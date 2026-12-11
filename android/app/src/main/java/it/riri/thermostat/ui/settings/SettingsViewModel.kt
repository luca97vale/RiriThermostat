package it.riri.thermostat.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.data.SettingsStore
import it.riri.thermostat.data.ThermostatRepository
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

data class SettingsUiState(
    val loaded: Boolean = false,
    val serverUrl: String = "",
    val apiToken: String = "",
    val memberName: String = "",
    val connectionTest: ConnectionTest = ConnectionTest.Idle,
    val saved: Boolean = false,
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
}
