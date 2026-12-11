package it.riri.thermostat.geofence

import it.riri.thermostat.data.ApiErrorKind
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.graphql.type.PresenceEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeofenceLogicTest {
    @Test fun mapsTransitionsToPresenceEvents() {
        assertEquals(PresenceEvent.ENTER, mapGeofenceEvent(GeofenceZone.INNER, Transition.ENTER))
        assertEquals(PresenceEvent.EXIT, mapGeofenceEvent(GeofenceZone.OUTER, Transition.EXIT))
        assertEquals(PresenceEvent.APPROACH, mapGeofenceEvent(GeofenceZone.OUTER, Transition.ENTER))
    }

    @Test fun ignoresInnerExit() {
        assertNull(mapGeofenceEvent(GeofenceZone.INNER, Transition.EXIT))
    }

    @Test fun zoneFromRequestId() {
        assertEquals(GeofenceZone.INNER, GeofenceZone.fromRequestId("riri_inner"))
        assertEquals(GeofenceZone.OUTER, GeofenceZone.fromRequestId("riri_outer"))
        assertNull(GeofenceZone.fromRequestId("other"))
        assertNull(GeofenceZone.fromRequestId(null))
    }

    @Test fun serverHomeWinsOverLocal() {
        val local = HomePoint(1.0, 2.0)
        assertEquals(HomePoint(45.0, 9.0), resolveHome(45.0, 9.0, local))
        assertEquals(local, resolveHome(null, null, local))
        assertEquals(local, resolveHome(45.0, null, local))
        assertNull(resolveHome(null, null, null))
    }

    @Test fun permissionStepsAreSequential() {
        assertEquals(PermissionStep.REQUEST_FOREGROUND, nextPermissionStep(false, false))
        assertEquals(PermissionStep.REQUEST_FOREGROUND, nextPermissionStep(false, true))
        assertEquals(PermissionStep.SHOW_BACKGROUND_RATIONALE, nextPermissionStep(true, false))
        assertEquals(PermissionStep.READY, nextPermissionStep(true, true))
    }

    @Test fun workOutcomes() {
        assertEquals(WorkOutcome.SUCCESS, workOutcome(Result.success(Unit), 0))
        assertEquals(WorkOutcome.RETRY, workOutcome(Result.failure<Unit>(ApiException(ApiErrorKind.UNREACHABLE)), 0))
        assertEquals(WorkOutcome.RETRY, workOutcome(Result.failure<Unit>(ApiException(ApiErrorKind.SERVER)), 2))
        assertEquals(WorkOutcome.FAILURE, workOutcome(Result.failure<Unit>(ApiException(ApiErrorKind.UNAUTHORIZED)), 0))
        assertEquals(WorkOutcome.FAILURE, workOutcome(Result.failure<Unit>(ApiException(ApiErrorKind.NOT_CONFIGURED)), 0))
        assertEquals(WorkOutcome.FAILURE, workOutcome(Result.failure<Unit>(ApiException(ApiErrorKind.UNREACHABLE)), MAX_REPORT_ATTEMPTS - 1))
    }
}
