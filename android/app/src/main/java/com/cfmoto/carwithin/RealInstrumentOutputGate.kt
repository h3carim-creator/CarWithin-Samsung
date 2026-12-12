package com.cfmoto.carwithin

import android.os.Looper
import android.os.SystemClock

/** Preflight only. No encoder, bitmap acceptance, or vehicle connection.
 * Main-thread capture and validation; never accepts caller-supplied navigation state.
 */
internal object RealInstrumentOutputGate {
    enum class Rejection { WRONG_THREAD, SERVICE_STOPPED, SIMULATION_ACTIVE, NO_SESSION,
        ROUTE_MISMATCH, EXPIRED, SESSION_CHANGED, STATE_CHANGED,
        GPS_CHANGED, ROUTE_SOURCE_INVALID, REROUTE_CHANGED }

    sealed class Result {
        data class Accepted(val ticket: Ticket) : Result()
        data class Rejected(val reason: Rejection) : Result()
    }

    class Ticket private constructor(
        val sessionId: Long,
        val capturedAtMs: Long,
        internal val route: MotorcycleRoute,
        internal val navigation: NavigationState,
        internal val gps: GpsStamp,
        internal val reroute: ReroutingState,
        internal val retryPending: Boolean,
        val state: InstrumentNavigationState
    ) {
        companion object {
            internal fun sessionChecks(): List<GateSafetyChecks.Check> {
                check(Looper.myLooper() == Looper.getMainLooper())
                val engine = NavigationEngineCore(false)
                val route = MotorcycleRoute(listOf(org.maplibre.android.geometry.LatLng(1.0, 103.0), org.maplibre.android.geometry.LatLng(1.01, 103.0)), 1.1, 120.0, emptyList(), NavigationRouteOrigin.REAL)
                val now = 10000L
                val gps = GpsStamp(null, false, null, null, null)
                val reroute = ReroutingState()
                try {
                    engine.start(route)
                    val nav = engine.state.value
                    val profile = VehicleProfiles.CFMOTO_450CL_C
                    val state = InstrumentStateFactory.build(profile, TelemetryMode.REAL, VehicleTelemetry(profile.id), nav, route, InstrumentRouteSource.REAL, now, now)
                    val ticket = Ticket(engine.sessionId, now, route, nav, gps, reroute, false, state)
                    val current = validateSnapshot(ticket, engine, route, gps, reroute, now) == null
                    engine.stop()
                    engine.start(route)
                    val changed = validateSnapshot(ticket, engine, route, gps, reroute, now + 1) == Rejection.SESSION_CHANGED
                    val expired = validateSnapshot(ticket, engine, route, gps, reroute, now + 2001) == Rejection.SESSION_CHANGED
                    return listOf(GateSafetyChecks.Check("Current isolated ticket valid", current), GateSafetyChecks.Check("Old ticket after same-route restart", changed), GateSafetyChecks.Check("Session rejection precedes expiry", expired))
                } finally { engine.stop() }
            }
            internal fun capture(): Result {
                if (Looper.myLooper() != Looper.getMainLooper()) return Result.Rejected(Rejection.WRONG_THREAD)
                if (!NavigationService.running.value) return Result.Rejected(Rejection.SERVICE_STOPPED)
                if (NavigationSimulator.isRunning) return Result.Rejected(Rejection.SIMULATION_ACTIVE)
                val engine = NavigationEngines.real
                val session = engine.sessionId
                val nav = engine.state.value
                if (session <= 0 || !nav.active || nav.arrived) return Result.Rejected(Rejection.NO_SESSION)
                val route = engine.getCurrentRoute()
                if (route == null || route !== RealRouteStore.route) return Result.Rejected(Rejection.ROUTE_MISMATCH)
                if (route.origin != NavigationRouteOrigin.REAL) return Result.Rejected(Rejection.ROUTE_SOURCE_INVALID)
                val fix = NavigationService.location.value?.let { android.location.Location(it) }
                val nowNanos = SystemClock.elapsedRealtimeNanos()
                val now = nowNanos / GpsTimePolicy.NS_PER_MS
                val gps = gpsStamp(fix, nowNanos)
                val fresh = gps.fresh
                val safeNav = if (fresh && nav.gpsReliable) nav else nav.copy(
                    status = NavigationStatus.WAITING_GPS, gpsReliable = false,
                    currentPosition = null, matchedPosition = null, bearing = null)
                val profile = VehicleProfiles.CFMOTO_450CL_C
                val reroute = NavigationService.currentRealRerouting() ?: return Result.Rejected(Rejection.SERVICE_STOPPED)
                val state = InstrumentStateFactory.build(profile, TelemetryMode.REAL,
                    VehicleTelemetry(profile.id), safeNav, route, InstrumentRouteSource.REAL,
                    now, System.currentTimeMillis(), rerouting = reroute.requesting,
                    rerouteFailed = reroute.message.startsWith("重新規劃失敗") && reroute.retryAtElapsedMs > now)
                val ticket = Ticket(session, now, route, nav, gps, reroute, reroute.retryAtElapsedMs > now, state)
                return validate(ticket)?.let { Result.Rejected(it) } ?: Result.Accepted(ticket)
            }
        }
    }

    internal data class GpsStamp(val nanos: Long?, val fresh: Boolean, val latitude: Double?, val longitude: Double?, val accuracy: Float?)

    private fun gpsStamp(fix: android.location.Location?, nowNanos: Long): GpsStamp {
        val fresh = fix != null && fix.provider == android.location.LocationManager.GPS_PROVIDER &&
            !fix.isFromMockProvider && fix.hasAccuracy() && fix.accuracy.isFinite() &&
            fix.accuracy in 0f..50f && fix.latitude in -90.0..90.0 && fix.longitude in -180.0..180.0 &&
            GpsTimePolicy.fresh(nowNanos, fix.elapsedRealtimeNanos, GpsTimePolicy.GUIDANCE_NS)
        return GpsStamp(fix?.elapsedRealtimeNanos, fresh, fix?.latitude, fix?.longitude, fix?.accuracy)
    }

    fun capture(): Result = Ticket.capture()

    /** Revalidate immediately before future consumption. Null means preflight passed,
     * NOT permission to transmit a bitmap. State changes require a new capture.
     */
    fun validate(ticket: Ticket): Rejection? {
        if (Looper.myLooper() != Looper.getMainLooper()) return Rejection.WRONG_THREAD
        if (!NavigationService.running.value) return Rejection.SERVICE_STOPPED
        if (NavigationSimulator.isRunning) return Rejection.SIMULATION_ACTIVE
        val engine = NavigationEngines.real
        val fix = NavigationService.location.value?.let { android.location.Location(it) }
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val now = nowNanos / GpsTimePolicy.NS_PER_MS
        val reroute = NavigationService.currentRealRerouting() ?: return Rejection.SERVICE_STOPPED
        return validateSnapshot(ticket, engine, RealRouteStore.route, gpsStamp(fix, nowNanos), reroute, now)
    }

    private fun validateSnapshot(ticket: Ticket, engine: NavigationEngineCore, storedRoute: MotorcycleRoute?, gps: GpsStamp, reroute: ReroutingState, now: Long): Rejection? {
        val facts = GateSafetyChecks.Facts(
            sessionMatches = engine.sessionId == ticket.sessionId,
            fresh = GateSafetyChecks.fresh(now, ticket.capturedAtMs, InstrumentSafetyPolicy.STATE_MS),
            routeMatches = engine.getCurrentRoute() === ticket.route && storedRoute === ticket.route,
            realOrigin = ticket.route.origin == NavigationRouteOrigin.REAL,
            gpsMatches = gps == ticket.gps,
            rerouteMatches = reroute == ticket.reroute && (reroute.retryAtElapsedMs > now) == ticket.retryPending,
            stateMatches = engine.state.value === ticket.navigation)
        return GateSafetyChecks.validate(facts)?.let { Rejection.valueOf(it.name) }
    }
}
