package it.riri.thermostat.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.data.SettingsStore
import it.riri.thermostat.data.ThermostatRepository
import it.riri.thermostat.domain.PresenceInfo
import it.riri.thermostat.domain.ServerSettings
import it.riri.thermostat.domain.SmartStartInfo
import it.riri.thermostat.geofence.GeofenceParams
import it.riri.thermostat.geofence.GeofenceScheduler
import it.riri.thermostat.geofence.HomePoint
import it.riri.thermostat.geofence.resolveHome
import it.riri.thermostat.ui.common.Loadable
import it.riri.thermostat.ui.common.toApiException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ConnectionTest {
    data object Idle : ConnectionTest
    data object Running : ConnectionTest
    data object Success : ConnectionTest
    data class Failure(val error: ApiException) : ConnectionTest
}

/** Everything read from the server for the Presenza / Avvio intelligente / Controllo sections. */
data class RemoteSettings(
    val settings: ServerSettings,
    val presence: PresenceInfo,
    val smartStart: SmartStartInfo,
)

data class SettingsUiState(
    val loaded: Boolean = false,
    val serverUrl: String = "",
    val apiToken: String = "",
    val memberName: String = "",
    val connectionTest: ConnectionTest = ConnectionTest.Idle,
    val saved: Boolean = false,
    val remote: Loadable<RemoteSettings> = Loadable.Loading,
    /** Values being edited but not yet sent (away temperature stepper, max-minutes slider). */
    val awayTempDraft: Double? = null,
    val maxMinutesDraft: Int? = null,
    val updating: Boolean = false,
    val actionError: ApiException? = null,
    val geofenceEnabled: Boolean = false,
    val localHome: HomePoint? = null,
    val geofenceMessage: GeofenceMessage? = null,
    val locating: Boolean = false,
)

class SettingsViewModel(
    private val store: SettingsStore,
    private val repository: ThermostatRepository,
    private val geofence: GeofenceScheduler,
) : ViewModel() {

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val config = store.config.first()
            _state.update {
                it.copy(
                    loaded = true,
                    serverUrl = config.serverUrl,
                    apiToken = config.apiToken,
                    memberName = config.memberName,
                    geofenceEnabled = config.geofenceEnabled,
                    localHome = localHomeOf(config.localHomeLatitude, config.localHomeLongitude),
                )
            }
            loadRemote()
        }
    }

    fun onServerUrlChange(value: String) =
        _state.update { it.copy(serverUrl = value, saved = false, connectionTest = ConnectionTest.Idle) }

    fun onTokenChange(value: String) =
        _state.update { it.copy(apiToken = value, saved = false, connectionTest = ConnectionTest.Idle) }

    fun onMemberNameChange(value: String) = _state.update { it.copy(memberName = value, saved = false) }

    fun save() {
        val s = _state.value
        viewModelScope.launch {
            store.setConnection(s.serverUrl, s.apiToken)
            store.setMemberName(s.memberName)
            _state.update { it.copy(saved = true) }
            loadRemote()
        }
    }

    fun testConnection() {
        val s = _state.value
        _state.update { it.copy(connectionTest = ConnectionTest.Running) }
        viewModelScope.launch {
            val result = repository.testConnection(s.serverUrl, s.apiToken)
            _state.update {
                it.copy(
                    connectionTest = result.fold(
                        onSuccess = { ConnectionTest.Success },
                        onFailure = { e -> ConnectionTest.Failure(e.toApiException()) },
                    ),
                )
            }
        }
    }

    // ---- server-side settings ------------------------------------------------------------

    fun retryRemote() {
        _state.update { it.copy(remote = Loadable.Loading) }
        viewModelScope.launch { loadRemote() }
    }

    private suspend fun loadRemote() {
        val settings = repository.settings()
        val presence = repository.presence()
        val smartStart = repository.smartStart()
        val failure = listOf(settings, presence, smartStart).firstNotNullOfOrNull { it.exceptionOrNull() }
        _state.update { s ->
            if (failure != null) {
                val error = failure.toApiException()
                // Keep what is already shown on a failed refresh.
                if (s.remote is Loadable.Data) s.copy(actionError = error) else s.copy(remote = Loadable.Error(error))
            } else {
                s.copy(
                    remote = Loadable.Data(RemoteSettings(settings.getOrThrow(), presence.getOrThrow(), smartStart.getOrThrow())),
                    awayTempDraft = null,
                    maxMinutesDraft = null,
                )
            }
        }
        if (failure == null) syncRegistration()
    }

    fun setPresenceEnabled(enabled: Boolean) = update(presenceEnabled = enabled)

    fun setSmartStartEnabled(enabled: Boolean) = update(smartStartEnabled = enabled)

    fun onAwayTempStep(delta: Double) {
        val current = _state.value.awayTempDraft ?: (_state.value.remote as? Loadable.Data)?.value?.settings?.awayTemp ?: return
        _state.update { it.copy(awayTempDraft = (current + delta).coerceIn(MIN_AWAY_TEMP, MAX_AWAY_TEMP)) }
    }

    fun applyAwayTemp() {
        val draft = _state.value.awayTempDraft ?: return
        update(awayTemp = draft)
    }

    fun onMaxMinutesChange(minutes: Int) = _state.update { it.copy(maxMinutesDraft = snapMinutes(minutes)) }

    fun commitMaxMinutes() {
        val draft = _state.value.maxMinutesDraft ?: return
        update(smartStartMaxMinutes = draft)
    }

    fun consumeActionError() = _state.update { it.copy(actionError = null) }


    // ---- geofence ------------------------------------------------------------------------

    fun consumeGeofenceMessage() = _state.update { it.copy(geofenceMessage = null) }

    /** Called when a required location permission was denied: the switch stays off. */
    fun onGeofencePermissionDenied() = _state.update { it.copy(geofenceMessage = GeofenceMessage.PermissionDenied) }

    private fun geofenceParams(): Result<GeofenceParams> {
        val s = _state.value
        val presence = s.presence ?: return Result.failure(GeofenceFailure(GeofenceMessage.ServerUnavailable))
        val home = s.home ?: return Result.failure(GeofenceFailure(GeofenceMessage.NoHome))
        return Result.success(GeofenceParams(home, presence.enterRadiusMeters, presence.exitRadiusMeters))
    }

    private class GeofenceFailure(val reason: GeofenceMessage) : Exception(reason.name)

    /** Call once the foreground and background location permissions are granted. */
    fun enableGeofence() {
        viewModelScope.launch {
            if (store.config.first().memberName.isBlank()) {
                _state.update { it.copy(geofenceMessage = GeofenceMessage.NoMemberName) }
                return@launch
            }
            val params = geofenceParams().getOrElse { e ->
                _state.update { it.copy(geofenceMessage = (e as GeofenceFailure).reason) }
                return@launch
            }
            if (geofence.register(params).isSuccess) {
                store.setGeofenceParams(params.home.latitude, params.home.longitude, params.enterRadiusMeters, params.exitRadiusMeters)
                store.setGeofenceEnabled(true)
                _state.update { it.copy(geofenceEnabled = true, geofenceMessage = null) }
            } else {
                _state.update { it.copy(geofenceEnabled = false, geofenceMessage = GeofenceMessage.RegisterFailed) }
            }
        }
    }

    fun disableGeofence() {
        viewModelScope.launch {
            geofence.unregister()
            store.setGeofenceEnabled(false)
            _state.update { it.copy(geofenceEnabled = false, geofenceMessage = null) }
        }
    }

    /** Needs the foreground location permission. */
    fun useCurrentLocationAsHome() {
        _state.update { it.copy(locating = true) }
        viewModelScope.launch {
            geofence.currentLocation().fold(
                onSuccess = { point ->
                    store.setLocalHome(point.latitude, point.longitude)
                    _state.update { it.copy(locating = false, localHome = point, geofenceMessage = null) }
                    syncRegistration()
                },
                onFailure = {
                    _state.update { it.copy(locating = false, geofenceMessage = GeofenceMessage.LocationUnavailable) }
                },
            )
        }
    }

    /** Re-registers when the home or the radii changed since the last registration. */
    private suspend fun syncRegistration() {
        if (!_state.value.geofenceEnabled) return
        val params = geofenceParams().getOrNull() ?: return
        val c = store.config.first()
        val unchanged = c.geofenceLatitude == params.home.latitude && c.geofenceLongitude == params.home.longitude &&
            c.geofenceEnterRadius == params.enterRadiusMeters && c.geofenceExitRadius == params.exitRadiusMeters
        if (unchanged) return
        if (geofence.register(params).isSuccess) {
            store.setGeofenceParams(params.home.latitude, params.home.longitude, params.enterRadiusMeters, params.exitRadiusMeters)
        }
    }

    private fun update(
        smartStartEnabled: Boolean? = null,
        smartStartMaxMinutes: Int? = null,
        presenceEnabled: Boolean? = null,
        awayTemp: Double? = null,
    ) {
        viewModelScope.launch {
            _state.update { it.copy(updating = true) }
            repository.updateSettings(smartStartEnabled, smartStartMaxMinutes, presenceEnabled, awayTemp).fold(
                onSuccess = {
                    _state.update { it.copy(updating = false) }
                    loadRemote()
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(updating = false, actionError = e.toApiException(), awayTempDraft = null, maxMinutesDraft = null)
                    }
                },
            )
        }
    }

    companion object {
        const val MIN_AWAY_TEMP = 5.0
        const val MAX_AWAY_TEMP = 25.0
        const val AWAY_STEP = 0.5
        const val MIN_LEAD_MINUTES = 30
        const val MAX_LEAD_MINUTES = 240
        const val LEAD_STEP = 15

        fun snapMinutes(value: Int): Int =
            (Math.round(value.toDouble() / LEAD_STEP).toInt() * LEAD_STEP).coerceIn(MIN_LEAD_MINUTES, MAX_LEAD_MINUTES)
    }
}

enum class GeofenceMessage { PermissionDenied, NoHome, NoMemberName, ServerUnavailable, RegisterFailed, LocationUnavailable }

private fun localHomeOf(lat: Double?, lon: Double?): HomePoint? = if (lat != null && lon != null) HomePoint(lat, lon) else null

private val SettingsUiState.presence: PresenceInfo? get() = (remote as? Loadable.Data)?.value?.presence

/** Server home wins over the locally stored one. */
val SettingsUiState.home: HomePoint? get() = resolveHome(presence?.homeLatitude, presence?.homeLongitude, localHome)

/** True when the server has no coordinates, so "Usa posizione attuale come casa" is needed. */
val SettingsUiState.homeIsLocal: Boolean get() = presence != null && presence?.homeLatitude == null

/** The current member's last reported state, matched by name. */
val SettingsUiState.ownMember: it.riri.thermostat.domain.Member?
    get() = presence?.members?.firstOrNull { it.name.equals(memberName.trim(), ignoreCase = true) }
