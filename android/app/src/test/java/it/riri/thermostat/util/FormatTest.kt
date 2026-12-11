package it.riri.thermostat.util

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {
    @Test fun hoursAndMinutes() = assertEquals("3 h 25 min", formatDuration(3.0 + 25.0 / 60))

    @Test fun onlyMinutes() = assertEquals("25 min", formatMinutes(25))

    @Test fun onlyHours() = assertEquals("2 h", formatMinutes(120))

    @Test fun zero() = assertEquals("0 min", formatDuration(0.0))

    @Test fun temperatureUsesComma() = assertEquals("21,5°", formatTemp(21.5))

    @Test fun unknownTemperature() = assertEquals("--", formatTemp(null))
}
