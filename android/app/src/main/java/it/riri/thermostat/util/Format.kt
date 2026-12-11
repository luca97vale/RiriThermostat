package it.riri.thermostat.util

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val ITALIAN: Locale = Locale.ITALY
private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** "3 h 25 min", "3 h", "25 min", "0 min". */
fun formatMinutes(totalMinutes: Int): String {
    val minutes = totalMinutes.coerceAtLeast(0)
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> "$h h $m min"
        h > 0 -> "$h h"
        else -> "$m min"
    }
}

fun formatDuration(hours: Double): String = formatMinutes((hours * 60).roundToInt())

/** "21,5°" with the Italian decimal comma; "--" when unknown. */
fun formatTemp(value: Double?): String =
    if (value == null) "--" else String.format(ITALIAN, "%.1f°", value)

fun formatTime(time: LocalTime): String = time.format(TIME_FORMAT)
