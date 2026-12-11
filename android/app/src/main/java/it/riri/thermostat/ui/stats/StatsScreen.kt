package it.riri.thermostat.ui.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.riri.thermostat.R
import it.riri.thermostat.ui.common.LoadableView
import it.riri.thermostat.ui.theme.HeatingOrange
import it.riri.thermostat.util.formatDuration
import kotlin.math.ceil
import kotlin.math.max

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(viewModel: StatsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.load() }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.nav_stats), style = MaterialTheme.typography.headlineSmall)

        // Heating hours
        Text(stringResource(R.string.stats_heating_hours), style = MaterialTheme.typography.titleMedium)
        val periods = StatsPeriod.entries
        val periodLabels = listOf(R.string.stats_day, R.string.stats_week, R.string.stats_month)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            periods.forEachIndexed { i, period ->
                SegmentedButton(
                    selected = state.period == period,
                    onClick = { viewModel.selectPeriod(period) },
                    shape = SegmentedButtonDefaults.itemShape(i, periods.size),
                ) { Text(stringResource(periodLabels[i])) }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LoadableView(state.heating, viewModel::retryHeating) { HeatingContent(it) }
            }
        }

        // Temperature
        Text(stringResource(R.string.stats_temperature), style = MaterialTheme.typography.titleMedium)
        val windows = TempWindow.entries
        val windowLabels = listOf(R.string.stats_last_24h, R.string.stats_last_7d)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            windows.forEachIndexed { i, window ->
                SegmentedButton(
                    selected = state.window == window,
                    onClick = { viewModel.selectWindow(window) },
                    shape = SegmentedButtonDefaults.itemShape(i, windows.size),
                ) { Text(stringResource(windowLabels[i])) }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LoadableView(state.temperature, viewModel::retryTemperature) { TemperatureContent(it) }
            }
        }
    }
}

// ---- heating bar chart ---------------------------------------------------------------------

@Composable
private fun HeatingContent(data: HeatingChartData) {
    val averageRes = when (data.period) {
        StatsPeriod.DAY -> R.string.stats_average_day
        StatsPeriod.WEEK -> R.string.stats_average_week
        StatsPeriod.MONTH -> R.string.stats_average_month
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Column {
            Text(stringResource(R.string.stats_total), style = MaterialTheme.typography.labelMedium)
            Text(formatDuration(data.totalHours), style = MaterialTheme.typography.titleLarge)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(stringResource(averageRes), style = MaterialTheme.typography.labelMedium)
            Text(formatDuration(data.averageHours), style = MaterialTheme.typography.titleLarge)
        }
    }
    HeatingBarChart(data, Modifier.fillMaxWidth().height(240.dp))
}

@Composable
private fun HeatingBarChart(data: HeatingChartData, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    val labelStyle = TextStyle(fontSize = 10.sp, color = textColor)
    val valueStyle = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface)

    Canvas(modifier) {
        val left = 28.dp.toPx()
        val bottom = 22.dp.toPx()
        val top = 16.dp.toPx()
        val plotW = size.width - left
        val plotH = size.height - bottom - top
        fun y(v: Double) = top + plotH - (v / data.axisMax * plotH).toFloat()

        // Grid + y labels
        var tick = 0.0
        while (tick <= data.axisMax + 1e-9) {
            drawLine(gridColor, Offset(left, y(tick)), Offset(size.width, y(tick)), strokeWidth = 1f)
            val text = ChartMath.hoursLabel(tick).removeSuffix(",0")
            val layout = measurer.measure(text, labelStyle)
            drawText(measurer, text, Offset(left - layout.size.width - 4.dp.toPx(), y(tick) - layout.size.height / 2f), labelStyle)
            tick += data.axisStep
        }

        val slot = plotW / data.bars.size
        val barW = slot * 0.62f
        // Skip x labels that would overlap.
        val widest = data.bars.maxOf { measurer.measure(it.label, labelStyle).size.width }
        val labelEvery = max(1, ceil((widest + 4.dp.toPx()) / slot).toInt())

        data.bars.forEachIndexed { i, bar ->
            val x = left + slot * i + (slot - barW) / 2
            val barTop = y(bar.hours)
            if (bar.hours > 0) {
                drawRoundRect(
                    HeatingOrange,
                    topLeft = Offset(x, barTop),
                    size = Size(barW, y(0.0) - barTop),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                )
            }
            // Value label (only when it fits horizontally)
            val valueText = ChartMath.hoursLabel(bar.hours)
            val valueLayout = measurer.measure(valueText, valueStyle)
            if (valueLayout.size.width <= slot + 2.dp.toPx() || data.bars.size <= 14) {
                drawText(measurer, valueText, Offset(x + barW / 2 - valueLayout.size.width / 2f, barTop - valueLayout.size.height - 1.dp.toPx()), valueStyle)
            }
            if (i % labelEvery == 0 || i == data.bars.lastIndex && (data.bars.lastIndex % labelEvery == 0)) {
                val layout = measurer.measure(bar.label, labelStyle)
                drawText(measurer, bar.label, Offset(left + slot * i + slot / 2 - layout.size.width / 2f, size.height - bottom + 4.dp.toPx()), labelStyle)
            }
        }
    }
}

// ---- temperature chart ---------------------------------------------------------------------

@Composable
private fun TemperatureContent(model: TempChartModel) {
    if (model.isEmpty) {
        Text(stringResource(R.string.stats_no_temperature_data), style = MaterialTheme.typography.bodyMedium)
    }
    TemperatureChart(model, Modifier.fillMaxWidth().height(240.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        LegendItem(MaterialTheme.colorScheme.primary, stringResource(R.string.stats_legend_room))
        LegendItem(MaterialTheme.colorScheme.tertiary, stringResource(R.string.stats_legend_setpoint))
        LegendItem(HeatingOrange.copy(alpha = 0.3f), stringResource(R.string.stats_legend_heating))
    }
}

@Composable
private fun LegendItem(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.size(12.dp)) { drawRoundRect(color, cornerRadius = CornerRadius(3f, 3f)) }
        Text(text, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun TemperatureChart(model: TempChartModel, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val roomColor = MaterialTheme.colorScheme.primary
    val setpointColor = MaterialTheme.colorScheme.tertiary
    val labelStyle = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

    Canvas(modifier) {
        val left = 32.dp.toPx()
        val bottom = 22.dp.toPx()
        val top = 8.dp.toPx()
        val right = 8.dp.toPx()
        val plotW = size.width - left - right
        val plotH = size.height - bottom - top
        val yScale = LinearScale(model.yMin, model.yMax, top + plotH, top)
        fun x(fraction: Float) = left + fraction * plotW

        // Heating areas
        model.heatingSpans.forEach {
            drawRect(
                HeatingOrange.copy(alpha = 0.25f),
                topLeft = Offset(x(it.startFraction), top),
                size = Size(x(it.endFraction) - x(it.startFraction), plotH),
            )
        }
        // Horizontal grid + y labels
        model.yTicks.forEach { t ->
            val y = yScale.map(t)
            drawLine(gridColor, Offset(left, y), Offset(left + plotW, y), strokeWidth = 1f)
            val text = "%d°".format(t.toInt())
            val layout = measurer.measure(text, labelStyle)
            drawText(measurer, text, Offset(left - layout.size.width - 4.dp.toPx(), y - layout.size.height / 2f), labelStyle)
        }
        // Vertical ticks + x labels (labels clamped inside the canvas)
        model.xTicks.forEach { tick ->
            val tx = x(tick.fraction)
            drawLine(gridColor, Offset(tx, top), Offset(tx, top + plotH), strokeWidth = 1f)
            val layout = measurer.measure(tick.label, labelStyle)
            val lx = (tx - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
            drawText(measurer, tick.label, Offset(lx, size.height - bottom + 4.dp.toPx()), labelStyle)
        }

        drawSeries(model.setpoint, setpointColor, ::x, yScale, 2.dp.toPx())
        drawSeries(model.room, roomColor, ::x, yScale, 2.5.dp.toPx())
    }
}

private fun DrawScope.drawSeries(
    points: List<ChartPoint>,
    color: Color,
    x: (Float) -> Float,
    yScale: LinearScale,
    width: Float,
) {
    if (points.isEmpty()) return
    if (points.size == 1) {
        drawCircle(color, radius = width * 1.5f, center = Offset(x(points[0].x), yScale.map(points[0].y)))
        return
    }
    val path = Path()
    points.forEachIndexed { i, p ->
        val px = x(p.x)
        val py = yScale.map(p.y)
        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
    }
    drawPath(path, color, style = Stroke(width = width))
}
