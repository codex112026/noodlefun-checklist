package at.noodlefun.checklist.ui

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import at.noodlefun.checklist.data.IconKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Einfache geometrische Symbole (ohne zusaetzliche Bibliothek) fuer die Kacheln. */
@Composable
fun ModuleIcon(kind: IconKind, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    Canvas(modifier) {
        val s = size.minDimension
        val w = s * 0.07f
        val stroke = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (kind) {
            IconKind.COOLING -> {
                // Schneeflocke: drei Linien durch die Mitte
                val r = s * 0.42f
                for (k in 0 until 3) {
                    val a = PI / 2 + k * PI / 3
                    val dx = (cos(a) * r).toFloat()
                    val dy = (sin(a) * r).toFloat()
                    drawLine(color, Offset(center.x - dx, center.y - dy), Offset(center.x + dx, center.y + dy), w, StrokeCap.Round)
                }
                drawCircle(color, radius = s * 0.07f, center = center)
            }
            IconKind.DELIVERY -> {
                // Kiste mit Pfeil nach unten
                drawRoundRect(
                    color, topLeft = Offset(s * 0.14f, s * 0.40f), size = Size(s * 0.72f, s * 0.48f),
                    cornerRadius = CornerRadius(s * 0.06f), style = stroke,
                )
                drawLine(color, Offset(s * 0.14f, s * 0.56f), Offset(s * 0.86f, s * 0.56f), w, StrokeCap.Round)
                drawLine(color, Offset(s * 0.5f, s * 0.06f), Offset(s * 0.5f, s * 0.30f), w, StrokeCap.Round)
                val head = Path().apply {
                    moveTo(s * 0.39f, s * 0.20f)
                    lineTo(s * 0.5f, s * 0.31f)
                    lineTo(s * 0.61f, s * 0.20f)
                }
                drawPath(head, color, style = stroke)
            }
            IconKind.CLEANING -> {
                // Funkeln: grosser und kleiner vierzackiger Stern
                fun star(cx: Float, cy: Float, outer: Float, inner: Float): Path {
                    val p = Path()
                    for (i in 0 until 8) {
                        val a = -PI / 2 + i * PI / 4
                        val r = if (i % 2 == 0) outer else inner
                        val x = cx + (cos(a) * r).toFloat()
                        val y = cy + (sin(a) * r).toFloat()
                        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                    }
                    p.close()
                    return p
                }
                drawPath(star(s * 0.42f, s * 0.58f, s * 0.36f, s * 0.09f), color)
                drawPath(star(s * 0.78f, s * 0.22f, s * 0.15f, s * 0.04f), color)
            }
            IconKind.DRINKS -> {
                // Glas (Trapez) mit Fuellstand und Strohhalm
                val glass = Path().apply {
                    moveTo(s * 0.20f, s * 0.20f)
                    lineTo(s * 0.80f, s * 0.20f)
                    lineTo(s * 0.70f, s * 0.90f)
                    lineTo(s * 0.30f, s * 0.90f)
                    close()
                }
                drawPath(glass, color, style = stroke)
                drawLine(color, Offset(s * 0.25f, s * 0.46f), Offset(s * 0.75f, s * 0.46f), w, StrokeCap.Round)
                drawLine(color, Offset(s * 0.60f, s * 0.05f), Offset(s * 0.50f, s * 0.55f), w, StrokeCap.Round)
            }
            IconKind.PEST -> {
                // Kaefer: Kopf, Koerper, Beine, Fuehler
                drawCircle(color, radius = s * 0.09f, center = Offset(s * 0.5f, s * 0.22f))
                drawOval(color, topLeft = Offset(s * 0.32f, s * 0.32f), size = Size(s * 0.36f, s * 0.54f), style = stroke)
                drawLine(color, Offset(s * 0.5f, s * 0.34f), Offset(s * 0.5f, s * 0.84f), w, StrokeCap.Round)
                val legs = listOf(
                    Offset(0.34f, 0.44f) to Offset(0.12f, 0.36f),
                    Offset(0.33f, 0.58f) to Offset(0.10f, 0.58f),
                    Offset(0.35f, 0.72f) to Offset(0.14f, 0.82f),
                    Offset(0.46f, 0.16f) to Offset(0.38f, 0.04f),
                )
                for ((a, b) in legs) {
                    drawLine(color, Offset(s * a.x, s * a.y), Offset(s * b.x, s * b.y), w, StrokeCap.Round)
                    drawLine(color, Offset(s * (1f - a.x), s * a.y), Offset(s * (1f - b.x), s * b.y), w, StrokeCap.Round)
                }
            }
            IconKind.LIGHT -> {
                // Gluehbirne mit Strahlen
                val c = Offset(s * 0.5f, s * 0.42f)
                drawCircle(color, radius = s * 0.22f, center = c, style = stroke)
                drawLine(color, Offset(s * 0.40f, s * 0.72f), Offset(s * 0.60f, s * 0.72f), w, StrokeCap.Round)
                drawLine(color, Offset(s * 0.42f, s * 0.83f), Offset(s * 0.58f, s * 0.83f), w, StrokeCap.Round)
                for (deg in listOf(200, 240, 270, 300, 340)) {
                    val a = deg * PI / 180.0
                    val x1 = c.x + (cos(a) * s * 0.30f).toFloat()
                    val y1 = c.y + (sin(a) * s * 0.30f).toFloat()
                    val x2 = c.x + (cos(a) * s * 0.42f).toFloat()
                    val y2 = c.y + (sin(a) * s * 0.42f).toFloat()
                    drawLine(color, Offset(x1, y1), Offset(x2, y2), w, StrokeCap.Round)
                }
            }
        }
    }
}
