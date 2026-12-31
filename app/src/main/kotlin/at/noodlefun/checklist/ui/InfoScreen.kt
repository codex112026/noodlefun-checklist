package at.noodlefun.checklist.ui

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.noodlefun.checklist.BuildConfig
import at.noodlefun.checklist.update.Phase
import at.noodlefun.checklist.update.UpdateUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun InfoScreen(vm: AppViewModel, state: UpdateUiState, onCheck: () -> Unit) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    FormScreen("Info · 信息", "", onBack = vm::back) {
        Text("NF 检查表")
        Text("Alser Straße 19/5, 1080 Wien")
        if (vm.testMode) {
            Text("测试阶段 · TESTMODUS", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleLarge)
            Text("Testdaten bleiben lokal, ohne Zugriff auf die zentrale Datenbank. Kein automatischer Upload nach Testende.\n测试数据仅保存在本机，不读写中央数据库，退出测试后也不会自动上传。", style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalDivider()
        Text("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        Text(statusText(state))
        val canPress = state.phase !in setOf(Phase.Checking, Phase.Downloading, Phase.NotConfigured)
        NfButton(onClick = onCheck, enabled = canPress) { Text("Nach Updates suchen · 检查更新") }
        HorizontalDivider()
        Text("Gespeicherte Einträge: ${entries.size} · 已保存记录：${entries.size}")
        if (!vm.testMode) {
            Text("Lokal gespeichert, Synchronisierung nach Berechtigung. · 本地保存，按权限同步。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

}

private fun statusText(s: UpdateUiState): String = when (s.phase) {
    Phase.Idle -> "Noch nicht geprüft. · 尚未检查。"
    Phase.Checking -> "Prüfe auf Updates … · 正在检查更新…"
    Phase.UpToDate -> "Die App ist aktuell. · 已是最新版本。" + lastChecked(s.lastCheckedMillis)
    Phase.Available -> "Neue Version ${s.info?.versionName.orEmpty()} verfügbar. · 有新版本 ${s.info?.versionName.orEmpty()}。"
    Phase.Downloading -> "Update wird geladen … · 正在下载更新…"
    Phase.ReadyToInstall -> "Update bereit zur Installation. · 更新已下载，可以安装。"
    Phase.Error -> s.errorMessage ?: "Fehler · 出错"
    Phase.NotConfigured -> "Update-Server nicht konfiguriert. · 未配置更新服务器。"
}

private fun lastChecked(millis: Long): String {
    if (millis <= 0L) return ""
    val time = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(millis))
    return "\nZuletzt geprüft: $time · 上次检查：$time"
}
