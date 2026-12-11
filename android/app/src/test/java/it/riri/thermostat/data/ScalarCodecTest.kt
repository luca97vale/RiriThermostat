package it.riri.thermostat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

class ScalarCodecTest {
    @Test fun timeParsesHoursAndMinutes() = assertEquals(LocalTime.of(7, 30), ScalarCodec.parseTime("07:30"))

    @Test fun timeParsesSeconds() = assertEquals(LocalTime.of(17, 5), ScalarCodec.parseTime("17:05:00"))

    @Test fun timeIsFormattedWithSeconds() = assertEquals("06:15:00", ScalarCodec.formatTime(LocalTime.of(6, 15)))

    @Test fun timeRejectsGarbage() {
        assertThrows(Exception::class.java) { ScalarCodec.parseTime("nope") }
    }

    @Test fun dateRoundTrip() {
        val d = LocalDate.of(2026, 12, 11)
        assertEquals("2026-12-11", ScalarCodec.formatDate(d))
        assertEquals(d, ScalarCodec.parseDate("2026-12-11"))
    }

    @Test fun dateTimeKeepsOffset() {
        val parsed = ScalarCodec.parseDateTime("2026-12-11T18:30:00+01:00")
        assertEquals(OffsetDateTime.of(2026, 12, 11, 18, 30, 0, 0, ZoneOffset.ofHours(1)), parsed)
        assertEquals("2026-12-11T18:30:00+01:00", ScalarCodec.formatDateTime(parsed))
    }

    @Test fun dateTimeParsesZulu() =
        assertEquals(OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC), ScalarCodec.parseDateTime("2026-01-01T00:00:00Z"))
}
