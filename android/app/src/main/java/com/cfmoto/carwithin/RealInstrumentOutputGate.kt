package com.cfmoto.carwithin

import android.os.Looper
import android.os.SystemClock

/** Preflight only. No encoder, bitmap acceptance, or vehicle connection.
 * Main-thread capture and validation; never accepts caller-supplied navigation state.
 */
internal object RealInstrumentOutputGate {
    enum class Rejection { WRONG_THREAD, SERVICE_STOPPED, SIMULATION_ACTIVE, NO_SESSION,
        ROUTE_MISMATCH, EXPIRED, SESSION_CHANGED, STATE_CHANGED }

    sealed class Result {
        data class Accepted(val ticket: Ticket) : Result()
        data class Rejected(val reason: Rejection) : Result()
    }

    class Ticket private constructor(
        val sessionId: Long,
        val capturedAtMs: Long,
        internal val route: MotorcycleRoute,
        internal val navigation: NavigationState,
        val state: InstrumentNavigationState
    ) {
        companion object {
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
                val now = SystemClock.elapsedRealtime()
                val fix = NavigationService.location.value
                val fresh = fix != null && fix.provider == android.location.LocationManager.GPS_PROVIDER &&
                    !fix.isFromMockProvider && fix.hasAccuracy() && fix.accuracy.isFinite() &&
                    fix.accuracy in 0f..50f && InstrumentSafetyPolicy.fresh(now, fix.elapsedRealtimeNanos / 1000000L, 3000L)
                val safeNav = if (fresh && nav.gpsReliable) nav else nav.copy(
                    status = NavigationStatus.WAITING_GPS, gpsReliable = false,
                    currentPosition = null, matchedPosition = null, bearing = null)
                val profile = VehicleProfiles.CFMOTO_450CL_C
                val reroute = NavigationService.rerouting.value
                val state = InstrumentStateFactory.build(profile, TelemetryMode.REAL,
                    VehicleTelemetry(profile.id), safeNav, route, InstrumentRouteSource.REAL,
                    now, System.currentTimeMillis(), rerouting = reroute.requesting,
                    rerouteFailed = reroute.retryAtElapsedMs > now)
                val ticket = Ticket(session, now, route, nav, state)
                return validate(ticket)?.let { Result.Rejected(it) } ?: Result.Accepted(ticket)
            }
        }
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
        if (engine.sessionId != ticket.sessionId) return Rejection.SESSION_CHANGED
        if (!InstrumentSafetyPolicy.fresh(SystemClock.elapsedRealtime(), ticket.capturedAtMs,
                InstrumentSafetyPolicy.STATE_MS)) return Rejection.EXPIRED
        if (engine.getCurrentRoute() !== ticket.route || RealRouteStore.route !== ticket.route)
            return Rejection.ROUTE_MISMATCH
        if (engine.state.value !== ticket.navigation) return Rejection.STATE_CHANGED
        return null
    }
}
