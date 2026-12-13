package com.cfmoto.carwithin

internal class GpsCallbackMetrics(private val start: Long, initialInteractive: Boolean) {
    private class Histogram {
        val bins = LongArray(302)
        var count = 0L; var peak = 0L; var mean = 0.0
        fun add(ns: Long) { if (ns < 0) return; val ms = ns / 1_000_000L
            val bucket = if (ms > 30_000) 301 else ((ms + 99) / 100).toInt()
            bins[bucket]++; count++; peak = maxOf(peak, ms); mean += (ms - mean) / count
        }
        fun percentile(p: Double): String { if (count == 0L) return "NONE"; val target = kotlin.math.ceil(count*p).toLong(); var sum = 0L
            for (i in bins.indices) { sum += bins[i]; if (sum >= target) return if (i == 301) ">30000" else (i*100).toString() }; return "NONE" }
        fun report() = "n=$count avg=$mean P50=${percentile(.5)} P95=${percentile(.95)} P99=${percentile(.99)} peak=$peak ms (P50/P95/P99 bucket upper bounds; >30000 is overflow)"
    }
    private class Group { var raw=0L; var accepted=0L; var dispatch=0L; var duration=0L
        val callback=Histogram(); val acceptedGap=Histogram(); val fixGap=Histogram(); val age=Histogram()
        var lastRaw: Long?=null; var lastAccepted: Long?=null; var lastFix: Long?=null
        var segmentStart=0L; var rawBoundary=0L; var acceptedBoundary=0L
        var initialRaw: Long?=null; var initialAccepted: Long?=null
        var trailingRaw=0L; var trailingAccepted=0L
        fun boundary(now: Long) {
            trailingRaw=now-(lastRaw ?: segmentStart); trailingAccepted=now-(lastAccepted ?: segmentStart)
            rawBoundary=maxOf(rawBoundary,trailingRaw); acceptedBoundary=maxOf(acceptedBoundary,trailingAccepted)
        }
        fun resetGaps() { lastRaw=null; lastAccepted=null; lastFix=null }
        fun add(r: GpsCallbackRecord) { if(lastRaw==null) { val gap=r.arrivalNanos-segmentStart; rawBoundary=maxOf(rawBoundary,gap); if(initialRaw==null) initialRaw=gap }; raw++; lastRaw?.let { callback.add(r.arrivalNanos-it) }; lastRaw=r.arrivalNanos
            if (r.rejection==null) { if(lastAccepted==null) { val gap=r.arrivalNanos-segmentStart; acceptedBoundary=maxOf(acceptedBoundary,gap); if(initialAccepted==null) initialAccepted=gap }; accepted++; if(r.realDispatch) dispatch++; lastAccepted?.let { acceptedGap.add(r.arrivalNanos-it) }; lastFix?.let { fixGap.add(r.fixNanos-it) }; lastAccepted=r.arrivalNanos; lastFix=r.fixNanos; age.add(r.arrivalNanos-r.fixNanos) }
        }
        fun report() = "durationNs=$duration raw=$raw accepted=$accepted dispatch=$dispatch rateHz=${if(duration>0) accepted*1e9/duration else 0.0}\nCallback gap: ${callback.report()}\nAccepted arrival gap: ${acceptedGap.report()}\nFix timestamp gap: ${fixGap.report()}\nAccepted age: ${age.report()}\nInitial raw/accepted ms=${initialRaw?.div(1_000_000) ?: "NONE"}/${initialAccepted?.div(1_000_000) ?: "NONE"}\nTrailing raw/accepted ms=${trailingRaw/1_000_000}/${trailingAccepted/1_000_000}\nEffective longest raw/accepted ms=${maxOf(callback.peak,rawBoundary/1_000_000)}/${maxOf(acceptedGap.peak,acceptedBoundary/1_000_000)}"
    }
    private data class Minute(val index: Long, var on: Long=0, var off: Long=0, var raw: Long=0, var accepted: Long=0, var peakGap: Long=0)
    private val minutes=java.util.ArrayDeque<Minute>(); private val all=Group(); private val on=Group(); private val off=Group()
    private val reasons=LongArray(GpsRejectionReason.values().size)
    private var interactive=initialInteractive; private var cursor=start; private var lastAccepted: Long?=null
    init { all.segmentStart=start; on.segmentStart=start; off.segmentStart=start }
    var screenCorrections=0L; private set
    private fun minute(i: Long): Minute { if(minutes.lastOrNull()?.index!=i) { if(minutes.size==180) minutes.removeFirst(); minutes.addLast(Minute(i)) }; return minutes.last() }
    fun advance(now: Long, screen: Boolean, inferred: Boolean=false) {
        if(now<cursor) return
        val delta=now-cursor; all.duration+=delta; (if(interactive) on else off).duration+=delta
        // Skip old minute detail after very long suspension; totals still include all time.
        var t=maxOf(cursor, start+maxOf(0L,(maxOf(start,now-1)-start)/60_000_000_000L-179)*60_000_000_000L)
        while(t<now) { val i=(t-start)/60_000_000_000L; val end=minOf(now,start+(i+1)*60_000_000_000L); val m=minute(i); if(interactive) m.on+=end-t else m.off+=end-t; t=end }
        cursor=now
        if(screen!=interactive) { if(inferred) screenCorrections++; (if(interactive) on else off).boundary(now); interactive=screen; (if(screen) on else off).apply { resetGaps(); segmentStart=now } }
    }
    fun add(r: GpsCallbackRecord) { advance(r.arrivalNanos,r.interactive,true); all.add(r); (if(r.interactive) on else off).add(r)
        val m=minute((r.arrivalNanos-start)/60_000_000_000L); m.raw++
        if(r.rejection==null) { m.accepted++; lastAccepted?.let { m.peakGap=maxOf(m.peakGap,(r.arrivalNanos-it)/1_000_000) }; lastAccepted=r.arrivalNanos } else reasons[r.rejection.ordinal]++
    }
    fun report(): String = buildString { all.boundary(cursor); (if(interactive) on else off).boundary(cursor); appendLine("ALL\n${all.report()}\nSCREEN ON\n${on.report()}\nSCREEN OFF\n${off.report()}"); appendLine("Inferred screen transitions: $screenCorrections"); appendLine("Rejected: ${reasons.sum()}"); GpsRejectionReason.values().forEach { appendLine("$it: ${reasons[it.ordinal]}") }; appendLine("Minute history (arrival gaps assigned to ending minute):"); minutes.forEach { appendLine("${it.index+1}: onMs=${it.on/1_000_000} offMs=${it.off/1_000_000} raw=${it.raw} accepted=${it.accepted} peakGapMs=${it.peakGap}") } }
}
