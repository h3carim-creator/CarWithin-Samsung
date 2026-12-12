package com.cfmoto.carwithin

import android.os.PowerManager
import android.os.SystemClock

internal class GpsWakeLockController(private val power: PowerManager) {
    private var lock: PowerManager.WakeLock?=null
    private var renewAt=0L
    var errors=0; private set
    val held: Boolean get() = lock?.isHeld == true
    var releaseFailed=false; private set
    fun tick(requested: Boolean) {
        if(!requested) { release(); return }
        try { val w=lock ?: power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"CarWithin:RealGps").apply { setReferenceCounted(false) }.also { lock=it }
            val now=SystemClock.elapsedRealtime(); if(!w.isHeld || now>=renewAt) { w.acquire(120_000L); renewAt=now+60_000L }
        } catch(e: Exception) { errors++; release() }
    }
    fun release() { try { if(held) lock?.release(); releaseFailed=held; if(!releaseFailed) { lock=null; renewAt=0 } else errors++ } catch(e: Exception) { errors++; releaseFailed=true } }
}
