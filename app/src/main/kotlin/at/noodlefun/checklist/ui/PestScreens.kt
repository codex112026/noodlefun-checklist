package at.noodlefun.checklist.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import at.noodlefun.checklist.R
import at.noodlefun.checklist.data.Forms
import at.noodlefun.checklist.data.Logic

private val BEFUND = listOf("ok" to "In Ordnung\n正常", "auffaellig" to "Auffällig\n异常")

// Chinesische Beschriftungen der Kontrollpunkte (nur zur Anzeige; gespeichert wird weiterhin der deutsche Text).
private val ZH_POS = mapOf(
    "Eingang / Gastraum" to "入口 / 客区",
    "Küche – Eingang" to "厨房 – 入口",
    "Lager – Lebensmittel" to "仓库 – 食品",
    "Lager / Umkleide" to "仓库 / 更衣室",
    "Übergang Küche" to "厨房过渡区",
    "Gastraum – rechts" to "客区 – 右侧",
    "WC – Bereich" to "卫生间区域",
    "Servicebereich" to "服务区",
)
private val ZH_DEVICE = mapOf("Ultraschallgerät" to "超声波驱鼠器", "Klebefalle" to "粘虫板", "Pheromonfalle" to "信息素诱捕器")
private val ZH_TARGET = mapOf("Ratten / Mäuse" to "老鼠 / 鼠类", "Kakerlaken" to "蟑螂", "Motten" to "飞蛾（食品蛾）", "Silberfische" to "衣鱼（蠹虫）")

private fun withZh(de: String, zh: String?): String = if (zh == null) de else "$de · $zh"

@Composable
fun KontrollblattScreen(vm: AppViewModel) {
    val d = vm.draft(Forms.SCHAEDLINGE)
    var showSign by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val def = Forms.schaedlinge

    FormScreen(def.de, def.zh, onBack = vm::back, badge = true) {
        Text("Alle 8 Kontrollpunkte laut Plan prüfen. · 按平面图检查全部 8 个点位。", style = MaterialTheme.typography.bodyMedium)
        for (p in Forms.pestPoints) {
            SectionCard {
                Text(
                    "${p.id} · " + withZh(p.position, ZH_POS[p.position]),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleSmall,
                )
                val zhDev = ZH_DEVICE[p.device]
                val zhTarget = ZH_TARGET[p.target]
                Text(
                    "${p.device} – ${p.target}" + if (zhDev != null && zhTarget != null) " · $zhDev – $zhTarget" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
                ChoiceButtons(BEFUND, d["p.${p.id}"], { d["p.${p.id}"] = it }, bad = setOf("auffaellig"))
                if (d["p.${p.id}"] == "auffaellig") {
                    TextInput(
                        label = "Feststellung / Maßnahme (Pflicht) · 发现/措施（必填）",
                        value = d["pm.${p.id}"],
                        onChange = { d["pm.${p.id}"] = it },
                        minLines = 2,
                        error = d["pm.${p.id}"].isBlank(),
                    )
                }
            }
        }
        TextInput("Weitere Feststellungen (optional) · 其他发现（可选）", d["note"], { d["note"] = it }, minLines = 2)
        SubmitSection(error) {
            error = when {
                Forms.pestPoints.any { d["p.${it.id}"].isBlank() } ->
                    "Bitte alle Kontrollpunkte beantworten. · 请完成所有点位。"
                Forms.pestPoints.any { d["p.${it.id}"] == "auffaellig" && d["pm.${it.id}"].isBlank() } ->
                    "Bei Auffälligkeit bitte Feststellung/Maßnahme eintragen. · 异常点位请填写发现/措施。"
                else -> null
            }
            if (error == null) showSign = true
        }
    }

    if (showSign) {
        SignatureDialog(
            initialName = vm.lastName,
            nameHistory = vm.recentNames(),
            onDismiss = { showSign = false },
            onConfirm = { name, bmp ->
                showSign = false
                val wasEditing = vm.isEditing(Forms.SCHAEDLINGE)
                val abnormal = Forms.pestPoints.filter { d["p.${it.id}"] == "auffaellig" }
                val firstText = abnormal.firstOrNull()?.let { d["pm.${it.id}"] }.orEmpty()
                vm.submit(Forms.SCHAEDLINGE, d.values(), name, bmp)
                val savedControl = vm.entries.value.filter { it.formId == Forms.SCHAEDLINGE }.maxByOrNull { it.timeMillis }
                vm.back()
                if (abnormal.isNotEmpty() && !wasEditing) {
                    val m = vm.draft(Forms.MASSNAHME)
                    m["controlId"] = savedControl?.id.orEmpty()
                    m["point"] = abnormal.first().id
                    m["befund"] = firstText
                    vm.toast("Auffälligkeit: bitte Maßnahmenblatt ausfüllen. · 有异常：请填写措施表。")
                    vm.go(Route.Form(Forms.MASSNAHME))
                }
            },
        )
    }
}

@Composable
fun MassnahmeScreen(vm: AppViewModel) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val latestPest = entries.filter { it.formId == Forms.SCHAEDLINGE }.maxByOrNull { it.timeMillis }
    val d = vm.draft(Forms.MASSNAHME)
    val activeControl = entries.firstOrNull { it.formId == Forms.SCHAEDLINGE && it.id == d["controlId"] } ?: latestPest
    val abnormalPoints = activeControl?.let { entry ->
        Forms.pestPoints.filter { entry.values["p.${it.id}"] == "auffaellig" }
    }.orEmpty()
    val completedPointIds = activeControl?.let { control ->
        entries.filter { it.formId == Forms.MASSNAHME && it.values["status"] == "erledigt" }
            .filter { it.values["controlId"] == control.id || (it.values["controlId"].isNullOrBlank() && it.timeMillis >= control.timeMillis) }
            .mapNotNull { it.values["point"] }.toSet()
    }.orEmpty()
    val pendingPoints = abnormalPoints.filterNot { it.id in completedPointIds }
    val availablePoints = if (vm.isEditing(Forms.MASSNAHME)) {
        (pendingPoints + abnormalPoints.filter { it.id == d["point"] } + listOfNotNull(Forms.pest(d["point"])))
            .distinctBy { it.id }
    } else pendingPoints
    var showSign by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val def = Forms.massnahme
    val point = Forms.pest(d["point"])
    LaunchedEffect(availablePoints, activeControl?.id) {
        if (availablePoints.isNotEmpty() && availablePoints.none { it.id == d["point"] }) {
            d["point"] = availablePoints.first().id
            d["befund"] = activeControl?.values?.get("pm.${availablePoints.first().id}").orEmpty()
            d["controlId"] = activeControl?.id.orEmpty()
        }
    }

    FormScreen(def.de, def.zh, onBack = vm::back, badge = true) {
        Text("Kontrollpunkt · 点位", fontWeight = FontWeight.SemiBold)
        if (abnormalPoints.isEmpty() && availablePoints.isEmpty()) {
            InfoNote("Im letzten Kontrollblatt wurde keine Auffälligkeit festgestellt. Das Maßnahmenblatt ist daher nicht verfügbar.\n最近一次检查没有发现异常，因此无需填写措施表。")
        } else if (availablePoints.isEmpty()) {
            InfoNote("Alle auffälligen Kontrollpunkte dieses Kontrollblatts sind als erledigt dokumentiert. Änderungen sind nur im Verlauf möglich.\n本次检查的异常点位均已完成；如需修改，请在历史记录中操作。")
        } else {
            RadioList(
                options = availablePoints.map { it.id to "${it.id} · ${it.position}" },
                selected = d["point"].takeIf { id -> availablePoints.any { it.id == id } }.orEmpty(),
                onSelect = {
                    d["point"] = it
                    d["controlId"] = activeControl?.id.orEmpty()
                    d["befund"] = activeControl?.values?.get("pm.$it").orEmpty()
                },
            )
        }
        if (availablePoints.isNotEmpty()) {
            if (point != null && availablePoints.any { it.id == point.id }) {
                Text("Gerät: ${point.device} · Zielschädling: ${point.target}", style = MaterialTheme.typography.bodySmall)
            }
            TextInput("Feststellung / Beobachtung · 发现/观察到的情况", d["befund"], { d["befund"] = it }, minLines = 2)
        TextInput("Sofortmaßnahme · 立即措施", d["sofort"], { d["sofort"] = it }, minLines = 2)
        TextInput("Weitere Maßnahmen / Ursache (optional) · 后续措施/原因（可选）", d["weitere"], { d["weitere"] = it }, minLines = 2)
        TextInput("Nachkontrolle am (TT.MM.JJJJ, optional) · 复查日期（可选）", d["nachkontrolle"], { d["nachkontrolle"] = it })
        Text("Status · 状态", fontWeight = FontWeight.SemiBold)
        ChoiceButtons(
            listOf("erledigt" to "Erledigt\n已完成", "offen" to "Weitere Kontrolle\n需继续跟进"),
            d["status"], { d["status"] = it }, bad = setOf("offen"),
        )
            SubmitSection(error) {
                error = when {
                    d["point"].isBlank() || availablePoints.none { it.id == d["point"] } -> "Bitte einen verfügbaren auffälligen Kontrollpunkt wählen. · 请选择可处理的异常点位。"
                    d["befund"].isBlank() || d["sofort"].isBlank() ->
                        "Feststellung und Sofortmaßnahme ausfüllen. · 请填写发现情况和立即措施。"
                    d["status"].isBlank() -> "Bitte Status wählen. · 请选择状态。"
                    else -> null
                }
                if (error == null) showSign = true
            }
        }
    }

    if (showSign) {
        SignatureDialog(
            initialName = vm.lastName,
            nameHistory = vm.recentNames(),
            onDismiss = { showSign = false },
            onConfirm = { name, bmp ->
                showSign = false
                vm.submit(Forms.MASSNAHME, d.values(), name, bmp)
                vm.back()
            },
        )
    }
}

@Composable
fun PestInfoScreen(vm: AppViewModel) {
    var zoom by remember { mutableStateOf(false) }
    if (zoom) ZoomImageDialog(R.drawable.pest_plan) { zoom = false }
    FormScreen("Schädlingsmonitoring – Anweisung", "虫害监测 – 员工须知", onBack = vm::back) {
        Text("Standort: Alser Straße 19/5, 1080 Wien", style = MaterialTheme.typography.bodySmall)
        SectionCard {
            Text("WICHTIG – Diese Regeln gelten für alle Mitarbeiter", fontWeight = FontWeight.Bold)
            Text(
                "1. Lebensmittel immer geschlossen und sauber lagern.\n" +
                    "2. Krümel, Lebensmittelreste und verschüttete Flüssigkeiten sofort entfernen.\n" +
                    "3. Türen und Zugänge nicht unnötig offen stehen lassen.\n" +
                    "4. Schädlingsfallen und Monitoringboxen nicht verschieben, öffnen oder entfernen.\n" +
                    "5. Jede Auffälligkeit sofort der verantwortlichen Person melden.",
            )
        }
        SectionCard {
            Text("1. Lebensmittel & Lagerung", fontWeight = FontWeight.SemiBold)
            Text(
                "• Lebensmittel nach der Arbeit wieder verschließen.\n" +
                    "• Verpackungen sauber und unbeschädigt halten.\n" +
                    "• Keine offenen Lebensmittel unnötig stehen lassen.\n" +
                    "• Lagerbereiche ordentlich halten und Lebensmittelreste sofort entfernen.",
            )
            Text("2. Küche, Gastraum & Abfall", fontWeight = FontWeight.SemiBold)
            Text(
                "• Arbeitsflächen nach der Tätigkeit sauber hinterlassen.\n" +
                    "• Lebensmittelreste und Abfälle sofort beseitigen.\n" +
                    "• Unter und hinter Geräten auf Krümel oder Rückstände achten.\n" +
                    "• Abfallbehälter nicht überfüllen und Verschüttetes sofort reinigen.",
            )
        }
        SectionCard {
            Text("3. Schädlingsmonitoring – richtig reagieren", fontWeight = FontWeight.SemiBold)
            Text(
                "Lebendes oder totes Insekt: Nicht berühren oder eigenständig entfernen. Sofort verantwortliche Person informieren.\n\n" +
                    "Kakerlake oder Verdacht auf Kakerlake: Nicht sprühen und nicht selbst bekämpfen. Fundstelle merken und sofort melden.\n\n" +
                    "Motte / Lebensmittelmotte: Betroffenen Bereich melden. Lebensmittel nicht eigenständig entsorgen.\n\n" +
                    "Maus/Ratte oder Spuren: Nicht anfassen. Bereich melden und verantwortliche Person informieren.\n\n" +
                    "Falle / Monitoringbox beschädigt oder verschoben: Nicht selbst umstellen oder entfernen. Sofort melden.",
            )
        }
        SectionCard {
            Text("4. Was Mitarbeiter nicht machen dürfen", fontWeight = FontWeight.SemiBold)
            Text(
                "• Keine Fallen eigenständig öffnen, umstellen oder entsorgen.\n" +
                    "• Keine Schädlingsbekämpfungsmittel eigenständig einsetzen.\n" +
                    "• Befall nicht selbst behandeln und anschließend verschweigen.\n" +
                    "• Monitoringgeräte nicht als Ablagefläche verwenden.",
            )
        }
        SectionCard {
            Text("MELDEPFLICHT", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
            Text(
                "Bei jedem Verdacht auf Schädlingsbefall sofort die verantwortliche Person informieren. " +
                    "Die weitere Dokumentation und Maßnahme erfolgt gemäß Schädlingsmonitoring-Plan, Kontrollblatt und Maßnahmenblatt.",
            )
        }
        Text("Plan der Kontrollpunkte · 点位平面图", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("Antippen zum Vergrößern · 点击图片放大", style = MaterialTheme.typography.bodySmall)
        Image(
            painter = painterResource(R.drawable.pest_plan),
            contentDescription = "Schädlingsmonitoring Plan",
            modifier = Modifier.fillMaxWidth().clickable { zoom = true },
            contentScale = ContentScale.FillWidth,
        )
        SectionCard {
            for (p in Forms.pestPoints) {
                Text("${p.id}  ${p.position} – ${p.device} (${p.target})", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
