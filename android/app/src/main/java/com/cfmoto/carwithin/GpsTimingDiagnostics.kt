package com.cfmoto.carwithin

/** Bounded foreground polling statistics, not a GPS callback history. */
internal class GpsTimingDiagnostics(private val start: Long) {
    private var samples = 0L
    private var missing = 0L
    private var invalid = 0L
    private var future = 0L
    private var stale = 0L
    private var changes = 0L
    private var backwards = 0L
    private var last: Long? = null
    private var count = 0L
    private var min = Long.MAX_VALUE
    private var max = 0L
    private var mean = 0.0
    fun sample(now: Long, fix: Long?) {
        samples++
        if (fix == null) { missing++; return }
        val age = GpsTimePolicy.ageNanos(now, fix)
        if (age == null) { invalid++; return }
        if (fix != last) {
            if (last?.let { fix < it } == true) backwards++
            changes++
            last = fix
        }
        if (age < 0L) { future++; return }
        if (age > GpsTimePolicy.GUIDANCE_NS) stale++
        count++
        min = minOf(min, age); max = maxOf(max, age)
        mean += (age.toDouble() - mean) / count
    }
    fun report(now: Long): String = buildString {
        appendLine("GPS Timing Diagnostics (foreground polling)")
        appendLine("Observation duration: ${(now-start)/1_000_000_000L} s")
        appendLine("Total samples: $samples")
        appendLine("Observed fix timestamp changes (including first): $changes")
        appendLine("Minimum GPS age: ${if(count == 0L) "—" else "${min/1_000_000L} ms"}")
        appendLine("Maximum GPS age: ${if(count == 0L) "—" else "${max/1_000_000L} ms"}")
        appendLine("Average GPS age: ${if(count == 0L) "—" else "${mean/1_000_000.0} ms"}")
        appendLine("Negative age samples: $future")
        appendLine("Future timestamp samples: $future")
        appendLine("Non-monotonic timestamp changes: $backwards")
        appendLine("Stale samples (>3 s): $stale")
        appendLine("Missing GPS samples: $missing")
        append("Invalid timestamp samples: $invalid")
    }
}
