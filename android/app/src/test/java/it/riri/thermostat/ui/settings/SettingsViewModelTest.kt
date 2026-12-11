package it.riri.thermostat.ui.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import it.riri.thermostat.data.ApiErrorKind
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.data.SettingsStore
import it.riri.thermostat.domain.Member
import it.riri.thermostat.domain.PresenceInfo
import it.riri.thermostat.domain.ServerSettings
import it.riri.thermostat.domain.SmartStartInfo
import it.riri.thermostat.geofence.GeofenceParams
import it.riri.thermostat.geofence.GeofenceScheduler
import it.riri.thermostat.geofence.HomePoint
import it.riri.thermostat.graphql.type.ControlStrategy
import it.riri.thermostat.graphql.type.PresenceState
import it.riri.thermostat.testing.FakeThermostatRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

private class InMemoryDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val next = transform(state.value)
        state.value = next
        return next
    }
}

private class FakeGeofenceScheduler : GeofenceScheduler {
    val registered = mutableListOf<GeofenceParams>()
    var unregisterCount = 0
    var registerResult: Result<Unit> = Result.success(Unit)
    var location: Result<HomePoint> = Result.success(HomePoint(44.5, 11.3))
    override suspend fun register(params: GeofenceParams): Result<Unit> {
        registered += params
        return registerResult
    }
    override suspend fun unregister(): Result<Unit> {
        unregisterCount++
        return Result.success(Unit)
    }
    override suspend fun currentLocation() = location
}

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val repo = FakeThermostatRepository()
    private val scheduler = FakeGeofenceScheduler()
    private lateinit var store: SettingsStore

    @Before fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        store = SettingsStore(InMemoryDataStore())
        repo.settingsResult = Result.success(ServerSettings(60, false, 90, true, 16.0, ControlStrategy.PROGRAM_HOLD))
        repo.smartStartResult = Result.success(SmartStartInfo(false, false, 0, null, null, null, null, null, 90))
        repo.presenceResult = Result.success(presence())
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun presence(lat: Double? = 45.0, lon: Double? = 9.0, members: List<Member> = emptyList()) =
        PresenceInfo(true, 16.0, false, members, lat, lon, 500, 150)

    private suspend fun TestScope.vm(member: String = "Luca"): SettingsViewModel {
        store.setConnection("http://pi:8000", "tok")
        store.setMemberName(member)
        val vm = SettingsViewModel(store, repo, scheduler)
        advanceUntilIdle()
        return vm
    }

    @Test fun loadsRemoteSettings() = runTest {
        val vm = vm()
        assertTrue(vm.state.value.loaded)
        assertEquals("Luca", vm.state.value.memberName)
        assertNotNull((vm.state.value.remote as it.riri.thermostat.ui.common.Loadable.Data).value)
    }

    @Test fun presenceToggleUpdatesServerAndReloads() = runTest {
        val vm = vm()
        vm.setPresenceEnabled(false)
        advanceUntilIdle()
        assertEquals(listOf<Any?>(null, null, false, null), repo.settingsUpdates.single())
        assertFalse(((vm.state.value.remote as it.riri.thermostat.ui.common.Loadable.Data).value).settings.presenceEnabled)
        assertFalse(vm.state.value.updating)
    }

    @Test fun smartStartToggleAndLeadTimeAreSent() = runTest {
        val vm = vm()
        vm.setSmartStartEnabled(true)
        advanceUntilIdle()
        vm.onMaxMinutesChange(100) // snaps to 105
        assertEquals(105, vm.state.value.maxMinutesDraft)
        vm.commitMaxMinutes()
        advanceUntilIdle()
        assertEquals(listOf<Any?>(true, null, null, null), repo.settingsUpdates[0])
        assertEquals(listOf<Any?>(null, 105, null, null), repo.settingsUpdates[1])
        assertNull(vm.state.value.maxMinutesDraft)
    }

    @Test fun awayTempStepsClampAndApply() = runTest {
        val vm = vm()
        vm.onAwayTempStep(0.5)
        vm.onAwayTempStep(0.5)
        assertEquals(17.0, vm.state.value.awayTempDraft!!, 0.0)
        vm.applyAwayTemp()
        advanceUntilIdle()
        assertEquals(listOf<Any?>(null, null, null, 17.0), repo.settingsUpdates.single())
        assertNull(vm.state.value.awayTempDraft)
        repeat(40) { vm.onAwayTempStep(-0.5) }
        assertEquals(SettingsViewModel.MIN_AWAY_TEMP, vm.state.value.awayTempDraft!!, 0.0)
    }

    @Test fun failedUpdateReportsErrorAndDropsDrafts() = runTest {
        val vm = vm()
        repo.updateSettingsFailure = ApiException(ApiErrorKind.UNREACHABLE)
        vm.onAwayTempStep(0.5)
        vm.applyAwayTemp()
        advanceUntilIdle()
        assertEquals(ApiErrorKind.UNREACHABLE, vm.state.value.actionError!!.kind)
        assertNull(vm.state.value.awayTempDraft)
        assertFalse(vm.state.value.updating)
        vm.consumeActionError()
        assertNull(vm.state.value.actionError)
    }

    @Test fun enableGeofenceRegistersServerHomeAndPersists() = runTest {
        val vm = vm()
        vm.enableGeofence()
        advanceUntilIdle()
        assertTrue(vm.state.value.geofenceEnabled)
        assertEquals(GeofenceParams(HomePoint(45.0, 9.0), 150, 500), scheduler.registered.single())
        val c = store.config.first()
        assertTrue(c.geofenceEnabled)
        assertEquals(45.0, c.geofenceLatitude!!, 0.0)
        assertEquals(150, c.geofenceEnterRadius)
        assertEquals(500, c.geofenceExitRadius)
    }

    @Test fun enableGeofenceWithoutHomeStaysOff() = runTest {
        repo.presenceResult = Result.success(presence(lat = null, lon = null))
        val vm = vm()
        assertTrue(vm.state.value.homeIsLocal)
        vm.enableGeofence()
        advanceUntilIdle()
        assertFalse(vm.state.value.geofenceEnabled)
        assertEquals(GeofenceMessage.NoHome, vm.state.value.geofenceMessage)
        assertTrue(scheduler.registered.isEmpty())
    }

    @Test fun currentLocationBecomesLocalHomeThenEnableWorks() = runTest {
        repo.presenceResult = Result.success(presence(lat = null, lon = null))
        val vm = vm()
        vm.useCurrentLocationAsHome()
        advanceUntilIdle()
        assertEquals(HomePoint(44.5, 11.3), vm.state.value.home)
        assertEquals(44.5, store.config.first().localHomeLatitude!!, 0.0)
        vm.enableGeofence()
        advanceUntilIdle()
        assertTrue(vm.state.value.geofenceEnabled)
        assertEquals(HomePoint(44.5, 11.3), scheduler.registered.single().home)
    }

    @Test fun locationFailureShowsMessage() = runTest {
        scheduler.location = Result.failure(IllegalStateException())
        val vm = vm()
        vm.useCurrentLocationAsHome()
        advanceUntilIdle()
        assertEquals(GeofenceMessage.LocationUnavailable, vm.state.value.geofenceMessage)
        assertFalse(vm.state.value.locating)
    }

    @Test fun enableGeofenceNeedsMemberName() = runTest {
        val vm = vm(member = "")
        vm.enableGeofence()
        advanceUntilIdle()
        assertEquals(GeofenceMessage.NoMemberName, vm.state.value.geofenceMessage)
        assertFalse(vm.state.value.geofenceEnabled)
    }

    @Test fun registrationFailureKeepsSwitchOff() = runTest {
        scheduler.registerResult = Result.failure(SecurityException())
        val vm = vm()
        vm.enableGeofence()
        advanceUntilIdle()
        assertFalse(vm.state.value.geofenceEnabled)
        assertEquals(GeofenceMessage.RegisterFailed, vm.state.value.geofenceMessage)
        assertFalse(store.config.first().geofenceEnabled)
    }

    @Test fun permissionDeniedKeepsSwitchOffWithMessage() = runTest {
        val vm = vm()
        vm.onGeofencePermissionDenied()
        assertFalse(vm.state.value.geofenceEnabled)
        assertEquals(GeofenceMessage.PermissionDenied, vm.state.value.geofenceMessage)
        vm.consumeGeofenceMessage()
        assertNull(vm.state.value.geofenceMessage)
    }

    @Test fun disableGeofenceUnregisters() = runTest {
        val vm = vm()
        vm.enableGeofence()
        advanceUntilIdle()
        vm.disableGeofence()
        advanceUntilIdle()
        assertEquals(1, scheduler.unregisterCount)
        assertFalse(vm.state.value.geofenceEnabled)
        assertFalse(store.config.first().geofenceEnabled)
    }

    @Test fun reRegistersWhenServerRadiiChange() = runTest {
        val vm = vm()
        vm.enableGeofence()
        advanceUntilIdle()
        repo.presenceResult = Result.success(presence().copy(exitRadiusMeters = 800))
        vm.retryRemote()
        advanceUntilIdle()
        assertEquals(2, scheduler.registered.size)
        assertEquals(800, scheduler.registered.last().exitRadiusMeters)
    }

    @Test fun ownMemberMatchedByNameIgnoringCase() = runTest {
        repo.presenceResult = Result.success(presence(members = listOf(Member("luca", PresenceState.AWAY, null, "geofence"))))
        val vm = vm("Luca")
        assertEquals(PresenceState.AWAY, vm.state.value.ownMember!!.state)
    }
}
