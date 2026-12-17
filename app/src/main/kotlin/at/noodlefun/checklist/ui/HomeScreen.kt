package at.noodlefun.checklist.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.noodlefun.checklist.R
import at.noodlefun.checklist.data.FormModule
import at.noodlefun.checklist.data.Logic
import at.noodlefun.checklist.data.Modules
import at.noodlefun.checklist.update.Phase
import at.noodlefun.checklist.update.UpdateUiState

private val GreenOk = Color(0xFF2E7D32)

@Composable
fun HomeScreen(vm: AppViewModel, update: UpdateUiState, onShowUpdate: () -> Unit) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val lists by vm.lists.collectAsStateWithLifecycle()
    val showBanner = update.info != null && update.dismissed && !update.mandatory &&
        update.phase != Phase.Downloading
    val visible = Modules.all.filter { it.id !in vm.hiddenModules }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .aspectRatio(1674.72f / 863.641f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.primary),
                ) {
                    Image(
                        painter = painterResource(R.drawable.logo_full),
                        contentDescription = "NOODLE FUN",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
                Text(
                    "Checklisten · 检查表",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
        if (showBanner) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                UpdateBanner(versionName = update.info?.versionName.orEmpty(), onClick = onShowUpdate)
            }
        }
        items(visible, key = { it.id }) { m ->
            val status = Logic.statusFor(m.forms.first().formId, entries, lists)
            ModuleCard(m, status.text, status.ok) { vm.go(Route.Module(m.id)) }
        }
        if (visible.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    "Alle Tabellen sind ausgeblendet. Einblenden unter Einstellungen → Tabellen ein-/ausblenden. · 所有表格都已隐藏，可在 设置 → 显示/隐藏表格 中恢复。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(
                    text = "PDF-Export für Behörden · 导出PDF（检查用）",
                    onClick = { vm.go(Route.Export()) },
                    filled = true,
                )
                PillButton(
                    text = "PDF-Archiv · PDF归档",
                    onClick = { vm.go(Route.Archive()) },
                    neutralBorder = true,
                )
                PillButton(
                    text = "Einstellungen · 设置",
                    onClick = { vm.go(Route.Settings) },
                    neutralBorder = true,
                )
                TextButton(onClick = { vm.go(Route.Info) }) { Text("Info & Update · 信息与更新") }
            }
        }
    }
}

@Composable
private fun ModuleCard(module: FormModule, statusText: String, statusOk: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().height(190.dp).clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Tint),
    ) {
        Column(
            Modifier.fillMaxSize().padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            ModuleIcon(module.icon, Modifier.size(52.dp))
            Column {
                Text(
                    module.de,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(module.zh, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF5D4037))
            }
            Text(
                statusText,
                style = MaterialTheme.typography.labelMedium,
                color = if (statusOk) GreenOk else MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun UpdateBanner(versionName: String, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Neue Version $versionName verfügbar · 有新版本 $versionName",
                color = MaterialTheme.colorScheme.onPrimary,
                fontWeight = FontWeight.SemiBold,
            )
            Button(onClick = onClick) { Text("Anzeigen · 查看") }
        }
    }
}
