package com.cfmoto.carwithin

/** Pure decision policy. No access to services, tickets or vehicle output. */
internal object GateSafetyChecks {
    enum class Reason { SESSION_CHANGED, EXPIRED, ROUTE_MISMATCH, ROUTE_SOURCE_INVALID, GPS_CHANGED, REROUTE_CHANGED, STATE_CHANGED }
    data class Facts(val sessionMatches: Boolean = true, val fresh: Boolean = true,
        val routeMatches: Boolean = true, val realOrigin: Boolean = true,
        val gpsMatches: Boolean = true, val rerouteMatches: Boolean = true,
        val stateMatches: Boolean = true)
    fun fresh(now: Long, at: Long, limit: Long) = at >= 0 && now >= at && now - at <= limit
    fun validate(f: Facts): Reason? = when {
        !f.sessionMatches -> Reason.SESSION_CHANGED
        !f.fresh -> Reason.EXPIRED
        !f.routeMatches -> Reason.ROUTE_MISMATCH
        !f.realOrigin -> Reason.ROUTE_SOURCE_INVALID
        !f.gpsMatches -> Reason.GPS_CHANGED
        !f.rerouteMatches -> Reason.REROUTE_CHANGED
        !f.stateMatches -> Reason.STATE_CHANGED
        else -> null
    }
    fun callbackCurrent(expectedGeneration: Long, actualGeneration: Long,
        expectedSession: Long, actualSession: Long): Boolean =
        expectedGeneration == actualGeneration && expectedSession == actualSession

    data class Check(val name: String, val passed: Boolean)
    fun runTests(): List<Check> {
        val out = mutableListOf<Check>()
        fun test(name: String, passed: Boolean) { out.add(Check(name, passed)) }
        val f = Facts()
        test("Valid facts", validate(f) == null)
        for (age in listOf(1999L, 2000L, 2001L)) {
            test("Ticket age $age", validate(f.copy(fresh = fresh(10000 + age, 10000, 2000))) == if (age <= 2000) null else Reason.EXPIRED)
        }
        test("Future ticket", !fresh(9999, 10000, 2000))
        test("Negative timestamp", !fresh(10000, -1, 2000))
        for (age in listOf(2999L, 3000L, 3001L)) {
            test("GPS age $age", validate(f.copy(gpsMatches = fresh(10000 + age, 10000, 3000))) == if (age <= 3000) null else Reason.GPS_CHANGED)
        }
        test("New GPS fix", validate(f.copy(gpsMatches = false)) == Reason.GPS_CHANGED)
        test("Old session", validate(f.copy(sessionMatches = false)) == Reason.SESSION_CHANGED)
        test("Changed route", validate(f.copy(routeMatches = false)) == Reason.ROUTE_MISMATCH)
        test("Simulation origin", validate(f.copy(realOrigin = false)) == Reason.ROUTE_SOURCE_INVALID)
        test("Unknown origin", validate(f.copy(realOrigin = false)) == Reason.ROUTE_SOURCE_INVALID)
        test("Reroute changed", validate(f.copy(rerouteMatches = false)) == Reason.REROUTE_CHANGED)
        test("State changed", validate(f.copy(stateMatches = false)) == Reason.STATE_CHANGED)
        test("Session before expiry", validate(f.copy(sessionMatches = false, fresh = false)) == Reason.SESSION_CHANGED)
        test("Current callback", callbackCurrent(2, 2, 7, 7))
        test("Old generation callback", !callbackCurrent(1, 2, 7, 7))
        test("Old session callback", !callbackCurrent(2, 2, 6, 7))
        test("Old generation and session", !callbackCurrent(1, 2, 6, 7))
        return out
    }
}
