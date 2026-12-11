package com.cfmoto.carwithin

/** Fixed-size session statistics. All calls are serialized by the controller lock. */
class InstrumentMapMetrics {
    data class Distribution(val count: Long = 0, val average: Double = 0.0,
        val p50: Long = 0, val p95: Long = 0, val p99: Long = 0, val peak: Long = 0,
        val over200: Long = 0, val over500: Long = 0, val over1000: Long = 0)
    data class Report(val gaps: Distribution = Distribution(), val snapshots: Distribution = Distribution(),
        val ages: Distribution = Distribution(), val failures: Long = 0, val timeouts: Long = 0,
        val rejected: Long = 0, val expiredEvents: Long = 0, val noMapFrames: Long = 0,
        val stalePublishedFrames: Long = 0, val lastPublishedMapAgeMs: Long? = null)
    private class Histogram {
        // 10 ms buckets through 10 s, plus overflow. Quantiles are bucket upper bounds.
        private val bins = LongArray(1001)
        private var n = 0L; private var sum = 0.0; private var peak = 0L
        private var a = 0L; private var b = 0L; private var c = 0L
        fun add(ms: Long) {
            val v = ms.coerceAtLeast(0L)
            val index = if (v > 10000L) 1000 else ((v.coerceAtLeast(1L) - 1L) / 10L).toInt()
            bins[index]++; n++; sum += v; peak = maxOf(peak, v)
            if (v > 200) a++; if (v > 500) b++; if (v > 1000) c++
        }
        fun summary(): Distribution {
            if (n == 0L) return Distribution()
            fun q(p: Double): Long {
                val rank = kotlin.math.ceil(n * p).toLong(); var total = 0L
                for (i in bins.indices) { total += bins[i]; if (total >= rank) return if (i == 1000) peak else minOf(peak, (i + 1L) * 10L) }
                return peak
            }
            return Distribution(n, sum / n, q(.5), q(.95), q(.99), peak, a, b, c)
        }
    }
    private var gaps = Histogram(); private var snapshots = Histogram(); private var ages = Histogram()
    private var failures = 0L; private var timeouts = 0L; private var rejected = 0L
    private var expired = 0L; private var noMap = 0L; private var stale = 0L; private var lastAge: Long? = null
    fun reset() { gaps = Histogram(); snapshots = Histogram(); ages = Histogram(); failures = 0; timeouts = 0; rejected = 0; expired = 0; noMap = 0; stale = 0; lastAge = null }
    fun gap(ms: Long) = gaps.add(ms)
    fun result(durationMs: Long?, failure: String?, rejected: Boolean) {
        if (durationMs != null) snapshots.add(durationMs)
        if (failure != null) { failures++; if (failure == "Map rendering timed out") timeouts++ }
        if (rejected) this.rejected++
    }
    fun expired() { expired++ }
    fun frame(age: Long?) { lastAge = age; if (age == null) noMap++ else { ages.add(age); if (age !in 0L..5000L) stale++ } }
    fun report() = Report(gaps.summary(), snapshots.summary(), ages.summary(), failures, timeouts, rejected, expired, noMap, stale, lastAge)
}
