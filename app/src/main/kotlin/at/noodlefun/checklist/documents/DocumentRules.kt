package at.noodlefun.checklist.documents

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class DocumentInfo(val supplier: String, val type: String, val number: String) {
    val valid get() = supplier.isNotBlank() && number.isNotBlank() && type in setOf("LS", "RN")
}

internal data class Naming(val date: String = "yy-MM-dd", val separator: String = "_", val order: String = "date-supplier-type") {
    fun filename(day: LocalDate, info: DocumentInfo): String {
        require(info.valid)
        require(date in setOf("yy-MM-dd", "yyyy-MM-dd", "dd-MM-yy"))
        require(separator in setOf("_", "-"))
        require(order in setOf("date-supplier-type", "supplier-date-type", "supplier-type-date"))
        fun safe(s: String): String {
            val cleaned = s.trim().replace(Regex("[\\\\/:*?\"<>|%\\p{Cntrl}\\p{Cf}]"), "_")
                .replace(Regex("\\s+"), "_").replace('.', '_').trim(' ', '_')
            val out=StringBuilder()
            var bytes=0
            for(cp in cleaned.codePoints().toArray()){
                val part=String(Character.toChars(cp))
                val n=part.toByteArray(Charsets.UTF_8).size
                if(bytes+n>85)break
                out.append(part);bytes+=n
            }
            return out.toString().trimEnd(' ', '_').also {require(it.isNotBlank())}
        }
        val sections = mapOf("date" to day.format(DateTimeFormatter.ofPattern(date, Locale.ROOT)),
            "supplier" to safe(info.supplier), "type" to info.type + "-" + safe(info.number))
        return order.split('-').joinToString(separator) { sections.getValue(it) } + ".pdf"
    }
}

internal fun recognizeDocument(text: String, suppliers: List<String>): DocumentInfo {
    val t = text.replace('\u00a0', ' ')
    val supplier = suppliers.filter { it.isNotBlank() }.distinct()
        .filter { Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(it) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).containsMatchIn(t) }
        .sortedByDescending { it.length }
        .let { candidates -> candidates.firstOrNull()?.takeIf { first -> candidates.drop(1).all { first.contains(it,true) } } }.orEmpty()
    val ls = Regex("(?iu)\\bLieferschein(?:nummer|-?\\s*Nr\\.?)?\\b").containsMatchIn(t)
    val rn = Regex("(?iu)\\bRechnung(?:snummer|s?[- ]?\\s*Nr\\.?)?\\b").containsMatchIn(t)
    val type = if (ls && !rn) "LS" else if (rn && !ls) "RN" else ""
    val label = when(type) {"LS" -> "Lieferschein(?:nummer|-?\\s*Nr\\.?|(?=[ \t]*:))"; "RN" -> "Rechnung(?:snummer|s?[- ]?\\s*Nr\\.?|(?=[ \t]*:))"; else -> null}
    val numbers = label?.let { Regex("(?iu)\\b$it[ \\t]*[:#]?[ \\t]*([A-Z0-9][A-Z0-9/-]{1,39})(?![A-Z0-9/-])").findAll(t)
        .map { it.groupValues[1] }.filter { it.any(Char::isDigit) }.distinct().toList() }.orEmpty()
    return DocumentInfo(supplier,type,numbers.singleOrNull().orEmpty())
}

// Separate namespace for test drafts and jobs, never promoted to live transport.
internal fun scanOwner(owner:String,test:Boolean):String=if(test) "test-"+owner.ifEmpty{"local"} else owner
internal fun mayUploadScan(owner:String,requested:Boolean):Boolean=requested && owner.isNotBlank() && !owner.startsWith("test-")
internal fun validHomeDropToken(token:String):Boolean=Regex("^(?:hd_)?[a-f0-9]{64}$").matches(token)

// Recovery never promotes test jobs or silently crosses an unrelated destination.
internal fun mayRecoverDocument(eligible:Boolean,status:String,previousOwner:String,owner:String,previousDestination:String,destination:String):Boolean {
    if(!eligible || previousOwner.startsWith("test-") || owner.isBlank() || owner.startsWith("test-") || destination.isBlank())return false
    if(status!="quarantine" && !(status=="pending" && previousOwner!=owner))return false
    return previousDestination==destination || (previousDestination.isBlank() && previousOwner==owner)
}
