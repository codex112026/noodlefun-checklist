package at.noodlefun.checklist.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.noodlefun.checklist.update.UpdateViewModel

private enum class Screen { Home, Info }

@Composable
fun App(vm: UpdateViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (screen) {
                Screen.Home -> HomeScreen(
                    state = state,
                    onOpenInfo = { screen = Screen.Info },
                    onShowUpdate = vm::manualCheck,
                )
                Screen.Info -> InfoScreen(
                    state = state,
                    onBack = { screen = Screen.Home },
                    onCheck = vm::manualCheck,
                )
            }
        }
    }

    UpdateDialog(
        state = state,
        onUpdate = vm::startDownload,
        onInstall = vm::installAgain,
        onLater = vm::dismiss,
    )
}
