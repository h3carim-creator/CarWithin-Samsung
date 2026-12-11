package com.cfmoto.carwithin

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Standalone settings panel; mount in the phone UI in stage 13.8. */
@Composable
fun InstrumentSettingsPanel() {
    val context = LocalContext.current
    val settings by InstrumentPreferences.state.collectAsState()
    var ready by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        InstrumentPreferences.initialize(context)
        ready = true
    }
    if (!ready) return
    val profile = settings.profile
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Instrument settings", style = MaterialTheme.typography.titleLarge)
        Text("Vehicle profile")
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text("${profile.manufacturer} ${profile.model}")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                VehicleProfiles.productionCandidates.filterNot { it.previewOnly }.forEach { candidate ->
                    DropdownMenuItem(text = { Text("${candidate.manufacturer} ${candidate.model}") }, onClick = {
                        InstrumentPreferences.selectVehicle(candidate.id)
                        expanded = false
                    })
                }
            }
        }
        Text("RPM scale: ${profile.tachometer.maxRpm ?: "Unverified"}")
        Text("Redline: ${profile.tachometer.redlineRpm ?: "Unverified"}")
        Text("Display: ${profile.display.widthPx} × ${profile.display.heightPx} · ${profile.display.shape}")
        Text("Low fuel: below ${profile.fuel.lowPercent}% / critical: below ${profile.fuel.criticalPercent}%")
        Text("Theme")
        InstrumentTheme.values().forEach { theme ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RadioButton(selected = settings.theme == theme, onClick = { InstrumentPreferences.setTheme(theme) })
                Text(theme.name, modifier = Modifier.padding(top = 12.dp))
            }
        }
        Text("AUTO follows Android system theme.", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Show music")
            Switch(checked = settings.showMusic, onCheckedChange = InstrumentPreferences::setShowMusic)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Safe area guide (preview only)")
            Switch(checked = settings.showSafeArea, onCheckedChange = InstrumentPreferences::setShowSafeArea)
        }
        Text("Map performance", style = MaterialTheme.typography.titleMedium)
        InstrumentMapPerformance.values().forEach { mode ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RadioButton(selected = settings.mapPerformance == mode,
                    onClick = { InstrumentPreferences.setMapPerformance(mode) })
                Text("${mode.label} · ${mode.fps} FPS", modifier = Modifier.padding(top = 12.dp))
            }
        }
        Text("Target maximum only. Actual frame rate depends on rendering time.", style = MaterialTheme.typography.bodySmall)
        Text("Vehicle telemetry and display geometry are not yet verified.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { confirmReset = true }) { Text("Reset settings") }
    }
    if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false },
        title = { Text("Reset instrument settings?") },
        text = { Text("Restore the default vehicle and display preferences.") },
        confirmButton = { TextButton(onClick = { InstrumentPreferences.reset(); confirmReset = false }) { Text("Reset") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } })
}
