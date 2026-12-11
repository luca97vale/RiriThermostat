package it.riri.thermostat.ui.stats

import it.riri.thermostat.domain.HeatingBucket
import it.riri.thermostat.domain.TempPoint
import it.riri.thermostat.graphql.type.StatsGroupBy
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Granularity of the heating-hours bar chart. */
enum class StatsPeriod(val groupBy: StatsGroupBy, val bucketCount: Int) {
    DAY(StatsGroupBy.DAY, 14),
    WEEK(StatsGroupBy.WEEK, 12),
    MONTH(StatsGroupBy.MONTH, 12),
}

/** Window of the temperature chart. */
enum class TempWindow(val hours: Long) {
    LAST_24H(24),
    LAST_7D(24 * 7),
}

data class ChartBar(val periodStart: LocalDate, val label: String, val hours: Double)

data class HeatingChartData(
    val period: StatsPeriod,
    val bars: List<ChartBar>,
    val totalHours: Double,
    val averageHours: Double,
    /** Upper bound of the value axis (a "nice" number >= max). */
    val axisMax: Double,
    val axisStep: Double,
)

data class XTick(val fraction: Float, val label: String)

/** [x] is the fraction (0..1) of the time window. */
data class ChartPoint(val x: Float, val y: Double)

data class Span(val startFraction: Float, val endFraction: Float)

data class TempChartModel(
    val from: ZonedDateTime,
    val to: ZonedDateTime,
    val yMin: Double,
    val yMax: Double,
    val yTicks: List<Double>,
    val xTicks: List<XTick>,
    val room: List<ChartPoint>,
    val setpoint: List<ChartPoint>,
    val heatingSpans: List<Span>,
) {
    val isEmpty: Boolean get() = room.isEmpty() && setpoint.isEmpty()
}

/** Linear mapping between a data domain and a pixel range. */
class LinearScale(private val domainMin: Double, private val domainMax: Double, private val rangeMin: Float, private val rangeMax: Float) {
    fun map(value: Double): Float {
        val span = domainMax - domainMin
        if (span == 0.0) return rangeMin
        return (rangeMin + ((value - domainMin) / span) * (rangeMax - rangeMin)).toFloat()
    }
}

/** Pure chart maths (Italian labels, buckets, scales), kept free of Compose so it is unit-testable. */
object ChartMath {
    private val DAY_SHORT = listOf("lun", "mar", "mer", "gio", "ven", "sab", "dom")
    private val MONTH_SHORT = listOf("gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov", "dic")

    fun dayLabel(date: LocalDate): String = "${DAY_SHORT[date.dayOfWeek.value - 1]} ${date.dayOfMonth}"

    fun weekLabel(weekStart: LocalDate): String = "sett. ${weekStart.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}"

    fun monthLabel(monthStart: LocalDate): String = MONTH_SHORT[monthStart.monthValue - 1]

    fun bucketLabel(period: StatsPeriod, start: LocalDate): String = when (period) {
        StatsPeriod.DAY -> dayLabel(start)
        StatsPeriod.WEEK -> weekLabel(start)
        StatsPeriod.MONTH -> monthLabel(start)
    }

    /** First day of the bucket that contains [date]. */
    fun bucketStart(period: StatsPeriod, date: LocalDate): LocalDate = when (period) {
        StatsPeriod.DAY -> date
        StatsPeriod.WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        StatsPeriod.MONTH -> date.withDayOfMonth(1)
    }

    /** Starts of the buckets shown, oldest first, ending with the one containing [today]. */
    fun bucketStarts(period: StatsPeriod, today: LocalDate): List<LocalDate> {
        val current = bucketStart(period, today)
        return (period.bucketCount - 1 downTo 0).map {
            when (period) {
                StatsPeriod.DAY -> current.minusDays(it.toLong())
                StatsPeriod.WEEK -> current.minusWeeks(it.toLong())
                StatsPeriod.MONTH -> current.minusMonths(it.toLong())
            }
        }
    }

    /** Inclusive date range to request: from the first bucket start up to [today]. */
    fun statsRange(period: StatsPeriod, today: LocalDate): Pair<LocalDate, LocalDate> =
        bucketStarts(period, today).first() to today

    /**
     * Builds the chart data: one bar per expected bucket (missing ones are 0 h), server buckets
     * are folded into the bucket containing their start, so any alignment is tolerated.
     */
    fun heatingChart(period: StatsPeriod, today: LocalDate, buckets: List<HeatingBucket>): HeatingChartData {
        val byStart = buckets.groupBy { bucketStart(period, it.periodStart) }.mapValues { (_, v) -> v.sumOf { it.hours } }
        val bars = bucketStarts(period, today).map { ChartBar(it, bucketLabel(period, it), byStart[it] ?: 0.0) }
        val total = bars.sumOf { it.hours }
        val average = if (bars.isEmpty()) 0.0 else total / bars.size
        val (axisMax, step) = niceAxis(bars.maxOfOrNull { it.hours } ?: 0.0)
        return HeatingChartData(period, bars, total, average, axisMax, step)
    }

    /** "3,4" (one decimal, Italian comma); "0" for zero. */
    fun hoursLabel(hours: Double): String =
        if (hours <= 0.0) "0" else String.format(Locale.ITALY, "%.1f", hours)

    /** A nice step (1, 2, 2.5, 5 x 10^k) giving at most [maxTicks] intervals over [range]. */
    fun niceStep(range: Double, maxTicks: Int): Double {
        if (range <= 0.0 || maxTicks <= 0) return 1.0
        val raw = range / maxTicks
        val magnitude = 10.0.pow(floor(log10(raw)))
        val normalized = raw / magnitude
        val factor = when {
            normalized <= 1.0 -> 1.0
            normalized <= 2.0 -> 2.0
            normalized <= 2.5 -> 2.5
            normalized <= 5.0 -> 5.0
            else -> 10.0
        }
        return factor * magnitude
    }

    /** Axis top (>= [max], at least one step) and the step used for grid lines. */
    fun niceAxis(max: Double, maxTicks: Int = 4): Pair<Double, Double> {
        if (max <= 0.0) return 1.0 to 1.0
        val step = niceStep(max, maxTicks)
        return ceil(max / step - 1e-9) * step to step
    }

    // ---- temperature chart ---------------------------------------------------------------

    private fun fractionOf(at: ZonedDateTime, from: ZonedDateTime, to: ZonedDateTime): Float {
        val total = Duration.between(from, to).toMillis().toDouble()
        if (total <= 0) return 0f
        return (Duration.between(from, at).toMillis() / total).toFloat().coerceIn(0f, 1f)
    }

    fun temperatureChart(points: List<TempPoint>, from: ZonedDateTime, to: ZonedDateTime, window: TempWindow): TempChartModel {
        val sorted = points.sortedBy { it.at }
        val zone = from.zone
        fun x(p: TempPoint) = fractionOf(p.at.atZoneSameInstant(zone), from, to)

        val room = sorted.mapNotNull { p -> p.currentTemp?.let { ChartPoint(x(p), it) } }

        // Setpoint as a step line: hold the previous value until the next change, and to the window end.
        val setpoint = mutableListOf<ChartPoint>()
        sorted.forEach { p ->
            val sp = p.setpoint ?: return@forEach
            val last = setpoint.lastOrNull()
            if (last != null && last.y != sp) setpoint += ChartPoint(x(p), last.y)
            if (last == null || last.y != sp) setpoint += ChartPoint(x(p), sp)
        }
        setpoint.lastOrNull()?.let { if (it.x < 1f) setpoint += ChartPoint(1f, it.y) }

        // Heating spans: a point with heating=true lasts until the next point (or the window end).
        val spans = mutableListOf<Span>()
        sorted.forEachIndexed { i, p ->
            if (!p.heating) return@forEachIndexed
            val start = x(p)
            val end = if (i + 1 < sorted.size) x(sorted[i + 1]) else 1f
            if (end <= start) return@forEachIndexed
            val last = spans.lastOrNull()
            if (last != null && last.endFraction >= start) spans[spans.size - 1] = Span(last.startFraction, end) else spans += Span(start, end)
        }

        val values = room.map { it.y } + setpoint.map { it.y }
        val (yMin, yMax) = if (values.isEmpty()) 15.0 to 25.0 else {
            var lo = floor(values.min() - 1.0)
            var hi = ceil(values.max() + 1.0)
            if (hi - lo < 4.0) {
                val mid = (hi + lo) / 2
                lo = floor(mid - 2.0)
                hi = lo + 4.0
            }
            lo to hi
        }
        val yStep = niceStep(yMax - yMin, 5)
        val yTicks = generateSequence(ceil(yMin / yStep) * yStep) { it + yStep }.takeWhile { it <= yMax + 1e-9 }.toList()

        return TempChartModel(from, to, yMin, yMax, yTicks, timeTicks(from, to, window), room, setpoint, spans)
    }

    /** Axis labels: every 6 h ("06:00") for 24 h, every local midnight ("lun 7") for 7 days. */
    fun timeTicks(from: ZonedDateTime, to: ZonedDateTime, window: TempWindow): List<XTick> {
        val ticks = mutableListOf<XTick>()
        when (window) {
            TempWindow.LAST_24H -> {
                var t = from.truncatedTo(ChronoUnit.HOURS)
                while (t.hour % 6 != 0 || t.isBefore(from)) t = t.plusHours(1)
                while (!t.isAfter(to)) {
                    ticks += XTick(fractionOf(t, from, to), "%02d:00".format(t.hour))
                    t = t.plusHours(6)
                }
            }
            TempWindow.LAST_7D -> {
                var t = from.toLocalDate().atStartOfDay(from.zone)
                if (t.isBefore(from)) t = t.toLocalDate().plusDays(1).atStartOfDay(from.zone)
                while (!t.isAfter(to)) {
                    ticks += XTick(fractionOf(t, from, to), dayLabel(t.toLocalDate()))
                    t = t.toLocalDate().plusDays(1).atStartOfDay(from.zone)
                }
            }
        }
        return ticks
    }
}
