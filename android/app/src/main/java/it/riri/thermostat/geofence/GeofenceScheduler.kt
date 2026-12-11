package it.riri.thermostat.geofence

/** Abstraction over the Play Services geofencing/location APIs so view models can be unit-tested. */
interface GeofenceScheduler {
    /** Replaces any registered geofences with the two home geofences. */
    suspend fun register(params: GeofenceParams): Result<Unit>

    suspend fun unregister(): Result<Unit>

    /** Current device position (requires foreground location permission). */
    suspend fun currentLocation(): Result<HomePoint>
}
