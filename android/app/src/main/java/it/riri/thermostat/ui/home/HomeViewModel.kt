package it.riri.thermostat.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import it.riri.thermostat.data.ThermostatRepository
import it.riri.thermostat.domain.ControlState
import it.riri.thermostat.domain.HomeSnapshot
import it.riri.thermostat.domain.OverrideDuration
import it.riri.thermostat.graphql.type.OverrideSource
import it.riri.thermostat.ui.common.toApiException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Duration
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import kotlin.math.roundToInt

class HomeViewModel(
    private val repository: ThermostatRepository,
    private val clock: Clock = Clock.systemDefaultZone(),
) : ViewModel() {

    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private var refreshJob: Job? = null

    /** Loads the snapshot. [userInitiated] shows the pull-to-refresh spinner. */
    fun refresh(userInitiated: Boolean = false) {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            if (userInitiated) _state.update { it.copy(isRefreshing = true) }
            val result = repository.homeSnapshot()
            _state.update { current ->
                result.fold(
                    onSuccess = {
                        current.copy(
                            isLoading = false,
                            isRefreshing = false,
                            content = it.toContent(clock),
                            refreshError = null,
                        )
                    },
                    onFailure = {
                        current.copy(isLoading = false, isRefreshing = false, refreshError = it.toApiException())
                    },
                )
            }
        }
    }

    fun onSetpointStep(delta: Double) {
        val s = _state.value
        val base = s.pendingSetpoint ?: s.content?.setpoint ?: return
        val next = (base + delta).coerceIn(MIN_SETPOINT, MAX_SETPOINT)
        _state.update { it.copy(pendingSetpoint = next) }
    }

    fun onCancelSetpoint() = _state.update { it.copy(pendingSetpoint = null, showOverrideSheet = false) }

    fun onConfirmSetpoint() {
        if (_state.value.pendingSetpoint != null) _state.update { it.copy(showOverrideSheet = true) }
    }

    fun onDismissSheet() = _state.update { it.copy(showOverrideSheet = false) }

    /** "Fino alle HH:MM": today, or tomorrow when the time has already passed. */
    fun applyOverrideUntil(time: LocalTime) = applyOverride(OverrideDuration.Until(resolveUntil(ZonedDateTime.now(clock), time)))

    fun applyOverride(duration: OverrideDuration) {
        val temp = _state.value.pendingSetpoint ?: return
        _state.update { it.copy(showOverrideSheet = false) }
        command({ repository.setSetpoint(temp, duration) }) { _state.update { s -> s.copy(pendingSetpoint = null) } }
    }

    fun resumeControl() = command({ repository.resumeControl() })

    fun clearOverride() = command({ repository.clearOverride() })

    fun setPower(on: Boolean) = command({ repository.setPower(on) })

    fun setChildLock(on: Boolean) = command({ repository.setChildLock(on) })

    fun consumeActionError() = _state.update { it.copy(actionError = null) }

    private fun <T> command(call: suspend () -> Result<T>, onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val result = call()
            result.fold(
                onSuccess = {
                    onSuccess()
                    _state.update { it.copy(busy = false) }
                    refreshJob?.join()
                    refresh()
                },
                onFailure = { e -> _state.update { it.copy(busy = false, actionError = e.toApiException()) } },
            )
        }
    }

    companion object {
        const val MIN_SETPOINT = 5.0
        const val MAX_SETPOINT = 35.0
        const val STEP = 0.5
    }
}

internal fun resolveUntil(now: ZonedDateTime, time: LocalTime): OffsetDateTime {
    var target = now.with(time).withSecond(0).withNano(0)
    if (!target.isAfter(now)) target = target.plusDays(1)
    return target.toOffsetDateTime()
}

internal fun HomeSnapshot.toContent(clock: Clock): HomeContent {
    val zone = clock.zone
    val now = ZonedDateTime.now(clock)
    val dayStart = today.date.atStartOfDay(zone)
    fun fraction(at: OffsetDateTime): Float {
        val minutes = Duration.between(dayStart, at.atZoneSameInstant(zone)).toMinutes()
        return (minutes / MINUTES_PER_DAY).toFloat().coerceIn(0f, 1f)
    }
    val segments = today.intervals
        .map { DaySegment(fraction(it.start), fraction(it.end ?: now.toOffsetDateTime())) }
        .filter { it.endFraction > it.startFraction }

    return HomeContent(
        currentTemp = status.currentTemp,
        setpoint = status.setpoint,
        heating = status.heating,
        power = status.power,
        childLock = status.childLock,
        batteryLow = status.batteryLow,
        online = status.online,
        targetSource = control.toTargetSource(zone),
        nextSlot = control.nextSlotAt?.let {
            NextSlot(it.atZoneSameInstant(zone).toLocalTime().withSecond(0).withNano(0), control.nextSlotTemp)
        },
        todayMinutes = (today.hours * 60).roundToInt(),
        segments = segments,
        nowFraction = fraction(now.toOffsetDateTime()),
    )
}

private const val MINUTES_PER_DAY = 1440.0

internal fun ControlState.toTargetSource(zone: java.time.ZoneId): TargetSourceInfo = when {
    suspended || targetSource == "suspended" -> TargetSourceInfo.Suspended
    override?.source == OverrideSource.PRESENCE -> TargetSourceInfo.Away
    targetSource == "smart_start" || override?.source == OverrideSource.SMART_START -> TargetSourceInfo.SmartStart
    targetSource == "override" ->
        TargetSourceInfo.TemporaryOverride(
            override?.until?.atZoneSameInstant(zone)?.toLocalTime()?.withSecond(0)?.withNano(0),
        )
    else -> TargetSourceInfo.Schedule
}
