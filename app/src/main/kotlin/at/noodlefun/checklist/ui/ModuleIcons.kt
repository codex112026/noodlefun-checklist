package at.noodlefun.checklist.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import at.noodlefun.checklist.data.IconKind

/** Zeichnet ein Linien-Symbol aus [Li] (SVG-Pfadtext, 24x24) in der gewuenschten Groesse und Farbe. */
@Composable
fun LineIcon(
    path: String,
    modifier: Modifier = Modifier.size(24.dp),
    color: Color = MaterialTheme.colorScheme.primary,
    strokeWidth: Float = 2f,
) {
    val parsed = remember(path) { PathParser().parsePathString(path).toPath() }
    Canvas(modifier) {
        val k = size.minDimension / 24f
        withTransform({ scale(k, k, pivot = Offset.Zero) }) {
            drawPath(
                parsed,
                color,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

/** Symbol einer Kachel (Startseite, Modulseite, Kopf der Formulare). */
@Composable
fun ModuleIcon(kind: IconKind, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    when (kind) {
        IconKind.COOLING -> LineIcon(Li.ThermometerSnowflake, modifier, color)
        IconKind.DELIVERY -> LineIcon(Li.PackageCheck, modifier, color)
        IconKind.CLEANING -> LineIcon(Li.SprayCan, modifier, color)
        IconKind.DRINKS -> LineIcon(Li.CupSoda, modifier, color)
        IconKind.LIGHT -> LineIcon(Li.Siren, modifier, color)
        IconKind.PEST -> Box(modifier) {
            LineIcon(Li.Scan, Modifier.fillMaxSize(), color)
            // Kaefer innerhalb der Scan-Ecken: etwas kleiner, mittig
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LineIcon(Li.Bug, Modifier.fillMaxSize(0.62f), color)
            }
        }
    }
}

/** Kleines Symbol-Feld in der Listenzeile (rosa Rundung mit Symbol). */
@Composable
fun IconChip(path: String, size: Dp = 40.dp) {
    Box(
        Modifier
            .size(size)
            .background(Tint, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        LineIcon(path, Modifier.size(size * 0.6f))
    }
}
