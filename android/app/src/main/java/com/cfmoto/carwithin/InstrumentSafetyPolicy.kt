package com.cfmoto.carwithin

object InstrumentSafetyPolicy {
    const val STATE_MS = 2000L
    const val FRAME_MS = 2000L
    const val MAP_MS = 5000L
    fun fresh(now: Long, at: Long, limit: Long): Boolean = at >= 0 && now >= at && now - at <= limit
    fun degraded(s: InstrumentNavigationState, nowWall: Long) = s.copy(
        clockMillis = nowWall, routeSource = InstrumentRouteSource.UNKNOWN,
        guidanceStatus = InstrumentGuidanceStatus.IDLE, primaryTurn = null, nextTurn = null,
        remainingDistanceMeters = null, etaMillis = null, position = null, bearing = null,
        positionReliable = false, routePoints = emptyList(), media = null,
        vehicle = VehicleTelemetry(s.profile.id).evaluate(s.profile, s.mode, 0L))
}
