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
class NavigationRerouter private constructor(
    private val scope: CoroutineScope, private val simulation: Boolean,
    private val engine: NavigationEngineCore,
    private val modeMatches: () -> Boolean,
    private val adopt: (MotorcycleRoute, Location) -> Unit
) {
    constructor(scope: CoroutineScope, simulation: Boolean = false) : this(
        scope, simulation, if (simulation) NavigationEngines.simulation else NavigationEngines.real,
        { NavigationSimulator.isRunning == simulation },
        { result, current ->
            if (simulation) NavigationSimulator.adoptRoute(result)
            else {
                NavigationEngines.real.start(result, preserveSession = true)
                NavigationEngines.real.updateLocation(current)
                RealRouteStore.updateReal(result, RealRouteStore.destination)
            }
        }
    )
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
                completeSuccess(token, session, oldRoute, start, manual, result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                completeFailure(token, session, e)
            } finally {
                completeFinally(token, session)
            }
        }
        job?.start()
    }
    private fun completeSuccess(token: Long, session: Long, oldRoute: MotorcycleRoute,
        start: Location, manual: Boolean, result: MotorcycleRoute): Boolean {
                val nav = engine.state.value
                val current = latestFix
                if (!modeMatches() || !GateSafetyChecks.callbackCurrent(token, generation, session, engine.sessionId) || engine.getCurrentRoute() !== oldRoute ||
                    !nav.active || !nav.gpsReliable || !validFix(current) ||
                    (!manual && nav.status != NavigationStatus.OFF_ROUTE)) return false
                // Reject responses whose origin has become too stale while travelling.
                if (current == null || start.distanceTo(current) > 150f) {
                    throw IllegalStateException("目前位置已改變，等待重新規劃")
                }
                require(result.origin == if (simulation) NavigationRouteOrigin.SIMULATION else NavigationRouteOrigin.REAL)
                require(result.points.size >= 2 && result.distanceKm.isFinite() &&
                    result.distanceKm > 0 && result.durationSeconds.isFinite() && result.durationSeconds >= 0)
                adopt(result, current)
                observedRoute = result
                offSince = null
                failures = 0
                nextAllowed = SystemClock.elapsedRealtime() + 15000L
                _state.value = ReroutingState(false, "重新規劃成功", _state.value.successfulRequests + 1, nextAllowed)
        return true
    }
    private fun completeFailure(token: Long, session: Long, e: Exception): Boolean {
                if (!GateSafetyChecks.callbackCurrent(token, generation, session, engine.sessionId)) return false
                run {
                    failures = (failures + 1).coerceAtMost(4)
                    nextAllowed = SystemClock.elapsedRealtime() + 30000L * (1L shl (failures - 1))
                    _state.value = _state.value.copy(requesting = false,
                        message = "重新規劃失敗，保留原路線：${e.message ?: "未知錯誤"}", retryAtElapsedMs = nextAllowed)
                }
        return true
    }
    private fun completeFinally(token: Long, session: Long): Boolean {
                if (!GateSafetyChecks.callbackCurrent(token, generation, session, engine.sessionId)) return false
                run {
                    job = null
                    manualRequest = false
                    if (_state.value.requesting) _state.value = _state.value.copy(requesting = false, message = "重新規劃已取消")
                }
        return true
    }

    companion object {
        /** Isolated callback-boundary integration; never calls the network or global engines. */
        internal suspend fun runSessionIntegrationTests(): String = coroutineScope {
            val results = mutableListOf<Pair<String, Boolean>>()
            fun test(name: String, pass: Boolean) { results.add(name to pass) }
            var lateSuccess = 0; var lateFailure = 0; var lateFinally = 0
            var rejected = 0; var cancellations = 0
            val e = NavigationEngineCore(true)
            val r = NavigationRerouter(this, true, e, { true }, { route, fix ->
                e.start(route, preserveSession = true); e.updateLocation(fix)
            })
            fun route(offset: Double) = MotorcycleRoute(
                listOf(LatLng(2.0, 103.0), LatLng(2.01 + offset, 103.0)),
                1.5, 90.0, emptyList(), NavigationRouteOrigin.SIMULATION)
            val a = route(0.0); val b = route(0.01); val result = route(0.02)
            fun fix() = Location("CarWithinSimulator").apply {
                latitude = 2.0; longitude = 103.0; accuracy = 5f
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            }
            fun prepare(route: MotorcycleRoute) {
                e.start(route); val f = fix(); e.updateLocation(f); r.latestFix = f
            }
            try {
                for (kind in listOf("generation", "session", "both", "stopped")) {
                    r.reset(); prepare(a)
                    val oldToken = ++r.generation; val oldSession = e.sessionId
                    val oldFix = fix()
                    val release = CompletableDeferred<Unit>()
                    val entered = CompletableDeferred<Unit>()
                    val callback = launch(start = CoroutineStart.UNDISPATCHED) {
                        entered.complete(Unit); release.await()
                        lateSuccess++; val success = r.completeSuccess(oldToken, oldSession, a, oldFix, true, result)
                        lateFailure++; val failure = r.completeFailure(oldToken, oldSession, IllegalStateException("late"))
                        lateFinally++; val cleanup = r.completeFinally(oldToken, oldSession)
                        rejected += listOf(success, failure, cleanup).count { !it }
                        test("$kind: success rejected", !success)
                        test("$kind: failure rejected", !failure)
                        test("$kind: finally rejected", !cleanup)
                    }
                    entered.await()
                    if (kind == "generation" || kind == "both" || kind == "stopped") r.generation++
                    if (kind == "session" || kind == "both") prepare(if (kind == "session") a else b)
                    if (kind == "stopped") e.stop()
                    val marker = Job()
                    r.job = marker; r.manualRequest = true
                    r._state.value = ReroutingState(true, "new request", 7, 123L)
                    val before = r.state.value; val nav = e.state.value; val currentRoute = e.getCurrentRoute()
                    release.complete(Unit); callback.join()
                    if (callback.isCancelled) cancellations++
                    test("$kind: route and navigation unchanged", e.getCurrentRoute() === currentRoute && e.state.value === nav)
                    test("$kind: new state and job unchanged", r.state.value == before && r.job === marker && r.manualRequest)
                    r.reset(); marker.cancel()
                }
                prepare(a)
                val token = ++r.generation; val session = e.sessionId
                val f = fix(); r.latestFix = f
                test("positive: reliable fixture", e.state.value.gpsReliable)
                test("positive: success accepted", r.completeSuccess(token, session, a, f, true, result))
                test("positive: route adopted", e.getCurrentRoute() === result && r.state.value.successfulRequests == 1 && e.sessionId == session)
                val marker = Job(); r.job = marker; r.manualRequest = true
                test("positive: failure accepted", r.completeFailure(token, session, IllegalStateException("controlled")))
                test("positive: failure state updated", r.state.value.message.contains("controlled") && !r.state.value.requesting)
                test("positive: finally accepted", r.completeFinally(token, session) && r.job == null && !r.manualRequest)
                marker.cancel()
            } finally { r.reset(); e.stop() }
            test("cleanup", r.job == null && !e.state.value.active && !r.state.value.requesting)
            test("all delayed callbacks reached guards", lateSuccess == 4 && lateFailure == 4 && lateFinally == 4 && rejected == 12 && cancellations == 0)
            "Session callback integration: ${results.count { it.second }}/${results.size}\n" +
                "Late success/failure/finally: $lateSuccess/$lateFailure/$lateFinally\nGuard rejections: $rejected\nCallback cancellations: $cancellations\n" +
                results.joinToString("\n") { "${if (it.second) "PASS" else "FAIL"}: ${it.first}" }
        }
    }
}
