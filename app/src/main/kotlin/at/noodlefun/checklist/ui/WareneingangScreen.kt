package at.noodlefun.checklist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.noodlefun.checklist.data.Entry
import at.noodlefun.checklist.data.Forms
import at.noodlefun.checklist.data.IconKind
import at.noodlefun.checklist.data.Logic
import at.noodlefun.checklist.data.fmtDate

private val ACCEPT = listOf(
    "angenommen" to "Angenommen\n已接收",
    "teilweise" to "Teilweise\n部分接收",
    "abgelehnt" to "Zurückgew.\n退回",
)

/** Die letzten bis zu 10 verschiedenen Werte je Feld (neueste zuerst). */
private class WareHistory(
    val suppliers: List<String>,
    val wares: List<String>,
    val mengen: List<String>,
    val temps: List<String>,
)

private fun buildHistory(entries: List<Entry>): WareHistory {
    val mine = entries.filter { it.formId == Forms.WARE }.sortedByDescending { it.timeMillis }

    fun lineValues(e: Entry, key: String): List<String> {
        val n = e.values["lines"]?.toIntOrNull() ?: 0
        return (0 until n).mapNotNull { e.values["l$it.$key"] }
    }

    fun top(f: (Entry) -> List<String>): List<String> =
        mine.flatMap(f).filter { it.isNotBlank() }.distinct().take(10)

    return WareHistory(
        suppliers = top { listOfNotNull(it.values["supplier"]) },
        wares = top { lineValues(it, "ware") },
        mengen = top { lineValues(it, "menge") },
        temps = top { lineValues(it, "temp") },
    )
}

@Composable
fun WareneingangScreen(vm: AppViewModel) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val d = vm.draft(Forms.WARE)
    val n = d["lines"].toIntOrNull() ?: 1
    var showSign by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val def = Forms.ware

    val hist = remember(entries) { buildHistory(entries) }

    fun issue(i: Int): Boolean =
        d["l$i.pack"] == "nein" || d["l$i.fresh"] == "nein" || d["l$i.label"] == "nein" ||
            d["l$i.accept"] == "teilweise" || d["l$i.accept"] == "abgelehnt"

    FormScreen(def.de, def.zh, onBack = vm::back, icon = IconKind.DELIVERY) {
        val boxShape = RoundedCornerShape(18.dp)
        // Datum + Rechnungs-/Lieferscheinnummer
        Row(
            Modifier
                .fillMaxWidth()
                .clip(boxShape)
                .border(1.dp, TintBorder, boxShape)
                .background(CardBody)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(fmtDate(Logic.today()), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Box(Modifier.width(1.dp).height(32.dp).background(TintBorder))
            TextInput(
                label = "Rn.Nr / Ls.Nr.",
                value = d["docnr"],
                onChange = { d["docnr"] = it },
                modifier = Modifier.weight(1f),
            )
        }
        // Lieferant
        Row(
            Modifier
                .fillMaxWidth()
                .clip(boxShape)
                .border(1.dp, TintBorder, boxShape)
                .background(CardBody)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LineIcon(Li.Truck, Modifier.size(32.dp))
            Text("Lieferant · 供应商", fontWeight = FontWeight.Bold, modifier = Modifier.width(96.dp))
            OutlinedTextField(
                value = d["supplier"],
                onValueChange = { d["supplier"] = it },
                placeholder = { Text("Bitte eingeben · 请输入", color = Color(0xFF9A8F8C)) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = FieldShape,
                colors = fieldColors(),
            )
        }
        HistoryChips(hist.suppliers) { d["supplier"] = it }

        for (i in 0 until n) {
            HeaderCard(title = "Ware ${i + 1} · 货物 ${i + 1}", icon = Li.Package, ghost = Li.PackageOpen) {
                IconTextField(Li.Tag, "Ware / Produkt · 货物名称", d["l$i.ware"], { d["l$i.ware"] = it })
                HistoryChips(hist.wares) { d["l$i.ware"] = it }
                IconTextField(Li.Scale, "Menge · 数量 (z. B. 5 kg, 2 Kartons)", d["l$i.menge"], { d["l$i.menge"] = it })
                HistoryChips(hist.mengen) { d["l$i.menge"] = it }
                QuestionBlock(Li.PackageOpen, "Verpackung in Ordnung? · 包装完好？") {
                    ChoiceButtons(YES_NO, d["l$i.pack"], { d["l$i.pack"] = it }, bad = setOf("nein"), icons = YES_NO_ICONS)
                }
                QuestionBlock(Li.Sparkles, "Frische / Zustand in Ordnung? · 新鲜度/状态正常？") {
                    ChoiceButtons(YES_NO, d["l$i.fresh"], { d["l$i.fresh"] = it }, bad = setOf("nein"), icons = YES_NO_ICONS)
                }
                QuestionBlock(Li.Calendar, "Kennzeichnung / Datum in Ordnung? · 标识/日期正常？") {
                    ChoiceButtons(YES_NO, d["l$i.label"], { d["l$i.label"] = it }, bad = setOf("nein"), icons = YES_NO_ICONS)
                }
                TempField(
                    label = "Temperatur bei Anlieferung °C (nur Kühlware)\n到货温度（仅冷藏/冷冻货物）",
                    value = d["l$i.temp"],
                    onChange = { d["l$i.temp"] = it },
                )
                HistoryChips(hist.temps, " °C") { d["l$i.temp"] = it }
                Hairline()
                QuestionBlock(Li.ClipboardList, "Annahme · 验收结果") {
                    ChoiceButtons(
                        ACCEPT, d["l$i.accept"], { d["l$i.accept"] = it },
                        bad = setOf("teilweise", "abgelehnt"),
                        icons = mapOf("angenommen" to Li.CircleCheck, "teilweise" to Li.Package, "abgelehnt" to Li.Undo2),
                    )
                }
                if (issue(i)) {
                    TextInput(
                        label = "Abweichung / Maßnahme (Pflicht) · 偏差/措施（必填）",
                        value = d["l$i.note"],
                        onChange = { d["l$i.note"] = it },
                        minLines = 2,
                        error = d["l$i.note"].isBlank(),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton(
                text = "Weitere Ware · 添加货物",
                onClick = { d["lines"] = (n + 1).toString() },
                modifier = Modifier,
                icon = Li.Plus,
            )
            if (n > 1) {
                TextButton(onClick = {
                    d.removePrefix("l${n - 1}.")
                    d["lines"] = (n - 1).toString()
                }) { Text("Letzte entfernen · 删除最后一项") }
            }
        }
        SubmitSection(error) {
            var msg: String? = null
            if (d["supplier"].isBlank()) msg = "Bitte Lieferant eingeben. · 请填写供应商。"
            for (i in 0 until n) {
                if (msg != null) break
                if (d["l$i.ware"].isBlank() || d["l$i.menge"].isBlank()) {
                    msg = "Ware ${i + 1}: Produkt und Menge ausfüllen. · 货物${i + 1}：请填写名称和数量。"
                } else if (d["l$i.pack"].isBlank() || d["l$i.fresh"].isBlank() ||
                    d["l$i.label"].isBlank() || d["l$i.accept"].isBlank()
                ) {
                    msg = "Ware ${i + 1}: Alle Prüfpunkte beantworten. · 货物${i + 1}：请完成所有检查项。"
                } else if (issue(i) && d["l$i.note"].isBlank()) {
                    msg = "Ware ${i + 1}: Maßnahme eintragen. · 货物${i + 1}：请填写措施。"
                }
            }
            error = msg
            if (msg == null) showSign = true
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
                values["lines"] = n.toString()
                vm.submit(Forms.WARE, values, name, bmp)
                vm.back()
            },
        )
    }
}
