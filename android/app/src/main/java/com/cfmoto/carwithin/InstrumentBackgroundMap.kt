package com.cfmoto.carwithin

import android.content.Context
import android.os.SystemClock

/** Main-thread, preview-only map producer. No Activity or View ownership. */
class InstrumentBackgroundMap(context: Context, private val controller: InstrumentRenderController) : AutoCloseable {
    private val renderer = InstrumentMapRenderer(context.applicationContext)
    private data class Key(val profile: VehicleProfile, val route: List<InstrumentPosition>, val night: Boolean, val expanded: Boolean, val reliable: Boolean, val guidance: InstrumentGuidanceStatus)
    private var key: Key? = null
    private var generation = 0L
    private var lastPosition: InstrumentPosition? = null
    private var camera = BackgroundCameraPolicy()
    private var capturedAt = -1L
    private var closed = false
    private var fault = InstrumentFault.NONE
    fun setFault(value: InstrumentFault) {
        if (fault == value) return
        fault = value; generation++; renderer.cancel()
    }
    fun tick(s: InstrumentNavigationState?) {
        if (closed) return
        if (s == null || !s.previewOnly || s.routeSource != InstrumentRouteSource.SIMULATION || !NavigationSimulator.isRunning) {
            if (key != null) reset()
            return
        }
        val next = Key(s.profile, s.routePoints, s.night, s.expandMap, s.positionReliable, s.guidanceStatus)
        if (key != next) {
            renderer.cancel(); generation++; controller.submitMap(null); capturedAt = -1L
            if (key?.route != next.route || key?.profile != next.profile) { lastPosition = null; camera = BackgroundCameraPolicy() }
            key = next
        }
        val now = SystemClock.elapsedRealtime()
        if (capturedAt >= 0 && now - capturedAt > 5000L) { controller.recordMapExpiry(); controller.submitMap(null); capturedAt = -1L }
        if (fault == InstrumentFault.MAP) return
        if (s.positionReliable) lastPosition = s.position
        val position = lastPosition ?: return
        if (position.latitude !in -85.0..85.0 || position.longitude !in -180.0..180.0) return
        val speed = NavigationEngines.simulation.state.value.speedKmh
        camera.update(s, speed, s.bearing?.toDouble() ?: camera.bearing, now)
        val session = NavigationEngines.simulation.sessionId
        val token = generation
        val request = InstrumentMapRenderer.Request(position.latitude, position.longitude,
            zoom = camera.zoom, bearing = camera.bearing, expanded = s.expandMap,
            route = s.routePoints, position = position, positionReliable = s.positionReliable,
            heading = s.bearing, night = s.night, performance = InstrumentPreferences.state.value.mapPerformance)
        renderer.render(request, fault = fault) { result ->
            if (result is InstrumentMapRenderer.Result.Ready) {
                try {
                    if (!closed && token == generation && session == NavigationEngines.simulation.sessionId && key == next && NavigationSimulator.isRunning &&
                        SystemClock.elapsedRealtime() - result.capturedAtMs in 0L..5000L) {
                        controller.recordMapResult(result.renderDurationMs)
                        controller.submitMap(result.bitmap, result.capturedAtMs, if (fault == InstrumentFault.INCOMPATIBLE) s.copy(night = !s.night) else s)
                        capturedAt = result.capturedAtMs
                    } else if (!closed && token == generation && session == NavigationEngines.simulation.sessionId && key == next && NavigationSimulator.isRunning) {
                        controller.recordMapResult(result.renderDurationMs, rejected = true)
                    }
                } finally { result.bitmap.recycle() }
            } else if (result is InstrumentMapRenderer.Result.Failed && !closed && token == generation && session == NavigationEngines.simulation.sessionId && key == next && NavigationSimulator.isRunning) {
                controller.recordMapResult(null, failure = result.message)
            }
        }
    }
    fun reset() {
        generation++; renderer.cancel(); key = null; lastPosition = null; capturedAt = -1L
        camera = BackgroundCameraPolicy(); controller.submitMap(null)
    }
    override fun close() { if (!closed) { reset(); closed = true; renderer.close() } }
}
private class BackgroundCameraPolicy {
    var zoom = 16.0
        private set
    var bearing = 0.0
        private set
    private var initialized = false
    private var pending = 16.0
    private var pendingSince = 0L
    private var lastUpdate = 0L
    fun update(s: InstrumentNavigationState, speed: Double, heading: Double, now: Long) {
        if (!s.positionReliable) return
        val d = s.primaryTurn?.distanceMeters
        val v = speed.takeIf { it.isFinite() && it >= 0 } ?: 0.0
        val target = when {
            s.guidanceStatus == InstrumentGuidanceStatus.OFF_ROUTE || s.guidanceStatus == InstrumentGuidanceStatus.REROUTING || s.guidanceStatus == InstrumentGuidanceStatus.REROUTE_FAILED -> 15.5
            d != null && d < 100 -> 18.0
            d != null && d < 300 -> 17.0
            v >= 90 -> 14.0
            v >= 60 -> 15.0
            else -> 16.0
        }
        val h = ((heading % 360) + 360) % 360
        if (!initialized) { initialized = true; zoom = target; bearing = h; pending = target; pendingSince = now; lastUpdate = now; return }
        val dt = ((now - lastUpdate).coerceIn(0L, 1000L)) / 1000.0
        lastUpdate = now
        if (target != pending) { pending = target; pendingSince = now }
        if (now - pendingSince >= 2000 || (d != null && d < 100 && target > zoom)) {
            zoom += (target - zoom).coerceIn(-dt, dt)
        }
        if (v >= 5 && h.isFinite()) {
            val delta = (h - bearing + 540) % 360 - 180
            if (kotlin.math.abs(delta) >= 5) bearing = (bearing + delta.coerceIn(-45 * dt, 45 * dt) + 360) % 360
        }
    }
}
