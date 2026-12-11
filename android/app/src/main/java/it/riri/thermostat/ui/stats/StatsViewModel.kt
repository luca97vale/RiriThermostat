package it.riri.thermostat.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import it.riri.thermostat.data.ThermostatRepository
import it.riri.thermostat.ui.common.Loadable
import it.riri.thermostat.ui.common.toApiException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.ZonedDateTime

data class StatsUiState(
    val period: StatsPeriod = StatsPeriod.DAY,
    val window: TempWindow = TempWindow.LAST_24H,
    val heating: Loadable<HeatingChartData> = Loadable.Loading,
    val temperature: Loadable<TempChartModel> = Loadable.Loading,
)

class StatsViewModel(
    private val repository: ThermostatRepository,
    private val clock: Clock = Clock.systemDefaultZone(),
) : ViewModel() {

    private val _state = MutableStateFlow(StatsUiState())
    val state: StateFlow<StatsUiState> = _state.asStateFlow()

    private var heatingJob: Job? = null
    private var temperatureJob: Job? = null

    /** Loads both charts (called when the screen is shown). */
    fun load() {
        loadHeating()
        loadTemperature()
    }

    fun selectPeriod(period: StatsPeriod) {
        if (period == _state.value.period && _state.value.heating is Loadable.Data) return
        _state.update { it.copy(period = period, heating = Loadable.Loading) }
        loadHeating()
    }

    fun selectWindow(window: TempWindow) {
        if (window == _state.value.window && _state.value.temperature is Loadable.Data) return
        _state.update { it.copy(window = window, temperature = Loadable.Loading) }
        loadTemperature()
    }

    fun retryHeating() {
        _state.update { it.copy(heating = Loadable.Loading) }
        loadHeating()
    }

    fun retryTemperature() {
        _state.update { it.copy(temperature = Loadable.Loading) }
        loadTemperature()
    }

    private fun loadHeating() {
        heatingJob?.cancel()
        val period = _state.value.period
        heatingJob = viewModelScope.launch {
            val today = ZonedDateTime.now(clock).toLocalDate()
            val (from, to) = ChartMath.statsRange(period, today)
            val result = repository.heatingStats(from, to, period.groupBy)
            _state.update { s ->
                s.copy(
                    heating = result.fold(
                        onSuccess = { Loadable.Data(ChartMath.heatingChart(period, today, it)) },
                        onFailure = { Loadable.Error(it.toApiException()) },
                    ),
                )
            }
        }
    }

    private fun loadTemperature() {
        temperatureJob?.cancel()
        val window = _state.value.window
        temperatureJob = viewModelScope.launch {
            val to = ZonedDateTime.now(clock)
            val from = to.minusHours(window.hours)
            val result = repository.temperatureHistory(from.toOffsetDateTime(), to.toOffsetDateTime())
            _state.update { s ->
                s.copy(
                    temperature = result.fold(
                        onSuccess = { Loadable.Data(ChartMath.temperatureChart(it, from, to, window)) },
                        onFailure = { Loadable.Error(it.toApiException()) },
                    ),
                )
            }
        }
    }
}
