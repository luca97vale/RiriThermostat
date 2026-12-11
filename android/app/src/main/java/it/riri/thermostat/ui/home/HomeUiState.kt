package it.riri.thermostat.ui.home

import it.riri.thermostat.data.ApiException
import java.time.LocalTime

/** Why the target temperature is what it is (Casa screen, "target source" line). */
sealed interface TargetSourceInfo {
    data object Schedule : TargetSourceInfo
    data class TemporaryOverride(val until: LocalTime?) : TargetSourceInfo
    data object SmartStart : TargetSourceInfo
    data object Away : TargetSourceInfo
    data object Suspended : TargetSourceInfo
}

data class NextSlot(val at: LocalTime, val temp: Double?)

/** A heating interval as fractions (0..1) of the day. */
data class DaySegment(val startFraction: Float, val endFraction: Float)

data class HomeContent(
    val currentTemp: Double?,
    val setpoint: Double?,
    val heating: Boolean,
    val power: Boolean,
    val childLock: Boolean,
    val batteryLow: Boolean,
    val online: Boolean,
    val targetSource: TargetSourceInfo,
    val nextSlot: NextSlot?,
    val todayMinutes: Int,
    val segments: List<DaySegment>,
    /** Fraction of the day elapsed now, for the "now" marker on the bar. */
    val nowFraction: Float,
)

data class HomeUiState(
    /** True until the first response (success or failure) arrives. */
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val content: HomeContent? = null,
    /** Last refresh failed; [content] (if any) is stale. */
    val refreshError: ApiException? = null,
    /** A command (setpoint, power...) failed; shown once in a snackbar. */
    val actionError: ApiException? = null,
    val busy: Boolean = false,
    /** Setpoint chosen with -/+ and not yet sent. */
    val pendingSetpoint: Double? = null,
    val showOverrideSheet: Boolean = false,
)
