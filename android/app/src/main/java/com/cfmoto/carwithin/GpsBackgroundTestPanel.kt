package com.cfmoto.carwithin

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

@Composable
internal fun GpsBackgroundTestPanel() {
    val running by NavigationService.running.collectAsState()
    val cleanup by NavigationService.gpsCleanupPending.collectAsState()
    val observing by NavigationService.gpsObservationRunning.collectAsState()
    val sim by NavigationSimulator.state.collectAsState()
    val renderer by NavigationService.instrumentRunning.collectAsState()
    val saved by NavigationService.gpsObservationReport.collectAsState()
    var wake by rememberSaveable { mutableStateOf(false) }
    var report by remember { mutableStateOf(saved) }
    var message by remember { mutableStateOf("") }
    var tests by rememberSaveable { mutableStateOf("") }
    val context=LocalContext.current
    val lifecycle=(context as LifecycleOwner).lifecycle
    LaunchedEffect(lifecycle, observing, saved) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do { report=NavigationService.gpsReportNow(); if(observing) delay(1000) } while(observing)
        }
    }
    fun copy(label: String, value: String) {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label,value))
        message="Copied $label"
    }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("GPS Service: $running | Simulator: ${sim.running} | Renderer: $renderer")
        if(cleanup) { Text("GPS WakeLock cleanup pending: restricted modes blocked"); OutlinedButton(onClick={NavigationService.retryGpsCleanup()}) { Text("Recheck WakeLock release") } }
        Text(if(observing) "Observation RUNNING" else "Observation IDLE / STOPPED")
        Text("Start GPS from Home first. Stop projection and simulator before testing. Returning Home does not stop observation.")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Switch(checked=wake,onCheckedChange={wake=it},enabled=!cleanup&&!observing)
            Text("Independent GPS WakeLock (next session): ${if(wake) "ON" else "OFF"}")
        }
        Button(onClick={message=if(NavigationService.startGpsObservation(wake)) "Started" else "Start rejected; check service and modes"},enabled=running&&!cleanup&&!observing&&!sim.running&&!renderer,modifier=Modifier.fillMaxWidth()) { Text("Start GPS Observation") }
        OutlinedButton(onClick={NavigationService.stopGpsObservation()},enabled=observing,modifier=Modifier.fillMaxWidth()) { Text("Stop Observation") }
        OutlinedButton(onClick={copy("GPS report",NavigationService.gpsReportNow())},modifier=Modifier.fillMaxWidth()) { Text("Copy Diagnostic Report") }
        OutlinedButton(onClick={copy("GPS callback history",NavigationService.gpsHistoryNow())},modifier=Modifier.fillMaxWidth()) { Text("Copy Callback History (up to 600)") }
        OutlinedButton(onClick={NavigationService.clearGpsReport(); report="Not run"; tests=""},enabled=!cleanup&&!observing,modifier=Modifier.fillMaxWidth()) { Text("Clear Report") }
        OutlinedButton(onClick={tests=GpsBackgroundSafetyTests.run()},enabled=!cleanup&&!observing&&!sim.running&&!renderer,modifier=Modifier.fillMaxWidth()) { Text("Run GPS Core Tests") }
        OutlinedButton(onClick={tests=GpsLifecycleSafetyTests.run()},enabled=!cleanup&&!observing&&!sim.running&&!renderer) { Text("Run GPS Lifecycle Tests") }
        Text(message)
        if(tests.isNotEmpty()) { Text(tests); OutlinedButton(onClick={copy("GPS core tests",tests)}) { Text("Copy Core Test Report") } }
        Text(report,style=MaterialTheme.typography.bodySmall)
    }
}
