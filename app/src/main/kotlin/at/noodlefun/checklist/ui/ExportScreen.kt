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
import at.noodlefun.checklist.data.Modules
import at.noodlefun.checklist.data.Period
import at.noodlefun.checklist.data.Periods
import at.noodlefun.checklist.data.Tz
import at.noodlefun.checklist.data.fmtDate
import java.time.LocalDate

@Composable
fun ExportScreen(vm: AppViewModel, moduleId: String? = null) {
    val context = LocalContext.current
    val module = moduleId?.let { Modules.get(it) }
    val formDefs = module?.formIds?.map { Forms.def(it) } ?: Forms.all
    var selected by remember { mutableStateOf(module?.formIds?.toSet() ?: setOf(Forms.KUEHL)) }
    var combined by remember { mutableStateOf("one") }
    var period by remember { mutableStateOf(Period.THIS_MONTH) }
    var from by remember { mutableStateOf(LocalDate.now(Tz.vienna).withDayOfMonth(1)) }
    var to by remember { mutableStateOf(LocalDate.now(Tz.vienna)) }
    val scroll = rememberScrollState()
    val files = vm.pdfFiles

    LaunchedEffect(vm.pdfBusy, files, vm.pdfError) {
        scroll.animateScrollTo(scroll.maxValue)
    }
    LaunchedEffect(files) {
        if (files.size == 1) openOrShare(context, files.first())
    }

    FormScreen(
        title = if (module != null) "Drucken / PDF · ${module.de}" else "PDF-Export",
        zh = if (module != null) "打印 / PDF · ${module.zh}" else "导出PDF（供检查使用）",
        onBack = vm::back,
        scrollState = scroll,
    ) {
        if (module == null || formDefs.size > 1) {
            Text("Tabellen auswählen · 选择表格", fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { selected = formDefs.map { it.id }.toSet(); vm.clearPdf() }) { Text("Alle · 全选") }
                OutlinedButton(onClick = { selected = emptySet(); vm.clearPdf() }) { Text("Keine · 全不选") }
            }
            for (f in formDefs) {
                CheckRow(
                    checked = f.id in selected,
                    onChange = {
                        selected = if (it) selected + f.id else selected - f.id
                        vm.clearPdf()
                    },
                ) {
                    Text("${f.de} · ${f.zh}")
                }
            }
        }
        if (selected.size > 1) {
            Text("Ausgabe · 输出方式", fontWeight = FontWeight.SemiBold)
            RadioList(
                options = listOf(
                    "one" to "Ein gemeinsames PDF · 合并为一个PDF",
                    "each" to "Pro Tabelle ein PDF · 每张表单独一个PDF",
                ),
                selected = combined,
                onSelect = { combined = it; vm.clearPdf() },
            )
        }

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
                    val ids = formDefs.map { it.id }.filter { it in selected }
                    vm.createPdfs(ids, range, combined == "one")
                }
            },
            enabled = !vm.pdfBusy && selected.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (vm.pdfBusy) "Wird erstellt … · 生成中…" else "PDF erstellen · 生成PDF") }

        if (selected.isEmpty()) Text("Bitte mindestens eine Tabelle wählen. · 请至少选择一张表。", style = MaterialTheme.typography.bodySmall)
        if (vm.pdfBusy) Text("Wird erstellt … · 正在生成…", fontWeight = FontWeight.SemiBold)
        vm.pdfError?.let {
            Text("Fehler beim Erstellen · 生成失败:\n$it", color = MaterialTheme.colorScheme.error)
        }
        if (files.isNotEmpty()) {
            Text("Fertig · 已生成 (${files.size})", fontWeight = FontWeight.SemiBold)
            for (file in files) {
                SectionCard {
                    Text(file.name, style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { sharePdf(context, file) }) { Text("Teilen · 分享") }
                        OutlinedButton(onClick = { openPdf(context, file) }) { Text("Öffnen · 打开") }
                    }
                }
            }
            if (files.size > 1) {
                OutlinedButton(onClick = { sharePdfs(context, files) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Alle teilen · 全部分享")
                }
            }
        }
        OutlinedButton(onClick = { vm.go(Route.Archive(moduleId)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Alle PDFs ansehen / löschen · 查看/删除全部PDF")
        }
    }
}
