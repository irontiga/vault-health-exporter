package com.vaulthealth.core.model

import com.vaulthealth.core.checksum.ContentHash
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RouteConsentTest {
    private val start = "2026-01-01T01:00:00Z"
    private val end = "2026-01-01T01:10:00Z"
    private val exercise = HealthRecord(
        id = "workout", type = RecordType.EXERCISE, sourcePackage = "test.watch",
        startTime = start, endTime = end, route = Route(RouteState.CONSENT_REQUIRED),
    )
    private val path = Route(RouteState.AVAILABLE, listOf(
        RoutePoint(start, 1.0, 2.0, 5.0), RoutePoint("2026-01-01T01:00:01.123Z", 1.1, 2.1),
    ))

    @Test fun onlyAttachesReturnedPointsToTheRequestedExercise() {
        assertEquals(exercise.copy(route = path), exercise.withConsentedRoute("workout", path))
        assertNull(exercise.withConsentedRoute("another", path))
        assertNull(exercise.copy(type = RecordType.STEPS).withConsentedRoute("workout", path))
    }

    @Test fun rejectsUnavailableEmptyAndOutOfSessionResults() {
        assertNull(exercise.withConsentedRoute("workout", Route(RouteState.NO_DATA)))
        assertNull(exercise.withConsentedRoute("workout", Route(RouteState.AVAILABLE)))
        val late = path.points.first().copy(t = "2026-01-01T01:10:01Z")
        assertNull(exercise.withConsentedRoute("workout", path.copy(points = listOf(late))))
    }

    @Test fun preservesPrecisionAndDeduplicatesRepeatedApprovals() {
        val first = exercise.withConsentedRoute("workout", path)!!
        val repeat = exercise.withConsentedRoute("workout", path)!!
        assertEquals(path.points, first.route!!.points)
        assertEquals(ContentHash.ofRecords(listOf(first)), ContentHash.ofRecords(listOf(repeat)))
        assertNotEquals(ContentHash.ofRecords(listOf(first)), ContentHash.ofRecords(listOf(exercise)))
    }
}
