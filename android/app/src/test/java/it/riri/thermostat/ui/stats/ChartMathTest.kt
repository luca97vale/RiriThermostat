package it.riri.thermostat.ui.stats

import it.riri.thermostat.domain.HeatingBucket
import it.riri.thermostat.domain.TempPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ChartMathTest {
    private val today = LocalDate.of(2026, 12, 11) // Friday

    @Test fun italianLabels() {
        assertEquals("lun 7", ChartMath.dayLabel(LocalDate.of(2026, 12, 7)))
        assertEquals("dom 13", ChartMath.dayLabel(LocalDate.of(2026, 12, 13)))
        assertEquals("sett. 50", ChartMath.weekLabel(LocalDate.of(2026, 12, 7)))
        assertEquals("sett. 53", ChartMath.weekLabel(LocalDate.of(2026, 12, 28)))
        assertEquals("sett. 1", ChartMath.weekLabel(LocalDate.of(2027, 1, 4)))
        assertEquals("dic", ChartMath.monthLabel(LocalDate.of(2026, 12, 1)))
        assertEquals("gen", ChartMath.monthLabel(LocalDate.of(2026, 1, 1)))
    }

    @Test fun bucketStartsAndRanges() {
        val days = ChartMath.bucketStarts(StatsPeriod.DAY, today)
        assertEquals(14, days.size)
        assertEquals(LocalDate.of(2026, 11, 28), days.first())
        assertEquals(today, days.last())

        val weeks = ChartMath.bucketStarts(StatsPeriod.WEEK, today)
        assertEquals(12, weeks.size)
        assertEquals(LocalDate.of(2026, 12, 7), weeks.last())
        assertEquals(LocalDate.of(2026, 9, 21), weeks.first())

        val months = ChartMath.bucketStarts(StatsPeriod.MONTH, today)
        assertEquals(12, months.size)
        assertEquals(LocalDate.of(2026, 12, 1), months.last())
        assertEquals(LocalDate.of(2026, 1, 1), months.first())

        assertEquals(LocalDate.of(2026, 9, 21) to today, ChartMath.statsRange(StatsPeriod.WEEK, today))
    }

    @Test fun heatingChartFillsMissingBucketsAndSummarises() {
        val data = ChartMath.heatingChart(
            StatsPeriod.DAY,
            today,
            listOf(HeatingBucket(today, 4.0), HeatingBucket(LocalDate.of(2026, 12, 9), 2.0)),
        )
        assertEquals(14, data.bars.size)
        assertEquals(4.0, data.bars.last().hours, 0.0)
        assertEquals("ven 11", data.bars.last().label)
        assertEquals(0.0, data.bars.first().hours, 0.0)
        assertEquals(6.0, data.totalHours, 1e-9)
        assertEquals(6.0 / 14, data.averageHours, 1e-9)
        assertTrue(data.axisMax >= 4.0)
    }

    @Test fun serverBucketsAreFoldedIntoTheirPeriod() {
        // a week bucket starting on a Wednesday still lands in the Monday bucket
        val data = ChartMath.heatingChart(
            StatsPeriod.WEEK,
            today,
            listOf(HeatingBucket(LocalDate.of(2026, 12, 9), 10.0), HeatingBucket(LocalDate.of(2026, 12, 8), 5.0)),
        )
        assertEquals(15.0, data.bars.last().hours, 0.0)
        assertEquals(15.0, data.totalHours, 0.0)
    }

    @Test fun niceAxis() {
        assertEquals(1.0 to 1.0, ChartMath.niceAxis(0.0))
        val (max, step) = ChartMath.niceAxis(9.3)
        assertEquals(10.0, max, 1e-9)
        assertEquals(2.5, step, 1e-9)
        assertEquals(6.0, ChartMath.niceAxis(5.0).first, 1e-9)
        assertEquals(1.0, ChartMath.niceStep(4.0, 5), 1e-9)
        assertEquals(2.0, ChartMath.niceStep(10.0, 5), 1e-9)
    }

    @Test fun hoursLabelUsesItalianComma() {
        assertEquals("0", ChartMath.hoursLabel(0.0))
        assertEquals("3,4", ChartMath.hoursLabel(3.4))
    }

    @Test fun linearScale() {
        val s = LinearScale(10.0, 20.0, 100f, 0f)
        assertEquals(100f, s.map(10.0), 0f)
        assertEquals(0f, s.map(20.0), 0f)
        assertEquals(50f, s.map(15.0), 0f)
    }

    // ---- temperature chart ----

    private val zone = ZoneId.of("Europe/Rome")
    private val to = ZonedDateTime.of(2026, 12, 11, 12, 0, 0, 0, zone)
    private val from24 = to.minusHours(24)

    private fun p(h: Int, m: Int, temp: Double?, sp: Double?, heating: Boolean) = TempPoint(
        OffsetDateTime.of(2026, 12, if (h < 0) 10 else 11, if (h < 0) h + 24 else h, m, 0, 0, ZoneOffset.ofHours(1)),
        temp, sp, heating,
    )

    @Test fun timeTicks24h() {
        val ticks = ChartMath.timeTicks(from24, to, TempWindow.LAST_24H)
        assertEquals(listOf("12:00", "18:00", "00:00", "06:00", "12:00"), ticks.map { it.label })
        assertEquals(0f, ticks[0].fraction, 1e-6f)
        assertEquals(0.25f, ticks[1].fraction, 1e-6f)
        assertEquals(1f, ticks.last().fraction, 1e-6f)
    }

    @Test fun timeTicks7DaysAtMidnights() {
        val ticks = ChartMath.timeTicks(to.minusDays(7), to, TempWindow.LAST_7D)
        assertEquals(listOf("sab 5", "dom 6", "lun 7", "mar 8", "mer 9", "gio 10", "ven 11"), ticks.map { it.label })
    }

    @Test fun temperatureChartBuildsSeriesSetpointStepsAndHeatingSpans() {
        val points = listOf(
            p(-1, 0, 19.0, 20.0, false), // 23:00 yesterday
            p(6, 0, 19.5, 20.0, true),
            p(7, 0, 20.5, 21.0, true),
            p(8, 0, 21.0, 21.0, false),
        )
        val m = ChartMath.temperatureChart(points, from24, to, TempWindow.LAST_24H)
        assertEquals(4, m.room.size)
        // setpoint: 20 held, step to 21 at 07:00, extended to the window end
        assertEquals(listOf(20.0, 20.0, 21.0, 21.0), m.setpoint.map { it.y })
        assertEquals(1f, m.setpoint.last().x, 0f)
        // heating 06:00 -> 08:00 merged into a single span
        assertEquals(1, m.heatingSpans.size)
        val frac6 = 18f / 24
        val frac8 = 20f / 24
        assertEquals(frac6, m.heatingSpans[0].startFraction, 1e-4f)
        assertEquals(frac8, m.heatingSpans[0].endFraction, 1e-4f)
        assertTrue(m.yMin <= 18.0 && m.yMax >= 22.0)
        assertTrue(m.yTicks.isNotEmpty() && m.yTicks.all { it in m.yMin..m.yMax })
    }

    @Test fun emptyTemperatureChartHasDefaultAxis() {
        val m = ChartMath.temperatureChart(emptyList(), from24, to, TempWindow.LAST_24H)
        assertTrue(m.isEmpty)
        assertEquals(15.0, m.yMin, 0.0)
        assertEquals(25.0, m.yMax, 0.0)
    }
}
