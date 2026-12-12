package com.cfmoto.carwithin

import android.graphics.Bitmap
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.util.Locale

/** UI observer only. The service owns rendering and its lifecycle. */
@Composable
fun InstrumentBackgroundPanel() {
    val context = LocalContext.current
    val lifecycle = (LocalContext.current as LifecycleOwner).lifecycle
    val running by NavigationService.instrumentRunning.collectAsState()
    val gps by NavigationService.running.collectAsState()
    val sim by NavigationSimulator.state.collectAsState()
    val diagnostics by NavigationService.instrumentDiagnostics.collectAsState()
    val error by NavigationService.instrumentError.collectAsState()
    var wakeLock by rememberSaveable { mutableStateOf(false) }
    var fps by rememberSaveable { mutableStateOf(2) }
    var message by remember { mutableStateOf("") }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var observedFps by remember { mutableStateOf<Double?>(null) }
    var age by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(lifecycle, running, sim.running) {
        if (!running || !sim.running) {
            frame = null; observedFps = null; age = null
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var previousFrames = NavigationService.instrumentDiagnostics.value.frames
            var previousTime = SystemClock.elapsedRealtime()
            var lastCopied: Long? = null
            try {
                while (true) {
                    val d = NavigationService.instrumentDiagnostics.value
                    val now = SystemClock.elapsedRealtime()
                    age = d.lastFrameAtMs?.let { (now - it).coerceAtLeast(0L) }
                    if (!NavigationService.hasFreshInstrumentFrame() || age == null || (age ?: 0L) > 2000L || !NavigationService.instrumentRunning.value || !NavigationSimulator.isRunning) {
                        frame = null; lastCopied = null
                    } else if (lastCopied != d.frames) {
                        frame = NavigationService.copyInstrumentFrame()
                        lastCopied = if (frame != null) d.frames else null
                    }
                    if (now - previousTime >= 1000L) {
                        observedFps = if (d.frames >= previousFrames) (d.frames - previousFrames) * 1000.0 / (now - previousTime) else null
                        previousFrames = d.frames; previousTime = now
                    }
                    delay(250L)
                }
            } finally {
                // Compose may still reference the bitmap; let GC release it safely.
                frame = null; observedFps = null; age = null
            }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Background Instrument Rendering", style = MaterialTheme.typography.titleLarge)
        Text("SIMULATION — PHONE TEST ONLY", color = MaterialTheme.colorScheme.error)
        val fault by NavigationService.instrumentFault.collectAsState()
        if (running && sim.running) {
            Text("Fault injection: ${fault.label}", color = MaterialTheme.colorScheme.error)
            InstrumentFault.values().forEach { option ->
                OutlinedButton(onClick = { NavigationService.setInstrumentFault(option) },
                    enabled = fault != option, modifier = Modifier.fillMaxWidth()) { Text(option.label) }
            }
        }
        Text(if (running) "Running · ${diagnostics.targetFps} FPS target" else "Stopped")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(2, 5, 10).forEach { option ->
                FilterChip(selected = (if (running) diagnostics.targetFps else fps) == option,
                    onClick = { fps = option }, enabled = !running, label = { Text("$option FPS") })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = if (running) diagnostics.wakeRequested else wakeLock,
                onCheckedChange = { wakeLock = it }, enabled = !running)
            Text("Partial WakeLock (next session)")
        }
        Button(onClick = {
            message = if (NavigationService.startInstrumentRendering(fps, wakeLock)) "Start requested" else "Unable to start background rendering"
        }, enabled = gps && sim.running && !running, modifier = Modifier.fillMaxWidth()) { Text("Start Background Rendering") }
        OutlinedButton(onClick = { NavigationService.stopInstrumentRendering(); message = "Stopped" },
            enabled = running, modifier = Modifier.fillMaxWidth()) { Text("Stop Background Rendering") }
        if (!gps || !sim.running) Text("Start GPS and route simulation on the home page first.")
        if (message.isNotEmpty()) Text(message)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val image = frame
        if (running && sim.running && image != null) {
            Image(bitmap = image.asImageBitmap(), contentDescription = "Latest background simulation frame",
                modifier = Modifier.fillMaxWidth().aspectRatio(image.width.toFloat() / image.height))
        } else Text(if (running) "DISPLAY UNAVAILABLE" else "Waiting for background frame / stopped")
        Text("Rendered frames: ${diagnostics.frames}")
        Text("Observed FPS (foreground sample): ${observedFps?.let { String.format(Locale.US, "%.2f", it) } ?: "—"}")
        Text("Frame allocations: ${diagnostics.frameAllocations} · reuses: ${diagnostics.frameReuses}")
        val total = diagnostics.frameAllocations + diagnostics.frameReuses
        Text("Buffer reuse: ${if (total > 0) String.format(Locale.US, "%.2f%%", diagnostics.frameReuses * 100.0 / total) else "—"}")
        Text("Last render: ${diagnostics.lastRenderMs} ms · peak: ${diagnostics.peakRenderMs} ms")
        Text("Latest frame age: ${age?.let { "$it ms" } ?: "—"}")
        val d = diagnostics
        val now = if (d.running) SystemClock.elapsedRealtime() else d.endedAt
        val runtime = if (d.startedAt >= 0) (now - d.startedAt).coerceAtLeast(0L) else 0L
        val off = d.offMs + if (d.screenOff && d.offSince >= 0) (now - d.offSince).coerceAtLeast(0L) else 0L
        val gap = if (d.startedAt >= 0) maxOf(d.longestGapMs, now - maxOf(d.startedAt, d.lastSuccessAt)) else 0L
        fun rate(count: Long, ms: Long) = if (ms > 0) String.format(Locale.US, "%.2f", count * 1000.0 / ms) else "—"
        val lastMinute = ((runtime - 1).coerceAtLeast(0L)) / 60000L
        val history = if (d.startedAt >= 0) (maxOf(0L, lastMinute - 179L)..lastMinute).map { "Minute ${it + 1}: ${d.history[it] ?: 0L}" } else emptyList()
        val m = d.mapMetrics
        fun distribution(name: String, v: InstrumentMapMetrics.Distribution): String =
            if (v.count == 0L) "$name: no samples" else
                "$name: n=${v.count}; avg=${String.format(Locale.US, "%.2f", v.average)} ms; P50=${v.p50}; P95=${v.p95}; P99=${v.p99}; peak=${v.peak} ms; >200=${v.over200}; >500=${v.over500}; >1000=${v.over1000}"
        val report = listOf("Session runtime: ${runtime / 1000} s", "Target FPS: ${d.targetFps}", "Published frames: ${d.frames}",
            "Session average FPS: ${rate(d.frames, runtime)}", "Longest gap (including idle): $gap ms",
            "Screen-off duration: ${off / 1000} s", "Screen-off frames: ${d.offFrames}", "Screen-off FPS: ${rate(d.offFrames, off)}",
            "Discarded: ${d.discarded}", "Render errors: ${d.renderErrors}", "State interruptions: ${d.interrupted}",
            "Allocations: ${d.frameAllocations}; reuses: ${d.frameReuses}", "Peak render: ${d.peakRenderMs} ms",
            "WakeLock requested: ${d.wakeRequested}", "WakeLock held (last sample): ${d.wakeHeld}", "WakeLock ever held (sampled): ${d.wakeEverHeld}",
            "CPU suspend estimate: ${d.suspendMs} ms", "Scheduler ticks: ${d.schedulerTicks}", "Scheduler peak delay: ${d.schedulerPeakMs} ms",
            "State updates: ${d.stateUpdates}; peak gap: ${d.stateGapMs} ms", "Accepted map updates: ${d.mapUpdates}; peak gap: ${d.mapGapMs} ms",
            distribution("Map accepted gap", m.gaps), distribution("Snapshot success duration", m.snapshots),
            distribution("Published map age", m.ages),
            "Snapshot failures: ${m.failures}; timeouts: ${m.timeouts}; rejected ready: ${m.rejected}",
            "Map expiry events: ${m.expiredEvents}; no-map frames: ${m.noMapFrames}; stale published frames: ${m.stalePublishedFrames}",
            "Last published map age: ${m.lastPublishedMapAgeMs?.let { "$it ms" } ?: "—"}",
            "State expiry events: ${d.stateExpiryEvents}; state expired: ${d.stateExpired}",
            "Incompatible map rejections: ${d.incompatibleMaps}; navigation degraded frames: ${d.degradedFrames}; safety recoveries: ${d.safetyRecoveries}",
            "Unchanged frame skips: ${d.unchangedSkips}", "Interactive now: ${context.getSystemService(android.os.PowerManager::class.java).isInteractive}").joinToString("\n")
        HorizontalDivider()
        Text(report)
        Text("Frame history (last 180 minutes; current minute may be partial)")
        Text(history.takeLast(10).joinToString("\n"))
        Text("Screen events (receiver delivery time)")
        Text(d.screenEvents.takeLast(8).joinToString("\n"))
        OutlinedButton(onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Instrument diagnostics", report + "\n" + history.joinToString("\n") + "\n" + d.screenEvents.joinToString("\n")))
        }) { Text("Copy Diagnostics Report") }
        Text("Display polling ≤4 FPS. Last session retained in memory until next start or process death. Screen events are not lock events.", style = MaterialTheme.typography.bodySmall)
    }
}
