package com.cfmoto.carwithin

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import org.maplibre.android.geometry.LatLng

/** Read-only simulation preview. Never writes to NavigationEngine or ProjectionService. */
@Composable
fun InstrumentPreviewPanel(onSettings: () -> Unit) {
    var gatePanel by rememberSaveable { mutableStateOf(false) }
    if (gatePanel) {
        RealInstrumentGateTestPanel(onBack = { gatePanel = false })
        return
    }
    var backgroundPanel by rememberSaveable { mutableStateOf(false) }
    if (backgroundPanel) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { backgroundPanel = false }, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.primary)) { Text("Back to Instrument Preview", color = MaterialTheme.colorScheme.primary) }
            InstrumentBackgroundPanel()
        }
        return
    }
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val settings by InstrumentPreferences.state.collectAsState()
    LaunchedEffect(context) { InstrumentPreferences.initialize(context) }
    var liveSimulation by rememberSaveable { mutableStateOf(false) }
    val engineState by NavigationEngines.simulation.state.collectAsState()
    val simulatorState by NavigationSimulator.state.collectAsState()
    val rerouteState by NavigationSimulator.rerouting.collectAsState()
    var speed by rememberSaveable { mutableStateOf(78f) }
    var rpm by rememberSaveable { mutableStateOf(4800f) }
    var fuel by rememberSaveable { mutableStateOf(100f) }
    var gear by rememberSaveable { mutableStateOf(5) }
    var limit by rememberSaveable { mutableStateOf(8000) }
    var unknown by rememberSaveable { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf("NAVIGATING") }
    var music by rememberSaveable { mutableStateOf("NONE") }
    var next by rememberSaveable { mutableStateOf(true) }
    var turn by rememberSaveable { mutableStateOf(15) }
    var now by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (true) { now = SystemClock.elapsedRealtime(); delay(1000) } }
    val profile = settings.profile.copy(id = "preview_${settings.profile.id}", previewOnly = true,
        tachometer = if (unknown) VehicleTachometerProfile() else VehicleTachometerProfile(maxRpm = limit, redlineRpm = limit * 85 / 100))
    fun <T> sample(value: T): TelemetrySample<T>? = if (unknown) null else TelemetrySample(value, now, TelemetrySource.SIMULATION)
    val telemetry = VehicleTelemetry(profile.id, speedKmh = sample(speed.toDouble()), rpm = sample(rpm.toInt()),
        gear = sample(if (gear == 0) VehicleGear(VehicleGearKind.NEUTRAL) else VehicleGear(VehicleGearKind.FORWARD, gear)), fuelPercent = sample(fuel.toDouble()))
    val points = listOf(LatLng(1.85, 102.93), LatLng(1.852, 102.93), LatLng(1.852, 102.931))
    val route = MotorcycleRoute(points, 28.5, 1680.0, listOf(
        RouteManeuver(turn, "Turn", "Turn", listOf("Jalan Maju"), if (next) 0.08 else 1.0, 10.0, 0, 1),
        RouteManeuver(10, "Turn right", "Turn right", listOf("Jalan Example"), 1.0, 60.0, 1, 2)), NavigationRouteOrigin.SIMULATION)
    val nav = NavigationState(status = when(status) {
        "GPS LOST" -> NavigationStatus.WAITING_GPS
        "ARRIVED" -> NavigationStatus.ARRIVED
        "IDLE" -> NavigationStatus.IDLE
        "OFF ROUTE", "REROUTING", "REROUTE FAILED" -> NavigationStatus.OFF_ROUTE
        else -> NavigationStatus.NAVIGATING
    }, active = status != "IDLE" && status != "ARRIVED", instruction = "Turn", streetName = "Jalan Maju",
        maneuverType = turn, maneuverIndex = 0, distanceToNextTurnMeters = 250.0, remainingDistanceMeters = 28500.0,
        etaMillis = System.currentTimeMillis() + 1680000, currentPosition = points.first(), bearing = 0f,
        gpsReliable = status != "GPS LOST", offRoute = status in listOf("OFF ROUTE", "REROUTING", "REROUTE FAILED"), arrived = status == "ARRIVED")
    val media = settings.filterMedia(if (music == "NONE") null else InstrumentMedia("Dreams", InstrumentPlayback.valueOf(music), now))
    // Only accept the running simulator. Never infer REAL provenance from its absence.
    val liveAvailable = simulatorState.running && NavigationSimulator.isRunning
    val selectedNav = if (!liveSimulation) nav else if (liveAvailable) engineState else NavigationState()
    val selectedRoute = if (!liveSimulation) route else if (liveAvailable) NavigationEngines.simulation.getCurrentRoute() else null
    val snapshot = InstrumentStateFactory.build(profile, TelemetryMode.PREVIEW, telemetry, selectedNav, selectedRoute,
        InstrumentRouteSource.SIMULATION, now, System.currentTimeMillis(), settings.theme,
        configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES,
        media,
        if (liveSimulation) liveAvailable && rerouteState.requesting else status == "REROUTING",
        if (liveSimulation) liveAvailable && rerouteState.message.startsWith("重新規劃失敗") else status == "REROUTE FAILED")
    val mapEnabled = liveSimulation && liveAvailable
    val mapResult = rememberInstrumentMapFrame(snapshot, mapEnabled, selectedNav.speedKmh, settings.mapPerformance)
    val mapFrame = mapResult?.bitmap
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("SIMULATION — PHONE PREVIEW ONLY", color = MaterialTheme.colorScheme.error)
        Button(onClick = onSettings, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary)) { Text("Instrument Settings", color = MaterialTheme.colorScheme.onPrimary) }
        OutlinedButton(onClick = { backgroundPanel = true }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.primary)) { Text("Background Rendering Test", color = MaterialTheme.colorScheme.primary) }
        OutlinedButton(onClick = { gatePanel = true }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.primary)) { Text("REAL-only Gate Test", color = MaterialTheme.colorScheme.primary) }
        AndroidView(factory = { InstrumentNavigationView(it) }, update = { it.submit(snapshot, mapFrame); it.showSafeArea = settings.showSafeArea },
            modifier = Modifier.fillMaxWidth().aspectRatio(profile.display.widthPx.toFloat() / profile.display.heightPx).clipToBounds())
        if (mapEnabled) {
            Text(if (mapFrame == null) "Map loading / unavailable" else "Live simulation map", style = MaterialTheme.typography.labelSmall)
            mapResult?.let { Text("Snapshot: ${it.renderDurationMs} ms · target ≤${settings.mapPerformance.fps} FPS", style = MaterialTheme.typography.labelSmall) }
            Text(InstrumentMapRenderer.ATTRIBUTION, style = MaterialTheme.typography.labelSmall)
        }
        PreviewChoice("Navigation source", listOf("STATIC", "LIVE SIMULATION"), if (liveSimulation) "LIVE SIMULATION" else "STATIC") { liveSimulation = it == "LIVE SIMULATION" }
        Text(if (!liveSimulation) "Static navigation scenario. Map not connected." else if (liveAvailable) "Following NavigationSimulator / NavigationEngines.simulation. Vehicle values remain synthetic." else "No active simulation. Start a route simulation on the home map first.")
        Row { Checkbox(unknown, { unknown = it }); Text("Unknown vehicle data / RPM scale", Modifier.padding(top = 12.dp)) }
        PreviewChoice("RPM scale", listOf("6000", "8000", "10000", "12000", "16000"), limit.toString()) { limit = it.toInt(); rpm = rpm.coerceAtMost(limit.toFloat()) }
        Text("Vehicle speed: ${speed.toInt()} km/h"); Slider(speed, { speed = it }, valueRange = 0f..180f)
        Text("RPM: ${rpm.toInt()}"); Slider(rpm, { rpm = it }, valueRange = 0f..limit.toFloat())
        Text("Fuel: ${fuel.toInt()}%"); Slider(fuel, { fuel = it.toInt().toFloat() }, valueRange = 0f..100f, steps = 99)
        PreviewChoice("Gear", (0..(profile.maxGear ?: 6)).map { if(it==0) "N" else it.toString() }, if(gear==0) "N" else gear.toString()) { gear = if(it=="N") 0 else it.toInt() }
        if (!liveSimulation) {
        PreviewChoice("Navigation", listOf("NAVIGATING", "OFF ROUTE", "REROUTING", "REROUTE FAILED", "GPS LOST", "ARRIVED", "IDLE"), status) { status = it }
        PreviewChoice("Turn", listOf("8", "10", "15"), turn.toString()) { turn = it.toInt() }
        Row { Checkbox(next, { next = it }); Text("Show THEN", Modifier.padding(top = 12.dp)) }
        }
        PreviewChoice("Music", listOf("NONE", "PLAYING", "PAUSED"), music) { music = it }
    }
}

@Composable private fun PreviewChoice(label: String, options: List<String>, value: String, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box { OutlinedButton(onClick = { expanded = true }) { Text("$label: $value") }
        DropdownMenu(expanded, { expanded = false }) { options.forEach { option -> DropdownMenuItem(text = { Text(option) }, onClick = { select(option); expanded = false }) } }
    }
}

/** Foreground phone preview only. The bitmap is never shared with production output. */
@Composable
private fun rememberInstrumentMapFrame(
    snapshot: InstrumentNavigationState, enabled: Boolean, navigationSpeedKmh: Double, performance: InstrumentMapPerformance
): InstrumentMapRenderer.Result.Ready? {
    val context = LocalContext.current
    val lifecycle = (context as LifecycleOwner).lifecycle
    val latest by rememberUpdatedState(snapshot)
    val latestSpeed by rememberUpdatedState(navigationSpeedKmh)
    val latestPerformance by rememberUpdatedState(performance)
    val night = snapshot.night
    val session = NavigationEngines.simulation.sessionId
    val camera = remember(enabled, session) { InstrumentCameraPolicy() }
    val route = snapshot.routePoints
    val expanded = snapshot.expandMap
    val reliable = snapshot.positionReliable
    var frame by remember(enabled, session, route, expanded, reliable, night) {
        mutableStateOf<InstrumentMapRenderer.Result.Ready?>(null)
    }
    var lastPosition by remember(enabled, session) { mutableStateOf<InstrumentPosition?>(null) }
    var lastBearing by remember(enabled, session) { mutableStateOf(0.0) }
    SideEffect {
        if (enabled && snapshot.positionReliable) {
            snapshot.position?.let { lastPosition = it }
            snapshot.bearing?.let { lastBearing = it.toDouble() }
        }
    }
    LaunchedEffect(enabled, session, route, expanded, reliable, night, lifecycle) {
        if (!enabled || route.isEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val renderer = InstrumentMapRenderer(context)
            try {
                while (true) {
                    val state = latest
                    val position = if (state.positionReliable) state.position else lastPosition
                    if (session == NavigationEngines.simulation.sessionId && NavigationSimulator.isRunning && state.previewOnly &&
                        state.routeSource == InstrumentRouteSource.SIMULATION &&
                        state.routePoints == route && state.expandMap == expanded &&
                        state.positionReliable == reliable && position != null &&
                        position.latitude in -85.0..85.0 && position.longitude in -180.0..180.0) {
                        camera.update(state, latestSpeed, lastBearing, SystemClock.elapsedRealtime())
                        val request = InstrumentMapRenderer.Request(
                            latitude = position.latitude, longitude = position.longitude,
                            zoom = camera.zoom, bearing = camera.bearing, expanded = expanded, night = night,
                            route = route, position = position, positionReliable = reliable,
                            heading = state.bearing, performance = latestPerformance)
                        renderer.render(request) { result ->
                            val current = latest
                            if (session == NavigationEngines.simulation.sessionId && NavigationSimulator.isRunning && current.routePoints == route &&
                                current.expandMap == expanded && current.positionReliable == reliable && current.night == night &&
                                current.routeSource == InstrumentRouteSource.SIMULATION) {
                                if (result is InstrumentMapRenderer.Result.Ready) frame = result
                            }
                        }
                    }
                    if (frame?.let { SystemClock.elapsedRealtime() - it.capturedAtMs > 5000L } == true) frame = null
                    delay(50L)
                }
            } finally {
                renderer.close()
                frame = null
            }
        }
    }
    // Never recycle a bitmap that may still be referenced by Android's drawing pipeline.
    // Replaced frames become eligible for GC after the View releases its reference.
    return frame?.takeIf { enabled && session == NavigationEngines.simulation.sessionId && NavigationSimulator.isRunning && !it.bitmap.isRecycled }
}

/** Preview camera policy; GPS speed is used only for map scale. */
private class InstrumentCameraPolicy {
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
