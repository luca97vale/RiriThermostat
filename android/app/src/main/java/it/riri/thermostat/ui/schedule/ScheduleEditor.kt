package it.riri.thermostat.ui.schedule

import it.riri.thermostat.domain.DaySchedule
import it.riri.thermostat.domain.Profile
import it.riri.thermostat.domain.Slot
import java.time.LocalTime
import kotlin.math.roundToInt

/** A validation problem; [weekday] is 0 = Monday ... 6 = Sunday, null for profile-level problems. */
data class ValidationIssue(val weekday: Int?, val message: String)

/** One coloured piece of a 24 h bar; fractions are of the day (0..1). */
data class BarSegment(val startFraction: Float, val endFraction: Float, val temp: Double)

/**
 * Pure editing rules for a weekly profile (REQ-003): immutable model, every operation returns
 * a new value. Slots of a day are always kept sorted by start time with unique 5-minute starts.
 * Validation messages are user-facing and therefore Italian.
 */
object ScheduleEditor {
    const val MIN_TEMP = 5.0
    const val MAX_TEMP = 35.0
    const val TEMP_STEP = 0.5
    const val TIME_STEP_MINUTES = 5
    const val DEFAULT_TEMP = 18.0
    const val MAX_NAME_LENGTH = 40
    private const val MINUTES_PER_DAY = 1440

    val WEEKDAY_NAMES = listOf("Lunedì", "Martedì", "Mercoledì", "Giovedì", "Venerdì", "Sabato", "Domenica")

    // ---- normalisation -------------------------------------------------------------------

    /** Rounds to the nearest 5-minute step (never past 23:55). */
    fun snapTime(time: LocalTime): LocalTime {
        val minutes = time.hour * 60 + time.minute
        val snapped = ((minutes + TIME_STEP_MINUTES / 2) / TIME_STEP_MINUTES) * TIME_STEP_MINUTES
        val capped = snapped.coerceAtMost(MINUTES_PER_DAY - TIME_STEP_MINUTES)
        return LocalTime.of(capped / 60, capped % 60)
    }

    /** Rounds to 0.5 °C and clamps to 5–35 °C. */
    fun snapTemp(temp: Double): Double = ((temp * 2).roundToInt() / 2.0).coerceIn(MIN_TEMP, MAX_TEMP)

    fun stepTemp(temp: Double, steps: Int): Double = snapTemp(temp + steps * TEMP_STEP)

    fun sortedSlots(slots: List<Slot>): List<Slot> = slots.sortedBy { it.start }

    // ---- construction --------------------------------------------------------------------

    fun emptyDays(temp: Double = DEFAULT_TEMP): List<DaySchedule> =
        (0 until 7).map { DaySchedule(it, listOf(Slot(LocalTime.MIDNIGHT, snapTemp(temp)))) }

    fun newProfile(name: String): Profile =
        Profile(id = "", name = name, active = false, smartStart = false, days = emptyDays())

    /** Returns [days] with exactly one entry per weekday 0..6 (missing ones filled with a default slot). */
    fun normalizeDays(days: List<DaySchedule>): List<DaySchedule> = (0 until 7).map { weekday ->
        val day = days.firstOrNull { it.weekday == weekday }
        if (day == null || day.slots.isEmpty()) {
            DaySchedule(weekday, listOf(Slot(LocalTime.MIDNIGHT, DEFAULT_TEMP)))
        } else {
            DaySchedule(weekday, sortedSlots(day.slots))
        }
    }

    // ---- day operations ------------------------------------------------------------------

    /** First free 5-minute start at or after [from], wrapping around midnight; null if the day is full. */
    private fun firstFreeStart(slots: List<Slot>, from: LocalTime): LocalTime? {
        val taken = slots.map { it.start }.toSet()
        val total = MINUTES_PER_DAY / TIME_STEP_MINUTES
        val first = (from.hour * 60 + from.minute) / TIME_STEP_MINUTES
        for (i in 0 until total) {
            val m = ((first + i) % total) * TIME_STEP_MINUTES
            val candidate = LocalTime.of(m / 60, m % 60)
            if (candidate !in taken) return candidate
        }
        return null
    }

    /** A sensible new slot: the middle of the longest free stretch, inheriting the temperature before it. */
    fun suggestSlot(day: DaySchedule): Slot {
        val slots = sortedSlots(day.slots)
        if (slots.isEmpty()) return Slot(LocalTime.MIDNIGHT, DEFAULT_TEMP)
        val starts = slots.map { it.start.hour * 60 + it.start.minute }
        var bestIndex = 0
        var bestGap = -1
        for (i in starts.indices) {
            val end = if (i + 1 < starts.size) starts[i + 1] else MINUTES_PER_DAY
            val gap = end - starts[i]
            if (gap > bestGap) {
                bestGap = gap
                bestIndex = i
            }
        }
        val mid = starts[bestIndex] + bestGap / 2
        val start = snapTime(LocalTime.of(mid / 60, mid % 60))
        return Slot(start, slots[bestIndex].temp)
    }

    /** Adds [slot]; if its (snapped) start is taken it moves to the next free 5-minute start. */
    fun addSlot(day: DaySchedule, slot: Slot): DaySchedule {
        val snapped = Slot(snapTime(slot.start), snapTemp(slot.temp))
        val start = firstFreeStart(day.slots, snapped.start) ?: return day
        return day.copy(slots = sortedSlots(day.slots + snapped.copy(start = start)))
    }

    /** Removes the slot at [index] (index in the sorted list); a day always keeps at least one slot. */
    fun removeSlot(day: DaySchedule, index: Int): DaySchedule {
        val slots = sortedSlots(day.slots)
        if (slots.size <= 1 || index !in slots.indices) return day
        return day.copy(slots = slots.filterIndexed { i, _ -> i != index })
    }

    /**
     * Replaces the slot at [index] (index in the sorted list). Time and temperature are snapped;
     * a start that collides with another slot is kept so that [validate] can report it.
     */
    fun updateSlot(day: DaySchedule, index: Int, slot: Slot): DaySchedule {
        val slots = sortedSlots(day.slots)
        if (index !in slots.indices) return day
        val updated = slots.toMutableList().also { it[index] = Slot(snapTime(slot.start), snapTemp(slot.temp)) }
        return day.copy(slots = sortedSlots(updated))
    }

    /** Copies the slots of [from] onto every weekday in [targets] (the source itself is ignored). */
    fun copyDay(days: List<DaySchedule>, from: Int, targets: Set<Int>): List<DaySchedule> {
        val source = days.firstOrNull { it.weekday == from } ?: return days
        return days.map { if (it.weekday in targets && it.weekday != from) it.copy(slots = source.slots) else it }
    }

    fun replaceDay(days: List<DaySchedule>, day: DaySchedule): List<DaySchedule> =
        days.map { if (it.weekday == day.weekday) day else it }

    // ---- validation ----------------------------------------------------------------------

    fun validate(profile: Profile): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()
        if (profile.name.isBlank()) {
            issues += ValidationIssue(null, "Il nome del profilo non può essere vuoto.")
        } else if (profile.name.trim().length > MAX_NAME_LENGTH) {
            issues += ValidationIssue(null, "Il nome del profilo può avere al massimo $MAX_NAME_LENGTH caratteri.")
        }
        for (weekday in 0 until 7) {
            val name = WEEKDAY_NAMES[weekday]
            val day = profile.days.firstOrNull { it.weekday == weekday }
            if (day == null || day.slots.isEmpty()) {
                issues += ValidationIssue(weekday, "$name: serve almeno una fascia.")
                continue
            }
            val duplicates = day.slots.groupBy { it.start }.filter { it.value.size > 1 }.keys.sorted()
            duplicates.forEach {
                issues += ValidationIssue(weekday, "$name: due fasce iniziano alle ${it.format5()}.")
            }
            day.slots.forEach { slot ->
                val minutes = slot.start.hour * 60 + slot.start.minute
                if (minutes % TIME_STEP_MINUTES != 0 || slot.start.second != 0) {
                    issues += ValidationIssue(weekday, "$name: l'orario ${slot.start.format5()} deve essere a passi di 5 minuti.")
                }
                if (slot.temp < MIN_TEMP || slot.temp > MAX_TEMP) {
                    issues += ValidationIssue(weekday, "$name: la temperatura delle ${slot.start.format5()} deve essere tra 5 e 35 °C.")
                }
            }
        }
        return issues
    }

    private fun LocalTime.format5(): String = "%02d:%02d".format(hour, minute)

    // ---- bar geometry --------------------------------------------------------------------

    /**
     * Segments of the 24 h bar of [weekday]. Before the first slot the temperature of the last
     * slot of the previous day applies (schedules wrap across days).
     */
    fun segments(days: List<DaySchedule>, weekday: Int): List<BarSegment> {
        val day = days.firstOrNull { it.weekday == weekday } ?: return emptyList()
        val slots = sortedSlots(day.slots)
        if (slots.isEmpty()) return emptyList()
        val result = mutableListOf<BarSegment>()
        val firstMinutes = slots.first().start.let { it.hour * 60 + it.minute }
        if (firstMinutes > 0) {
            val previous = days.firstOrNull { it.weekday == (weekday + 6) % 7 }?.slots?.maxByOrNull { it.start }
            result += BarSegment(0f, firstMinutes / MINUTES_PER_DAY.toFloat(), (previous ?: slots.last()).temp)
        }
        slots.forEachIndexed { i, slot ->
            val start = slot.start.hour * 60 + slot.start.minute
            val end = if (i + 1 < slots.size) slots[i + 1].start.let { it.hour * 60 + it.minute } else MINUTES_PER_DAY
            result += BarSegment(start / MINUTES_PER_DAY.toFloat(), end / MINUTES_PER_DAY.toFloat(), slot.temp)
        }
        return result
    }

    private const val COLD_TEMP = 12.0
    private const val WARM_TEMP = 24.0
    private const val COLD_ARGB = 0xFF1E88E5.toInt()
    private const val WARM_ARGB = 0xFFF57C00.toInt()

    /** Cool blue (12 °C and below) to warm orange (24 °C and above), as ARGB. */
    fun temperatureColor(temp: Double): Int {
        val t = ((temp - COLD_TEMP) / (WARM_TEMP - COLD_TEMP)).coerceIn(0.0, 1.0)
        fun channel(shift: Int): Int {
            val a = (COLD_ARGB shr shift) and 0xFF
            val b = (WARM_ARGB shr shift) and 0xFF
            return (a + (b - a) * t).roundToInt()
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
