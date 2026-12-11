package at.noodlefun.checklist.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.noodlefun.checklist.data.Forms
import at.noodlefun.checklist.data.ListKeys
import at.noodlefun.checklist.data.Logic

private val GreenOk = Color(0xFF2E7D32)

private val GROUPS = listOf(
    "täglich" to "Täglich · 每日",
    "wöchentlich" to "Wöchentlich · 每周",
    "monatlich / bei Bedarf" to "Monatlich / bei Bedarf · 每月/按需",
    "" to "Häufigkeit noch nicht festgelegt · 频率待定",
)

@Composable
fun ReinigungScreen(vm: AppViewModel) {
    val lists by vm.lists.collectAsStateWithLifecycle()
    val entries by vm.entries.collectAsStateWithLifecycle()
    val tasks = lists[ListKeys.CLEANING].orEmpty().filter { it.active }
    val d = vm.draft(Forms.REINIGUNG)
    var showSign by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val def = Forms.reinigung

    FormScreen(def.de, def.zh, onBack = vm::back) {
        Text(
            "Erledigte Aufgaben abhaken. Methode und Mittel stehen unter jeder Aufgabe. · 请勾选已完成的项目。",
            style = MaterialTheme.typography.bodySmall,
        )
        for ((freq, title) in GROUPS) {
            val inGroup = tasks.filter {
                val f = it.attr("freq")
                if (freq.isEmpty()) f !in GROUPS.map { g -> g.first }.filter { g -> g.isNotEmpty() } else f == freq
            }
            if (inGroup.isEmpty()) continue
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            SectionCard {
                for (t in inGroup) {
                    val doneLabel = Logic.cleaningDoneLabel(t.attr("freq"), Logic.lastDone(entries, t.id))
                    CheckRow(
                        checked = d["c.${t.id}"] == "1",
                        onChange = { d["c.${t.id}"] = if (it) "1" else "" },
                    ) {
                        Text(t.name, fontWeight = FontWeight.SemiBold)
                        val zh = t.attr("zh")
                        if (zh.isNotBlank()) Text(zh, style = MaterialTheme.typography.bodySmall)
                        val info = listOf(
                            t.attr("how").takeIf { it.isNotBlank() }?.let { "Wie: $it" },
                            t.attr("agent").takeIf { it.isNotBlank() }?.let { "Mittel: $it" },
                            t.attr("contact").takeIf { it.isNotBlank() }?.let { "Einwirkzeit: $it" },
                        ).filterNotNull()
                        if (info.isNotEmpty()) {
                            Text(info.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                        }
                        if (doneLabel != null) {
                            Text(doneLabel, style = MaterialTheme.typography.labelSmall, color = GreenOk)
                        }
                    }
                }
            }
        }
        TextInput("Bemerkung (optional) · 备注（可选）", d["note"], { d["note"] = it }, minLines = 2)
        SubmitSection(error) {
            val any = tasks.any { d["c.${it.id}"] == "1" }
            error = if (any) null else "Bitte mindestens eine Aufgabe abhaken. · 请至少勾选一项。"
            if (any) showSign = true
        }
    }

    if (showSign) {
        SignatureDialog(
            initialName = vm.lastName,
            nameHistory = vm.recentNames(),
            onDismiss = { showSign = false },
            onConfirm = { name, bmp ->
                showSign = false
                vm.submit(Forms.REINIGUNG, d.values(), name, bmp)
                vm.back()
            },
        )
    }
}
