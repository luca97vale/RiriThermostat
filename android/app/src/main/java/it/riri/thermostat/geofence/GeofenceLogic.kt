package it.riri.thermostat.geofence

import it.riri.thermostat.data.ApiErrorKind
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.graphql.type.PresenceEvent

/** The two circular geofences around home: the inner one detects arrival, the outer one approach and exit. */
enum class GeofenceZone(val requestId: String) {
    INNER("riri_inner"),
    OUTER("riri_outer");

    companion object {
        fun fromRequestId(id: String?): GeofenceZone? = entries.firstOrNull { it.requestId == id }
    }
}

enum class Transition { ENTER, EXIT }

/** inner ENTER -> ENTER, outer EXIT -> EXIT, outer ENTER -> APPROACH; anything else is ignored. */
fun mapGeofenceEvent(zone: GeofenceZone, transition: Transition): PresenceEvent? = when (zone) {
    GeofenceZone.INNER -> if (transition == Transition.ENTER) PresenceEvent.ENTER else null
    GeofenceZone.OUTER -> if (transition == Transition.ENTER) PresenceEvent.APPROACH else PresenceEvent.EXIT
}

data class HomePoint(val latitude: Double, val longitude: Double)

/** Server coordinates win; the locally stored ones are the fallback. */
fun resolveHome(serverLatitude: Double?, serverLongitude: Double?, local: HomePoint?): HomePoint? =
    if (serverLatitude != null && serverLongitude != null) HomePoint(serverLatitude, serverLongitude) else local

/** Everything needed to register the geofences. */
data class GeofenceParams(val home: HomePoint, val enterRadiusMeters: Int, val exitRadiusMeters: Int)

enum class PermissionStep { REQUEST_FOREGROUND, SHOW_BACKGROUND_RATIONALE, READY }

/** Foreground location must be granted before background location may be requested (separately). */
fun nextPermissionStep(fineGranted: Boolean, backgroundGranted: Boolean): PermissionStep = when {
    !fineGranted -> PermissionStep.REQUEST_FOREGROUND
    !backgroundGranted -> PermissionStep.SHOW_BACKGROUND_RATIONALE
    else -> PermissionStep.READY
}

enum class WorkOutcome { SUCCESS, RETRY, FAILURE }

const val MAX_REPORT_ATTEMPTS = 8

/** Network failures retry (with backoff, bounded); a missing configuration or bad token does not. */
fun workOutcome(result: Result<*>, runAttempt: Int): WorkOutcome {
    val error = result.exceptionOrNull() ?: return WorkOutcome.SUCCESS
    return when ((error as? ApiException)?.kind) {
        ApiErrorKind.NOT_CONFIGURED, ApiErrorKind.UNAUTHORIZED -> WorkOutcome.FAILURE
        else -> if (runAttempt + 1 >= MAX_REPORT_ATTEMPTS) WorkOutcome.FAILURE else WorkOutcome.RETRY
    }
}
