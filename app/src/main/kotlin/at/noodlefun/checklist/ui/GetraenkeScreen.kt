package at.noodlefun.checklist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import at.noodlefun.checklist.data.Forms
import at.noodlefun.checklist.data.IconKind
import at.noodlefun.checklist.data.ListKeys
import at.noodlefun.checklist.data.Logic
import at.noodlefun.checklist.data.fmtDate
import at.noodlefun.checklist.data.toLocalDate

private val MODES = listOf(
    "tag" to "Mitarbeiter + Gratis\n员工+赠饮",
    "eingang" to "Wareneingang\n进货",
    "bestand" to "Monatsende\n月末库存",
)

@Composable
fun GetraenkeScreen(vm: AppViewModel) {
    val lists by vm.lists.collectAsStateWithLifecycle()
    val entries by vm.entries.collectAsStateWithLifecycle()
    val drinks = lists[ListKeys.DRINKS].orEmpty().filter { it.active }
    val d = vm.draft(Forms.GETRAENKE)
    val mode = d["mode"].ifEmpty { "tag" }
    var showSign by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val def = Forms.getraenke
    val monthStart = Logic.today().withDayOfMonth(1)
    val previousStock = entries
        .filter { it.formId == Forms.GETRAENKE && it.values["mode"] == "bestand" && it.timeMillis.toLocalDate().isBefore(monthStart) }
        .maxByOrNull { it.timeMillis }
    val stockEstimate = drinks.associate { drink ->
        val opening = previousStock?.values?.get("d.${drink.id}").orEmpty().toIntOrNull() ?: 0
        val movementStart = previousStock?.timeMillis
        val movements = entries.filter { entry ->
            entry.formId == Forms.GETRAENKE &&
                (movementStart?.let { entry.timeMillis > it } ?: !entry.timeMillis.toLocalDate().isBefore(monthStart)) &&
                entry.values["mode"] != "bestand"
        }
        val incoming = movements.filter { it.values["mode"] == "eingang" }
            .sumOf { it.values["d.${drink.id}"].orEmpty().toIntOrNull() ?: 0 }
        val consumption = movements.filter { it.values["mode"] == "tag" }
            .sumOf { it.values["d.${drink.id}"].orEmpty().toIntOrNull() ?: 0 }
        drink.id to (opening + incoming - consumption).coerceAtLeast(0)
    }
    LaunchedEffect(mode, entries, drinks) {
        if (mode == "bestand") {
            for (drink in drinks) {
                if (d["d.${drink.id}"].isBlank()) {
                    d["d.${drink.id}"] = stockEstimate[drink.id]?.toString().orEmpty()
                }
            }
        }
    }

    FormScreen(def.de, def.zh, onBack = vm::back, icon = IconKind.DRINKS) {
        ChoiceButtons(MODES, mode, {
            d["mode"] = it
            if (it == "bestand") {
                for (drink in drinks) d["d.${drink.id}"] = stockEstimate[drink.id]?.toString().orEmpty()
            }
        }, neutral = true)
        Text(
            when (mode) {
                "tag" -> "Nur Mitarbeiterverbrauch (Eigenverbrauch) und Gratisgetränke – keine Verkäufe. Täglich nur die Flaschenanzahl eintragen.\n员工自用和赠送的饮料（不含销售），每天只填瓶数。"
                "eingang" -> "Gelieferte Flaschen eintragen.\n填写本次到货的瓶数。"
                else -> "Berechneter Richtwert: letzter Bestand + Wareneingang − Mitarbeiter/Gratisverbrauch. Bitte zählen und den Wert bei Bedarf manuell korrigieren; Kassenverkäufe sind nicht automatisch enthalten.\n自动参考值：上次库存 + 进货 − 员工/赠饮消耗。请实际盘点并可手动修改；收银销售数量不会自动计入。"
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        if (vm.store.permissionCanManageForms) {
            PillButton(
                text = "Getränkeliste bearbeiten (hinzufügen/löschen) · 编辑饮料列表（增删）",
                onClick = { vm.go(Route.ListEdit(ListKeys.DRINKS)) },
                icon = Li.Pencil,
                chevron = true,
            )
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Tint).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            LineIcon(Li.Calendar, Modifier.size(32.dp))
            Text(fmtDate(Logic.today()), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        if (drinks.isEmpty()) Text("Keine Getränke angelegt (Einstellungen). · 请先在设置中添加饮料。")
        val listShape = RoundedCornerShape(18.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(listShape)
                .background(CardBody)
                .border(1.dp, TintBorder, listShape)
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            for ((i, dr) in drinks.withIndex()) {
                if (i > 0) Hairline()
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(dr.name, style = MaterialTheme.typography.titleMedium)
                        if (mode == "bestand") {
                            Text(
                                "Berechnet: ${stockEstimate[dr.id] ?: 0} · 自动计算",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                    Stepper(value = d["d.${dr.id}"], onChange = { d["d.${dr.id}"] = it })
                }
            }
        }
        SubmitSection(error, label = "Speichern · 保存记录", icon = Li.CircleCheck) {
            val any = drinks.any { d["d.${it.id}"].isNotBlank() }
            error = if (any) null else "Bitte mindestens eine Anzahl eintragen. · 请至少填写一个数量。"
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
                val values = LinkedHashMap(d.values())
                values["mode"] = mode
                vm.submit(Forms.GETRAENKE, values, name, bmp)
                vm.back()
            },
        )
    }
}
