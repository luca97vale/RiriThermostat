package it.riri.thermostat.geofence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import it.riri.thermostat.RiriApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Geofences do not survive a reboot or an app update: register them again when enabled. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val container = (context.applicationContext as RiriApplication).container
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val config = container.settingsStore.config.first()
                val lat = config.geofenceLatitude
                val lon = config.geofenceLongitude
                val enter = config.geofenceEnterRadius
                val exit = config.geofenceExitRadius
                if (config.geofenceEnabled && lat != null && lon != null && enter != null && exit != null) {
                    container.geofenceManager.register(GeofenceParams(HomePoint(lat, lon), enter, exit))
                }
            } finally {
                pending.finish()
            }
        }
    }
}
