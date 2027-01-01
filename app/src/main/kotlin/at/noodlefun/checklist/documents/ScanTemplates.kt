package at.noodlefun.checklist.documents

import android.content.Context
import at.noodlefun.checklist.data.Store
import org.json.JSONObject
import java.util.Locale

internal fun issuerKey(text:String):String {
    val head=text.lineSequence().map { it.trim() }.take(18).takeWhile {
        !Regex("""(?i)^(Firma\b|Kunde\b|Rechnungsadresse|Lieferadresse|Rechnung\b|Empfänger|Noodle\s*Fun\b)""").containsMatchIn(it)
    }.joinToString("\n")
    val keys=Regex("""(?i)\bATU\s?(\d{8})\b""").findAll(head).map { "ATU"+it.groupValues[1] }.distinct().toList()
    if(keys.isNotEmpty())return keys.singleOrNull().orEmpty()
    return Regex("""(?i)\bwww\.([a-z0-9-]{2,50}\.[a-z]{2,12})\b""").findAll(head)
        .map { it.groupValues[1].lowercase(Locale.ROOT) }.distinct().singleOrNull().orEmpty()
}

internal class ScanTemplates(context:Context, private val store:Store, private val owner:String) {
    private val prefs=context.applicationContext.getSharedPreferences("scan_rules_v1",Context.MODE_PRIVATE)
    private fun allowed()=owner.isNotBlank() && !store.activationPending && !store.permissionTestMode &&
        !store.pendingTestQuarantineAck && store.permissionCanView && "wareneingang" in store.permissionVisibleForms &&
        owner==ownerFor(store)
    private fun read()=JSONObject(prefs.getString(owner,"{}") ?: "{}")
    private fun rules(data:JSONObject)=data.keys().asSequence().map { data.getJSONObject(it) }

    fun suggest(text:String, key:String, base:DocumentInfo):DocumentInfo {
        if(key.isEmpty() || !allowed())return base
        val matching=rules(read()).filter { it.getString("issuer")==key && it.getInt("count")>=3 &&
            it.optBoolean("enabled",true) }.toList()
        val name=matching.map { it.getString("supplier") }.distinct().singleOrNull() ?: return base
        if(base.supplier.isNotEmpty() && !base.supplier.equals(name,true))return base
        val result=base.copy(supplier=name)
        if(base.number.isNotEmpty() || base.type.isEmpty())return result
        val rule=matching.singleOrNull { it.getString("kind")==base.type } ?: return result
        val prefix=Regex.escape(rule.getString("prefix"))
        val digits=rule.getInt("digits")
        val label=if(base.type=="RN") "Rechnung" else "Lieferschein"
        val candidates=Regex("""(?i)\b$label\b[\s.:#-]{1,10}($prefix\d{$digits})(?![\p{L}\d/-])""")
            .findAll(text).map { it.groupValues[1] }.distinct().toList()
        return result.copy(number=candidates.singleOrNull().orEmpty())
    }

    fun confirmed(key:String, info:DocumentInfo)=synchronized(lock) {
        if(key.isBlank() || !allowed() || !store.permissionCanFill || !info.valid)return@synchronized
        if(!Regex("""[\p{L}\d &.'’/-]{2,96}""").matches(info.supplier))return@synchronized
        val parts=Regex("""([A-Z]{1,8}-?)(\d{3,16})""").matchEntire(info.number.uppercase(Locale.ROOT)) ?: return@synchronized
        val data=read()
        val id=shaBytes(listOf(key,info.type,info.supplier.lowercase(Locale.ROOT),parts.groupValues[1],
            parts.groupValues[2].length.toString()).joinToString("|").toByteArray())
        val row=data.optJSONObject(id) ?: JSONObject().put("issuer",key).put("kind",info.type)
            .put("supplier",info.supplier).put("prefix",parts.groupValues[1]).put("digits",parts.groupValues[2].length)
            .put("count",0).put("votes",JSONObject())
        if(row.getInt("count")>=3 || !row.optBoolean("enabled",true))return@synchronized
        if(!row.getString("supplier").equals(info.supplier,true) || row.getString("prefix")!=parts.groupValues[1] ||
            row.getInt("digits")!=parts.groupValues[2].length)return@synchronized
        val votes=row.getJSONObject("votes")
        val digest=shaBytes(("$owner|$key|"+info.type+"|"+parts.value).toByteArray())
        if(rules(data).any { it.optJSONObject("votes")?.has(digest)==true })return@synchronized
        votes.put(digest,true)
        row.put("count",votes.length())
        data.put(id,row)
        prefs.edit().putString(owner,data.toString()).apply()
    }
    private companion object { val lock=Any() }
}
