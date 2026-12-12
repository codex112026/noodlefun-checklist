package at.noodlefun.checklist.ui

import android.app.DatePickerDialog
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import at.noodlefun.checklist.data.Forms
import at.noodlefun.checklist.data.Period
import at.noodlefun.checklist.data.Periods
import at.noodlefun.checklist.data.Tz
import at.noodlefun.checklist.data.fmtDate
import java.time.LocalDate

private fun pickDate(context: Context, current: LocalDate, onPick: (LocalDate) -> Unit) {
    DatePickerDialog(
        context,
        { _, y, m, d -> onPick(LocalDate.of(y, m + 1, d)) },
        current.year, current.monthValue - 1, current.dayOfMonth,
    ).show()
}

@Composable
fun ExportScreen(vm: AppViewModel) {
    val context = LocalContext.current
    var formId by remember { mutableStateOf(Forms.KUEHL) }
    var period by remember { mutableStateOf(Period.THIS_MONTH) }
    var from by remember { mutableStateOf(LocalDate.now(Tz.vienna).withDayOfMonth(1)) }
    var to by remember { mutableStateOf(LocalDate.now(Tz.vienna)) }
    val scroll = rememberScrollState()
    val file = vm.pdfFile

    LaunchedEffect(vm.pdfBusy, file, vm.pdfError) {
        scroll.animateScrollTo(scroll.maxValue)
    }
    LaunchedEffect(file) {
        if (file != null) openOrShare(context, file)
    }

    FormScreen("PDF-Export", "导出PDF（供检查使用）", onBack = vm::back, scrollState = scroll) {
        Text("Formular · 表格", fontWeight = FontWeight.SemiBold)
        RadioList(
            options = Forms.all.map { it.id to "${it.de} · ${it.zh}" },
            selected = formId,
            onSelect = { formId = it; vm.clearPdf() },
        )
        Text("Zeitraum · 期间", fontWeight = FontWeight.SemiBold)
        RadioList(
            options = Period.entries.map {
                val extra = if (it == Period.CUSTOM) "" else "  (${Periods.label(it)})"
                it.name to "${it.de} · ${it.zh}$extra"
            },
            selected = period.name,
            onSelect = { period = Period.valueOf(it); vm.clearPdf() },
        )
        if (period == Period.CUSTOM) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { pickDate(context, from) { from = it } },
                    modifier = Modifier.weight(1f),
                ) { Text("Von · 从\n${fmtDate(from)}") }
                OutlinedButton(
                    onClick = { pickDate(context, to) { to = it } },
                    modifier = Modifier.weight(1f),
                ) { Text("Bis · 到\n${fmtDate(to)}") }
            }
        }
        Button(
            onClick = {
                if (period == Period.CUSTOM && from.isAfter(to)) {
                    Toast.makeText(context, "„Von“ liegt nach „Bis“. · 开始日期晚于结束日期。", Toast.LENGTH_LONG).show()
                } else {
                    val range = if (period == Period.CUSTOM) Periods.custom(from, to) else Periods.resolve(period)
                    vm.createPdf(formId, range)
                }
            },
            enabled = !vm.pdfBusy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (vm.pdfBusy) "Wird erstellt … · 生成中…" else "PDF erstellen · 生成PDF") }

        if (vm.pdfBusy) Text("Wird erstellt … · 正在生成…", fontWeight = FontWeight.SemiBold)
        vm.pdfError?.let {
            Text("Fehler beim Erstellen · 生成失败:\n$it", color = MaterialTheme.colorScheme.error)
        }
        if (file != null) {
            Text("Fertig · 已生成: ${file.name}", fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { sharePdf(context, file) }) { Text("Teilen / Speichern · 分享/保存") }
                OutlinedButton(onClick = { openPdf(context, file) }) { Text("Öffnen · 打开") }
            }
        }
        OutlinedButton(onClick = { vm.go(Route.Archive) }, modifier = Modifier.fillMaxWidth()) {
            Text("Alle PDFs ansehen / löschen · 查看/删除全部PDF")
        }
    }
}
