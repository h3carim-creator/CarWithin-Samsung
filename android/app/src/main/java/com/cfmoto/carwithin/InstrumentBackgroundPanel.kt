package com.cfmoto.carwithin

import android.graphics.Bitmap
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
    val lifecycle = (LocalContext.current as LifecycleOwner).lifecycle
    val running by NavigationService.instrumentRunning.collectAsState()
    val gps by NavigationService.running.collectAsState()
    val sim by NavigationSimulator.state.collectAsState()
    val diagnostics by NavigationService.instrumentDiagnostics.collectAsState()
    val error by NavigationService.instrumentError.collectAsState()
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
                    if (age == null || (age ?: 0L) > 2000L || !NavigationService.instrumentRunning.value || !NavigationSimulator.isRunning) {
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
        Text(if (running) "Running · ${diagnostics.targetFps} FPS target" else "Stopped")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(2, 5, 10).forEach { option ->
                FilterChip(selected = (if (running) diagnostics.targetFps else fps) == option,
                    onClick = { fps = option }, enabled = !running, label = { Text("$option FPS") })
            }
        }
        Button(onClick = {
            message = if (NavigationService.startInstrumentRendering(fps)) "Start requested" else "Unable to start background rendering"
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
        } else Text("Waiting for background frame / stopped")
        Text("Rendered frames: ${diagnostics.frames}")
        Text("Observed FPS (foreground sample): ${observedFps?.let { String.format(Locale.US, "%.2f", it) } ?: "—"}")
        Text("Frame allocations: ${diagnostics.frameAllocations} · reuses: ${diagnostics.frameReuses}")
        val total = diagnostics.frameAllocations + diagnostics.frameReuses
        Text("Buffer reuse: ${if (total > 0) String.format(Locale.US, "%.2f%%", diagnostics.frameReuses * 100.0 / total) else "—"}")
        Text("Last render: ${diagnostics.lastRenderMs} ms · peak: ${diagnostics.peakRenderMs} ms")
        Text("Latest frame age: ${age?.let { "$it ms" } ?: "—"}")
        Text("Display polling ≤4 FPS. Leaving this panel does not stop the service. Diagnostics reset on stop.", style = MaterialTheme.typography.bodySmall)
    }
}
