package com.cfmoto.carwithin

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Preview-only state producer. Owner must start/stop/close on the main thread.
 * No Activity, View, vehicle commands, GPS requests or projection session is owned here.
 */
class InstrumentStateSynchronizer(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controller = InstrumentRenderController()
    private val maps = InstrumentBackgroundMap(app, controller)
    private var sessionId = -1L
    private fun sessionValid() = NavigationSimulator.isRunning && sessionId == NavigationEngines.simulation.sessionId
    private var fault = InstrumentFault.NONE
    fun setFault(value: InstrumentFault) {
        checkMain()
        if (closed || !sessionValid() || fault == value) return
        fault = value
        controller.freezePublishing(value == InstrumentFault.FRAME)
        maps.setFault(value)
    }
    private var mapJob: Job? = null
    val diagnostics = controller.diagnostics
    private val _snapshot = MutableStateFlow<InstrumentNavigationState?>(null)
    val snapshot = _snapshot.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private var job: Job? = null
    private var closed = false

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())

    fun start(fps: Int = 2) {
        checkMain()
        check(!closed)
        require(fps in 1..10)
        if (job?.isActive == true) return
        check(NavigationSimulator.isRunning)
        sessionId = NavigationEngines.simulation.sessionId
        InstrumentPreferences.initialize(app)
        controller.start(fps)
        mapJob = scope.launch {
            while (isActive && sessionValid()) {
                try { maps.tick(_snapshot.value) } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    maps.reset()
                }
                delay(50L)
            }
        }
        job = scope.launch {
            while (isActive && sessionValid()) {
                try {
                    if (fault == InstrumentFault.STATE) { delay(250L); continue }
                    val value = buildSnapshot()
                    controller.submitState(value)
                    _snapshot.value = value
                    _error.value = null
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // Fail closed: discard any previously published frame.
                    maps.reset()
                    controller.invalidateState()
                    _snapshot.value = null
                    _error.value = e.message ?: e.javaClass.simpleName
                }
                delay(250L)
            }
        }
    }

    private fun buildSnapshot(): InstrumentNavigationState {
        val settings = InstrumentPreferences.state.value
        val profile = settings.profile.copy(id = "preview_${settings.profile.id}", previewOnly = true)
        val now = SystemClock.elapsedRealtime()
        // Simulator and service updates run on Main; no suspension between these reads.
        val sim = NavigationSimulator.state.value
        val route = if (sim.running) NavigationEngines.simulation.getCurrentRoute() else null
        val accepted = sim.running && route != null
        val raw = if (accepted) NavigationEngines.simulation.state.value else NavigationState()
        val fix = if (accepted) NavigationSimulator.location.value else null
        val age = fix?.let { now - it.elapsedRealtimeNanos / 1_000_000L }
        val fresh = age != null && age in 0L..3000L
        val nav = if (raw.active && !fresh) raw.copy(
            status = NavigationStatus.WAITING_GPS, gpsReliable = false, speedKmh = 0.0
        ) else raw
        val reroute = NavigationSimulator.rerouting.value
        // Unknown vehicle signals are intentional. Simulated GPS speed is not vehicle telemetry.
        return InstrumentStateFactory.build(
            profile = profile,
            mode = TelemetryMode.PREVIEW,
            telemetry = VehicleTelemetry(profile.id),
            navigation = nav,
            route = route,
            routeSource = if (accepted) InstrumentRouteSource.SIMULATION else InstrumentRouteSource.UNKNOWN,
            nowElapsedMs = now,
            nowWallMillis = System.currentTimeMillis(),
            theme = settings.theme,
            autoNight = settings.resolveNight(app),
            media = null,
            rerouting = accepted && reroute.requesting,
            rerouteFailed = accepted && reroute.message.startsWith("重新規劃失敗")
        )
    }

    /** Main-thread consumer owns the returned bitmap. Never use for vehicle output. */
    fun copyLatestFrame(): android.graphics.Bitmap? {
        checkMain()
        if (!sessionValid()) return null
        val current = _snapshot.value ?: return null
        if ((current.routeSource == InstrumentRouteSource.SIMULATION) != NavigationSimulator.isRunning) return null
        return controller.copyLatestFrame()
    }

    fun hasFreshFrame(): Boolean = sessionValid() && controller.hasFreshFrame()
    fun workerAlive(): Boolean = sessionValid() && controller.workerAlive() && job?.isActive == true && mapJob?.isActive == true

    fun powerSample(requested: Boolean, held: Boolean) { checkMain(); controller.powerSample(requested, held) }

    fun screenChanged(off: Boolean) { checkMain(); controller.screenChanged(off) }

    fun stop() {
        checkMain()
        sessionId = -1L
        fault = InstrumentFault.NONE
        controller.freezePublishing(false)
        maps.setFault(InstrumentFault.NONE)
        mapJob?.cancel(); mapJob = null
        maps.reset()
        job?.cancel()
        job = null
        controller.stop()
        _snapshot.value = null
        _error.value = null
    }

    override fun close() {
        checkMain()
        if (closed) return
        stop()
        closed = true
        scope.cancel()
        maps.close()
        controller.close()
    }
}
