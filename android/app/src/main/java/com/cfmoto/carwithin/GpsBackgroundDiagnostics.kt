package com.cfmoto.carwithin

import android.os.PowerManager
import android.os.SystemClock

// Main-looper confined; no coordinates or Location objects retained.
internal class GpsBackgroundDiagnostics(private val power: PowerManager, private val id: Long, val requested: Boolean) {
    private val start=SystemClock.elapsedRealtimeNanos()
    private val suspendStart=SystemClock.elapsedRealtime()-SystemClock.uptimeMillis()
    private val history=GpsCallbackHistory()
    private val metrics=GpsCallbackMetrics(start,power.isInteractive)
    internal val wake=GpsWakeLockController({
        val lock=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"CarWithin:RealGps").apply { setReferenceCounted(false) }
        object : GpsWakeLockBackend {
            override fun isHeld()=lock.isHeld
            override fun acquire(timeoutMs: Long)=lock.acquire(timeoutMs)
            override fun release()=lock.release()
        }
    }, { SystemClock.elapsedRealtime() })
    private var sequence=0L
    private var ended: GpsObservationStop?=null
    private var suspendEnd=0L
    private var everHeld=false
    private var providerChanges=0
    fun tick() { if(ended!=null) return; metrics.advance(SystemClock.elapsedRealtimeNanos(),power.isInteractive,true); check(wake.tick(requested)) { "GPS WakeLock acquisition/renewal failed" }; everHeld=everHeld||wake.everHeld }
    fun screenChanged() { if(ended==null) metrics.advance(SystemClock.elapsedRealtimeNanos(),power.isInteractive) }
    fun providerChanged() { if(ended==null) providerChanges++ }
    fun record(fix: Long, arrival: Long, accuracy: Float?, provider: String?, mock: Boolean, reason: GpsRejectionReason?, session: Long, dispatch: Boolean) {
        if(ended!=null) return
        val r=GpsCallbackRecord(++sequence,id,fix,arrival,power.isInteractive,accuracy,provider,mock,reason,session,dispatch,wake.held)
        history.add(r); metrics.add(r)
    }
    fun stop(reason: GpsObservationStop) { if(ended!=null) return; ended=reason; try { metrics.advance(SystemClock.elapsedRealtimeNanos(),power.isInteractive,true); suspendEnd=SystemClock.elapsedRealtime()-SystemClock.uptimeMillis()-suspendStart } finally { wake.release() } }
    fun fullHistory(): String = history.snapshot().joinToString("\n")
    fun report(): String = buildString { appendLine("REAL GPS observation $id: ${ended ?: "RUNNING"}"); appendLine("Wake requested=$requested held=${wake.held} everHeld=${everHeld||wake.everHeld} errors=${wake.errors} releaseFailed=${wake.releaseFailed} cleanupPending=${ended!=null && !wake.safe} releaseAttempts=${wake.attempts}"); appendLine("CPU suspend estimate ms=${if(ended!=null) suspendEnd else SystemClock.elapsedRealtime()-SystemClock.uptimeMillis()-suspendStart}"); appendLine("Provider changes=$providerChanges"); appendLine("History retained=${history.snapshot().size} overwritten=${history.overwritten}"); appendLine(metrics.report()); appendLine("Recent callbacks (monotonic timestamps; no coordinates):"); history.snapshot().takeLast(20).forEach { appendLine(it) } }
}
