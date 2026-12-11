package it.riri.thermostat.ui.schedule

import it.riri.thermostat.data.ApiErrorKind
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.domain.DaySchedule
import it.riri.thermostat.domain.FallbackDay
import it.riri.thermostat.domain.FallbackPreview
import it.riri.thermostat.domain.Profile
import it.riri.thermostat.domain.Slot
import it.riri.thermostat.testing.FakeThermostatRepository
import it.riri.thermostat.ui.common.Loadable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalTime

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun profile(id: String, name: String, active: Boolean = false) =
        ScheduleEditor.newProfile(name).copy(id = id, active = active)

    private fun repo() = FakeThermostatRepository().apply {
        profilesResult = Result.success(listOf(profile("1", "Normale", active = true), profile("2", "Vacanza")))
        fallbackResult = Result.success(
            FallbackPreview(
                6, "7",
                (0 until 7).map { FallbackDay(it, listOf(Slot(LocalTime.MIDNIGHT, 18.0)), 0.4) },
                null,
            ),
        )
    }

    private suspend fun kotlinx.coroutines.test.TestScope.loaded(r: FakeThermostatRepository = repo()): Pair<ScheduleViewModel, FakeThermostatRepository> {
        val vm = ScheduleViewModel(r)
        vm.load()
        advanceUntilIdle()
        return vm to r
    }

    @Test fun loadsProfilesAndFallback() = runTest {
        val (vm, _) = loaded()
        assertEquals(2, (vm.state.value.profiles as Loadable.Data).value.size)
        assertEquals(7, (vm.state.value.fallback as Loadable.Data).value.days.size)
    }

    @Test fun loadFailureShowsErrorAndRetryRecovers() = runTest {
        val r = repo().apply { profilesResult = Result.failure(ApiException(ApiErrorKind.UNREACHABLE)) }
        val (vm, _) = loaded(r)
        assertEquals(ApiErrorKind.UNREACHABLE, (vm.state.value.profiles as Loadable.Error).error.kind)
        r.profilesResult = Result.success(listOf(profile("1", "Normale", true)))
        vm.retryProfiles()
        advanceUntilIdle()
        assertTrue(vm.state.value.profiles is Loadable.Data)
    }

    @Test fun failedReloadKeepsDisplayedProfiles() = runTest {
        val (vm, r) = loaded()
        r.profilesResult = Result.failure(ApiException(ApiErrorKind.UNREACHABLE))
        vm.load()
        advanceUntilIdle()
        assertTrue(vm.state.value.profiles is Loadable.Data)
        assertNotNull(vm.state.value.actionError)
    }

    @Test fun activateCallsRepository() = runTest {
        val (vm, r) = loaded()
        vm.activate("2")
        advanceUntilIdle()
        assertEquals(listOf("2"), r.activated)
    }

    @Test fun deleteIsRefusedForTheActiveProfile() = runTest {
        val (vm, r) = loaded()
        vm.delete(profile("1", "Normale", active = true))
        vm.delete(profile("2", "Vacanza"))
        advanceUntilIdle()
        assertEquals(listOf("2"), r.deleted)
    }

    @Test fun renameAndDuplicate() = runTest {
        val (vm, r) = loaded()
        vm.rename(profile("2", "Vacanza"), "  Ferie ")
        vm.duplicate(profile("1", "Normale", active = true))
        advanceUntilIdle()
        assertEquals("Ferie", r.saved[0].name)
        assertEquals("2", r.saved[0].id)
        assertEquals("", r.saved[1].id)
        assertEquals("Normale (copia)", r.saved[1].name)
        assertFalse(r.saved[1].active)
    }

    @Test fun editingTracksDirtyStateAndGuardsClose() = runTest {
        val (vm, _) = loaded()
        vm.openEditor(profile("2", "Vacanza"))
        assertFalse(vm.state.value.editor!!.isDirty)

        vm.selectDay(0)
        vm.addSlot()
        assertTrue(vm.state.value.editor!!.isDirty)
        assertEquals(2, vm.state.value.editor!!.draft.days[0].slots.size)

        vm.requestClose() // day editor -> week
        assertNull(vm.state.value.editor!!.selectedDay)
        vm.requestClose() // dirty -> asks
        assertTrue(vm.state.value.editor!!.confirmDiscard)
        vm.cancelDiscard()
        assertFalse(vm.state.value.editor!!.confirmDiscard)
        vm.requestClose()
        vm.discardChanges()
        assertNull(vm.state.value.editor)
    }

    @Test fun cleanEditorClosesWithoutAsking() = runTest {
        val (vm, _) = loaded()
        vm.openEditor(profile("2", "Vacanza"))
        vm.requestClose()
        assertNull(vm.state.value.editor)
    }

    @Test fun slotOperationsAndCopyDay() = runTest {
        val (vm, _) = loaded()
        vm.openEditor(profile("2", "Vacanza"))
        vm.selectDay(1)
        vm.addSlot()
        vm.updateSlot(1, Slot(LocalTime.of(7, 0), 21.0))
        vm.addSlot()
        vm.removeSlot(0)
        val day = vm.state.value.editor!!.draft.days[1]
        assertEquals(2, day.slots.size)
        vm.copySelectedDayTo(setOf(3, 4))
        val days = vm.state.value.editor!!.draft.days
        assertEquals(day.slots, days[3].slots)
        assertEquals(day.slots, days[4].slots)
        assertEquals(1, days[2].slots.size)
    }

    @Test fun saveWithInvalidDataShowsIssuesAndDoesNotCallServer() = runTest {
        val (vm, r) = loaded()
        vm.openEditor(profile("2", "Vacanza"))
        vm.setName("   ")
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.editor!!.issues.isNotEmpty())
        assertTrue(r.saved.isEmpty())
    }

    @Test fun saveSendsDraftClosesEditorAndReloads() = runTest {
        val (vm, r) = loaded()
        vm.openEditor(profile("2", "Vacanza"))
        vm.setSmartStart(true)
        vm.setName(" Ferie ")
        vm.save()
        advanceUntilIdle()
        assertEquals(1, r.saved.size)
        assertEquals("Ferie", r.saved[0].name)
        assertTrue(r.saved[0].smartStart)
        assertNull(vm.state.value.editor)
    }

    @Test fun saveFailureKeepsEditorOpenWithError() = runTest {
        val r = repo().apply { saveResult = { Result.failure(ApiException(ApiErrorKind.SERVER, "boom")) } }
        val (vm, _) = loaded(r)
        vm.newProfile("Nuovo profilo")
        vm.save()
        advanceUntilIdle()
        assertNotNull(vm.state.value.editor)
        assertFalse(vm.state.value.editor!!.saving)
        assertEquals(ApiErrorKind.SERVER, vm.state.value.actionError!!.kind)
        assertTrue(vm.state.value.editor!!.isNew)
    }

    @Test fun openEditorNormalisesIncompleteDays() = runTest {
        val (vm, _) = loaded()
        vm.openEditor(profile("2", "Vacanza").copy(days = listOf(DaySchedule(0, listOf(Slot(LocalTime.of(6, 0), 20.0))))))
        val days = vm.state.value.editor!!.draft.days
        assertEquals(7, days.size)
        assertTrue(days.all { it.slots.isNotEmpty() })
    }
}
