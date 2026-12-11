package it.riri.thermostat.geofence

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class GeofenceManager(context: Context) : GeofenceScheduler {
    private val appContext = context.applicationContext
    private val geofencingClient = LocationServices.getGeofencingClient(appContext)
    private val locationClient = LocationServices.getFusedLocationProviderClient(appContext)

    // Geofencing requires a mutable PendingIntent (Play Services fills in the event extras).
    private val pendingIntent: PendingIntent = PendingIntent.getBroadcast(
        appContext,
        0,
        Intent(appContext, GeofenceBroadcastReceiver::class.java).setAction(ACTION_GEOFENCE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    @SuppressLint("MissingPermission")
    override suspend fun register(params: GeofenceParams): Result<Unit> = runCatchingTask {
        val inner = geofence(GeofenceZone.INNER, params, params.enterRadiusMeters, Geofence.GEOFENCE_TRANSITION_ENTER)
        val outer = geofence(
            GeofenceZone.OUTER,
            params,
            params.exitRadiusMeters,
            Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT,
        )
        // No initial trigger: registering while at home must not emit a spurious APPROACH.
        val request = GeofencingRequest.Builder().setInitialTrigger(0).addGeofences(listOf(inner, outer)).build()
        // addGeofences with the same request ids replaces the previous ones.
        geofencingClient.addGeofences(request, pendingIntent)
    }

    override suspend fun unregister(): Result<Unit> = runCatchingTask { geofencingClient.removeGeofences(pendingIntent) }

    @SuppressLint("MissingPermission")
    override suspend fun currentLocation(): Result<HomePoint> {
        return try {
            val token = CancellationTokenSource()
            val location = suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { token.cancel() }
                locationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, token.token)
                    .addOnSuccessListener { cont.resume(Result.success(it)) }
                    .addOnFailureListener { cont.resume(Result.failure(it)) }
            }.getOrThrow()
            if (location == null) Result.failure(IllegalStateException("No location available"))
            else Result.success(HomePoint(location.latitude, location.longitude))
        } catch (e: SecurityException) {
            Result.failure(e)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Result.failure(e)
        }
    }

    private suspend fun runCatchingTask(block: () -> Task<Void>): Result<Unit> = try {
        suspendCancellableCoroutine { cont ->
            block()
                .addOnSuccessListener { cont.resume(Result.success(Unit)) }
                .addOnFailureListener { cont.resume(Result.failure(it)) }
        }
    } catch (e: SecurityException) {
        Result.failure(e)
    }

    private fun geofence(zone: GeofenceZone, params: GeofenceParams, radius: Int, transitions: Int): Geofence =
        Geofence.Builder()
            .setRequestId(zone.requestId)
            .setCircularRegion(params.home.latitude, params.home.longitude, radius.toFloat())
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(transitions)
            .build()

    companion object {
        const val ACTION_GEOFENCE = "it.riri.thermostat.action.GEOFENCE_EVENT"
    }
}
