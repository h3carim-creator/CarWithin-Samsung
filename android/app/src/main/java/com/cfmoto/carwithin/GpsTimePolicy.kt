package com.cfmoto.carwithin

internal object GpsTimePolicy {
    const val NS_PER_MS = 1_000_000L
    const val NAVIGATION_NS = 10_000_000_000L
    const val GUIDANCE_NS = 3_000_000_000L
    fun ageNanos(now: Long, fix: Long): Long? =
        if (now < 0L || fix <= 0L) null else now - fix
    fun fresh(now: Long, fix: Long, limit: Long): Boolean {
        val age = ageNanos(now, fix) ?: return false
        return age >= 0L && age <= limit
    }
    fun displayAge(now: Long, fix: Long): String {
        val age = ageNanos(now, fix) ?: return "INVALID_TIMESTAMP"
        return if (age < 0L) "FUTURE ($age ns)" else "${age / NS_PER_MS} ms"
    }
}
