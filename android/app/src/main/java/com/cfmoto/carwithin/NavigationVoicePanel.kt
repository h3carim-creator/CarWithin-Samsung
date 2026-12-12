package com.cfmoto.carwithin
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
fun NavigationVoicePanel() {
    val context = LocalContext.current
    LaunchedEffect(context) { VoicePreferences.load(context) }
    val settings by VoicePreferences.state.collectAsState()
    val status by NavigationService.voiceStatus.collectAsState()
    val running by NavigationService.running.collectAsState()
    val realNav by NavigationEngines.real.state.collectAsState()
    val simNav by NavigationEngines.simulation.state.collectAsState()
    val sim by NavigationSimulator.state.collectAsState()
    val nav = if (sim.running) simNav else realNav
    var expanded by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun save(value: VoiceSettings) { VoicePreferences.save(context,value); message = "" }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) { Text(if (expanded) "收合語音設定" else "Voice Navigation · 語音設定") }
            if (expanded) {
                Text(status)
                Row { Checkbox(settings.enabled, { save(settings.copy(enabled = it)) }); Text("Enable voice navigation") }
                Text("English offline voice preference")
                listOf("en-MY", "en-GB", "en-US").forEach { lang ->
                    FilterChip(selected = settings.language == lang, onClick = { save(settings.copy(language = lang)) }, label = { Text(lang) })
                }
                Text("Speech rate: %.1f×".format(settings.rate))
                Slider(value = settings.rate, onValueChange = { save(settings.copy(rate = it)) }, valueRange = .7f..1.5f, steps = 7)
                Text("Pitch: %.1f×".format(settings.pitch))
                Slider(value = settings.pitch, onValueChange = { save(settings.copy(pitch = it)) }, valueRange = .7f..1.3f, steps = 5)
                Text("Guidance detail")
                listOf("minimal", "standard", "detailed").forEach { detail -> FilterChip(selected = settings.detail == detail, onClick = { save(settings.copy(detail = detail)) }, label = { Text(detail) }) }
                Row { Checkbox(settings.duck, { save(settings.copy(duck = it)) }); Text("Lower music volume") }
                VoicePreferences.events.forEach { (key, label) ->
                    Row { Checkbox(key in settings.events, { checked -> save(settings.copy(events = if (checked) settings.events + key else settings.events - key)) }); Text(label) }
                }
                Button(enabled = running && settings.enabled && !nav.active && !NavigationSimulator.isRunning, onClick = { message = if (NavigationService.testVoice()) "Test requested" else "Voice unavailable; check offline voice and GPS service" }) { Text("Test voice") }
                if (message.isNotBlank()) Text(message)
                OutlinedButton(onClick = { save(VoiceSettings()) }) { Text("Reset defaults") }
                Text("Configure while parked. Other languages require translated navigation instructions.")
            }
        }
    }
}
