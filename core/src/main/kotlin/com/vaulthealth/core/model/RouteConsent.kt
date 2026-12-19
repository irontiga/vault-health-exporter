package com.vaulthealth.core.model

import java.time.Instant

/** A consent result belongs only to the exercise that launched the system dialog. */
fun HealthRecord.withConsentedRoute(requestedId: String, returned: Route): HealthRecord? {
    if (type != RecordType.EXERCISE || requestedId.isBlank() || id != requestedId) return null
    if (returned.state != RouteState.AVAILABLE || returned.points.isEmpty()) return null
    val start = Instant.parse(startTime)
    val end = Instant.parse(endTime ?: return null)
    if (returned.points.any { Instant.parse(it.t) !in start..end }) return null
    return copy(route = returned)
}
