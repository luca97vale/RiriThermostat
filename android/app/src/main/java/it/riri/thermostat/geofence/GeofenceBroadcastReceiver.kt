package it.riri.thermostat.geofence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent

class GeofenceBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) return
        val transition = when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> Transition.ENTER
            Geofence.GEOFENCE_TRANSITION_EXIT -> Transition.EXIT
            else -> return
        }
        event.triggeringGeofences.orEmpty()
            .mapNotNull { GeofenceZone.fromRequestId(it.requestId) }
            .mapNotNull { mapGeofenceEvent(it, transition) }
            .distinct()
            .forEach { PresenceWorker.enqueue(context.applicationContext, it) }
    }
}
