package it.riri.thermostat.ui.stats

import it.riri.thermostat.data.ApiErrorKind
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.domain.HeatingBucket
import it.riri.thermostat.graphql.type.StatsGroupBy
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class StatsViewModelTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-11T11:00:00Z"), ZoneId.of("Europe/Rome"))
    private val today = LocalDate.of(2026, 12, 11)

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun loadsDailyHeatingForLast14DaysAndTemperatureForLast24h() = runTest {
        val repo = FakeThermostatRepository().apply { heatingResult = Result.success(listOf(HeatingBucket(today, 3.5))) }
        val vm = StatsViewModel(repo, clock)
        assertTrue(vm.state.value.heating is Loadable.Loading)
        vm.load()
        advanceUntilIdle()

        assertEquals(Triple(LocalDate.of(2026, 11, 28), today, StatsGroupBy.DAY), repo.lastStatsCall)
        val heating = (vm.state.value.heating as Loadable.Data).value
        assertEquals(14, heating.bars.size)
        assertEquals(3.5, heating.totalHours, 0.0)
        val (from, to) = repo.lastHistoryCall!!
        assertEquals(24L, java.time.Duration.between(from, to).toHours())
        assertTrue(vm.state.value.temperature is Loadable.Data)
    }

    @Test fun periodSwitchRequestsWeeksAndMonths() = runTest {
        val repo = FakeThermostatRepository()
        val vm = StatsViewModel(repo, clock)
        vm.load()
        advanceUntilIdle()

        vm.selectPeriod(StatsPeriod.WEEK)
        advanceUntilIdle()
        assertEquals(Triple(LocalDate.of(2026, 9, 21), today, StatsGroupBy.WEEK), repo.lastStatsCall)
        assertEquals(12, (vm.state.value.heating as Loadable.Data).value.bars.size)

        vm.selectPeriod(StatsPeriod.MONTH)
        advanceUntilIdle()
        assertEquals(Triple(LocalDate.of(2026, 1, 1), today, StatsGroupBy.MONTH), repo.lastStatsCall)
        assertEquals(StatsPeriod.MONTH, vm.state.value.period)
    }

    @Test fun windowSwitchRequestsSevenDays() = runTest {
        val repo = FakeThermostatRepository()
        val vm = StatsViewModel(repo, clock)
        vm.load()
        advanceUntilIdle()
        vm.selectWindow(TempWindow.LAST_7D)
        advanceUntilIdle()
        val (from, to) = repo.lastHistoryCall!!
        assertEquals(7L, java.time.Duration.between(from, to).toDays())
    }

    @Test fun errorThenRetry() = runTest {
        val repo = FakeThermostatRepository().apply {
            heatingResult = Result.failure(ApiException(ApiErrorKind.UNREACHABLE))
            temperatureResult = Result.failure(ApiException(ApiErrorKind.UNAUTHORIZED))
        }
        val vm = StatsViewModel(repo, clock)
        vm.load()
        advanceUntilIdle()
        assertEquals(ApiErrorKind.UNREACHABLE, (vm.state.value.heating as Loadable.Error).error.kind)
        assertEquals(ApiErrorKind.UNAUTHORIZED, (vm.state.value.temperature as Loadable.Error).error.kind)

        repo.heatingResult = Result.success(emptyList())
        vm.retryHeating()
        assertTrue(vm.state.value.heating is Loadable.Loading)
        advanceUntilIdle()
        assertTrue(vm.state.value.heating is Loadable.Data)
    }
}
