package at.noodlefun.checklist.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Markenrot (#AA0D0C) stammt aus dem Logo; uebrige Farben sind abgestimmt darauf.
val BrandRed = Color(0xFFAA0D0C)

/** Zartrosa Kartenflaeche (Kacheln, Hinweise). */
val Tint = Color(0xFFFCEDEA)

/** Etwas kraeftigeres Rosa (Kartenkopf, Berg-Wasserzeichen). */
val TintStrong = Color(0xFFF8DCD7)

/** Hellrosa Rahmen. */
val TintBorder = Color(0xFFEFD3CE)

/** Sehr heller Kartenkoerper (Karten mit Kopfzeile). */
val CardBody = Color(0xFFFFF8F5)

/** Neutraler grauer Rahmen fuer zweitrangige Knoepfe. */
val NeutralBorder = Color(0xFF8E8683)

val OkGreen = Color(0xFF2E7D32)
val OkGreenBg = Color(0xFFE4F2DE)

private val Colors = lightColorScheme(
    primary = BrandRed,
    onPrimary = Color.White,
    secondary = Color(0xFF5D4037),
    background = Color(0xFFFFFBF7),
    surface = Color(0xFFFFFBF7),
    surfaceVariant = Tint,
    // Umrandete Knoepfe sind rot (wie im Entwurf); Textfelder setzen ihre Farben selbst.
    outline = BrandRed,
    outlineVariant = TintBorder,
)

@Composable
fun NoodleFunTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
