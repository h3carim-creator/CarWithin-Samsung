package com.cfmoto.carwithin

/** Read-only display data. No vehicle commands or GPS speed substitution. */
enum class TelemetrySource { VEHICLE, SIMULATION }
enum class TelemetryQuality { VALID, MISSING, STALE, INVALID, UNSUPPORTED, SOURCE_MISMATCH }
enum class TelemetryMode { REAL, PREVIEW }
enum class VehicleGearKind { NEUTRAL, FORWARD, PARK, REVERSE, DRIVE }
data class VehicleGear(val kind: VehicleGearKind, val number: Int? = null) {
    init { require(if (kind == VehicleGearKind.FORWARD) number != null && number > 0 else number == null) }
    fun label(): String = when (kind) {
        VehicleGearKind.NEUTRAL -> "N"
        VehicleGearKind.FORWARD -> number.toString()
        VehicleGearKind.PARK -> "P"
        VehicleGearKind.REVERSE -> "R"
        VehicleGearKind.DRIVE -> "D"
    }
}
data class VehicleTurnSignals(val left: Boolean, val right: Boolean)

/** Timestamp must use the same monotonic clock as the consumer (Android elapsedRealtime). */
data class TelemetrySample<T>(val value: T, val receivedAtMs: Long, val source: TelemetrySource)
data class TelemetryReading<T>(val value: T?, val quality: TelemetryQuality)

/** Provisional freshness limits; tune against the actual adapter update rates. */
data class TelemetryTimeouts(val motionMs: Long = 2000, val fuelMs: Long = 30000, val warningMs: Long = 3000) {
    init { require(motionMs > 0 && fuelMs > 0 && warningMs > 0) }
}

data class VehicleTelemetry(
    val profileId: String,
    val speedKmh: TelemetrySample<Double>? = null,
    val rpm: TelemetrySample<Int>? = null,
    val gear: TelemetrySample<VehicleGear>? = null,
    val fuelPercent: TelemetrySample<Double>? = null,
    val absWarning: TelemetrySample<Boolean>? = null,
    val engineWarning: TelemetrySample<Boolean>? = null,
    val coolantWarning: TelemetrySample<Boolean>? = null,
    val turnSignals: TelemetrySample<VehicleTurnSignals>? = null,
    val highBeam: TelemetrySample<Boolean>? = null,
    val oilPressureWarning: TelemetrySample<Boolean>? = null
) {
    fun evaluate(profile: VehicleProfile, mode: TelemetryMode, nowMs: Long,
                 timeouts: TelemetryTimeouts = TelemetryTimeouts()): VehicleTelemetryState {
        require(nowMs >= 0)
        val expected = if (mode == TelemetryMode.REAL) TelemetrySource.VEHICLE else TelemetrySource.SIMULATION
        fun <T> read(signal: VehicleSignal, sample: TelemetrySample<T>?, timeout: Long,
                     valid: (T) -> Boolean = { true }): TelemetryReading<T> {
            val quality = when {
                profileId != profile.id || (mode == TelemetryMode.REAL && profile.previewOnly) -> TelemetryQuality.SOURCE_MISMATCH
                profile.capability(signal) == CapabilityStatus.UNSUPPORTED -> TelemetryQuality.UNSUPPORTED
                sample == null -> TelemetryQuality.MISSING
                sample.source != expected -> TelemetryQuality.SOURCE_MISMATCH
                sample.receivedAtMs < 0 || sample.receivedAtMs > nowMs || !valid(sample.value) -> TelemetryQuality.INVALID
                nowMs - sample.receivedAtMs > timeout -> TelemetryQuality.STALE
                else -> TelemetryQuality.VALID
            }
            return TelemetryReading(if (quality == TelemetryQuality.VALID) sample?.value else null, quality)
        }
        val fuel = read(VehicleSignal.FUEL_PERCENT, fuelPercent, timeouts.fuelMs) { it.isFinite() && it in 0.0..100.0 }
        return VehicleTelemetryState(
            profileId = profile.id, mode = mode,
            speedKmh = read(VehicleSignal.SPEED, speedKmh, timeouts.motionMs) { it.isFinite() && it >= 0 },
            // A scale or redline is not a validity ceiling. Do not hide actual over-range RPM.
            rpm = read(VehicleSignal.RPM, rpm, timeouts.motionMs) { it >= 0 },
            gear = read(VehicleSignal.GEAR, gear, timeouts.motionMs) {
                val n = it.number
                val max = profile.maxGear
                (n == null || max == null || n <= max) &&
                    (profile.transmission != VehicleTransmission.MANUAL || it.kind in listOf(VehicleGearKind.NEUTRAL, VehicleGearKind.FORWARD))
            },
            fuelPercent = fuel, fuelWarning = profile.fuel.warning(fuel.value),
            absWarning = read(VehicleSignal.ABS, absWarning, timeouts.warningMs),
            engineWarning = read(VehicleSignal.ENGINE_WARNING, engineWarning, timeouts.warningMs),
            coolantWarning = read(VehicleSignal.COOLANT_WARNING, coolantWarning, timeouts.warningMs),
            turnSignals = read(VehicleSignal.TURN_SIGNALS, turnSignals, timeouts.warningMs),
            highBeam = read(VehicleSignal.HIGH_BEAM, highBeam, timeouts.warningMs),
            oilPressureWarning = read(VehicleSignal.OIL_PRESSURE, oilPressureWarning, timeouts.warningMs)
        )
    }
}

data class VehicleTelemetryState(
    val profileId: String,
    val mode: TelemetryMode,
    val speedKmh: TelemetryReading<Double>,
    val rpm: TelemetryReading<Int>,
    val gear: TelemetryReading<VehicleGear>,
    val fuelPercent: TelemetryReading<Double>,
    val fuelWarning: VehicleFuelWarning,
    val absWarning: TelemetryReading<Boolean>,
    val engineWarning: TelemetryReading<Boolean>,
    val coolantWarning: TelemetryReading<Boolean>,
    val turnSignals: TelemetryReading<VehicleTurnSignals>,
    val highBeam: TelemetryReading<Boolean>,
    val oilPressureWarning: TelemetryReading<Boolean>
)
