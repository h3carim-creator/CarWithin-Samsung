package com.cfmoto.carwithin

internal enum class GpsRejectionReason {
    SERVICE_NOT_RUNNING, PROVIDER_DISABLED, WRONG_PROVIDER, MOCK_LOCATION,
    INVALID_TIMESTAMP, FUTURE_TIMESTAMP, STALE_FIX, INVALID_COORDINATES,
    MISSING_ACCURACY, INVALID_ACCURACY, LOW_ACCURACY, DUPLICATE_TIMESTAMP, NON_MONOTONIC_TIMESTAMP
}
internal object GpsInputPolicy {
    fun reject(running: Boolean, enabled: Boolean, provider: String?, mock: Boolean,
               now: Long, fix: Long, last: Long, lat: Double, lon: Double,
               accuracy: Float?): GpsRejectionReason? = when {
        !running -> GpsRejectionReason.SERVICE_NOT_RUNNING
        !enabled -> GpsRejectionReason.PROVIDER_DISABLED
        provider != "gps" -> GpsRejectionReason.WRONG_PROVIDER
        mock -> GpsRejectionReason.MOCK_LOCATION
        now < 0 || fix <= 0 -> GpsRejectionReason.INVALID_TIMESTAMP
        fix > now -> GpsRejectionReason.FUTURE_TIMESTAMP
        !GpsTimePolicy.fresh(now, fix, GpsTimePolicy.NAVIGATION_NS) -> GpsRejectionReason.STALE_FIX
        !lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0 -> GpsRejectionReason.INVALID_COORDINATES
        accuracy == null -> GpsRejectionReason.MISSING_ACCURACY
        !accuracy.isFinite() || accuracy < 0 -> GpsRejectionReason.INVALID_ACCURACY
        accuracy > 50 -> GpsRejectionReason.LOW_ACCURACY
        fix == last -> GpsRejectionReason.DUPLICATE_TIMESTAMP
        fix < last -> GpsRejectionReason.NON_MONOTONIC_TIMESTAMP
        else -> null
    }
}
