package it.riri.thermostat.data

import com.apollographql.apollo.ApolloClient
import com.apollographql.apollo.api.ApolloResponse
import com.apollographql.apollo.api.Operation
import com.apollographql.apollo.api.Optional
import com.apollographql.apollo.exception.ApolloHttpException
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
import it.riri.thermostat.graphql.ActivateProfileMutation
import it.riri.thermostat.graphql.AppSettingsQuery
import it.riri.thermostat.graphql.ClearOverrideMutation
import it.riri.thermostat.graphql.CopyDayMutation
import it.riri.thermostat.graphql.DeleteProfileMutation
import it.riri.thermostat.graphql.FallbackPreviewQuery
import it.riri.thermostat.graphql.HeatingStatsQuery
import it.riri.thermostat.graphql.HomeQuery
import it.riri.thermostat.graphql.PresenceQuery
import it.riri.thermostat.graphql.ProfilesQuery
import it.riri.thermostat.graphql.ReportPresenceMutation
import it.riri.thermostat.graphql.ResumeControlMutation
import it.riri.thermostat.graphql.SaveProfileMutation
import it.riri.thermostat.graphql.SetChildLockMutation
import it.riri.thermostat.graphql.SetPowerMutation
import it.riri.thermostat.graphql.SetSetpointMutation
import it.riri.thermostat.graphql.SmartStartQuery
import it.riri.thermostat.graphql.StatusOnlyQuery
import it.riri.thermostat.graphql.TemperatureHistoryQuery
import it.riri.thermostat.graphql.UpdateSettingsMutation
import it.riri.thermostat.graphql.type.DayScheduleInput
import it.riri.thermostat.graphql.type.PresenceEvent
import it.riri.thermostat.graphql.type.ProfileInput
import it.riri.thermostat.graphql.type.SettingsInput
import it.riri.thermostat.graphql.type.SlotInput
import it.riri.thermostat.graphql.type.StatsGroupBy
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.OffsetDateTime

class ApolloThermostatRepository(private val provider: ApolloProvider) : ThermostatRepository {

    private suspend fun <D : Operation.Data, T> call(
        request: suspend (ApolloClient) -> ApolloResponse<D>,
        map: (D) -> T,
    ): Result<T> {
        val client = provider.client()
            ?: return Result.failure(ApiException(ApiErrorKind.NOT_CONFIGURED))
        return execute(client, request, map)
    }

    private suspend fun <D : Operation.Data, T> execute(
        client: ApolloClient,
        request: suspend (ApolloClient) -> ApolloResponse<D>,
        map: (D) -> T,
    ): Result<T> = try {
        val response = request(client)
        val data = response.data
        val exception = response.exception
        when {
            exception is ApolloHttpException ->
                Result.failure(
                    ApiException(
                        if (exception.statusCode == 401 || exception.statusCode == 403) {
                            ApiErrorKind.UNAUTHORIZED
                        } else {
                            ApiErrorKind.SERVER
                        },
                        "HTTP ${exception.statusCode}",
                        exception,
                    ),
                )
            exception != null -> Result.failure(ApiException(ApiErrorKind.UNREACHABLE, exception.message, exception))
            response.hasErrors() || data == null ->
                Result.failure(ApiException(ApiErrorKind.SERVER, response.errors?.firstOrNull()?.message))
            else -> Result.success(map(data))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(ApiException(ApiErrorKind.UNKNOWN, e.message, e))
    }

    override suspend fun homeSnapshot(): Result<HomeSnapshot> =
        call({ it.query(HomeQuery()).execute() }) {
            HomeSnapshot(it.status.statusFields.toDomain(), it.control.controlFields.toDomain(), it.todayHeating.toDomain())
        }

    override suspend fun testConnection(serverUrl: String, token: String): Result<DeviceStatus> {
        val endpoint = normalizeServerUrl(serverUrl)
            ?: return Result.failure(ApiException(ApiErrorKind.NOT_CONFIGURED))
        val client = ApolloProvider.create(endpoint, token)
        return try {
            execute(client, { it.query(StatusOnlyQuery()).execute() }) { it.status.statusFields.toDomain() }
        } finally {
            client.close()
        }
    }

    override suspend fun setSetpoint(temp: Double, duration: OverrideDuration): Result<ControlState> {
        val mutation = when (duration) {
            OverrideDuration.UntilNextSlot ->
                SetSetpointMutation(temp, untilNextSlot = Optional.present(true))
            is OverrideDuration.ForMinutes ->
                SetSetpointMutation(temp, minutes = Optional.present(duration.minutes))
            is OverrideDuration.Until ->
                SetSetpointMutation(temp, until = Optional.present(duration.at))
        }
        return call({ it.mutation(mutation).execute() }) { it.setSetpoint.controlFields.toDomain() }
    }

    override suspend fun clearOverride(): Result<ControlState> =
        call({ it.mutation(ClearOverrideMutation()).execute() }) { it.clearOverride.controlFields.toDomain() }

    override suspend fun resumeControl(): Result<ControlState> =
        call({ it.mutation(ResumeControlMutation()).execute() }) { it.resumeControl.controlFields.toDomain() }

    override suspend fun setPower(on: Boolean): Result<DeviceStatus> =
        call({ it.mutation(SetPowerMutation(on)).execute() }) { it.setPower.statusFields.toDomain() }

    override suspend fun setChildLock(on: Boolean): Result<DeviceStatus> =
        call({ it.mutation(SetChildLockMutation(on)).execute() }) { it.setChildLock.statusFields.toDomain() }

    override suspend fun profiles(): Result<List<Profile>> =
        call({ it.query(ProfilesQuery()).execute() }) { data -> data.profiles.map { it.profileFields.toDomain() } }

    override suspend fun saveProfile(profile: Profile): Result<Profile> {
        val input = ProfileInput(
            id = Optional.presentIfNotNull(profile.id.takeIf { it.isNotBlank() }),
            name = profile.name,
            smartStart = profile.smartStart,
            days = profile.days.map { day ->
                DayScheduleInput(day.weekday, day.slots.map { SlotInput(it.start, it.temp) })
            },
        )
        return call({ it.mutation(SaveProfileMutation(input)).execute() }) { it.saveProfile.profileFields.toDomain() }
    }

    override suspend fun deleteProfile(id: String): Result<Boolean> =
        call({ it.mutation(DeleteProfileMutation(id)).execute() }) { it.deleteProfile }

    override suspend fun activateProfile(id: String): Result<Profile> =
        call({ it.mutation(ActivateProfileMutation(id)).execute() }) { it.activateProfile.profileFields.toDomain() }

    override suspend fun copyDay(profileId: String, fromWeekday: Int, toWeekdays: List<Int>): Result<Profile> =
        call({ it.mutation(CopyDayMutation(profileId, fromWeekday, toWeekdays)).execute() }) {
            it.copyDay.profileFields.toDomain()
        }

    override suspend fun fallbackPreview(): Result<FallbackPreview> =
        call({ it.query(FallbackPreviewQuery()).execute() }) { it.fallbackPreview.toDomain() }

    override suspend fun heatingStats(
        from: LocalDate,
        to: LocalDate,
        groupBy: StatsGroupBy,
    ): Result<List<HeatingBucket>> =
        call({ it.query(HeatingStatsQuery(from, to, groupBy)).execute() }) { data ->
            data.heatingStats.map { HeatingBucket(it.periodStart, it.hours) }
        }

    override suspend fun temperatureHistory(from: OffsetDateTime, to: OffsetDateTime): Result<List<TempPoint>> =
        call({ it.query(TemperatureHistoryQuery(from, to)).execute() }) { data ->
            data.temperatureHistory.map { TempPoint(it.at, it.currentTemp, it.setpoint, it.heating) }
        }

    override suspend fun smartStart(): Result<SmartStartInfo> =
        call({ it.query(SmartStartQuery()).execute() }) { it.smartStart.toDomain() }

    override suspend fun presence(): Result<PresenceInfo> =
        call({ it.query(PresenceQuery()).execute() }) { it.presence.presenceFields.toDomain() }

    override suspend fun reportPresence(member: String, event: PresenceEvent): Result<PresenceInfo> =
        call({ it.mutation(ReportPresenceMutation(member, event)).execute() }) {
            it.reportPresence.presenceFields.toDomain()
        }

    override suspend fun settings(): Result<ServerSettings> =
        call({ it.query(AppSettingsQuery()).execute() }) { it.settings.settingsFields.toDomain() }

    override suspend fun updateSettings(
        smartStartEnabled: Boolean?,
        smartStartMaxMinutes: Int?,
        presenceEnabled: Boolean?,
        awayTemp: Double?,
    ): Result<ServerSettings> {
        val input = SettingsInput(
            smartStartEnabled = Optional.presentIfNotNull(smartStartEnabled),
            smartStartMaxMinutes = Optional.presentIfNotNull(smartStartMaxMinutes),
            presenceEnabled = Optional.presentIfNotNull(presenceEnabled),
            awayTemp = Optional.presentIfNotNull(awayTemp),
        )
        return call({ it.mutation(UpdateSettingsMutation(input)).execute() }) { it.updateSettings.settingsFields.toDomain() }
    }
}
