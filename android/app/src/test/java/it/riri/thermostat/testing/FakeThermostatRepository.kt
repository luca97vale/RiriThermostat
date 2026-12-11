package it.riri.thermostat.testing

import it.riri.thermostat.data.ThermostatRepository
import it.riri.thermostat.domain.ControlState
import it.riri.thermostat.domain.DeviceStatus
import it.riri.thermostat.domain.FallbackPreview
import it.riri.thermostat.domain.HeatingBucket
import it.riri.thermostat.domain.HomeSnapshot
import it.riri.thermostat.domain.OverrideDuration
import it.riri.thermostat.domain.PresenceInfo
import it.riri.thermostat.domain.Profile
import it.riri.thermostat.domain.ServerSettings
import it.riri.thermostat.domain.SmartStartInfo
import it.riri.thermostat.domain.TempPoint
import it.riri.thermostat.graphql.type.PresenceEvent
import it.riri.thermostat.graphql.type.StatsGroupBy
import java.time.LocalDate
import java.time.OffsetDateTime

/** Configurable in-memory repository; calls not needed by a test throw. */
class FakeThermostatRepository : ThermostatRepository {
    var profilesResult: Result<List<Profile>> = Result.success(emptyList())
    var fallbackResult: Result<FallbackPreview> = Result.failure(UnsupportedOperationException())
    var saveResult: ((Profile) -> Result<Profile>)? = null
    var heatingResult: Result<List<HeatingBucket>> = Result.success(emptyList())
    var temperatureResult: Result<List<TempPoint>> = Result.success(emptyList())

    val saved = mutableListOf<Profile>()
    val activated = mutableListOf<String>()
    val deleted = mutableListOf<String>()
    var lastStatsCall: Triple<LocalDate, LocalDate, StatsGroupBy>? = null
    var lastHistoryCall: Pair<OffsetDateTime, OffsetDateTime>? = null

    override suspend fun profiles() = profilesResult
    override suspend fun fallbackPreview() = fallbackResult
    override suspend fun saveProfile(profile: Profile): Result<Profile> {
        saved += profile
        return saveResult?.invoke(profile) ?: Result.success(profile.copy(id = profile.id.ifBlank { "new" }))
    }
    override suspend fun deleteProfile(id: String): Result<Boolean> {
        deleted += id
        return Result.success(true)
    }
    override suspend fun activateProfile(id: String): Result<Profile> {
        activated += id
        return Result.success(profilesResult.getOrThrow().first { it.id == id }.copy(active = true))
    }
    override suspend fun heatingStats(from: LocalDate, to: LocalDate, groupBy: StatsGroupBy): Result<List<HeatingBucket>> {
        lastStatsCall = Triple(from, to, groupBy)
        return heatingResult
    }
    override suspend fun temperatureHistory(from: OffsetDateTime, to: OffsetDateTime): Result<List<TempPoint>> {
        lastHistoryCall = from to to
        return temperatureResult
    }

    override suspend fun homeSnapshot(): Result<HomeSnapshot> = TODO()
    override suspend fun testConnection(serverUrl: String, token: String): Result<DeviceStatus> = TODO()
    override suspend fun setSetpoint(temp: Double, duration: OverrideDuration): Result<ControlState> = TODO()
    override suspend fun clearOverride(): Result<ControlState> = TODO()
    override suspend fun resumeControl(): Result<ControlState> = TODO()
    override suspend fun setPower(on: Boolean): Result<DeviceStatus> = TODO()
    override suspend fun setChildLock(on: Boolean): Result<DeviceStatus> = TODO()
    override suspend fun copyDay(profileId: String, fromWeekday: Int, toWeekdays: List<Int>): Result<Profile> = TODO()
    var smartStartResult: Result<SmartStartInfo> = Result.failure(UnsupportedOperationException())
    var presenceResult: Result<PresenceInfo> = Result.failure(UnsupportedOperationException())
    var settingsResult: Result<ServerSettings> = Result.failure(UnsupportedOperationException())
    var updateSettingsFailure: Throwable? = null

    /** Every updateSettings call as (smartStartEnabled, smartStartMaxMinutes, presenceEnabled, awayTemp). */
    val settingsUpdates = mutableListOf<List<Any?>>()
    val presenceReports = mutableListOf<Pair<String, PresenceEvent>>()

    override suspend fun smartStart() = smartStartResult
    override suspend fun presence() = presenceResult
    override suspend fun settings() = settingsResult
    override suspend fun reportPresence(member: String, event: PresenceEvent): Result<PresenceInfo> {
        presenceReports += member to event
        return presenceResult
    }
    override suspend fun updateSettings(
        smartStartEnabled: Boolean?,
        smartStartMaxMinutes: Int?,
        presenceEnabled: Boolean?,
        awayTemp: Double?,
    ): Result<ServerSettings> {
        settingsUpdates += listOf(smartStartEnabled, smartStartMaxMinutes, presenceEnabled, awayTemp)
        updateSettingsFailure?.let { return Result.failure(it) }
        val current = settingsResult.getOrThrow()
        val updated = current.copy(
            smartStartEnabled = smartStartEnabled ?: current.smartStartEnabled,
            smartStartMaxMinutes = smartStartMaxMinutes ?: current.smartStartMaxMinutes,
            presenceEnabled = presenceEnabled ?: current.presenceEnabled,
            awayTemp = awayTemp ?: current.awayTemp,
        )
        settingsResult = Result.success(updated)
        return settingsResult
    }
}
