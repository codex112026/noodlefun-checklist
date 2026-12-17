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

    FormScreen(module.de, module.zh, onBack = vm::back, icon = module.icon) {
        StatusBanner(status.text, status.ok)

        when (moduleId) {
            "notlicht" -> InfoNote(
                "Laut Bescheid (Auflage 3): Funktion monatlich prüfen; einmal jährlich Kapazitätskontrolle (Netz abschalten, mindestens 1 Stunde beobachten). " +
                    "Prüfbefunde mindestens 2 Jahre in der Betriebsanlage aufbewahren.\n" +
                    "批文要求：每月检查功能；每年一次电池容量检查（断电观察至少1小时）；记录在店内至少保存2年。",
            )
            "schaedlinge" -> Text(
                "Kontrolle monatlich. Bei Auffälligkeit zusätzlich das Maßnahmenblatt ausfüllen.\n每月检查一次；发现异常时另填措施表。",
                style = MaterialTheme.typography.bodyMedium,
            )
            else -> {}
        }

        val fillIcons = listOf(Li.ClipboardCheck, Li.ClipboardPen)
        val histIcons = listOf(Li.FileText, Li.ClipboardList)

        if (module.forms.size == 1) {
            val f = module.forms.first()
            SectionTitle("Erfassen · 填写记录")
            TileRow(
                listOf(
                    Tile(f.fillDe, f.fillZh, Li.ClipboardCheck) { vm.go(Route.Form(f.formId)) },
                    Tile(f.histDe, f.histZh, Li.ListChecks) { vm.go(Route.History(f.formId)) },
                ),
            )
        } else {
            SectionTitle("Ausfüllen · 填写")
            val latestPest = if (moduleId == "schaedlinge") {
                entries.filter { it.formId == at.noodlefun.checklist.data.Forms.SCHAEDLINGE }
                    .maxByOrNull { it.timeMillis }
            } else null
            val abnormalPestIds = latestPest?.values?.let { values ->
                at.noodlefun.checklist.data.Forms.pestPoints
                    .filter { values["p.${it.id}"] == "auffaellig" }
                    .map { it.id }
            }.orEmpty()
            val completedPestIds = latestPest?.let { control ->
                entries.filter { it.formId == at.noodlefun.checklist.data.Forms.MASSNAHME && it.values["status"] == "erledigt" }
                    .filter { it.values["controlId"] == control.id || (it.values["controlId"].isNullOrBlank() && it.timeMillis >= control.timeMillis) }
                    .mapNotNull { it.values["point"] }.toSet()
            }.orEmpty()
            val pendingPestIds = abnormalPestIds.filterNot { it in completedPestIds }
            val fill = module.forms.mapIndexed { i, f ->
                val isMeasure = moduleId == "schaedlinge" && f.formId == at.noodlefun.checklist.data.Forms.MASSNAHME
                Tile(
                    f.fillDe, f.fillZh, fillIcons[i % fillIcons.size],
                    enabled = !isMeasure || pendingPestIds.isNotEmpty(),
                ) {
                    if (isMeasure && pendingPestIds.isNotEmpty()) {
                        val draft = vm.draft(at.noodlefun.checklist.data.Forms.MASSNAHME)
                        val firstId = pendingPestIds.first()
                        draft["controlId"] = latestPest?.id.orEmpty()
                        draft["point"] = firstId
                        draft["befund"] = latestPest?.values?.get("pm.$firstId").orEmpty()
                    }
                    vm.go(Route.Form(f.formId))
                }
            }.toMutableList()
            if (moduleId == "schaedlinge") {
                fill.add(Tile("Anweisung & Plan ansehen", "须知与平面图", Li.BookOpen) { vm.go(Route.PestInfo) })
            }
            TileRow(fill)

            SectionTitle("Aufzeichnungen · 记录")
            TileRow(
                module.forms.mapIndexed { i, f ->
                    Tile(f.histDe, f.histZh, histIcons[i % histIcons.size]) { vm.go(Route.History(f.formId)) }
                },
            )
        }

        SectionTitle("Drucken & Archiv · 打印与归档")
        TileRow(
            listOf(
                Tile("Drucken /\nPDF erstellen", "打印 / 生成PDF", Li.Printer, corner = "PDF") { vm.go(Route.Export(module.id)) },
                Tile("Archiv\n(Monatsberichte)", "归档（月度报告）", Li.Archive) { vm.go(Route.Archive(module.id)) },
            ),
        )

        SectionTitle("Einstellungen · 设置")
        if (vm.store.permissionCanManageForms) {
            WideTile("Einstellungen dieser Tabelle", "本表设置", Li.Settings) { vm.go(Route.ModuleSettings(module.id)) }
        }
    }
}

/** Einstellungen einer einzelnen Kachel. */
@Composable
fun ModuleSettingsScreen(vm: AppViewModel, moduleId: String) {
    val module = Modules.get(moduleId)
    FormScreen("Einstellungen · ${module.de}", "设置 · ${module.zh}", onBack = vm::back) {
        val key = module.listKey
        if (key != null) {
            PillButton(
                text = "${module.listDe} · ${module.listZh}",
                onClick = { vm.go(Route.ListEdit(key)) },
                icon = Li.Pencil,
                filled = true,
            )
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
