package at.noodlefun.checklist.ui

import android.os.Build
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import at.noodlefun.checklist.data.fmtDateTime

@Composable
fun SyncScreen(vm: AppViewModel) {
    var url by remember { mutableStateOf(vm.store.syncUrl) }
    var email by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(Build.MODEL ?: "Gerät") }
    var confirmUnpair by remember { mutableStateOf(false) }

    FormScreen("Synchronisierung", "同步（网页后台）", onBack = vm::back) {
        Text(
            "Aktiviert dieses Gerät mit einer vom Administrator freigegebenen E-Mail-Adresse. Es werden keine Bestätigungscodes oder E-Mails versendet. Ohne Internet funktioniert die App weiter; Synchronisierung erfolgt wieder online. · 输入管理员在后台授权的邮箱即可激活设备，不发送验证码或邮件。无网络时 app 仍可使用，联网后恢复同步。",
            style = MaterialTheme.typography.bodySmall,
        )

        if (!vm.paired) {
            Text("Gerät aktivieren · 激活设备", fontWeight = FontWeight.SemiBold)
            Text("Die E-Mail-Adresse muss exakt mit dem Eintrag im Backend übereinstimmen (Groß-/Kleinschreibung beachten). Leerzeichen am Anfang und Ende werden entfernt. · 邮箱必须与后台授权列表完全一致（区分大小写），系统会自动去除前后空格。", style = MaterialTheme.typography.bodySmall)
            TextInput("Server-Adresse (https://…) · 服务器地址", url, { url = it })
            TextInput("Freigegebene E-Mail-Adresse · 授权邮箱", email, { email = it })
            TextInput("Name dieses Geräts · 本设备名称", name, { name = it })
            Button(
                onClick = { vm.activateDevice(url, email, name) },
                enabled = !vm.syncBusy && url.isNotBlank() && email.trim().isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (vm.syncBusy) "Bitte warten … · 请稍候…" else "Aktivieren · 激活") }
        } else {
            Text("Aktiviert · 已激活: ${vm.store.syncUrl}", fontWeight = FontWeight.SemiBold)
            val last = vm.store.lastSyncAt
            if (last > 0L) Text("Letzter Abgleich · 上次同步: ${fmtDateTime(last)}", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { vm.syncNowManual() }, enabled = !vm.syncBusy, modifier = Modifier.fillMaxWidth()) {
                Text(if (vm.syncBusy) "Synchronisiere … · 同步中…" else "Jetzt synchronisieren · 立即同步")
            }
            OutlinedButton(onClick = { confirmUnpair = true }, modifier = Modifier.fillMaxWidth()) { Text("Gerät deaktivieren · 取消激活") }
        }

        if (vm.syncStatus.isNotBlank()) {
            val isError = vm.syncStatus.startsWith("Fehler")
            Text(vm.syncStatus, color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("Gerät deaktivieren? · 取消激活？") },
            text = { Text("Die Daten bleiben auf diesem Gerät und im Backend erhalten, werden aber nicht mehr abgeglichen. · 本机和后台数据都会保留，但不再同步。") },
            confirmButton = { TextButton(onClick = { vm.unpair(); confirmUnpair = false }) { Text("Deaktivieren · 取消激活", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Abbrechen · 取消") } },
        )
    }
}
