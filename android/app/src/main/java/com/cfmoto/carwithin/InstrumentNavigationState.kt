package com.cfmoto.carwithin

/** Immutable render snapshot. No Android lifecycle, vehicle commands or GPS speed fallback. */
enum class InstrumentTheme { DAY, NIGHT, AUTO }
enum class InstrumentGuidanceStatus { IDLE, WAITING_GPS, NAVIGATING, OFF_ROUTE, REROUTING, REROUTE_FAILED, ARRIVED }
enum class InstrumentPlayback { PLAYING, PAUSED, NONE }
enum class InstrumentRouteSource { REAL, SIMULATION, UNKNOWN }

data class InstrumentMedia(
    val title: String = "",
    val playback: InstrumentPlayback = InstrumentPlayback.NONE,
    val receivedAtMs: Long = -1
)
data class InstrumentPosition(val latitude: Double, val longitude: Double)
data class InstrumentTurn(val type: Int, val instruction: String, val streetName: String, val distanceMeters: Double)
data class InstrumentNavigationState(
    val profile: VehicleProfile,
    val mode: TelemetryMode,
    val vehicle: VehicleTelemetryState,
    val theme: InstrumentTheme,
    val night: Boolean,
    val clockMillis: Long,
    val guidanceStatus: InstrumentGuidanceStatus,
    val primaryTurn: InstrumentTurn?,
    val nextTurn: InstrumentTurn?,
    val remainingDistanceMeters: Double?,
    val etaMillis: Long?,
    val position: InstrumentPosition?,
    val bearing: Float?,
    val positionReliable: Boolean,
    val routePoints: List<InstrumentPosition>,
    val media: InstrumentMedia?,
    val routeSource: InstrumentRouteSource
) {
    val previewOnly: Boolean get() = mode == TelemetryMode.PREVIEW
    val expandMap: Boolean get() = media == null
}

object InstrumentStateFactory {
    /** Caller must supply a coherent engine/route snapshot and explicit route provenance.
     * Rebuild periodically with elapsedRealtime, even if no new samples arrive.
     */
    fun build(
        profile: VehicleProfile,
        mode: TelemetryMode,
        telemetry: VehicleTelemetry,
        navigation: NavigationState,
        route: MotorcycleRoute?,
        routeSource: InstrumentRouteSource,
        nowElapsedMs: Long,
        nowWallMillis: Long,
        theme: InstrumentTheme = InstrumentTheme.AUTO,
        autoNight: Boolean = false,
        media: InstrumentMedia? = null,
        rerouting: Boolean = false,
        rerouteFailed: Boolean = false,
        timeouts: TelemetryTimeouts = TelemetryTimeouts()
    ): InstrumentNavigationState {
        require(nowElapsedMs >= 0 && nowWallMillis >= 0)
        require(mode != TelemetryMode.REAL || !profile.previewOnly)
        val expected = if (mode == TelemetryMode.REAL) InstrumentRouteSource.REAL else InstrumentRouteSource.SIMULATION
        val expectedOrigin = if (mode == TelemetryMode.REAL) NavigationRouteOrigin.REAL else NavigationRouteOrigin.SIMULATION
        val accepted = routeSource == expected && route != null && route.origin == expectedOrigin
        val nav = if (accepted) navigation else NavigationState()
        val safeRoute = if (accepted) route else null
        val status = when {
            nav.arrived || nav.status == NavigationStatus.ARRIVED -> InstrumentGuidanceStatus.ARRIVED
            !nav.active -> InstrumentGuidanceStatus.IDLE
            !nav.gpsReliable || nav.status == NavigationStatus.WAITING_GPS -> InstrumentGuidanceStatus.WAITING_GPS
            rerouting -> InstrumentGuidanceStatus.REROUTING
            rerouteFailed && nav.offRoute -> InstrumentGuidanceStatus.REROUTE_FAILED
            nav.offRoute || nav.status == NavigationStatus.OFF_ROUTE -> InstrumentGuidanceStatus.OFF_ROUTE
            nav.status == NavigationStatus.NAVIGATING -> InstrumentGuidanceStatus.NAVIGATING
            else -> InstrumentGuidanceStatus.IDLE
        }
        fun distance(value: Double): Double? = value.takeIf { it.isFinite() && it >= 0 }
        val guidance = status == InstrumentGuidanceStatus.NAVIGATING && safeRoute != null
        val primary = if (guidance && nav.instruction.isNotBlank()) distance(nav.distanceToNextTurnMeters)?.let {
            InstrumentTurn(nav.maneuverType, nav.instruction, nav.streetName, it)
        } else null
        // Next cue distance is relative to the primary maneuver, not the current position.
        val current = safeRoute?.maneuvers?.getOrNull(nav.maneuverIndex)
        val following = safeRoute?.maneuvers?.getOrNull(nav.maneuverIndex + 1)
        val next = if (primary != null && current != null && following != null &&
            current.type == primary.type && following.instruction.isNotBlank() && following.type in 9..16) {
            distance(current.distanceKm * 1000)?.takeIf { it <= 300 }?.let {
                InstrumentTurn(following.type, following.instruction, following.streetNames.firstOrNull().orEmpty(), it)
            }
        } else null
        fun point(lat: Double, lon: Double): InstrumentPosition? =
            if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) InstrumentPosition(lat, lon) else null
        val position = nav.currentPosition?.let { point(it.latitude, it.longitude) }
        val points = safeRoute?.points?.mapNotNull { point(it.latitude, it.longitude) }.orEmpty()
        val freshMedia = media?.takeIf { it.playback != InstrumentPlayback.NONE && it.title.isNotBlank() &&
            it.receivedAtMs in 0..nowElapsedMs && nowElapsedMs - it.receivedAtMs <= 30000 }
        return InstrumentNavigationState(profile, mode, telemetry.evaluate(profile, mode, nowElapsedMs, timeouts),
            theme, theme == InstrumentTheme.NIGHT || (theme == InstrumentTheme.AUTO && autoNight), nowWallMillis,
            status, primary, next, if (guidance) distance(nav.remainingDistanceMeters) else if (status == InstrumentGuidanceStatus.ARRIVED) 0.0 else null,
            nav.etaMillis.takeIf { guidance && it > 0 }, position,
            nav.bearing?.takeIf { nav.gpsReliable && it.isFinite() && it >= 0 && it < 360 },
            nav.gpsReliable && position != null, points, freshMedia, if (accepted) routeSource else InstrumentRouteSource.UNKNOWN)
    }
}
