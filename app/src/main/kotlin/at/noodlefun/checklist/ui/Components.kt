package at.noodlefun.checklist.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import at.noodlefun.checklist.data.IconKind
import java.time.LocalDate

private val GreenOk = OkGreen

// ---------- Berg-Wasserzeichen ----------

/** Zwei zarte Dreiecke (Berge) in der rechten Haelfte, wie im Entwurf hinter Kopfbereichen und Kacheln. */
fun Modifier.mountains(color: Color = TintStrong): Modifier = this.drawBehind {
    val w = size.width
    val h = size.height
    val small = Path().apply {
        moveTo(w * 0.32f, h)
        lineTo(w * 0.55f, h * 0.55f)
        lineTo(w * 0.78f, h)
        close()
    }
    val big = Path().apply {
        moveTo(w * 0.50f, h)
        lineTo(w * 0.76f, h * 0.20f)
        lineTo(w * 1.00f, h)
        close()
    }
    drawPath(small, color.copy(alpha = color.alpha * 0.7f))
    drawPath(big, color)
}

/** Rahmen fuer alle Unterseiten: Zurueck-Knopf, Titel (DE + ZH), optionales Symbol, scrollbarer Inhalt. */
@Composable
fun FormScreen(
    title: String,
    zh: String,
    onBack: () -> Unit,
    scrollState: ScrollState = rememberScrollState(),
    icon: IconKind? = null,
    badge: Boolean = false,
    showBack: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showBack) {
            TextButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)) {
                Text("‹ Zurück · 返回", fontWeight = FontWeight.Medium)
            }
        }
        Box(Modifier.fillMaxWidth().mountains()) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        fontSize = if (badge) 20.sp else 22.sp,
                        lineHeight = if (badge) 26.sp else 28.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (zh.isNotBlank()) Text(zh, style = MaterialTheme.typography.titleMedium)
                }
                if (icon != null) {
                    Spacer(Modifier.width(8.dp))
                    ModuleIcon(icon, Modifier.size(72.dp))
                } else if (badge) {
                    Spacer(Modifier.width(8.dp))
                    FillBadge()
                }
            }
        }
        content()
    }
}

/** "Ausfuellen · 填写" mit Klemmbrett rechts im Kopf der Formulare. */
@Composable
private fun FillBadge() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LineIcon(Li.ClipboardCheck, Modifier.size(34.dp))
        Box(Modifier.width(1.dp).height(30.dp).background(TintBorder))
        Column {
            Text("Ausfüllen", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text("填写", fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }
}

// ---------- Karten ----------

/** Rosa Karte (Kacheln, Kontrollpunkte, Hinweise). */
@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Tint),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

/**
 * Karte mit rosa Kopfzeile (Symbol, Titel, optional Zusatz rechts, blasses Wasserzeichen-Symbol)
 * und hellem Koerper, z. B. "Kuehlschrank 1" oder "Ausgangsleuchte 1".
 */
@Composable
fun HeaderCard(
    title: String,
    modifier: Modifier = Modifier,
    icon: String? = null,
    ghost: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = CardBody),
        border = BorderStroke(1.dp, TintBorder),
    ) {
        Box(Modifier.fillMaxWidth().background(Tint).mountains(Color.White.copy(alpha = 0.45f))) {
            if (ghost != null) {
                LineIcon(
                    ghost,
                    Modifier.align(Alignment.CenterEnd).padding(end = 18.dp).size(44.dp),
                    Color.White.copy(alpha = 0.9f),
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (leading != null) leading() else if (icon != null) LineIcon(icon, Modifier.size(28.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (trailing != null) trailing(this)
            }
        }
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

/** Notausgang-Zeichen: weisses Symbol auf rotem Quadrat (Kopf der Ausgangsleuchten). */
@Composable
fun ExitBadge(size: Dp = 36.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) { LineIcon(Li.LogOut, Modifier.size(size * 0.66f), Color.White) }
}

/** Dezente Trennlinie. */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(TintBorder))
}

/** Hinweisbox mit rotem Info-Symbol. */
@Composable
fun InfoNote(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Tint)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LineIcon(Li.Info, Modifier.size(26.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** Abschnittsueberschrift mit rotem Balken links. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Row(modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.width(4.dp).height(22.dp).background(MaterialTheme.colorScheme.primary))
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

/** Statusband: gruen mit Haken, wenn erledigt; sonst rosa mit Stern. */
@Composable
fun StatusBanner(text: String, ok: Boolean, modifier: Modifier = Modifier) {
    val fg = if (ok) OkGreen else MaterialTheme.colorScheme.primary
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (ok) OkGreenBg else Tint)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        LineIcon(if (ok) Li.CircleCheck else Li.Asterisk, Modifier.size(34.dp), fg)
        if (!ok) Box(Modifier.width(1.dp).height(34.dp).background(TintBorder))
        Text(text, color = fg, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
    }
}

// ---------- Kacheln (Modulseite) ----------

class Tile(
    val de: String,
    val zh: String,
    val icon: String,
    val corner: String? = null,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

@Composable
private fun ActionTile(t: Tile, modifier: Modifier) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier
            .clip(shape)
            .background(CardBody)
            .border(1.dp, TintBorder, shape)
            .alpha(if (t.enabled) 1f else 0.38f)
            .clickable(enabled = t.enabled, onClick = t.onClick),
    ) {
        Box(Modifier.matchParentSize().mountains(TintStrong.copy(alpha = 0.6f)))
        if (t.corner != null) {
            Text(
                t.corner,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 14.dp),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
            )
        }
        Column(
            Modifier.fillMaxWidth().fillMaxHeight().heightIn(min = 150.dp).padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            LineIcon(t.icon, Modifier.size(44.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(t.de, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                    Text(t.zh, style = MaterialTheme.typography.bodyMedium)
                }
                LineIcon(Li.ChevronRight, Modifier.size(22.dp))
            }
        }
    }
}

/** Eine Reihe Kacheln: bis zu zwei nebeneinander, mehr zum seitlichen Wischen. */
@Composable
fun TileRow(tiles: List<Tile>) {
    if (tiles.size <= 2) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (t in tiles) ActionTile(t, Modifier.weight(1f).fillMaxHeight())
            if (tiles.size == 1) Spacer(Modifier.weight(1f))
        }
    } else {
        val screenW = LocalConfiguration.current.screenWidthDp
        val w = ((screenW - 32 - 12) / 2.2f).dp
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            for (t in tiles) ActionTile(t, Modifier.width(w).fillMaxHeight())
        }
    }
}

/** Breite Kachel (z. B. "Einstellungen dieser Tabelle"). */
@Composable
fun WideTile(de: String, zh: String, icon: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(CardBody)
            .border(1.dp, TintBorder, shape)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.matchParentSize().mountains(TintStrong.copy(alpha = 0.6f)))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            LineIcon(icon, Modifier.size(40.dp))
            Column(Modifier.weight(1f)) {
                Text(de, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Text(zh, style = MaterialTheme.typography.bodyMedium)
            }
            LineIcon(Li.ChevronRight, Modifier.size(22.dp))
        }
    }
}

// ---------- Eingabefelder ----------

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = Color(0xFFB8AEAA),
    focusedLabelColor = MaterialTheme.colorScheme.primary,
    cursorColor = MaterialTheme.colorScheme.primary,
    focusedContainerColor = Color.White,
    unfocusedContainerColor = Color.White,
)

val FieldShape = RoundedCornerShape(14.dp)

@Composable
fun TextInput(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    minLines: Int = 1,
    error: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        modifier = modifier,
        minLines = minLines,
        singleLine = minLines == 1,
        isError = error,
        shape = FieldShape,
        colors = fieldColors(),
    )
}

@Composable
fun NumberInput(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    error: Boolean = false,
    integer: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { raw ->
            onChange(raw.filter { c -> c.isDigit() || (!integer && (c == ',' || c == '.' || c == '-')) })
        },
        label = { Text(label) },
        modifier = modifier,
        singleLine = true,
        isError = error,
        shape = FieldShape,
        colors = fieldColors(),
        keyboardOptions = KeyboardOptions(keyboardType = if (integer) KeyboardType.Number else KeyboardType.Decimal),
    )
}

/** Feld mit Symbol links und Beschriftung darueber (Wareneingang). */
@Composable
fun IconTextField(
    icon: String,
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Bitte eingeben · 请输入",
    error: Boolean = false,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        LineIcon(icon, Modifier.padding(top = 2.dp).size(32.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, fontWeight = FontWeight.Medium)
            OutlinedTextField(
                value = value,
                onValueChange = onChange,
                placeholder = { Text(placeholder, color = Color(0xFF9A8F8C)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                isError = error,
                shape = FieldShape,
                colors = fieldColors(),
            )
        }
    }
}

/** Rosa Zeile mit Thermometer, Beschriftung und kleinem Zahlenfeld mit "°C". */
@Composable
fun TempField(label: String, value: String, onChange: (String) -> Unit, error: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Tint)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LineIcon(Li.Thermometer, Modifier.size(30.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        OutlinedTextField(
            value = value,
            onValueChange = { raw -> onChange(raw.filter { c -> c.isDigit() || c == ',' || c == '.' || c == '-' }) },
            modifier = Modifier.width(116.dp),
            singleLine = true,
            isError = error,
            suffix = { Text("°C") },
            shape = FieldShape,
            colors = fieldColors(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
    }
}

/** Zaehler mit Minus / Zahl (antippbar zum Eintippen) / Plus. Leer = 0. */
@Composable
fun Stepper(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val n = value.toIntOrNull() ?: 0
    fun set(x: Int) = onChange(if (x <= 0) "" else x.toString())
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(50)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).clickable { set(n - 1) },
            contentAlignment = Alignment.Center,
        ) { LineIcon(Li.Minus, Modifier.size(22.dp), Color(0xFF5D4037)) }
        BasicTextField(
            value = value,
            onValueChange = { raw -> onChange(raw.filter { it.isDigit() }.take(4).trimStart('0')) },
            modifier = Modifier.width(52.dp),
            singleLine = true,
            textStyle = TextStyle(
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.Center) {
                    if (value.isEmpty()) {
                        Text("0", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    }
                    inner()
                }
            },
        )
        Box(
            Modifier.size(48.dp).clip(CircleShape).clickable { set(n + 1) },
            contentAlignment = Alignment.Center,
        ) { LineIcon(Li.Plus, Modifier.size(22.dp)) }
    }
}

// ---------- Knoepfe ----------

/**
 * Auswahl per Knopfreihe (Pillen). [bad] = Codes, die rot markiert werden; [neutral] = keine Gruen/Rot-Wertung.
 * Enthaelt ein Beschriftungstext einen Zeilenumbruch, steht ein Symbol ueber dem Text, sonst daneben.
 */
@Composable
fun ChoiceButtons(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    bad: Set<String> = emptySet(),
    neutral: Boolean = false,
    icons: Map<String, String> = emptyMap(),
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((code, label) in options) {
            val twoLine = label.contains('\n')
            val m = Modifier.weight(1f).heightIn(min = if (twoLine) 62.dp else 52.dp)
            val icon = icons[code]
            val pad = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            if (code == selected) {
                val color = when {
                    neutral -> MaterialTheme.colorScheme.primary
                    code in bad -> MaterialTheme.colorScheme.error
                    else -> GreenOk
                }
                Button(
                    onClick = { onSelect(code) },
                    modifier = m,
                    colors = ButtonDefaults.buttonColors(containerColor = color),
                    contentPadding = pad,
                ) { ChoiceLabel(label, icon, twoLine, Color.White) }
            } else {
                OutlinedButton(
                    onClick = { onSelect(code) },
                    modifier = m,
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                    contentPadding = pad,
                ) { ChoiceLabel(label, icon, twoLine, MaterialTheme.colorScheme.primary) }
            }
        }
    }
}

@Composable
private fun ChoiceLabel(text: String, icon: String?, twoLine: Boolean, color: Color) {
    if (icon != null && twoLine) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            LineIcon(icon, Modifier.size(22.dp), color)
            Text(text, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
        }
    } else if (icon != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LineIcon(icon, Modifier.size(20.dp), color)
            Text(text, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
        }
    } else {
        Text(text, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Grosser Pillen-Knopf. [filled] = rot gefuellt, sonst umrandet; [neutralBorder] = grauer Rand.
 * Mit [chevron] steht der Text linksbuendig und rechts ein Pfeil (Listenknopf).
 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    icon: String? = null,
    filled: Boolean = false,
    neutralBorder: Boolean = false,
    chevron: Boolean = false,
) {
    val pad = PaddingValues(horizontal = 20.dp, vertical = 14.dp)
    val content: @Composable RowScope.() -> Unit = {
        if (icon != null) {
            LineIcon(icon, Modifier.size(24.dp), if (filled) Color.White else MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
        }
        Text(
            text,
            modifier = if (chevron) Modifier.weight(1f) else Modifier,
            textAlign = if (chevron) TextAlign.Start else TextAlign.Center,
            fontWeight = FontWeight.SemiBold,
        )
        if (chevron) {
            Spacer(Modifier.width(8.dp))
            LineIcon(Li.ChevronRight, Modifier.size(22.dp), if (filled) Color.White else MaterialTheme.colorScheme.primary)
        }
    }
    if (filled) {
        Button(onClick = onClick, modifier = modifier.heightIn(min = 54.dp), contentPadding = pad, content = content)
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = 54.dp),
            border = BorderStroke(1.5.dp, if (neutralBorder) NeutralBorder else MaterialTheme.colorScheme.primary),
            contentPadding = pad,
            content = content,
        )
    }
}

/** Eine Zeile mit den letzten Werten, seitlich verschiebbar; Antippen uebernimmt den Wert. */
@Composable
fun HistoryChips(values: List<String>, suffix: String = "", onPick: (String) -> Unit) {
    if (values.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (v in values) {
            OutlinedButton(
                onClick = { onPick(v) },
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
            ) { Text(v + suffix, maxLines = 1) }
        }
    }
}

val YES_NO = listOf("ja" to "Ja · 是", "nein" to "Nein · 否")
val YES_NO_ICONS = mapOf("ja" to Li.Check, "nein" to Li.X)

@Composable
fun RadioList(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column {
        for ((code, label) in options) {
            Row(
                Modifier.fillMaxWidth().clickable { onSelect(code) }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = code == selected, onClick = { onSelect(code) })
                Text(label)
            }
        }
    }
}

@Composable
fun CheckRow(checked: Boolean, onChange: (Boolean) -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) { content() }
    }
}

/** Frage mit Symbol links; darunter die Antwortknoepfe. */
@Composable
fun QuestionBlock(icon: String, text: String, content: @Composable ColumnScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        LineIcon(icon, Modifier.padding(top = 2.dp).size(30.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            content()
        }
    }
}

/** Fehlermeldung und grosser roter Speichern-Knopf. */
@Composable
fun SubmitSection(
    error: String?,
    label: String = "Speichern & unterschreiben · 保存并签名",
    icon: String? = Li.Pencil,
    onSubmit: () -> Unit,
) {
    if (error != null) Text(error, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
    PillButton(text = label, onClick = onSubmit, icon = icon, filled = true)
}

// ---------- Unterschrift ----------

@Composable
fun SignatureDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String, Bitmap) -> Unit,
    nameHistory: List<String> = emptyList(),
) {
    var name by remember { mutableStateOf(initialName) }
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Unterschrift · 签名", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name · 姓名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                HistoryChips(nameHistory) { name = it }
                Text("Bitte hier unterschreiben · 请在此处签名", style = MaterialTheme.typography.bodySmall)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                        .background(Color.White)
                        .onSizeChanged { size = it }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { o -> current = listOf(o) },
                                onDrag = { change, _ ->
                                    change.consume()
                                    current = current + change.position
                                },
                                onDragEnd = {
                                    if (current.size > 1) strokes.add(current)
                                    current = emptyList()
                                },
                                onDragCancel = { current = emptyList() },
                            )
                        },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        for (s in strokes + listOf(current)) {
                            if (s.size < 2) continue
                            val path = Path()
                            path.moveTo(s[0].x, s[0].y)
                            for (i in 1 until s.size) path.lineTo(s[i].x, s[i].y)
                            drawPath(
                                path,
                                Color.Black,
                                style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        strokes.clear()
                        current = emptyList()
                    }) { Text("Löschen · 清除") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Abbrechen · 取消") }
                    Button(
                        enabled = name.isNotBlank() && strokes.isNotEmpty(),
                        onClick = { onConfirm(name.trim(), renderSignature(strokes.toList(), size.width, size.height)) },
                    ) { Text("OK · 确认") }
                }
            }
        }
    }
}

fun renderSignature(strokes: List<List<Offset>>, w: Int, h: Int): Bitmap {
    val width = if (w > 0) w else 600
    val height = if (h > 0) h else 200
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    canvas.drawColor(android.graphics.Color.WHITE)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
    }
    for (s in strokes) {
        if (s.size < 2) continue
        val p = android.graphics.Path()
        p.moveTo(s[0].x, s[0].y)
        for (i in 1 until s.size) p.lineTo(s[i].x, s[i].y)
        canvas.drawPath(p, paint)
    }
    return bmp
}

/** Vollbild-Ansicht mit Zwei-Finger-Zoom, Verschieben und Doppeltippen. */
@Composable
fun ZoomImageDialog(resId: Int, onDismiss: () -> Unit) {
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .onSizeChanged { box = it }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val ns = (scale * zoom).coerceIn(1f, 6f)
                        val mx = box.width * (ns - 1f) / 2f
                        val my = box.height * (ns - 1f) / 2f
                        scale = ns
                        offset = Offset(
                            (offset.x + pan.x).coerceIn(-mx, mx),
                            (offset.y + pan.y).coerceIn(-my, my),
                        )
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    })
                },
        ) {
            Image(
                painter = painterResource(resId),
                contentDescription = "Plan",
                modifier = Modifier.fillMaxSize().graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y,
                ),
                contentScale = ContentScale.Fit,
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
            ) { Text("Schließen · 关闭", color = Color.White) }
            Text(
                "Zwei Finger: zoomen · Doppeltippen: Zoom wechseln · 双指缩放，双击切换",
                color = Color.White,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
            )
        }
    }
}

/** Datumsauswahl (System-Dialog). */
fun pickDate(context: Context, current: LocalDate, onPick: (LocalDate) -> Unit) {
    android.app.DatePickerDialog(
        context,
        { _, y, m, d -> onPick(LocalDate.of(y, m + 1, d)) },
        current.year, current.monthValue - 1, current.dayOfMonth,
    ).show()
}

/** Uhrzeitauswahl (System-Dialog), Ergebnis als "HH:mm". */
fun pickTime(context: Context, current: String, onPick: (String) -> Unit) {
    val now = java.time.LocalTime.now(at.noodlefun.checklist.data.Tz.vienna)
    val parts = current.split(":")
    val h = parts.getOrNull(0)?.toIntOrNull() ?: now.hour
    val m = parts.getOrNull(1)?.toIntOrNull() ?: now.minute
    android.app.TimePickerDialog(
        context,
        { _, hh, mm -> onPick("%02d:%02d".format(hh, mm)) },
        h, m, true,
    ).show()
}
