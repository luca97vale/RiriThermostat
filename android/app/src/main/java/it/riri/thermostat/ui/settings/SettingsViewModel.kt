package it.riri.thermostat.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.data.SettingsStore
import it.riri.thermostat.data.ThermostatRepository
import it.riri.thermostat.domain.PresenceInfo
import it.riri.thermostat.domain.ServerSettings
import it.riri.thermostat.domain.SmartStartInfo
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
)

class SettingsViewModel(
    private val store: SettingsStore,
    private val repository: ThermostatRepository,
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
