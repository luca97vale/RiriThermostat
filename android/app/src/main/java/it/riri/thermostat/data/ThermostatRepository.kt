package it.riri.thermostat.data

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

/**
 * Single access point to the server. Every function returns a [Result]; failures carry an
 * [ApiException] and nothing is ever thrown to the UI (except coroutine cancellation).
 */
interface ThermostatRepository {
    suspend fun homeSnapshot(): Result<HomeSnapshot>

    /** Checks a (possibly unsaved) URL and token with a cheap query. */
    suspend fun testConnection(serverUrl: String, token: String): Result<DeviceStatus>

    suspend fun setSetpoint(temp: Double, duration: OverrideDuration): Result<ControlState>
    suspend fun clearOverride(): Result<ControlState>
    suspend fun resumeControl(): Result<ControlState>
    suspend fun setPower(on: Boolean): Result<DeviceStatus>
    suspend fun setChildLock(on: Boolean): Result<DeviceStatus>

    suspend fun profiles(): Result<List<Profile>>
    suspend fun saveProfile(profile: Profile): Result<Profile>
    suspend fun deleteProfile(id: String): Result<Boolean>
    suspend fun activateProfile(id: String): Result<Profile>
    suspend fun copyDay(profileId: String, fromWeekday: Int, toWeekdays: List<Int>): Result<Profile>
    suspend fun fallbackPreview(): Result<FallbackPreview>

    suspend fun heatingStats(from: LocalDate, to: LocalDate, groupBy: StatsGroupBy): Result<List<HeatingBucket>>
    suspend fun temperatureHistory(from: OffsetDateTime, to: OffsetDateTime): Result<List<TempPoint>>

    suspend fun smartStart(): Result<SmartStartInfo>
    suspend fun presence(): Result<PresenceInfo>
    suspend fun reportPresence(member: String, event: PresenceEvent): Result<PresenceInfo>
    suspend fun settings(): Result<ServerSettings>
    suspend fun updateSettings(
        smartStartEnabled: Boolean? = null,
        smartStartMaxMinutes: Int? = null,
        presenceEnabled: Boolean? = null,
        awayTemp: Double? = null,
    ): Result<ServerSettings>
}
