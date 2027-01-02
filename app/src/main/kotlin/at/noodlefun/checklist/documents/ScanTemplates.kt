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
    fun allowed()=owner.isNotBlank() && !store.inSession && !store.activationPending && !store.permissionTestMode &&
        !store.pendingTestQuarantineAck && store.permissionCanView && "wareneingang" in store.permissionVisibleForms &&
        owner==ownerFor(store)
    private fun read()=JSONObject(prefs.getString(owner,"{}") ?: "{}")
    private fun rules(data:JSONObject)=data.keys().asSequence().map { data.getJSONObject(it) }

    fun suggest(text:String, key:String, base:DocumentInfo):DocumentInfo {
        if(key.isEmpty() || !allowed())return base
        val data=read()
        val cloud=JSONObject(prefs.getString(cacheKey,"{}") ?: "{}")
        for(id in cloud.keys())data.put(id,cloud.getJSONObject(id))
        val matching=rules(data).filter { it.getString("issuer")==key &&
            it.optBoolean("enabled",true) && (it.optString("status")=="enabled" || it.getInt("count")>=3) }.toList()
        val name=matching.map { it.getString("supplier") }.distinctBy { it.lowercase(Locale.ROOT) }
            .singleOrNull() ?: return base
        if(matching.count { it.getString("kind")==base.type }>1)return base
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

    fun confirmed(key:String, info:DocumentInfo):Boolean=synchronized(lock) {
        if(key.isBlank() || !allowed() || !store.permissionCanFill || !info.valid)return@synchronized false
        if(!Regex("""[\p{L}\d &.'’/-]{2,96}""").matches(info.supplier))return@synchronized false
        val parts=Regex("""([A-Z]{1,8}-?)(\d{3,16})""").matchEntire(info.number.uppercase(Locale.ROOT)) ?: return@synchronized false
        val data=read()
        val id=shaBytes(listOf(key,info.type,info.supplier.lowercase(Locale.ROOT),parts.groupValues[1],
            parts.groupValues[2].length.toString()).joinToString("|").toByteArray())
        val row=data.optJSONObject(id) ?: JSONObject().put("issuer",key).put("kind",info.type)
            .put("supplier",info.supplier).put("prefix",parts.groupValues[1]).put("digits",parts.groupValues[2].length)
            .put("count",0).put("votes",JSONObject())
        val digest=shaBytes(("$owner|$key|"+info.type+"|"+parts.value).toByteArray())
        val votes=row.getJSONObject("votes")
        if(row.getInt("count")<3 && rules(data).none { it.optJSONObject("votes")?.has(digest)==true }){
            votes.put(digest,true)
            row.put("count",votes.length())
            data.put(id,row)
        }
        // Old owner-scoped votes stay local. Only this confirmed number is eligible.
        val numberHash=shaBytes(("$key|"+info.type+"|"+parts.value).toByteArray())
        val pending=queue()
        if(!pending.has(numberHash)){
            pending.put(numberHash,JSONObject().put("id",id).put("issuer",key).put("kind",info.type)
                .put("supplier",info.supplier).put("prefix",parts.groupValues[1])
                .put("digits",parts.groupValues[2].length).put("number_hash",numberHash))
        }
        if(!allowed() || !store.permissionCanFill)return@synchronized false
        check(prefs.edit().putString(owner,data.toString()).putString(queueKey,pending.toString()).commit())
        true
    }

    private val queueKey="queue:$owner"
    private val cacheKey="cloud:$owner"
    private fun queue()=JSONObject(prefs.getString(queueKey,"{}") ?: "{}")
    fun pending()=synchronized(lock) {
        val q=queue()
        q.keys().asSequence().take(32).map { q.getJSONObject(it) }.toList()
    }
    fun hasPending()=synchronized(lock){ queue().length()>0 }
    fun acknowledge(hash:String)=synchronized(lock) {
        val q=queue()
        q.remove(hash)
        check(prefs.edit().putString(queueKey,q.toString()).commit())
    }
    fun refresh(response:JSONObject){
        val rows=response.getJSONArray("templates")
        val cloud=JSONObject()
        for(i in 0 until rows.length()){
            val t=rows.getJSONObject(i)
            val status=t.getString("status")
            require(status in setOf("auto","enabled","disabled","deleted"))
            val active=status=="enabled" || (status=="auto" && t.getInt("votes")>=3)
            require(t.getInt("digits") in 3..16 && Regex("[A-Z]{1,8}-?").matches(t.getString("prefix")))
            require(t.getString("kind") in setOf("RN","LS"))
            t.getString("issuer")
            t.getString("supplier")
            cloud.put(t.getString("id"),t.put("enabled",active).put("count",t.getInt("votes")))
        }
        if(allowed())check(prefs.edit().putString(cacheKey,cloud.toString()).commit())
    }
    private companion object { val lock=Any() }
}
