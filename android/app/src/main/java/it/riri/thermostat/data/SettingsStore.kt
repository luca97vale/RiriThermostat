package it.riri.thermostat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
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
    /** Home position set locally ("Usa posizione attuale come casa"); used when the server has none. */
    val localHomeLatitude: Double? = null,
    val localHomeLongitude: Double? = null,
    /** Home position and radii the geofences were last registered with (re-used after boot). */
    val geofenceLatitude: Double? = null,
    val geofenceLongitude: Double? = null,
    val geofenceEnterRadius: Int? = null,
    val geofenceExitRadius: Int? = null,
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
                localHomeLatitude = prefs[LOCAL_LAT],
                localHomeLongitude = prefs[LOCAL_LON],
                geofenceLatitude = prefs[GEO_LAT],
                geofenceLongitude = prefs[GEO_LON],
                geofenceEnterRadius = prefs[GEO_ENTER],
                geofenceExitRadius = prefs[GEO_EXIT],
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

    suspend fun setLocalHome(latitude: Double, longitude: Double) {
        dataStore.edit {
            it[LOCAL_LAT] = latitude
            it[LOCAL_LON] = longitude
        }
    }

    /** Persists the parameters the geofences are registered with (needed to re-register after boot). */
    suspend fun setGeofenceParams(latitude: Double, longitude: Double, enterRadius: Int, exitRadius: Int) {
        dataStore.edit {
            it[GEO_LAT] = latitude
            it[GEO_LON] = longitude
            it[GEO_ENTER] = enterRadius
            it[GEO_EXIT] = exitRadius
        }
    }

    private companion object {
        val SERVER_URL = stringPreferencesKey("serverUrl")
        val API_TOKEN = stringPreferencesKey("apiToken")
        val MEMBER_NAME = stringPreferencesKey("memberName")
        val GEOFENCE_ENABLED = booleanPreferencesKey("geofenceEnabled")
        val LOCAL_LAT = doublePreferencesKey("localHomeLatitude")
        val LOCAL_LON = doublePreferencesKey("localHomeLongitude")
        val GEO_LAT = doublePreferencesKey("geofenceLatitude")
        val GEO_LON = doublePreferencesKey("geofenceLongitude")
        val GEO_ENTER = intPreferencesKey("geofenceEnterRadius")
        val GEO_EXIT = intPreferencesKey("geofenceExitRadius")
    }
}
