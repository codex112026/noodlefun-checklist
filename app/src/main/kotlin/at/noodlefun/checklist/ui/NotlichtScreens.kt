package at.noodlefun.checklist.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.noodlefun.checklist.data.Forms
import at.noodlefun.checklist.data.ListKeys
import at.noodlefun.checklist.data.Logic
import at.noodlefun.checklist.data.Tz
import at.noodlefun.checklist.data.fmtDate
import java.time.LocalDate

private val GreenOk = Color(0xFF2E7D32)

@Composable
fun LightHubScreen(vm: AppViewModel) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val annual = Logic.annualLightStatus(entries)

    FormScreen("Sicherheitsbeleuchtung", "出口标志灯（应急照明）", onBack = vm::back) {
        Text(
            "Laut Betriebsanlagen-Bescheid (Auflage 3): Funktion monatlich von einer unterwiesenen Person manuell prüfen; " +
                "einmal jährlich Kapazitätskontrolle der Batterie. Prüfbefunde mindestens 2 Jahre in der Betriebsanlage aufbewahren.\n" +
                "批文要求：每月由受培训人员手动检查功能；每年检查一次电池容量；检查记录在店内至少保存2年。",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            annual.text,
            color = if (annual.ok) GreenOk else MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.SemiBold,
        )
        Button(onClick = { vm.go(Route.Form(Forms.NOTLICHT)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Monatliche Funktionsprüfung · 每月功能检查")
        }
        Button(onClick = { vm.go(Route.Form(Forms.NOTLICHT_JAHR)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Jährliche Kapazitätsprüfung erfassen · 记录年度电池容量检查")
        }
        OutlinedButton(onClick = { vm.go(Route.History(Forms.NOTLICHT)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Verlauf Monatsprüfungen · 每月检查记录")
        }
        OutlinedButton(onClick = { vm.go(Route.History(Forms.NOTLICHT_JAHR)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Verlauf Jahresprüfungen · 年度检查记录")
        }
    }
}

@Composable
fun NotlichtScreen(vm: AppViewModel) {
    val lists by vm.lists.collectAsStateWithLifecycle()
    val lights = lists[ListKeys.LIGHTS].orEmpty().filter { it.active }
    val d = vm.draft(Forms.NOTLICHT)
    var showSign by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val def = Forms.notlicht

    fun lightBad(id: String): Boolean = listOf("s", "a", "b").any { d["$it.$id"] == "nein" }
    val anyBad = lights.any { lightBad(it.id) }

    FormScreen(def.de, def.zh, onBack = vm::back) {
        Text(
            "Prüfweise (Prüftaste bzw. kurze Netztrennung) laut Herstellerangabe. · 测试方法按厂家说明（测试键或短暂断电）。",
            style = MaterialTheme.typography.bodySmall,
        )
        if (lights.isEmpty()) {
            Text("Keine Leuchten angelegt (Einstellungen → Ausgangsleuchten). · 请先在设置中添加出口标志灯。")
        } else {
            OutlinedButton(
                onClick = {
                    for (li in lights) {
                        d["s.${li.id}"] = "ja"
                        d["a.${li.id}"] = "ja"
                        d["b.${li.id}"] = "ja"
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Alles in Ordnung · 全部正常") }
            Text(
                "Nur nach tatsächlicher Prüfung verwenden. · 请在实际检查之后再使用。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        for (li in lights) {
            SectionCard {
                Text(li.name, fontWeight = FontWeight.SemiBold)
                val pos = li.attr("pos")
                if (pos.isNotBlank()) Text(pos, style = MaterialTheme.typography.bodySmall)
                Text("Sichtkontrolle: unbeschädigt, nicht verdeckt, Symbol gut lesbar? · 外观：未损坏、未被遮挡、图标清晰？")
                ChoiceButtons(YES_NO, d["s.${li.id}"], { d["s.${li.id}"] = it }, bad = setOf("nein"))
                Text("Betriebsanzeige (Ladekontrolle / grüne LED) leuchtet? · 运行指示灯（绿灯）亮？")
                ChoiceButtons(YES_NO, d["a.${li.id}"], { d["a.${li.id}"] = it }, bad = setOf("nein"))
                Text("Batteriebetrieb: Leuchte brennt beim Test? · 电池供电：测试时灯亮？")
                ChoiceButtons(YES_NO, d["b.${li.id}"], { d["b.${li.id}"] = it }, bad = setOf("nein"))
            }
        }
        if (anyBad) {
            TextInput(
                label = "Mangel / Maßnahme (Pflicht) · 缺陷/措施（必填）",
                value = d["note"],
                onChange = { d["note"] = it },
                minLines = 2,
                error = d["note"].isBlank(),
            )
        }
        SubmitSection(error) {
            error = when {
                lights.isEmpty() -> "Keine Leuchten vorhanden. · 没有灯。"
                lights.any { li -> listOf("s", "a", "b").any { d["$it.${li.id}"].isBlank() } } ->
                    "Bitte alle Prüfpunkte beantworten. · 请完成所有检查项。"
                anyBad && d["note"].isBlank() -> "Bei Mängeln ist eine Maßnahme Pflicht. · 有缺陷时必须填写措施。"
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
                val values = LinkedHashMap(d.values())
                for (li in lights) values["n.${li.id}"] = li.name
                vm.submit(Forms.NOTLICHT, values, name, bmp)
                vm.back()
            },
        )
    }
}

@Composable
fun NotlichtJahrScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val d = vm.draft(Forms.NOTLICHT_JAHR)
    var showSign by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val def = Forms.notlichtJahr

    val date: LocalDate? = try {
        if (d["datum"].isBlank()) null else LocalDate.parse(d["datum"])
    } catch (e: Exception) {
        null
    }
    val needNote = d["kapazitaet"] == "nein" || d["ergebnis"] == "maengel"

    FormScreen(def.de, def.zh, onBack = vm::back) {
        Text(
            "Einmal jährlich, durchgeführt von einer befugten Person: Batterieanlage durch Unterbrechung der Netzversorgung des Ladegerätes einer Kapazitätskontrolle unterziehen. Mindestleuchtdauer: 1 Stunde. · " +
                "每年一次，由有资质的人员切断充电器供电后检查电池容量；最短亮灯时间1小时。",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(
            onClick = { pickDate(context, date ?: LocalDate.now(Tz.vienna)) { d["datum"] = it.toString() } },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Prüfdatum · 检查日期: " + (date?.let { fmtDate(it) } ?: "bitte wählen · 请选择")) }
        if (date != null) {
            Text(
                "Nächste Prüfung bis · 下次检查截止: ${fmtDate(date.plusYears(1))}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        TextInput("Prüfer / Firma · 检查人/公司", d["firma"], { d["firma"] = it })
        Text("Mindestleuchtdauer von 1 Stunde erreicht? · 亮灯时间达到1小时？")
        ChoiceButtons(YES_NO, d["kapazitaet"], { d["kapazitaet"] = it }, bad = setOf("nein"))
        Text("Ergebnis · 结果")
        ChoiceButtons(
            listOf("ok" to "Ohne Mängel\n无缺陷", "maengel" to "Mängel festgestellt\n发现缺陷"),
            d["ergebnis"], { d["ergebnis"] = it }, bad = setOf("maengel"),
        )
        if (needNote) {
            TextInput(
                label = "Mängel / Maßnahmen (Pflicht) · 缺陷/措施（必填）",
                value = d["mangel"],
                onChange = { d["mangel"] = it },
                minLines = 2,
                error = d["mangel"].isBlank(),
            )
        }
        TextInput("Prüfbefund-Nr. / Berichtsnummer (optional) · 报告编号（可选）", d["befundnr"], { d["befundnr"] = it })
        Text(
            "Den Prüfbefund (Papier oder PDF) mindestens 2 Jahre in der Betriebsanlage aufbewahren. · 检查报告请在店内至少保存2年。",
            style = MaterialTheme.typography.bodySmall,
        )
        SubmitSection(error) {
            error = when {
                date == null -> "Bitte Prüfdatum wählen. · 请选择检查日期。"
                date.isAfter(Logic.today()) -> "Das Prüfdatum liegt in der Zukunft. · 检查日期在未来。"
                d["firma"].isBlank() -> "Bitte Prüfer / Firma eintragen. · 请填写检查人/公司。"
                d["kapazitaet"].isBlank() || d["ergebnis"].isBlank() -> "Bitte alle Fragen beantworten. · 请回答全部问题。"
                needNote && d["mangel"].isBlank() -> "Bei Mängeln ist eine Maßnahme Pflicht. · 有缺陷时必须填写措施。"
                else -> null
            }
            if (error == null) showSign = true
        }
    }

    if (showSign && date != null) {
        SignatureDialog(
            initialName = vm.lastName,
            nameHistory = vm.recentNames(),
            onDismiss = { showSign = false },
            onConfirm = { name, bmp ->
                showSign = false
                val values = LinkedHashMap(d.values())
                values["faellig"] = date.plusYears(1).toString()
                vm.submit(Forms.NOTLICHT_JAHR, values, name, bmp)
                vm.back()
            },
        )
    }
}
