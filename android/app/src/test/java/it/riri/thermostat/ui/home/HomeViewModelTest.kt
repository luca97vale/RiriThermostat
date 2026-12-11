package it.riri.thermostat.ui.home

import it.riri.thermostat.data.ApiErrorKind
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.data.ThermostatRepository
import it.riri.thermostat.domain.ControlState
import it.riri.thermostat.domain.DeviceStatus
import it.riri.thermostat.domain.FallbackPreview
import it.riri.thermostat.domain.HeatingBucket
import it.riri.thermostat.domain.HeatingInterval
import it.riri.thermostat.domain.HomeSnapshot
import it.riri.thermostat.domain.OverrideDuration
import it.riri.thermostat.domain.OverrideInfo
import it.riri.thermostat.domain.PresenceInfo
import it.riri.thermostat.domain.Profile
import it.riri.thermostat.domain.ServerSettings
import it.riri.thermostat.domain.SmartStartInfo
import it.riri.thermostat.domain.TempPoint
import it.riri.thermostat.domain.TodayHeating
import it.riri.thermostat.graphql.type.ControlStrategy
import it.riri.thermostat.graphql.type.DeviceMode
import it.riri.thermostat.graphql.type.OverrideSource
import it.riri.thermostat.graphql.type.PresenceEvent
import it.riri.thermostat.graphql.type.StatsGroupBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    private val zone = ZoneId.of("Europe/Rome")
    private val clock = Clock.fixed(Instant.parse("2026-12-11T11:00:00Z"), zone) // 12:00 local
    private val offset = ZoneOffset.ofHours(1)

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun at(h: Int, m: Int = 0) = OffsetDateTime.of(2026, 12, 11, h, m, 0, 0, offset)

    private fun snapshot(
        control: ControlState = control(),
        status: DeviceStatus = status(),
    ) = HomeSnapshot(
        status,
        control,
        TodayHeating(
            LocalDate.of(2026, 12, 11),
            3.0 + 25.0 / 60,
            listOf(HeatingInterval(at(6), at(8, 30)), HeatingInterval(at(11), null)),
        ),
    )

    private fun status(online: Boolean = true) =
        DeviceStatus(19.5, 21.0, true, true, DeviceMode.PROGRAM, false, true, at(11, 59), online)

    private fun control(
        source: String = "schedule",
        suspended: Boolean = false,
        override: OverrideInfo? = null,
    ) = ControlState(21.0, source, at(17, 30), 21.0, suspended, ControlStrategy.PROGRAM_HOLD, override)

    @Test fun mapsSnapshotToContent() = runTest {
        val vm = HomeViewModel(FakeRepo(Result.success(snapshot())), clock)
        vm.refresh()
        advanceUntilIdle()
        val s = vm.state.value
        val c = s.content!!
        assertEquals(false, s.isLoading)
        assertEquals(19.5, c.currentTemp!!, 0.0)
        assertTrue(c.batteryLow)
        assertEquals(TargetSourceInfo.Schedule, c.targetSource)
        assertEquals(NextSlot(LocalTime.of(17, 30), 21.0), c.nextSlot)
        assertEquals(205, c.todayMinutes)
        assertEquals(2, c.segments.size)
        assertEquals(6f / 24, c.segments[0].startFraction, 1e-4f)
        assertEquals(8.5f / 24, c.segments[0].endFraction, 1e-4f)
        // open interval closes at "now" (12:00)
        assertEquals(12f / 24, c.segments[1].endFraction, 1e-4f)
        assertEquals(12f / 24, c.nowFraction, 1e-4f)
    }

    @Test fun temporaryOverrideShowsLocalUntilTime() = runTest {
        val override = OverrideInfo(22.0, at(14, 30), OverrideSource.APP, at(11))
        val vm = HomeViewModel(FakeRepo(Result.success(snapshot(control("override", override = override)))), clock)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(TargetSourceInfo.TemporaryOverride(LocalTime.of(14, 30)), vm.state.value.content!!.targetSource)
    }

    @Test fun suspendedAndAwayAndSmartStart() = runTest {
        suspend fun sourceFor(c: ControlState): TargetSourceInfo {
            val vm = HomeViewModel(FakeRepo(Result.success(snapshot(c))), clock)
            vm.refresh()
            advanceUntilIdle()
            return vm.state.value.content!!.targetSource
        }
        assertEquals(TargetSourceInfo.Suspended, sourceFor(control("suspended", suspended = true)))
        assertEquals(
            TargetSourceInfo.Away,
            sourceFor(control("override", override = OverrideInfo(16.0, null, OverrideSource.PRESENCE, at(9)))),
        )
        assertEquals(TargetSourceInfo.SmartStart, sourceFor(control("smart_start")))
    }

    @Test fun failureKeepsNoContentAndReportsError() = runTest {
        val vm = HomeViewModel(FakeRepo(Result.failure(ApiException(ApiErrorKind.UNREACHABLE))), clock)
        vm.refresh()
        advanceUntilIdle()
        assertNull(vm.state.value.content)
        assertEquals(ApiErrorKind.UNREACHABLE, vm.state.value.refreshError!!.kind)
        assertEquals(false, vm.state.value.isLoading)
    }

    @Test fun offlineDeviceIsFlagged() = runTest {
        val vm = HomeViewModel(FakeRepo(Result.success(snapshot(status = status(online = false)))), clock)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(false, vm.state.value.content!!.online)
    }

    @Test fun setpointStepsAndSendsOverride() = runTest {
        val repo = FakeRepo(Result.success(snapshot()))
        val vm = HomeViewModel(repo, clock)
        vm.refresh()
        advanceUntilIdle()
        vm.onSetpointStep(0.5)
        vm.onSetpointStep(0.5)
        assertEquals(22.0, vm.state.value.pendingSetpoint!!, 0.0)
        vm.onConfirmSetpoint()
        assertTrue(vm.state.value.showOverrideSheet)
        vm.applyOverride(OverrideDuration.ForMinutes(60))
        advanceUntilIdle()
        assertEquals(22.0 to OverrideDuration.ForMinutes(60), repo.lastSetpoint)
        assertNull(vm.state.value.pendingSetpoint)
        assertEquals(false, vm.state.value.showOverrideSheet)
    }

    @Test fun failedCommandKeepsPendingAndReportsError() = runTest {
        val repo = FakeRepo(Result.success(snapshot()), setpointResult = Result.failure(ApiException(ApiErrorKind.SERVER, "x")))
        val vm = HomeViewModel(repo, clock)
        vm.refresh()
        advanceUntilIdle()
        vm.onSetpointStep(-0.5)
        vm.applyOverride(OverrideDuration.UntilNextSlot)
        advanceUntilIdle()
        assertNotNull(vm.state.value.actionError)
        assertEquals(20.5, vm.state.value.pendingSetpoint!!, 0.0)
    }

    @Test fun setpointIsClamped() = runTest {
        val vm = HomeViewModel(FakeRepo(Result.success(snapshot())), clock)
        vm.refresh()
        advanceUntilIdle()
        repeat(100) { vm.onSetpointStep(-0.5) }
        assertEquals(HomeViewModel.MIN_SETPOINT, vm.state.value.pendingSetpoint!!, 0.0)
    }

    @Test fun untilTimeRollsToTomorrowWhenPast() {
        val now = java.time.ZonedDateTime.now(clock)
        assertEquals(at(14, 30).toInstant(), resolveUntil(now, LocalTime.of(14, 30)).toInstant())
        assertEquals(at(8).plusDays(1).toInstant(), resolveUntil(now, LocalTime.of(8, 0)).toInstant())
    }
}

private class FakeRepo(
    private val home: Result<HomeSnapshot>,
    private val setpointResult: Result<ControlState>? = null,
) : ThermostatRepository {
    var lastSetpoint: Pair<Double, OverrideDuration>? = null

    override suspend fun homeSnapshot() = home
    override suspend fun setSetpoint(temp: Double, duration: OverrideDuration): Result<ControlState> {
        lastSetpoint = temp to duration
        return setpointResult ?: Result.success(home.getOrThrow().control)
    }
    override suspend fun clearOverride() = Result.success(home.getOrThrow().control)
    override suspend fun resumeControl() = Result.success(home.getOrThrow().control)
    override suspend fun setPower(on: Boolean) = Result.success(home.getOrThrow().status)
    override suspend fun setChildLock(on: Boolean) = Result.success(home.getOrThrow().status)
    override suspend fun testConnection(serverUrl: String, token: String) = Result.success(home.getOrThrow().status)

    override suspend fun profiles(): Result<List<Profile>> = TODO()
    override suspend fun saveProfile(profile: Profile): Result<Profile> = TODO()
    override suspend fun deleteProfile(id: String): Result<Boolean> = TODO()
    override suspend fun activateProfile(id: String): Result<Profile> = TODO()
    override suspend fun copyDay(profileId: String, fromWeekday: Int, toWeekdays: List<Int>): Result<Profile> = TODO()
    override suspend fun fallbackPreview(): Result<FallbackPreview> = TODO()
    override suspend fun heatingStats(from: LocalDate, to: LocalDate, groupBy: StatsGroupBy): Result<List<HeatingBucket>> = TODO()
    override suspend fun temperatureHistory(from: OffsetDateTime, to: OffsetDateTime): Result<List<TempPoint>> = TODO()
    override suspend fun smartStart(): Result<SmartStartInfo> = TODO()
    override suspend fun presence(): Result<PresenceInfo> = TODO()
    override suspend fun reportPresence(member: String, event: PresenceEvent): Result<PresenceInfo> = TODO()
    override suspend fun settings(): Result<ServerSettings> = TODO()
    override suspend fun updateSettings(
        smartStartEnabled: Boolean?,
        smartStartMaxMinutes: Int?,
        presenceEnabled: Boolean?,
        awayTemp: Double?,
    ): Result<ServerSettings> = TODO()
}
