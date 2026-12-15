package at.noodlefun.checklist.data

enum class IconKind { COOLING, DELIVERY, CLEANING, DRINKS, PEST, LIGHT }

/** Ein Formular eines Moduls mit den Beschriftungen fuer "Ausfuellen" und "Aufzeichnungen". */
data class FormOption(
    val formId: String,
    val fillDe: String,
    val fillZh: String,
    val histDe: String,
    val histZh: String,
)

/** Eine Kachel auf der Startseite (kann mehrere zusammengehoerige Formulare enthalten). */
data class FormModule(
    val id: String,
    val de: String,
    val zh: String,
    val icon: IconKind,
    val forms: List<FormOption>,
    val listKey: String?,
    val listDe: String,
    val listZh: String,
) {
    val formIds: List<String> get() = forms.map { it.formId }
}

object Modules {
    val all = listOf(
        FormModule(
            "kuehl", "Kühltemperatur", "冷藏温度", IconKind.COOLING,
            listOf(FormOption(Forms.KUEHL, "Ausfüllen", "填写", "Aufzeichnungen ansehen", "查看记录")),
            ListKeys.DEVICES, "Geräte & Sollwerte bearbeiten", "编辑设备与标准温度",
        ),
        FormModule(
            "wareneingang", "Wareneingang", "进货验收", IconKind.DELIVERY,
            listOf(FormOption(Forms.WARE, "Ausfüllen", "填写", "Aufzeichnungen ansehen", "查看记录")),
            null, "", "",
        ),
        FormModule(
            "reinigung", "Reinigung & Desinfektion", "清洁消毒", IconKind.CLEANING,
            listOf(FormOption(Forms.REINIGUNG, "Ausfüllen", "填写", "Aufzeichnungen ansehen", "查看记录")),
            ListKeys.CLEANING, "Reinigungsplan bearbeiten", "编辑清洁计划",
        ),
        FormModule(
            "getraenke", "Getränke", "饮料", IconKind.DRINKS,
            listOf(FormOption(Forms.GETRAENKE, "Ausfüllen", "填写", "Aufzeichnungen ansehen", "查看记录")),
            ListKeys.DRINKS, "Getränkeliste bearbeiten", "编辑饮料列表",
        ),
        FormModule(
            "schaedlinge", "Schädlingsmonitoring", "虫害监测", IconKind.PEST,
            listOf(
                FormOption(Forms.SCHAEDLINGE, "Kontrollblatt ausfüllen", "填写检查表", "Verlauf Kontrollblätter", "检查记录"),
                FormOption(Forms.MASSNAHME, "Maßnahmenblatt ausfüllen", "填写措施表", "Verlauf Maßnahmenblätter", "措施记录"),
            ),
            null, "", "",
        ),
        FormModule(
            "notlicht", "Sicherheitslicht", "出口标志灯", IconKind.LIGHT,
            listOf(
                FormOption(Forms.NOTLICHT, "Monatliche Funktionsprüfung", "每月功能检查", "Verlauf Monatsprüfungen", "每月检查记录"),
                FormOption(Forms.NOTLICHT_JAHR, "Jährliche Eigenprüfung (Strom aus)", "年度自检（断电观察）", "Verlauf Jahresprüfungen", "年度检查记录"),
            ),
            ListKeys.LIGHTS, "Ausgangsleuchten bearbeiten", "编辑出口标志灯",
        ),
    )

    fun get(id: String): FormModule = all.first { it.id == id }
}
