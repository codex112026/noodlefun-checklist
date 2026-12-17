package at.noodlefun.checklist.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.noodlefun.checklist.data.Entry
import at.noodlefun.checklist.data.Forms
import at.noodlefun.checklist.data.IconKind
import at.noodlefun.checklist.data.ListKeys
import at.noodlefun.checklist.data.Logic
import at.noodlefun.checklist.data.ManagedItem

private val GreenOk = OkGreen

/** Karteireiter: Haeufigkeitsgruppe, Beschriftung, Zahl im Kalendersymbol. */
private class FreqTab(val key: String, val de: String, val zh: String, val number: String, val progressDe: String, val progressZh: String)

private val TABS = listOf(
    FreqTab("täglich", "Täglich", "每日检查", "1", "Fortschritt heute", "今日进度"),
    FreqTab("wöchentlich", "Wöchentlich", "每周检查", "7", "Fortschritt Woche", "本周进度"),
    FreqTab("monatlich", "Monatlich", "每月检查", "30", "Fortschritt Monat", "本月进度"),
)

private fun groupOf(freq: String): String = when {
    freq == "täglich" -> "täglich"
    freq == "wöchentlich" -> "wöchentlich"
    freq.startsWith("monatlich") -> "monatlich"
    freq == "bei Bedarf" -> "bei Bedarf"
    else -> ""
}

/** Passendes Symbol zur Aufgabe (nach Stichwort im Namen). */
private fun iconFor(name: String): String {
    val n = name.lowercase()
    return when {
        "kühl" in n -> Li.Refrigerator
        "arbeitsfl" in n -> Li.Table2
        "gerät" in n || "kochutensil" in n -> Li.CookingPot
        "boden" in n -> Li.Grid3x3
        "kontakt" in n || "desinfiz" in n -> Li.Hand
        "abfall" in n || "müll" in n -> Li.Trash2
        "spül" in n -> Li.Droplets
        "dunst" in n || "abzug" in n || "haube" in n -> Li.Wind
        else -> Li.Sparkles
    }
}

@Composable
fun ReinigungScreen(vm: AppViewModel) {
    val lists by vm.lists.collectAsStateWithLifecycle()
    val entries by vm.entries.collectAsStateWithLifecycle()
    val tasks = lists[ListKeys.CLEANING].orEmpty().filter { it.active }
    val d = vm.draft(Forms.REINIGUNG)
    var showSign by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tabKey by remember { mutableStateOf("täglich") }
    var openId by remember { mutableStateOf<String?>(null) }
    val def = Forms.reinigung

    val tab = TABS.first { it.key == tabKey }
    val inTab = tasks.filter { groupOf(it.attr("freq")) == tab.key }
    val doneCount = inTab.count { d["c.${it.id}"] == "1" }
    val percent = if (inTab.isEmpty()) 0 else doneCount * 100 / inTab.size
    val allChecked = inTab.isNotEmpty() && doneCount == inTab.size

    FormScreen(
        title = "${def.de} · ${def.zh}",
        zh = "${tab.zh.removeSuffix("检查")}清洁项目（共 ${inTab.size} 项）",
        onBack = vm::back,
        icon = IconKind.CLEANING,
    ) {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (t in TABS) {
                FreqTabCard(t, selected = t.key == tabKey, modifier = Modifier.weight(1f).fillMaxHeight()) {
                    tabKey = t.key
                    openId = null
                }
            }
        }

        // Fortschritt und Sammelaktion bleiben bewusst in einer gemeinsamen Zeile.
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Tint).padding(horizontal = 10.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(tab.progressZh, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(tab.progressDe, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    LinearProgressIndicator(
                        progress = { if (inTab.isEmpty()) 0f else doneCount.toFloat() / inTab.size },
                        modifier = Modifier.fillMaxWidth().padding(top = 5.dp).height(8.dp).clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color(0xFFD9D4D2),
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("$doneCount / ${inTab.size}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 19.sp, maxLines = 1)
                    Text("$percent%", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
                }
            }
            if (inTab.isNotEmpty()) {
                OutlinedButton(
                    onClick = { for (t in inTab) d["c.${t.id}"] = if (allChecked) "" else "1" },
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier.widthIn(min = 112.dp),
                ) {
                    Text(if (allChecked) "Alle\nabwählen" else "Alle erledigt ✓\n一键完成", textAlign = TextAlign.Center, lineHeight = 16.sp, fontSize = 12.sp)
                }
            }
        }

        TaskCard(inTab, d, entries, openId) { openId = it }

        if (vm.store.permissionCanManageForms) {
            OutlinedButton(
                onClick = { vm.go(Route.ListEdit(ListKeys.CLEANING, tabKey)) },
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.5.dp, NeutralBorder),
            ) { Text("Reinigungsplan verwalten · 管理清洁计划") }
        }

        TextInput("Bemerkung (optional) · 备注（可选）", d["note"], { d["note"] = it }, minLines = 2)
        SubmitSection(error, label = "Alle erledigten Aufgaben speichern · 保存今日记录", icon = Li.CircleCheck) {
            val any = inTab.any { d["c.${it.id}"] == "1" }
            error = if (any) null else "Bitte mindestens eine Aufgabe abhaken. · 请至少勾选一项。"
            if (any) showSign = true
        }
    }

    if (showSign) {
        SignatureDialog(
            initialName = vm.lastName,
            nameHistory = vm.recentNames(),
            onDismiss = { showSign = false },
            onConfirm = { name, bmp ->
                showSign = false
                val periodKeys = inTab.map { "c.${it.id}" }.toSet()
                val submitted = d.values().filterKeys { it == "note" || it in periodKeys }.toMutableMap()
                submitted["period"] = tabKey
                vm.submit(Forms.REINIGUNG, submitted, name, bmp)
                vm.back()
            },
        )
    }
}

@Composable
private fun FreqTabCard(tab: FreqTab, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .clip(shape)
            .background(Tint)
            .then(if (selected) Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
            LineIcon(Li.Calendar, Modifier.size(34.dp))
            Text(
                tab.number,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 7.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(tab.de, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text(tab.zh, style = MaterialTheme.typography.bodySmall)
            }
            LineIcon(Li.ChevronRight, Modifier.size(18.dp))
        }
    }
}

/** Aufgabenliste einer Gruppe: Haken, Symbol, Name; Antippen klappt Methode/Mittel/Einwirkzeit auf. */
@Composable
private fun TaskCard(
    tasks: List<ManagedItem>,
    d: FormDraft,
    entries: List<Entry>,
    openId: String?,
    onOpen: (String?) -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(CardBody)
            .border(1.dp, TintBorder, shape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        if (tasks.isEmpty()) {
            Text(
                "Keine Aufgaben in dieser Gruppe. · 此分组没有项目。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(12.dp),
            )
        }
        for ((i, t) in tasks.withIndex()) {
            val expanded = openId == t.id
            val zh = t.attr("zh")
            val doneLabel = Logic.cleaningDoneLabel(t.attr("freq"), Logic.lastDone(entries, t.id))
            if (i > 0) Hairline()
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(if (expanded) null else t.id) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Checkbox(
                    checked = d["c.${t.id}"] == "1",
                    onCheckedChange = { d["c.${t.id}"] = if (it) "1" else "" },
                )
                Box(
                    Modifier.width(52.dp).height(36.dp).clip(RoundedCornerShape(12.dp)).background(Tint),
                    contentAlignment = Alignment.Center,
                ) { LineIcon(iconFor(t.name), Modifier.size(24.dp)) }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(
                        if (zh.isNotBlank()) "${t.name} · $zh" else t.name,
                        fontWeight = FontWeight.Medium,
                    )
                    if (doneLabel != null) {
                        Text(doneLabel, style = MaterialTheme.typography.labelSmall, color = GreenOk)
                    }
                }
                LineIcon(if (expanded) Li.ChevronUp else Li.ChevronRight, Modifier.size(22.dp))
            }
            if (expanded) TaskDetails(t)
        }
    }
}

@Composable
private fun TaskDetails(t: ManagedItem) {
    val rows = listOf(
        Triple(Li.Settings, "Wie · 操作方法:", t.attr("how")),
        Triple(Li.SprayCan, "Mittel · 使用清洁剂:", t.attr("agent")),
        Triple(Li.Clock, "Einwirkzeit · 作用时间:", t.attr("contact")),
    ).filter { it.third.isNotBlank() }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Tint)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (rows.isEmpty()) {
            Text("Keine Angaben hinterlegt. · 未填写说明。", style = MaterialTheme.typography.bodySmall)
        }
        for ((i, r) in rows.withIndex()) {
            if (i > 0) Hairline()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                LineIcon(r.first, Modifier.size(22.dp))
                Text(r.second, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(108.dp))
                Text(r.third, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), textAlign = TextAlign.Start)
            }
        }
    }
}
