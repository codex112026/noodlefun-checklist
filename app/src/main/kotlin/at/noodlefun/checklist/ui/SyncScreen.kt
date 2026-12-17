package at.noodlefun.checklist.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import at.noodlefun.checklist.data.fmtDateTime

/** Synchronisierungsseite nach erfolgreicher Erstaktivierung; Aktivierung erfolgt nur beim App-Start. */
@Composable
fun SyncScreen(vm: AppViewModel) {
    FormScreen("Synchronisierung", "同步（网页后台）", onBack = vm::back) {
        Text("Dieses Gerät ist aktiviert. Die App kann offline verwendet werden; die Synchronisierung wird bei bestehender Internetverbindung fortgesetzt. · 设备已激活。无网络时仍可使用，联网后自动恢复同步。", style = MaterialTheme.typography.bodySmall)
        Text("Aktiviert · 已激活: ${vm.store.syncUrl}", fontWeight = FontWeight.SemiBold)
        val last = vm.store.lastSyncAt
        if (last > 0L) Text("Letzter Abgleich · 上次同步: ${fmtDateTime(last)}", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { vm.syncNowManual() }, enabled = !vm.syncBusy) {
            Text(if (vm.syncBusy) "Synchronisiere … · 同步中…" else "Jetzt synchronisieren · 立即同步")
        }
        if (vm.syncStatus.isNotBlank()) {
            val isError = vm.syncStatus.startsWith("Fehler")
            Text(vm.syncStatus, color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Erzwungener Erststart-Bildschirm. Lokaler Token verhindert erneute Eingabe bei jedem Neustart. */
@Composable
fun ActivationScreen(vm: AppViewModel) {
    val defaultServer = "https://check.noodlefun.at"
    androidx.compose.runtime.key("first-activation") {
        var url by remember { mutableStateOf(vm.store.syncUrl.ifBlank { defaultServer }) }
        var email by remember { mutableStateOf("") }
        var name by remember { mutableStateOf(android.os.Build.MODEL ?: "Gerät") }
        FormScreen("Gerät aktivieren", "设备激活", onBack = {}, showBack = false) {
            Text("Bitte gib die vom Administrator freigegebene E-Mail-Adresse ein. Die Eingabe ist nur bei der ersten Aktivierung erforderlich. Es werden keine Codes oder E-Mails versendet. · 请输入管理员授权的邮箱。只需首次激活时输入，不发送验证码或邮件。", style = MaterialTheme.typography.bodySmall)
            Text("Die E-Mail-Adresse muss exakt übereinstimmen (Groß-/Kleinschreibung beachten). Leerzeichen am Anfang und Ende werden entfernt. · 邮箱必须完全一致（区分大小写），系统自动去除前后空格。", style = MaterialTheme.typography.bodySmall)
            TextInput("Server-Adresse · 服务器地址", url, { url = it })
            TextInput("Freigegebene E-Mail-Adresse · 管理员授权邮箱", email, { email = it })
            TextInput("Name dieses Geräts · 设备名称", name, { name = it })
            Button(onClick = { vm.activateDevice(url, email, name) }, enabled = !vm.syncBusy && url.isNotBlank() && email.trim().isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(if (vm.syncBusy) "Bitte warten … · 请稍候…" else "Aktivieren · 激活")
            }
            if (vm.syncStatus.isNotBlank()) {
                Text(vm.syncStatus, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
