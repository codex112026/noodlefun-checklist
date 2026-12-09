package at.noodlefun.checklist.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import at.noodlefun.checklist.BuildConfig
import at.noodlefun.checklist.update.Phase
import at.noodlefun.checklist.update.UpdateUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun InfoScreen(
    state: UpdateUiState,
    onBack: () -> Unit,
    onCheck: () -> Unit,
) {
    BackHandler(onBack = onBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack) { Text("‹ Zurück · 返回") }
        Text("Info · 信息", style = MaterialTheme.typography.headlineSmall)
        Text("NOODLE FUN Checkliste")
        Text("Alser Straße 19/5, 1080 Wien")
        HorizontalDivider()
        Text("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        Text(statusText(state))
        val canPress = state.phase !in setOf(Phase.Checking, Phase.Downloading, Phase.NotConfigured)
        Button(onClick = onCheck, enabled = canPress) { Text("Nach Updates suchen · 检查更新") }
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
