package it.riri.thermostat.domain

import it.riri.thermostat.graphql.type.ControlStrategy
import it.riri.thermostat.graphql.type.DeviceMode
import it.riri.thermostat.graphql.type.OverrideSource
import it.riri.thermostat.graphql.type.PresenceState
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime

data class DeviceStatus(
    val currentTemp: Double?,
    val setpoint: Double?,
    val heating: Boolean,
    val power: Boolean,
    val mode: DeviceMode,
    val childLock: Boolean,
    val batteryLow: Boolean,
    val readAt: OffsetDateTime?,
    val online: Boolean,
)

data class OverrideInfo(
    val temp: Double,
    val until: OffsetDateTime?,
    val source: OverrideSource,
    val createdAt: OffsetDateTime,
)

data class ControlState(
    val target: Double?,
    val targetSource: String,
    val nextSlotAt: OffsetDateTime?,
    val nextSlotTemp: Double?,
    val suspended: Boolean,
    val strategy: ControlStrategy,
    val override: OverrideInfo?,
)

data class HeatingInterval(val start: OffsetDateTime, val end: OffsetDateTime?)

data class TodayHeating(val date: LocalDate, val hours: Double, val intervals: List<HeatingInterval>)

data class HomeSnapshot(val status: DeviceStatus, val control: ControlState, val today: TodayHeating)

data class Slot(val start: LocalTime, val temp: Double)

data class DaySchedule(val weekday: Int, val slots: List<Slot>)

data class Profile(
    val id: String,
    val name: String,
    val active: Boolean,
    val smartStart: Boolean,
    val days: List<DaySchedule>,
)

data class FallbackDay(val weekday: Int, val slots: List<Slot>, val maxErrorDegrees: Double)

data class FallbackPreview(
    val slotsPerDay: Int,
    val dayGrouping: String,
    val days: List<FallbackDay>,
    val writtenAt: OffsetDateTime?,
)

data class HeatingBucket(val periodStart: LocalDate, val hours: Double)

data class TempPoint(
    val at: OffsetDateTime,
    val currentTemp: Double?,
    val setpoint: Double?,
    val heating: Boolean,
)

data class SmartStartInfo(
    val enabled: Boolean,
    val active: Boolean,
    val observations: Int,
    val rateIntercept: Double?,
    val rateSlope: Double?,
    val outdoorTemp: Double?,
    val nextPreheatAt: OffsetDateTime?,
    val nextPreheatTarget: Double?,
    val maxLeadMinutes: Int,
)

data class Member(
    val name: String,
    val state: PresenceState,
    val updatedAt: OffsetDateTime?,
    val source: String?,
)

data class PresenceInfo(
    val enabled: Boolean,
    val awayTemp: Double,
    val allAway: Boolean,
    val members: List<Member>,
    val homeLatitude: Double?,
    val homeLongitude: Double?,
    val exitRadiusMeters: Int,
    val enterRadiusMeters: Int,
)

data class ServerSettings(
    val pollIntervalSeconds: Int,
    val smartStartEnabled: Boolean,
    val smartStartMaxMinutes: Int,
    val presenceEnabled: Boolean,
    val awayTemp: Double,
    val strategy: ControlStrategy,
)

/** How a setpoint change should last. Exactly one is sent to the server. */
sealed interface OverrideDuration {
    data object UntilNextSlot : OverrideDuration
    data class ForMinutes(val minutes: Int) : OverrideDuration
    data class Until(val at: OffsetDateTime) : OverrideDuration
}
