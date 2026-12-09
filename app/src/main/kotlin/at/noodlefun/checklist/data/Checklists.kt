package at.noodlefun.checklist.data

data class ChecklistDef(
    val id: String,
    val de: String,
    val zh: String,
    val frequencyDe: String,
)

/** Uebersicht der Checklisten (Phase 1: nur Anzeige, Ausfuellen folgt in Phase 2). */
object Checklists {
    val all = listOf(
        ChecklistDef("kuehl", "Kühltemperaturkontrolle", "冷藏温度检查", "täglich"),
        ChecklistDef("wareneingang", "Wareneingangskontrolle", "进货验收检查", "bei jeder Lieferung"),
        ChecklistDef("reinigung", "Reinigungs- und Desinfektionsplan", "清洁与消毒计划", "täglich / wöchentlich / monatlich"),
        ChecklistDef("getraenke", "Getränke-Tagesprotokoll", "饮料每日记录", "täglich, Inventur monatlich"),
        ChecklistDef("schaedlinge", "Schädlingsmonitoring", "虫害监测", "monatlich (Maßnahmenblatt bei Auffälligkeit)"),
    )
}
