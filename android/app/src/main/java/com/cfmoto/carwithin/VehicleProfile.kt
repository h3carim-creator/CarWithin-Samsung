package com.cfmoto.carwithin

/** Display configuration only. Never controls the vehicle or ECU. */
enum class VehicleTransmission { MANUAL, CVT, AUTOMATIC, UNKNOWN }
enum class InstrumentShape { CIRCULAR, RECTANGULAR }
enum class CapabilityStatus { UNKNOWN, SUPPORTED, UNSUPPORTED }
enum class VehicleSignal { SPEED, RPM, GEAR, FUEL_PERCENT, ABS, ENGINE_WARNING, COOLANT_WARNING, TURN_SIGNALS, HIGH_BEAM, OIL_PRESSURE }

data class VehicleTachometerProfile(
    val maxRpm: Int? = null,
    val redlineRpm: Int? = null,
    val revLimiterRpm: Int? = null,
    val majorTickRpm: Int? = null
) {
    init {
        require(listOfNotNull(maxRpm, redlineRpm, revLimiterRpm, majorTickRpm).all { it > 0 })
        require(maxRpm == null || redlineRpm == null || redlineRpm <= maxRpm)
        require(maxRpm == null || majorTickRpm == null || majorTickRpm <= maxRpm)
    }

    /** No scale is invented when the vehicle specification is unknown. */
    fun majorTicks(): List<Int> {
        val limit = maxRpm ?: return emptyList()
        val step = majorTickRpm ?: listOf(500, 1000, 2000, 2500, 5000, 10000)
            .firstOrNull { limit / it <= 10 } ?: limit
        require(limit / step <= 1000) { "Too many tachometer ticks" }
        val ticks = (0..limit step step).toMutableList()
        if (ticks.last() != limit) ticks.add(limit)
        return ticks
    }
}

data class VehicleFuelProfile(
    val capacityLitres: Double? = null,
    val lowPercent: Int = 15,
    val criticalPercent: Int = 5,
    val voiceWarning: Boolean = false
) {
    init {
        require(capacityLitres == null || (capacityLitres.isFinite() && capacityLitres > 0))
        require(criticalPercent in 1..99 && lowPercent in 1..100 && criticalPercent < lowPercent)
    }
    fun warning(percent: Double?): VehicleFuelWarning = when {
        percent == null || !percent.isFinite() || percent !in 0.0..100.0 -> VehicleFuelWarning.UNKNOWN
        percent < criticalPercent -> VehicleFuelWarning.CRITICAL
        percent < lowPercent -> VehicleFuelWarning.LOW
        else -> VehicleFuelWarning.NORMAL
    }
}
enum class VehicleFuelWarning { UNKNOWN, NORMAL, LOW, CRITICAL }

data class VehicleDisplayProfile(
    val widthPx: Int,
    val heightPx: Int,
    val shape: InstrumentShape,
    val safeInsetFraction: Double = 0.10,
    val centerOffsetXPx: Int = 0,
    val centerOffsetYPx: Int = 0,
    val calibrated: Boolean = false
) {
    init {
        require(widthPx > 0 && heightPx > 0)
        require(safeInsetFraction.isFinite() && safeInsetFraction in 0.0..0.45)
        require(kotlin.math.abs(centerOffsetXPx.toLong()) < widthPx / 2.0)
        require(kotlin.math.abs(centerOffsetYPx.toLong()) < heightPx / 2.0)
    }
    val centerX: Double get() = widthPx / 2.0 + centerOffsetXPx
    val centerY: Double get() = heightPx / 2.0 + centerOffsetYPx
    val safeHalfWidth: Double get() = minOf(centerX, widthPx - centerX) * (1 - safeInsetFraction)
    val safeHalfHeight: Double get() = minOf(centerY, heightPx - centerY) * (1 - safeInsetFraction)
    val safeRadius: Double get() = minOf(safeHalfWidth, safeHalfHeight)

    /** Check measured element bounds, not just its anchor point. */
    fun containsBounds(left: Double, top: Double, right: Double, bottom: Double): Boolean {
        if (!listOf(left, top, right, bottom).all { it.isFinite() } || left > right || top > bottom) return false
        return listOf(left to top, left to bottom, right to top, right to bottom).all { (x, y) ->
            val dx = x - centerX
            val dy = y - centerY
            when (shape) {
                InstrumentShape.CIRCULAR -> dx * dx + dy * dy <= safeRadius * safeRadius
                InstrumentShape.RECTANGULAR -> kotlin.math.abs(dx) <= safeHalfWidth && kotlin.math.abs(dy) <= safeHalfHeight
            }
        }
    }
}

data class VehicleProfile(
    val id: String,
    val manufacturer: String,
    val model: String,
    val modelYear: Int? = null,
    val transmission: VehicleTransmission = VehicleTransmission.UNKNOWN,
    val maxGear: Int? = null,
    val tachometer: VehicleTachometerProfile = VehicleTachometerProfile(),
    val fuel: VehicleFuelProfile = VehicleFuelProfile(),
    val display: VehicleDisplayProfile,
    val telemetryAdapterId: String? = null,
    val capabilities: Map<VehicleSignal, CapabilityStatus> = emptyMap(),
    val previewOnly: Boolean = false
) {
    init {
        require(id.isNotBlank() && manufacturer.isNotBlank() && model.isNotBlank())
        require(maxGear == null || maxGear > 0)
    }
    fun capability(signal: VehicleSignal): CapabilityStatus = capabilities[signal] ?: CapabilityStatus.UNKNOWN
}

object VehicleProfiles {
    /** Candidate output geometry; original vehicle specifications and telemetry are unverified. */
    val CFMOTO_450CL_C = VehicleProfile(
        id = "cfmoto_450cl_c",
        manufacturer = "CFMOTO",
        model = "450CL-C",
        transmission = VehicleTransmission.MANUAL,
        maxGear = 6,
        display = VehicleDisplayProfile(544, 512, InstrumentShape.CIRCULAR)
    )

    /** Explicitly synthetic configuration for parked/phone preview only. */
    val DEMO = CFMOTO_450CL_C.copy(
        id = "demo_preview",
        model = "SIMULATION ONLY",
        tachometer = VehicleTachometerProfile(maxRpm = 10000, redlineRpm = 8500),
        previewOnly = true
    )

    val productionCandidates: List<VehicleProfile> = listOf(CFMOTO_450CL_C)
    fun find(id: String): VehicleProfile? = productionCandidates.firstOrNull { it.id == id }
}
