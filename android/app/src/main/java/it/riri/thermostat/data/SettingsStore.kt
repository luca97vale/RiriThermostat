package it.riri.thermostat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

data class AppConfig(
    val serverUrl: String = "",
    val apiToken: String = "",
    val memberName: String = "",
    val geofenceEnabled: Boolean = false,
) {
    val isConfigured: Boolean get() = serverUrl.isNotBlank()
}

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "riri_settings")

class SettingsStore(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.settingsDataStore)

    val config: Flow<AppConfig> = dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { prefs ->
            AppConfig(
                serverUrl = prefs[SERVER_URL].orEmpty(),
                apiToken = prefs[API_TOKEN].orEmpty(),
                memberName = prefs[MEMBER_NAME].orEmpty(),
                geofenceEnabled = prefs[GEOFENCE_ENABLED] ?: false,
            )
        }

    suspend fun setConnection(serverUrl: String, apiToken: String) {
        dataStore.edit {
            it[SERVER_URL] = serverUrl.trim()
            it[API_TOKEN] = apiToken.trim()
        }
    }

    suspend fun setMemberName(name: String) {
        dataStore.edit { it[MEMBER_NAME] = name.trim() }
    }

    suspend fun setGeofenceEnabled(enabled: Boolean) {
        dataStore.edit { it[GEOFENCE_ENABLED] = enabled }
    }

    private companion object {
        val SERVER_URL = stringPreferencesKey("serverUrl")
        val API_TOKEN = stringPreferencesKey("apiToken")
        val MEMBER_NAME = stringPreferencesKey("memberName")
        val GEOFENCE_ENABLED = booleanPreferencesKey("geofenceEnabled")
    }
}
