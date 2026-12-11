package it.riri.thermostat.data

import it.riri.thermostat.domain.ControlState
import it.riri.thermostat.domain.DaySchedule
import it.riri.thermostat.domain.DeviceStatus
import it.riri.thermostat.domain.FallbackDay
import it.riri.thermostat.domain.FallbackPreview
import it.riri.thermostat.domain.HeatingInterval
import it.riri.thermostat.domain.Member
import it.riri.thermostat.domain.OverrideInfo
import it.riri.thermostat.domain.PresenceInfo
import it.riri.thermostat.domain.Profile
import it.riri.thermostat.domain.ServerSettings
import it.riri.thermostat.domain.Slot
import it.riri.thermostat.domain.SmartStartInfo
import it.riri.thermostat.domain.TodayHeating
import it.riri.thermostat.graphql.FallbackPreviewQuery
import it.riri.thermostat.graphql.HomeQuery
import it.riri.thermostat.graphql.SmartStartQuery
import it.riri.thermostat.graphql.fragment.ControlFields
import it.riri.thermostat.graphql.fragment.PresenceFields
import it.riri.thermostat.graphql.fragment.ProfileFields
import it.riri.thermostat.graphql.fragment.SettingsFields
import it.riri.thermostat.graphql.fragment.StatusFields

internal fun StatusFields.toDomain() = DeviceStatus(
    currentTemp = currentTemp,
    setpoint = setpoint,
    heating = heating,
    power = power,
    mode = mode,
    childLock = childLock,
    batteryLow = batteryLow,
    readAt = readAt,
    online = online,
)

internal fun ControlFields.toDomain() = ControlState(
    target = target,
    targetSource = targetSource,
    nextSlotAt = nextSlotAt,
    nextSlotTemp = nextSlotTemp,
    suspended = suspended,
    strategy = strategy,
    override = override?.let { OverrideInfo(it.temp, it.until, it.source, it.createdAt) },
)

internal fun HomeQuery.TodayHeating.toDomain() = TodayHeating(
    date = date,
    hours = hours,
    intervals = intervals.map { HeatingInterval(it.start, it.end) },
)

internal fun ProfileFields.toDomain() = Profile(
    id = id,
    name = name,
    active = active,
    smartStart = smartStart,
    days = days.map { day -> DaySchedule(day.weekday, day.slots.map { Slot(it.start, it.temp) }) },
)

internal fun FallbackPreviewQuery.FallbackPreview.toDomain() = FallbackPreview(
    slotsPerDay = slotsPerDay,
    dayGrouping = dayGrouping,
    writtenAt = writtenAt,
    days = days.map { day ->
        FallbackDay(day.weekday, day.slots.map { Slot(it.start, it.temp) }, day.maxErrorDegrees)
    },
)

internal fun SmartStartQuery.SmartStart.toDomain() = SmartStartInfo(
    enabled = enabled,
    active = active,
    observations = observations,
    rateIntercept = rateIntercept,
    rateSlope = rateSlope,
    outdoorTemp = outdoorTemp,
    nextPreheatAt = nextPreheatAt,
    nextPreheatTarget = nextPreheatTarget,
    maxLeadMinutes = maxLeadMinutes,
)

internal fun PresenceFields.toDomain() = PresenceInfo(
    enabled = enabled,
    awayTemp = awayTemp,
    allAway = allAway,
    members = members.map { Member(it.name, it.state, it.updatedAt, it.source) },
    homeLatitude = homeLatitude,
    homeLongitude = homeLongitude,
    exitRadiusMeters = exitRadiusMeters,
    enterRadiusMeters = enterRadiusMeters,
)

internal fun SettingsFields.toDomain() = ServerSettings(
    pollIntervalSeconds = pollIntervalSeconds,
    smartStartEnabled = smartStartEnabled,
    smartStartMaxMinutes = smartStartMaxMinutes,
    presenceEnabled = presenceEnabled,
    awayTemp = awayTemp,
    strategy = strategy,
)
