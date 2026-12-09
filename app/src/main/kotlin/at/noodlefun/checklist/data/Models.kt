package at.noodlefun.checklist.data

/** Ein gespeicherter Eintrag (unveraenderlich nach dem Speichern). */
data class Entry(
    val id: String,
    val formId: String,
    val timeMillis: Long,
    val values: Map<String, String>,
    val signerName: String,
)

/** Eintrag einer verwaltbaren Liste (Geraete, Getraenke, Reinigungsplan). */
data class ManagedItem(
    val id: String,
    val name: String,
    val attrs: Map<String, String> = emptyMap(),
    val active: Boolean = true,
) {
    fun attr(key: String): String = attrs[key].orEmpty()
}
