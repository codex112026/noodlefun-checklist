package at.noodlefun.checklist.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import at.noodlefun.checklist.data.Modules
import at.noodlefun.checklist.data.fmtDateTime
import at.noodlefun.checklist.pdf.Archive
import at.noodlefun.checklist.pdf.Reports
import java.io.File

@Composable
fun ArchiveScreen(vm: AppViewModel, moduleId: String? = null) {
    val context = LocalContext.current
    val tick = vm.archiveTick
    val module = moduleId?.let { Modules.get(it) }
    val auto = remember(tick, moduleId) {
        Archive.listAuto(context).filter { f ->
            module == null || f.nameWithoutExtension.substringAfter('_', "") in module.formIds
        }
    }
    val manual = remember(tick, moduleId) {
        Archive.listManual(context).filter { f ->
            module == null || module.formIds.any { f.name.startsWith("NoodleFun_${Reports.formSlug(it)}_") }
        }
    }
    var toDelete by remember { mutableStateOf<File?>(null) }

    FormScreen(
        title = if (module != null) "Archiv · ${module.de}" else "PDF-Archiv",
        zh = if (module != null) "归档 · ${module.zh}" else "PDF归档",
        onBack = vm::back,
    ) {
        Text("Monatsberichte (automatisch) · 月度报告（自动生成）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            "Automatisch beim ersten App-Start nach Monatsende. Nicht löschbar. · 月末后首次打开自动生成，不可删除。",
            style = MaterialTheme.typography.bodySmall,
        )
        if (auto.isEmpty()) Text("Noch keine Monatsberichte. · 暂无月度报告。")
        for (f in auto) PdfRow(context, Reports.archiveTitle(f), f, null)

        Text("Manuell erstellte PDFs · 手动生成的PDF", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (manual.isEmpty()) Text("Keine PDFs vorhanden. · 暂无PDF。")
        for (f in manual) PdfRow(context, f.name.removeSuffix(".pdf"), f) { toDelete = f }
    }

    val del = toDelete
    if (del != null) {
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("PDF löschen? · 删除这个PDF？") },
            text = { Text(del.name) },
            confirmButton = {
                NfTextButton(onClick = {
                    vm.deleteManualPdf(del)
                    toDelete = null
                }) { Text("Löschen · 删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { NfTextButton(onClick = { toDelete = null }) { Text("Abbrechen · 取消") } },
        )
    }
}

@Composable
private fun PdfRow(context: Context, title: String, file: File, onDelete: (() -> Unit)?) {
    SectionCard {
        Text(title, fontWeight = FontWeight.SemiBold)
        Text(
            "${fmtDateTime(file.lastModified())} · ${file.length() / 1024} KB",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            NfButton(onClick = { openPdf(context, file) }) { Text("Öffnen") }
            NfOutlinedButton(onClick = { sharePdf(context, file) }) { Text("Teilen") }
            if (onDelete != null) {
                NfTextButton(onClick = onDelete) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
            }
        }
        Text("打开 / 分享" + if (onDelete != null) " / 删除" else "", style = MaterialTheme.typography.labelSmall)
    }
}
