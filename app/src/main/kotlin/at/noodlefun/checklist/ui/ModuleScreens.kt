package at.noodlefun.checklist.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.noodlefun.checklist.data.Logic
import at.noodlefun.checklist.data.Modules

private val GreenOk = Color(0xFF2E7D32)

/** Eigene Seite einer Kachel: Ausfuellen, Aufzeichnungen, Drucken/PDF, Archiv, Einstellungen. */
@Composable
fun ModuleHubScreen(vm: AppViewModel, moduleId: String) {
    val module = Modules.get(moduleId)
    val entries by vm.entries.collectAsStateWithLifecycle()
    val lists by vm.lists.collectAsStateWithLifecycle()
    val status = Logic.statusFor(module.forms.first().formId, entries, lists)

    FormScreen(module.de, module.zh, onBack = vm::back) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ModuleIcon(module.icon, Modifier.size(56.dp))
            Text(
                status.text,
                color = if (status.ok) GreenOk else MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.SemiBold,
            )
        }

        when (moduleId) {
            "notlicht" -> Text(
                "Laut Bescheid (Auflage 3): Funktion monatlich prüfen; einmal jährlich Kapazitätskontrolle (Netz abschalten, mindestens 1 Stunde beobachten). " +
                    "Prüfbefunde mindestens 2 Jahre in der Betriebsanlage aufbewahren.\n" +
                    "批文要求：每月检查功能；每年一次电池容量检查（断电观察至少1小时）；记录在店内至少保存2年。",
                style = MaterialTheme.typography.bodySmall,
            )
            "schaedlinge" -> Text(
                "Kontrolle monatlich. Bei Auffälligkeit zusätzlich das Maßnahmenblatt ausfüllen. · 每月检查一次；发现异常时另填措施表。",
                style = MaterialTheme.typography.bodySmall,
            )
            else -> {}
        }

        Text("Ausfüllen · 填写", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        for (f in module.forms) {
            Button(onClick = { vm.go(Route.Form(f.formId)) }, modifier = Modifier.fillMaxWidth()) {
                Text("${f.fillDe} · ${f.fillZh}")
            }
        }

        Text("Aufzeichnungen · 记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        for (f in module.forms) {
            OutlinedButton(onClick = { vm.go(Route.History(f.formId)) }, modifier = Modifier.fillMaxWidth()) {
                Text("${f.histDe} · ${f.histZh}")
            }
        }

        Text("Drucken & Archiv · 打印与归档", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OutlinedButton(onClick = { vm.go(Route.Export(module.id)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Drucken / PDF erstellen · 打印 / 生成PDF")
        }
        OutlinedButton(onClick = { vm.go(Route.Archive(module.id)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Archiv (Monatsberichte) · 归档（月度报告）")
        }

        if (moduleId == "schaedlinge") {
            OutlinedButton(onClick = { vm.go(Route.PestInfo) }, modifier = Modifier.fillMaxWidth()) {
                Text("Anweisung & Plan ansehen · 须知与平面图")
            }
        }

        OutlinedButton(onClick = { vm.go(Route.ModuleSettings(module.id)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Einstellungen dieser Tabelle · 本表设置")
        }
    }
}

/** Einstellungen einer einzelnen Kachel. */
@Composable
fun ModuleSettingsScreen(vm: AppViewModel, moduleId: String) {
    val module = Modules.get(moduleId)
    FormScreen("Einstellungen · ${module.de}", "设置 · ${module.zh}", onBack = vm::back) {
        SectionCard {
            CheckRow(
                checked = module.id !in vm.hiddenModules,
                onChange = { vm.setModuleVisible(module.id, it) },
            ) {
                Text("Auf der Startseite anzeigen · 在首页显示", fontWeight = FontWeight.SemiBold)
                Text(
                    "Ausgeblendete Tabellen verschwinden von der Startseite; bisherige Daten, PDFs und die Synchronisierung bleiben unverändert. · " +
                        "隐藏后首页不再显示；已有数据、PDF和同步不受影响。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        val key = module.listKey
        if (key != null) {
            Button(onClick = { vm.go(Route.ListEdit(key)) }, modifier = Modifier.fillMaxWidth()) {
                Text("${module.listDe} · ${module.listZh}")
            }
        } else {
            Text(
                "Für diese Tabelle gibt es keine bearbeitbaren Listen. · 本表没有可编辑的列表。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Alle Kacheln ein-/ausblenden. */
@Composable
fun ModuleVisibilityScreen(vm: AppViewModel) {
    FormScreen("Tabellen ein-/ausblenden", "显示/隐藏表格", onBack = vm::back) {
        Text(
            "Nicht benötigte Tabellen auf der Startseite ausblenden. · 隐藏不需要的表格。",
            style = MaterialTheme.typography.bodySmall,
        )
        for (m in Modules.all) {
            SectionCard {
                CheckRow(checked = m.id !in vm.hiddenModules, onChange = { vm.setModuleVisible(m.id, it) }) {
                    Text("${m.de} · ${m.zh}", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
