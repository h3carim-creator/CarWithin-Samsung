package com.cfmoto.carwithin

import android.content.Context
import android.content.res.Configuration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class InstrumentMapPerformance(val label: String, val fps: Int) {
    ECO("Eco", 2), BALANCED("Balanced", 5), PERFORMANCE("Performance", 10);
    val intervalMs: Long get() = 1000L / fps
}

/** Display preferences only; no ECU commands or telemetry overrides. */
data class InstrumentSettings(
    val vehicleId: String = VehicleProfiles.CFMOTO_450CL_C.id,
    val theme: InstrumentTheme = InstrumentTheme.AUTO,
    val showMusic: Boolean = true,
    val showSafeArea: Boolean = false,
    val mapPerformance: InstrumentMapPerformance = InstrumentMapPerformance.PERFORMANCE
) {
    val profile: VehicleProfile get() = VehicleProfiles.find(vehicleId)
        ?: VehicleProfiles.CFMOTO_450CL_C
    fun resolveNight(systemNight: Boolean): Boolean = when (theme) {
        InstrumentTheme.DAY -> false
        InstrumentTheme.NIGHT -> true
        InstrumentTheme.AUTO -> systemNight
    }
    fun resolveNight(context: Context): Boolean = resolveNight(
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    )
    fun filterMedia(media: InstrumentMedia?): InstrumentMedia? = if (showMusic) media else null
}

/** One process-wide store. Initialize from an application or Activity context before use. */
object InstrumentPreferences {
    private const val FILE = "instrument_settings_v1"
    private val _state = MutableStateFlow(InstrumentSettings())
    val state = _state.asStateFlow()
    private var prefs: android.content.SharedPreferences? = null

    @Synchronized fun initialize(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val values = p.all
        val id = values["vehicle_id"] as? String
        val profile = id?.let(VehicleProfiles::find)?.takeUnless { it.previewOnly }
            ?: VehicleProfiles.CFMOTO_450CL_C
        val theme = InstrumentTheme.values().firstOrNull { it.name == values["theme"] }
            ?: InstrumentTheme.AUTO
        _state.value = InstrumentSettings(profile.id, theme,
            values["show_music"] as? Boolean ?: true,
            values["show_safe_area"] as? Boolean ?: false,
            InstrumentMapPerformance.values().firstOrNull { it.name == values["map_performance"] }
                ?: InstrumentMapPerformance.PERFORMANCE)
        prefs = p
    }

    @Synchronized fun update(transform: (InstrumentSettings) -> InstrumentSettings) {
        val p = checkNotNull(prefs) { "Initialize InstrumentPreferences first" }
        val next = transform(_state.value)
        val profile = VehicleProfiles.find(next.vehicleId)
        require(profile != null && !profile.previewOnly) { "Unknown or preview-only vehicle" }
        p.edit().putString("vehicle_id", next.vehicleId)
            .putString("theme", next.theme.name)
            .putBoolean("show_music", next.showMusic)
            .putBoolean("show_safe_area", next.showSafeArea)
            .putString("map_performance", next.mapPerformance.name).apply()
        _state.value = next
    }
    fun selectVehicle(id: String) = update { it.copy(vehicleId = id) }
    fun setTheme(theme: InstrumentTheme) = update { it.copy(theme = theme) }
    fun setShowMusic(value: Boolean) = update { it.copy(showMusic = value) }
    fun setShowSafeArea(value: Boolean) = update { it.copy(showSafeArea = value) }
    fun setMapPerformance(value: InstrumentMapPerformance) = update { it.copy(mapPerformance = value) }
    fun reset() = update { InstrumentSettings() }
}
