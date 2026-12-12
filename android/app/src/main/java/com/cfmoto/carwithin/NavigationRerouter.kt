package com.cfmoto.carwithin

import android.location.Location
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.maplibre.android.geometry.LatLng

data class ReroutingState(
    val requesting: Boolean = false,
    val message: String = "",
    val successfulRequests: Int = 0,
    val retryAtElapsedMs: Long = 0L
)

/** All public calls must run on the main thread. The service owns this controller. */
class NavigationRerouter(private val scope: CoroutineScope, private val simulation: Boolean = false) {
    private val engine = if (simulation) NavigationEngines.simulation else NavigationEngines.real
    private val _state = MutableStateFlow(ReroutingState())
    val state = _state.asStateFlow()
    private var job: Job? = null
    private var manualRequest = false
    private var generation = 0L
    private var observedSession = -1L
    private var observedRoute: MotorcycleRoute? = null
    private var offSince: Long? = null
    private var nextAllowed = 0L
    private var failures = 0
    private var latestFix: Location? = null
    private var target: LatLng? = null

    fun destinationFor(route: MotorcycleRoute): LatLng =
        if (observedRoute === route) target ?: route.points.last() else route.points.last()

    fun reset() {
        generation++
        job?.cancel()
        job = null
        manualRequest = false
        observedSession = -1L
        observedRoute = null
        offSince = null
        nextAllowed = 0L
        failures = 0
        latestFix = null
        target = null
        _state.value = ReroutingState()
    }

    private fun validFix(fix: Location?): Boolean {
        if (fix == null || !fix.hasAccuracy()) return false
        if (simulation != (fix.provider == "CarWithinSimulator")) return false
        if (!simulation && fix.isFromMockProvider) return false
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        return GpsTimePolicy.fresh(nowNanos, fix.elapsedRealtimeNanos, GpsTimePolicy.GUIDANCE_NS) &&
            fix.accuracy.isFinite() && fix.accuracy in 0f..30f &&
            fix.latitude in -90.0..90.0 && fix.longitude in -180.0..180.0
    }

    /** Call after the engine processes a real fix, and on GPS loss / watchdog ticks. */
    fun tick(fix: Location?, destination: LatLng?, enabled: Boolean) {
        val route = engine.getCurrentRoute()
        val nav = engine.state.value
        if (!enabled || !nav.active || route == null || destination == null) {
            reset()
            return
        }
        if (observedSession != engine.sessionId || observedRoute !== route || target != destination) {
            reset()
            observedSession = engine.sessionId
            observedRoute = route
            target = destination
        }
        latestFix = fix?.let { Location(it) }
        val now = SystemClock.elapsedRealtime()
        if (!validFix(latestFix) || !nav.gpsReliable ||
            (nav.status != NavigationStatus.OFF_ROUTE && !manualRequest)) {
            offSince = null
            if (job != null) {
                generation++
                job?.cancel()
                job = null
                manualRequest = false
                _state.value = _state.value.copy(requesting = false, message = "重新規劃已取消")
            }
            return
        }
        if (nav.status != NavigationStatus.OFF_ROUTE) {
            offSince = null
            return
        }
        val since = offSince ?: now.also { offSince = it }
        if (now - since >= 5000L && now >= nextAllowed && job == null) {
            request(route, destination, false)
        }
    }

    /** Manual retry still respects cooldown and valid real GPS. */
    fun requestManual(): Boolean {
        val route = observedRoute ?: return false
        val destination = target ?: return false
        if (observedSession != engine.sessionId || NavigationSimulator.isRunning != simulation || engine.getCurrentRoute() !== route ||
            !engine.state.value.active || !engine.state.value.gpsReliable || !validFix(latestFix) ||
            job != null || SystemClock.elapsedRealtime() < nextAllowed) return false
        request(route, destination, true)
        return true
    }

    private fun request(oldRoute: MotorcycleRoute, destination: LatLng, manual: Boolean) {
        val start = latestFix?.let { Location(it) } ?: return
        manualRequest = manual
        val session = engine.sessionId
        val token = ++generation
        nextAllowed = SystemClock.elapsedRealtime() + 15000L
        _state.value = _state.value.copy(requesting = true, message = "正在重新規劃路線…", retryAtElapsedMs = nextAllowed)
        job = scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
            try {
                val result = if (simulation && NavigationSimulator.state.value.rerouteMode != SimulatorRerouteMode.ONLINE) {
                    delay(1200L)
                    check(NavigationSimulator.state.value.rerouteMode != SimulatorRerouteMode.FAILURE) { "模擬網路失敗" }
                    NavigationSimulator.localReroute(start, oldRoute)
                } else ValhallaRouting.calculateRoute(start.latitude, start.longitude,
                    destination.latitude, destination.longitude,
                    if (simulation) NavigationRouteOrigin.SIMULATION else NavigationRouteOrigin.REAL)
                ensureActive()
                val nav = engine.state.value
                val current = latestFix
                if (NavigationSimulator.isRunning != simulation || !GateSafetyChecks.callbackCurrent(token, generation, session, engine.sessionId) || engine.getCurrentRoute() !== oldRoute ||
                    !nav.active || !nav.gpsReliable || !validFix(current) ||
                    (!manual && nav.status != NavigationStatus.OFF_ROUTE)) return@launch
                // Reject responses whose origin has become too stale while travelling.
                if (current == null || start.distanceTo(current) > 150f) {
                    throw IllegalStateException("目前位置已改變，等待重新規劃")
                }
                require(result.origin == if (simulation) NavigationRouteOrigin.SIMULATION else NavigationRouteOrigin.REAL)
                require(result.points.size >= 2 && result.distanceKm.isFinite() &&
                    result.distanceKm > 0 && result.durationSeconds.isFinite() && result.durationSeconds >= 0)
                if (simulation) NavigationSimulator.adoptRoute(result)
                else {
                    engine.start(result, preserveSession = true)
                    engine.updateLocation(current)
                    RealRouteStore.updateReal(result, RealRouteStore.destination)
                }
                observedRoute = result
                offSince = null
                failures = 0
                nextAllowed = SystemClock.elapsedRealtime() + 15000L
                _state.value = ReroutingState(false, "重新規劃成功", _state.value.successfulRequests + 1, nextAllowed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (GateSafetyChecks.callbackCurrent(token, generation, session, engine.sessionId)) {
                    failures = (failures + 1).coerceAtMost(4)
                    nextAllowed = SystemClock.elapsedRealtime() + 30000L * (1L shl (failures - 1))
                    _state.value = _state.value.copy(requesting = false,
                        message = "重新規劃失敗，保留原路線：${e.message ?: "未知錯誤"}", retryAtElapsedMs = nextAllowed)
                }
            } finally {
                if (GateSafetyChecks.callbackCurrent(token, generation, session, engine.sessionId)) {
                    job = null
                    manualRequest = false
                    if (_state.value.requesting) _state.value = _state.value.copy(requesting = false, message = "重新規劃已取消")
                }
            }
        }
        job?.start()
    }
}
