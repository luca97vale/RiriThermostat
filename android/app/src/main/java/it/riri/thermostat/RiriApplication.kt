package it.riri.thermostat

import android.app.Application
import it.riri.thermostat.data.ApolloProvider
import it.riri.thermostat.data.ApolloThermostatRepository
import it.riri.thermostat.data.SettingsStore
import it.riri.thermostat.data.ThermostatRepository
import it.riri.thermostat.geofence.GeofenceManager

/** Manual dependency container (single module, no DI framework). */
class AppContainer(application: Application) {
    val geofenceManager = GeofenceManager(application)
    val settingsStore = SettingsStore(application)
    private val apolloProvider = ApolloProvider(settingsStore)
    val repository: ThermostatRepository = ApolloThermostatRepository(apolloProvider)
}

class RiriApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
