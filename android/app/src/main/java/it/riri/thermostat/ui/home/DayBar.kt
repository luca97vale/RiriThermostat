package it.riri.thermostat.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import it.riri.thermostat.ui.theme.HeatingOrange

/** 24 h bar: a rounded track with the heating intervals in orange and a marker for "now". */
@Composable
fun DayBar(segments: List<DaySegment>, nowFraction: Float, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val marker = MaterialTheme.colorScheme.onSurface
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val radius = CornerRadius(size.height / 2, size.height / 2)
            drawRoundRect(track, size = size, cornerRadius = radius)
            segments.forEach {
                val x = it.startFraction * size.width
                val w = ((it.endFraction - it.startFraction) * size.width).coerceAtLeast(2f)
                drawRoundRect(HeatingOrange, topLeft = Offset(x, 0f), size = Size(w, size.height), cornerRadius = CornerRadius(4f, 4f))
            }
            val nowX = nowFraction * size.width
            drawLine(marker, Offset(nowX, 0f), Offset(nowX, size.height), strokeWidth = 3f)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween) {
            listOf("0", "6", "12", "18", "24").forEach {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
