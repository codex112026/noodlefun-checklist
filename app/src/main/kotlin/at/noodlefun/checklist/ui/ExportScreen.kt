package at.noodlefun.checklist.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import at.noodlefun.checklist.data.Forms
import at.noodlefun.checklist.data.Period
import at.noodlefun.checklist.data.Periods
import java.io.File

@Composable
fun ExportScreen(vm: AppViewModel) {
    val context = LocalContext.current
    var formId by remember { mutableStateOf(Forms.KUEHL) }
    var period by remember { mutableStateOf(Period.THIS_MONTH) }

    FormScreen("PDF-Export", "导出PDF（供检查使用）", onBack = vm::back) {
        Text("Formular · 表格", fontWeight = FontWeight.SemiBold)
        RadioList(
            options = Forms.all.map { it.id to "${it.de} · ${it.zh}" },
            selected = formId,
            onSelect = { formId = it; vm.clearPdf() },
        )
        Text("Zeitraum · 期间", fontWeight = FontWeight.SemiBold)
        RadioList(
            options = Period.entries.map { it.name to "${it.de} · ${it.zh}  (${Periods.label(it)})" },
            selected = period.name,
            onSelect = { period = Period.valueOf(it); vm.clearPdf() },
        )
        Button(
            onClick = { vm.createPdf(formId, period) },
            enabled = !vm.pdfBusy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (vm.pdfBusy) "Wird erstellt … · 生成中…" else "PDF erstellen · 生成PDF") }

        vm.pdfError?.let {
            Text("Fehler: $it", color = MaterialTheme.colorScheme.error)
        }
        vm.pdfFile?.let { file ->
            Text("Fertig · 已生成: ${file.name}", fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { sharePdf(context, file) }) { Text("Teilen / Speichern · 分享/保存") }
                OutlinedButton(onClick = { openPdf(context, file) }) { Text("Öffnen · 打开") }
            }
        }
    }
}

private fun uriFor(context: Context, file: File) =
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

private fun sharePdf(context: Context, file: File) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uriFor(context, file))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "PDF"))
}

private fun openPdf(context: Context, file: File) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uriFor(context, file), "application/pdf")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "Kein PDF-Programm gefunden – bitte „Teilen“ benutzen. · 没有PDF阅读器，请用“分享”。", Toast.LENGTH_LONG).show()
    }
}
