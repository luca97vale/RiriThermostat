package it.riri.thermostat.ui.schedule

import it.riri.thermostat.domain.DaySchedule
import it.riri.thermostat.domain.Slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class ScheduleEditorTest {
    private fun t(h: Int, m: Int = 0) = LocalTime.of(h, m)
    private fun day(vararg slots: Slot, weekday: Int = 0) = DaySchedule(weekday, slots.toList())

    @Test fun snapTimeRoundsToFiveMinutes() {
        assertEquals(t(7, 5), ScheduleEditor.snapTime(t(7, 3)))
        assertEquals(t(7, 0), ScheduleEditor.snapTime(t(7, 2)))
        assertEquals(t(8, 0), ScheduleEditor.snapTime(t(7, 58)))
        assertEquals(t(23, 55), ScheduleEditor.snapTime(t(23, 59)))
    }

    @Test fun snapTempRoundsAndClamps() {
        assertEquals(21.5, ScheduleEditor.snapTemp(21.4), 0.0)
        assertEquals(5.0, ScheduleEditor.snapTemp(1.0), 0.0)
        assertEquals(35.0, ScheduleEditor.snapTemp(50.0), 0.0)
        assertEquals(35.0, ScheduleEditor.stepTemp(35.0, 1), 0.0)
        assertEquals(20.5, ScheduleEditor.stepTemp(21.0, -1), 0.0)
    }

    @Test fun addSlotKeepsSortedOrder() {
        val d = ScheduleEditor.addSlot(day(Slot(t(6), 20.0), Slot(t(22), 17.0)), Slot(t(12, 30), 19.0))
        assertEquals(listOf(t(6), t(12, 30), t(22)), d.slots.map { it.start })
    }

    @Test fun addSlotNeverCreatesDuplicateStart() {
        val d = ScheduleEditor.addSlot(day(Slot(t(6), 20.0)), Slot(t(6, 1), 19.0))
        assertEquals(listOf(t(6), t(6, 5)), d.slots.map { it.start })
        assertTrue(ScheduleEditor.validate(profileOf(d)).none { it.weekday == 0 })
    }

    @Test fun suggestSlotUsesLargestGapAndInheritsTemp() {
        val s = ScheduleEditor.suggestSlot(day(Slot(t(0), 17.0), Slot(t(6), 21.0), Slot(t(8), 18.0)))
        // largest gap is 08:00-24:00 -> middle 16:00, temperature of the 08:00 slot
        assertEquals(t(16), s.start)
        assertEquals(18.0, s.temp, 0.0)
    }

    @Test fun removeSlotKeepsAtLeastOne() {
        val one = day(Slot(t(0), 18.0))
        assertEquals(one, ScheduleEditor.removeSlot(one, 0))
        val two = day(Slot(t(0), 18.0), Slot(t(7), 21.0))
        assertEquals(listOf(Slot(t(7), 21.0)), ScheduleEditor.removeSlot(two, 0).slots)
        assertEquals(two, ScheduleEditor.removeSlot(two, 5))
    }

    @Test fun updateSlotSnapsAndResorts() {
        val d = day(Slot(t(0), 18.0), Slot(t(7), 21.0))
        val updated = ScheduleEditor.updateSlot(d, 0, Slot(t(9, 2), 40.0))
        assertEquals(listOf(Slot(t(7), 21.0), Slot(t(9), 35.0)), updated.slots)
    }

    @Test fun updateSlotCollisionIsReportedByValidate() {
        val d = ScheduleEditor.updateSlot(day(Slot(t(0), 18.0), Slot(t(7), 21.0)), 1, Slot(t(0), 21.0))
        val issues = ScheduleEditor.validate(profileOf(d))
        assertEquals(1, issues.size)
        assertEquals("Lunedì: due fasce iniziano alle 00:00.", issues.single().message)
    }

    @Test fun copyDayCopiesOnlyToTargets() {
        val days = ScheduleEditor.emptyDays().toMutableList()
        days[0] = day(Slot(t(0), 17.0), Slot(t(7), 21.0))
        val copied = ScheduleEditor.copyDay(days, 0, setOf(1, 2, 0))
        assertEquals(days[0].slots, copied[1].slots)
        assertEquals(days[0].slots, copied[2].slots)
        assertEquals(days[3], copied[3])
        assertEquals(days[0], copied[0])
        assertEquals(7, copied.size)
    }

    @Test fun validateReportsItalianMessages() {
        val bad = ScheduleEditor.newProfile(" ").copy(
            days = ScheduleEditor.emptyDays().toMutableList().also {
                it[2] = DaySchedule(2, emptyList())
                it[4] = DaySchedule(4, listOf(Slot(t(6, 3), 40.0)))
            },
        )
        val messages = ScheduleEditor.validate(bad).map { it.message }
        assertTrue("Il nome del profilo non può essere vuoto." in messages)
        assertTrue("Mercoledì: serve almeno una fascia." in messages)
        assertTrue("Venerdì: l'orario 06:03 deve essere a passi di 5 minuti." in messages)
        assertTrue("Venerdì: la temperatura delle 06:03 deve essere tra 5 e 35 °C." in messages)
    }

    @Test fun validDefaultProfileHasNoIssues() {
        assertTrue(ScheduleEditor.validate(ScheduleEditor.newProfile("Test")).isEmpty())
    }

    @Test fun segmentsCoverTheDayAndWrapFromPreviousDay() {
        val days = ScheduleEditor.emptyDays().toMutableList()
        days[0] = day(Slot(t(6), 20.0), Slot(t(18), 22.0))
        days[6] = day(Slot(t(0), 15.0), Slot(t(23), 16.0), weekday = 6)
        val seg = ScheduleEditor.segments(days, 0)
        assertEquals(3, seg.size)
        assertEquals(16.0, seg[0].temp, 0.0) // from Sunday's last slot
        assertEquals(0f, seg[0].startFraction, 0f)
        assertEquals(0.25f, seg[0].endFraction, 1e-6f)
        assertEquals(20.0, seg[1].temp, 0.0)
        assertEquals(0.75f, seg[1].endFraction, 1e-6f)
        assertEquals(1f, seg[2].endFraction, 0f)
    }

    @Test fun temperatureColorGoesFromBlueToOrange() {
        assertEquals(0xFF1E88E5.toInt(), ScheduleEditor.temperatureColor(5.0))
        assertEquals(0xFFF57C00.toInt(), ScheduleEditor.temperatureColor(30.0))
        val mid = ScheduleEditor.temperatureColor(18.0)
        assertTrue(((mid shr 16) and 0xFF) > 0x1E && ((mid shr 16) and 0xFF) < 0xF5)
    }

    private fun profileOf(vararg d: DaySchedule): it.riri.thermostat.domain.Profile {
        val base = ScheduleEditor.newProfile("P")
        return base.copy(days = d.fold(base.days) { acc, day -> ScheduleEditor.replaceDay(acc, day) })
    }
}
