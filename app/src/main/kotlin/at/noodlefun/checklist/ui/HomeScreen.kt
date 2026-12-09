package at.noodlefun.checklist.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import at.noodlefun.checklist.R
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import at.noodlefun.checklist.data.ChecklistDef
import at.noodlefun.checklist.data.Checklists
import at.noodlefun.checklist.update.Phase
import at.noodlefun.checklist.update.UpdateUiState

@Composable
fun HomeScreen(
    state: UpdateUiState,
    onOpenInfo: () -> Unit,
    onShowUpdate: () -> Unit,
) {
    val showBanner = state.info != null && state.dismissed && !state.mandatory &&
        state.phase != Phase.Downloading

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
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
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
        if (showBanner) {
            item { UpdateBanner(versionName = state.info?.versionName.orEmpty(), onClick = onShowUpdate) }
        }
        items(Checklists.all, key = { it.id }) { ChecklistCard(it) }
        item {
            TextButton(onClick = onOpenInfo) { Text("Info & Update · 信息与更新") }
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

@Composable
private fun ChecklistCard(def: ChecklistDef) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(def.de, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(def.zh, style = MaterialTheme.typography.bodyMedium)
            Text(def.frequencyDe, style = MaterialTheme.typography.bodySmall)
            Text(
                "Folgt in Phase 2 · 将在第二阶段提供",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
    }
}
