package com.cfmoto.carwithin

import android.graphics.Bitmap
import android.graphics.Color
import org.maplibre.android.geometry.LatLng

/** Isolated fixtures; no global route writes, network, service control or output. */
internal object RouteRendererSafetyTests {
    fun run(): String {
        val results = mutableListOf<GateSafetyChecks.Check>()
        fun test(name: String, block: () -> Boolean) {
            val passed = try { block() } catch (e: Exception) { false }
            results.add(GateSafetyChecks.Check(name, passed))
        }
        fun rejected(block: () -> Unit): Boolean = try { block(); false } catch (e: IllegalArgumentException) { true }
        val points = listOf(LatLng(1.0, 103.0), LatLng(1.01, 103.0))
        fun route(origin: NavigationRouteOrigin) = MotorcycleRoute(points, 1.1, 120.0,
            listOf(RouteManeuver(10, "Turn right", "Turn right", listOf("Test"), 0.1, 10.0, 0, 1)), origin)
        for (sim in listOf(false, true)) for (origin in NavigationRouteOrigin.entries) {
            test("Engine simulation=$sim origin=$origin") {
                val engine = NavigationEngineCore(sim)
                val r = route(origin)
                try {
                    val expected = origin == if (sim) NavigationRouteOrigin.SIMULATION else NavigationRouteOrigin.REAL
                    if (expected) { engine.start(r); engine.getCurrentRoute() === r && engine.state.value.active }
                    else rejected { engine.start(r) } && engine.getCurrentRoute() == null && engine.sessionId == 0L && !engine.state.value.active
                } finally { engine.stop() }
            }
        }
        for (origin in NavigationRouteOrigin.entries) test("Store shared origin guard $origin") {
            if (origin == NavigationRouteOrigin.REAL) { RealRouteStore.requireRealOrigin(route(origin)); true }
            else rejected { RealRouteStore.requireRealOrigin(route(origin)) }
        }
        val profile = VehicleProfiles.CFMOTO_450CL_C
        val nav = NavigationState(status = NavigationStatus.NAVIGATING, active = true, instruction = "Turn right", maneuverType = 10,
            distanceToNextTurnMeters = 100.0, remainingDistanceMeters = 1100.0, etaMillis = 200000L, currentPosition = points.first(), gpsReliable = true)
        fun state(mode: TelemetryMode, source: InstrumentRouteSource, r: MotorcycleRoute?) = InstrumentStateFactory.build(
            profile, mode, VehicleTelemetry(profile.id), nav, r, source, 10000L, 10000L)
        for (mode in TelemetryMode.entries) for (source in InstrumentRouteSource.entries) for (origin in NavigationRouteOrigin.entries) {
            test("Factory $mode/$source/$origin") {
                val s = state(mode, source, route(origin))
                val allowed = if (mode == TelemetryMode.REAL) source == InstrumentRouteSource.REAL && origin == NavigationRouteOrigin.REAL
                    else source == InstrumentRouteSource.SIMULATION && origin == NavigationRouteOrigin.SIMULATION
                if (allowed) s.routeSource == source && s.routePoints.size == 2 && s.primaryTurn != null && s.etaMillis != null && s.positionReliable
                else s.routeSource == InstrumentRouteSource.UNKNOWN && s.routePoints.isEmpty() && s.primaryTurn == null && s.nextTurn == null && s.etaMillis == null && s.position == null && !s.positionReliable && s.guidanceStatus == InstrumentGuidanceStatus.IDLE
            }
        }
        for (mode in TelemetryMode.entries) test("Factory missing route $mode") {
            val s = state(mode, if (mode == TelemetryMode.REAL) InstrumentRouteSource.REAL else InstrumentRouteSource.SIMULATION, null)
            s.routeSource == InstrumentRouteSource.UNKNOWN && s.primaryTurn == null && s.etaMillis == null && s.routePoints.isEmpty() && !s.positionReliable
        }
        val preview = state(TelemetryMode.PREVIEW, InstrumentRouteSource.SIMULATION, route(NavigationRouteOrigin.SIMULATION))
        val real = state(TelemetryMode.REAL, InstrumentRouteSource.REAL, route(NavigationRouteOrigin.REAL))
        val sentinel = Color.MAGENTA
        fun bitmap(w: Int = profile.display.widthPx, h: Int = profile.display.heightPx) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(sentinel) }
        fun unchanged(b: Bitmap): Boolean {
            val pixels = IntArray(b.width * b.height)
            b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
            return pixels.all { it == sentinel }
        }
        val renderer = InstrumentFrameRenderer()
        try {
            for (mode in TelemetryMode.entries) for (source in InstrumentRouteSource.entries) test("Renderer $mode/$source") {
                val s = (if (mode == TelemetryMode.REAL) real else preview).copy(routeSource = source)
                val b = bitmap()
                try {
                    if (mode == TelemetryMode.PREVIEW && source != InstrumentRouteSource.REAL) {
                        renderer.renderInto(s, null, b); !unchanged(b)
                    } else rejected { renderer.renderInto(s, null, b) } && unchanged(b)
                } finally { b.recycle() }
            }
            test("Wrong target dimensions unchanged") {
                val b = bitmap(16, 16)
                try { rejected { renderer.renderInto(preview, null, b) } && unchanged(b) } finally { b.recycle() }
            }
            test("Immutable target rejected") {
                val original = bitmap()
                try {
                    val b = original.copy(Bitmap.Config.ARGB_8888, false) ?: return@test false
                    try { rejected { renderer.renderInto(preview, null, b) } && unchanged(b) } finally { b.recycle() }
                } finally { original.recycle() }
            }
            test("Recycled target rejected") {
                val b = bitmap(); b.recycle(); rejected { renderer.renderInto(preview, null, b) }
            }
            test("Allocated preview frame succeeds") {
                val b = renderer.render(preview)
                try { b.width == profile.display.widthPx && b.height == profile.display.heightPx && !b.isRecycled && b.getPixel(b.width / 2, b.height / 2) != sentinel } finally { b.recycle() }
            }
            test("Allocated REAL frame rejected") { rejected { renderer.render(real).recycle() } }
        } finally { renderer.close() }
        results.addAll(RealInstrumentOutputGate.Ticket.sessionChecks())
        return "Route & renderer checks: ${results.count { it.passed }}/${results.size}\n" + results.joinToString("\n") { "${if (it.passed) "PASS" else "FAIL"}: ${it.name}" }
    }
}
