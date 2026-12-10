package com.cfmoto.carwithin
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VoiceSettings(val enabled: Boolean = true, val language: String = "en-MY", val rate: Float = 1.1f, val pitch: Float = 1f, val duck: Boolean = true, val detail: String = "standard", val events: Set<String> = VoicePreferences.events.keys)
object VoicePreferences {
    val events = linkedMapOf("start" to "Start navigation", "turn" to "Turn guidance", "exit" to "Roundabouts and exits", "off" to "Off route", "request" to "Recalculating", "success" to "New route", "failure" to "Rerouting failed", "gps" to "GPS lost/restored", "arrival" to "Arrival", "end" to "End navigation")
    private val _state = MutableStateFlow(VoiceSettings(events = events.keys.toSet()))
    val state = _state.asStateFlow()
    private var loaded = false
    fun load(context: Context) {
        if (loaded) return
        val p = context.getSharedPreferences("navigation_voice", Context.MODE_PRIVATE)
        _state.value = VoiceSettings(p.getBoolean("enabled", true), p.getString("language", "en-MY") ?: "en-MY", p.getFloat("rate", 1.1f).coerceIn(.7f,1.5f), p.getFloat("pitch",1f).coerceIn(.7f,1.3f), p.getBoolean("duck",true), p.getString("detail","standard") ?: "standard", p.getStringSet("events",events.keys)?.toSet() ?: events.keys)
        loaded = true
    }
    fun save(context: Context, value: VoiceSettings) {
        load(context)
        _state.value = value
        context.getSharedPreferences("navigation_voice", Context.MODE_PRIVATE).edit().putBoolean("enabled",value.enabled).putString("language",value.language).putFloat("rate",value.rate).putFloat("pitch",value.pitch).putBoolean("duck",value.duck).putString("detail",value.detail).putStringSet("events",value.events.toSet()).apply()
    }
}
