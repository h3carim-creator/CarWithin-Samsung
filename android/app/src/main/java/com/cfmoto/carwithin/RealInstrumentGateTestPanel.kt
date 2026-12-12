package com.cfmoto.carwithin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Phone diagnostics only. No renderer, service control or vehicle output. */
@Composable
internal fun RealInstrumentGateTestPanel(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by NavigationService.running.collectAsState()
    val fix by NavigationService.location.collectAsState()
    val real by NavigationEngines.real.state.collectAsState()
    val sim by NavigationSimulator.state.collectAsState()
    var now by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (true) { now = SystemClock.elapsedRealtime(); delay(250) } }
    var ticket by remember { mutableStateOf<RealInstrumentOutputGate.Ticket?>(null) }
    var captureResult by remember { mutableStateOf("Not tested") }
    var validationResult by remember { mutableStateOf("Not tested") }
    var accepted by remember { mutableStateOf(0) }
    var rejected by remember { mutableStateOf(0) }
    var valid by remember { mutableStateOf(0) }
    var invalid by remember { mutableStateOf(0) }
    var expectedPass by remember { mutableStateOf(0) }
    var expectedFail by remember { mutableStateOf(0) }
    var inconclusive by remember { mutableStateOf(0) }
    var routeReport by remember { mutableStateOf("Route & renderer: Not run") }
    var sessionReport by remember { mutableStateOf("Session integration: Not run") }
    var policyReport by remember { mutableStateOf("Not run") }
    var busy by remember { mutableStateOf(false) }
    var events by remember { mutableStateOf(emptyList<String>()) }
    fun log(message: String) {
        events = (events + "${SystemClock.elapsedRealtime()} ms: $message").takeLast(100)
    }
    fun capture() {
        ticket = null
        validationResult = "Not tested"
        when (val result = RealInstrumentOutputGate.capture()) {
            is RealInstrumentOutputGate.Result.Accepted -> {
                ticket = result.ticket; accepted++; captureResult = "ACCEPTED"
                val s = result.ticket.state
                log("Capture ACCEPTED session=${result.ticket.sessionId} origin=${result.ticket.route.origin} guidance=${s.guidanceStatus} reliable=${s.positionReliable} primary=${s.primaryTurn != null} ETA=${s.etaMillis != null}")
            }
            is RealInstrumentOutputGate.Result.Rejected -> {
                rejected++; captureResult = result.reason.name; log("Capture REJECTED: $captureResult")
            }
        }
    }
    fun validate(saved: RealInstrumentOutputGate.Ticket): RealInstrumentOutputGate.Rejection? {
        val reason = RealInstrumentOutputGate.validate(saved)
        validationResult = reason?.name ?: "VALID"
        if (reason == null) valid++ else invalid++
        log("Validate session=${saved.sessionId} age=${SystemClock.elapsedRealtime()-saved.capturedAtMs} ms: $validationResult")
        return reason
    }
    // Read the observed fix before reading its comparison clock.
    val fixSnapshot = fix?.let { android.location.Location(it) }
    val age = fixSnapshot?.let { GpsTimePolicy.displayAge(SystemClock.elapsedRealtimeNanos(), it.elapsedRealtimeNanos) }
    var timingReport by remember { mutableStateOf("GPS Timing Diagnostics: Not run") }
    var observing by remember { mutableStateOf(false) }
    val route = NavigationEngines.real.getCurrentRoute()
    val live = "GPS Service: $running\nSimulator: ${sim.running}\nReal status: ${real.status}\nReal session: ${NavigationEngines.real.sessionId}\nRoute origin: ${route?.origin ?: "NONE"}\nGPS age: ${age ?: "NONE"}\nGPS provider: ${fix?.provider ?: "NONE"}\nMock GPS: ${fix?.isFromMockProvider ?: "UNKNOWN"}\nGPS accuracy: ${fix?.accuracy ?: "UNKNOWN"}\nEngine GPS reliable: ${real.gpsReliable}\nRerouting: ${NavigationService.currentRealRerouting()?.requesting ?: false}"
    val saved = ticket
    val details = saved?.let {
        val s = it.state
        "Ticket session: ${it.sessionId}\nTicket age: ${(now-it.capturedAtMs).coerceAtLeast(0)} ms\nTicket TTL: ${InstrumentSafetyPolicy.STATE_MS} ms\nOrigin: ${it.route.origin}\nMode: ${s.mode}\nGuidance: ${s.guidanceStatus}\nGPS fresh at capture: ${it.gps.fresh}\nPosition reliable: ${s.positionReliable}\nPrimary turn present: ${s.primaryTurn != null}\nNext turn present: ${s.nextTurn != null}\nETA present: ${s.etaMillis != null}\nSpeed: ${s.vehicle.speedKmh.quality}\nRPM: ${s.vehicle.rpm.quality}\nGear: ${s.vehicle.gear.quality}\nFuel: ${s.vehicle.fuelPercent.quality}"
    } ?: "No saved ticket"
    val stats = "Capture accepted: $accepted\nCapture rejected: $rejected\nValidation valid: $valid\nValidation rejected: $invalid\nExplicit checks passed: $expectedPass\nExplicit checks failed: $expectedFail\nInconclusive: $inconclusive"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Back to Instrument Preview") }
        Text("REAL-only Gate Test", style = MaterialTheme.typography.titleLarge)
        Text("DIAGNOSTICS ONLY — Vehicle transmission disabled", color = MaterialTheme.colorScheme.error)
        Text(live)
        Text(timingReport)
        OutlinedButton(onClick = {
            observing = true
            scope.launch {
                val start = SystemClock.elapsedRealtimeNanos()
                val metrics = GpsTimingDiagnostics(start)
                try {
                    while (true) {
                        val stamp = NavigationService.location.value?.elapsedRealtimeNanos
                        val sampleNow = SystemClock.elapsedRealtimeNanos()
                        metrics.sample(sampleNow, stamp)
                        timingReport = metrics.report(sampleNow)
                        if (sampleNow - start >= 60_000_000_000L) break
                        delay(250)
                    }
                    log("GPS timing observation completed")
                } finally { observing = false }
            }
        }, enabled = !observing && !busy, modifier = Modifier.fillMaxWidth()) { Text("Start 60-second Observation") }
        OutlinedButton(onClick = { timingReport = "GPS Timing Diagnostics: Not run" },
            enabled = !observing, modifier = Modifier.fillMaxWidth()) { Text("Reset Timing Statistics") }
        Button(onClick = { capture() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Capture Ticket") }
        OutlinedButton(onClick = { ticket?.let { validate(it) } }, enabled = saved != null && !busy, modifier = Modifier.fillMaxWidth()) { Text("Validate Saved Ticket") }
        OutlinedButton(onClick = {
            val t = ticket ?: return@OutlinedButton
            busy = true
            scope.launch {
                try {
                    delay(2200)
                    when (val reason = validate(t)) {
                        RealInstrumentOutputGate.Rejection.EXPIRED -> { expectedPass++; log("Expiry check PASS") }
                        null -> { expectedFail++; log("Expiry check FAIL: accepted expired ticket") }
                        else -> { inconclusive++; log("Expiry check INCONCLUSIVE: $reason") }
                    }
                } finally { busy = false }
            }
        }, enabled = saved != null && !busy, modifier = Modifier.fillMaxWidth()) { Text("Delayed Validation (2.2 s)") }
        OutlinedButton(onClick = {
            busy = true
            scope.launch {
                try {
                    val result = withContext(Dispatchers.Default) { RealInstrumentOutputGate.capture() }
                    if (result is RealInstrumentOutputGate.Result.Rejected) rejected++ else accepted++
                    if (result is RealInstrumentOutputGate.Result.Rejected && result.reason == RealInstrumentOutputGate.Rejection.WRONG_THREAD) {
                        expectedPass++; log("Worker capture PASS: WRONG_THREAD")
                    } else { expectedFail++; log("Worker capture FAIL: unexpected result") }
                    val t = ticket
                    if (t != null) {
                        val reason = withContext(Dispatchers.Default) { RealInstrumentOutputGate.validate(t) }
                        if (reason == null) valid++ else invalid++
                        if (reason == RealInstrumentOutputGate.Rejection.WRONG_THREAD) { expectedPass++; log("Worker validation PASS: WRONG_THREAD") }
                        else { expectedFail++; log("Worker validation FAIL: $reason") }
                    }
                } finally { busy = false }
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Wrong-thread Test") }
        OutlinedButton(onClick = {
            val results = GateSafetyChecks.runTests()
            policyReport = "Pure policy checks: ${results.count { it.passed }}/${results.size}\n" +
                results.joinToString("\n") { "${if (it.passed) "PASS" else "FAIL"}: ${it.name}" }
            log("Pure policy suite: ${results.count { it.passed }}/${results.size}")
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Run Deterministic Policy Tests") }
        OutlinedButton(onClick = {
            busy = true
            scope.launch {
                try { sessionReport = NavigationRerouter.runSessionIntegrationTests() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { sessionReport = "Session integration ERROR: ${e.message}" }
                finally { busy = false }
            }
        }, enabled = !busy && !observing, modifier = Modifier.fillMaxWidth()) { Text("Run Session Integration Tests") }
        OutlinedButton(onClick = {
            busy = true
            scope.launch {
                try { routeReport = RouteRendererSafetyTests.run() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { routeReport = "Route & renderer ERROR: ${e.message}" }
                finally { busy = false }
            }
        }, enabled = !busy && !observing, modifier = Modifier.fillMaxWidth()) { Text("Run Route & Renderer Safety Tests") }
        Text(routeReport)
        Text(sessionReport)
        Text(policyReport)
        Text("Capture: $captureResult\nLast validation: $validationResult")
        Text("Saved ticket (historical, not live permission)", style = MaterialTheme.typography.titleMedium)
        Text(details)
        Text(stats)
        OutlinedButton(onClick = {
            val report = "REAL-only Gate diagnostics\nVehicle transmission disabled\n$live\nCapture: $captureResult\nLast validation: $validationResult\n$details\n $stats\n$policyReport\n$sessionReport\n$routeReport\n$timingReport\n${events.joinToString("\n")}"
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Gate diagnostics", report))
        }, modifier = Modifier.fillMaxWidth()) { Text("Copy Diagnostic Report") }
        OutlinedButton(onClick = {
            ticket = null; captureResult = "Not tested"; validationResult = "Not tested"
            accepted = 0; rejected = 0; valid = 0; invalid = 0; expectedPass = 0; expectedFail = 0; inconclusive = 0; events = emptyList(); policyReport = "Not run"; sessionReport = "Session integration: Not run"; routeReport = "Route & renderer: Not run"; timingReport = "GPS Timing Diagnostics: Not run"
        }, enabled = !busy && !observing, modifier = Modifier.fillMaxWidth()) { Text("Clear Diagnostics") }
        Text("Recent events (last 100)", style = MaterialTheme.typography.titleMedium)
        Text(events.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
    }
}
