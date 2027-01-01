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
    val matches = suppliers.filter { it.isNotBlank() }.distinct()
        .filter { Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(it) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).containsMatchIn(t) }
        .sortedByDescending { it.length }
    // Only suggest an unambiguous issuer from the letterhead, never the address block.
    val company = Regex("""(?i)^(\p{L}[\p{L}\d &.'’/-]{1,75}?\s+(?:GmbH(?:\s*&\s*Co\.?\s*KG)?|Ges\.?m\.?b\.?H\.?|AG|KG|OG|e\.U\.?))(?=$|\s+[-–]\s+)""")
    val header = t.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(14)
        .takeWhile { !Regex("""(?i)^(?:Firma\b|Kunde\b|Rechnungsadresse|Lieferadresse|Rechnung\b|An\s+|Empfänger|Noodle\s*Fun\b)""").containsMatchIn(it) }
        .mapNotNull { company.find(it)?.groupValues?.get(1) }
        .filterNot { it.contains("Noodle Fun", ignoreCase = true) }
        .distinctBy { it.lowercase(Locale.ROOT) }.singleOrNull()
    val supplier = if (matches.isEmpty()) header.orEmpty()
        else matches.first().takeIf { first -> matches.drop(1).all { first.contains(it,true) } }.orEmpty()

    val invoice = Regex("""(?i)\bRechnung(?:\s+(?:I{1,3}|1{1,3}))?\s*(?:s?[-–]?\s*Nr\.?|snummer|:)""")
    val delivery = Regex("""(?i)\bLieferschein\s*(?:Beleg\s*)?(?:[-–]?\s*Nr\.?|nummer|:)""")
    val number = Regex("""^\s*[:#]?\s*([A-Z0-9][A-Z0-9/-]{1,39})(?![A-Z0-9/.-])""",RegexOption.IGNORE_CASE)
    fun ids(label:Regex) = label.findAll(t).mapNotNull { match ->
        number.find(t.substring(match.range.last+1).take(100))?.groupValues?.get(1)
    }.filter { it.any(Char::isDigit) }.distinct().toList()
    val rn = ids(invoice)
    val ls = ids(delivery)
    val hasInvoice = invoice.containsMatchIn(t) || Regex("""(?i)\bRechnung\b""").containsMatchIn(t)
    val hasDelivery = delivery.containsMatchIn(t) || Regex("""(?i)\bLieferschein\b""").containsMatchIn(t)
    val type = when {
        rn.isNotEmpty() || (hasInvoice && !hasDelivery) -> "RN"
        hasDelivery && !hasInvoice -> "LS"
        else -> ""
    }
    val primary = when(type) {
        "RN" -> rn.singleOrNull()
        "LS" -> ls.singleOrNull()
        else -> null
    }.orEmpty()
    return DocumentInfo(supplier,type,primary)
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
