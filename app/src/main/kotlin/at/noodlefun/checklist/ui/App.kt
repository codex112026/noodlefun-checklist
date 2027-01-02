package at.noodlefun.checklist.ui

import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.noodlefun.checklist.data.Forms
import at.noodlefun.checklist.update.UpdateViewModel

@Composable
fun App(updateVm: UpdateViewModel, vm: AppViewModel) {
    val update by updateVm.state.collectAsStateWithLifecycle()

    BackHandler(enabled = vm.canGoBack && vm.paired) { vm.back() }

    // Erstaktivierung ist ein Start-Gate: keine Navigation in die App ohne gespeichertes Token.
    if (!vm.paired) {
        ActivationScreen(vm)
        return
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
          val phase by vm.store.testPhase.collectAsStateWithLifecycle()
          if (vm.testMode || phase.isNotEmpty()) {
            Text(
                if(phase=="WAIT_ACK" || phase=="CLEANING") "Testabschluss läuft · 正在完成测试初始化" else "测试阶段 · TESTMODUS：本设备数据仅保存在本机，不会同步到中央数据库。",
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.error).padding(10.dp),
                color = MaterialTheme.colorScheme.onError,
                style = MaterialTheme.typography.labelLarge,
            )
          }
          if (vm.editingId != null && vm.route is Route.Form) {
            Text(
                "Eintrag wird bearbeitet – Änderungen werden vermerkt. · 正在修改已有记录，修改会被标注。",
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary).padding(8.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                style = MaterialTheme.typography.labelMedium,
            )
          }
          Box(Modifier.weight(1f).fillMaxWidth()) {
            androidx.compose.runtime.key(phase.isNotEmpty()) {
            when (val r = vm.route) {
                Route.Home -> HomeScreen(vm, update, onShowUpdate = updateVm::manualCheck)
                is Route.Form -> when (r.id) {
                    Forms.KUEHL -> KuehlScreen(vm)
                    Forms.WARE -> WareneingangScreen(vm)
                    Forms.REINIGUNG -> ReinigungScreen(vm)
                    Forms.GETRAENKE -> GetraenkeScreen(vm)
                    Forms.SCHAEDLINGE -> KontrollblattScreen(vm)
                    Forms.MASSNAHME -> MassnahmeScreen(vm)
                    Forms.NOTLICHT -> NotlichtScreen(vm)
                    Forms.NOTLICHT_JAHR -> NotlichtJahrScreen(vm)
                    else -> HomeScreen(vm, update, onShowUpdate = updateVm::manualCheck)
                }
                Route.PestInfo -> PestInfoScreen(vm)
                is Route.History -> HistoryScreen(vm, r.formId)
                is Route.Export -> ExportScreen(vm, r.moduleId)
                is Route.Module -> ModuleHubScreen(vm, r.id)
                is Route.ModuleSettings -> if (vm.store.permissionCanManageForms) ModuleSettingsScreen(vm, r.id) else HomeScreen(vm, update, onShowUpdate = updateVm::manualCheck)
                Route.ModuleVisibility -> ModuleVisibilityScreen(vm)
                is Route.Archive -> ArchiveScreen(vm, r.moduleId)
                Route.Sync -> SyncScreen(vm)
                Route.Settings -> SettingsScreen(vm)
                is Route.ListEdit -> if (vm.store.permissionCanManageForms) ListEditScreen(vm, r.key, r.freqFilter) else HomeScreen(vm, update, onShowUpdate = updateVm::manualCheck)
                Route.Info -> InfoScreen(vm, update, onCheck = updateVm::manualCheck)
            }
            }
          }
        }
    }

    UpdateDialog(
        state = update,
        onUpdate = updateVm::startDownload,
        onInstall = updateVm::installAgain,
        onLater = updateVm::dismiss,
    )
}
