package com.cfmoto.carwithin

// Main-thread confined. A failed status query is never evidence of release.
internal class GpsWakeLockController(private val factory: () -> GpsWakeLockBackend, private val clock: () -> Long) {
    private var lock: GpsWakeLockBackend? = null
    private var renewAt = 0L
    private var stopped = false
    var errors = 0; private set
    var releaseFailed = false; private set
    var everHeld = false; private set
    var attempts = 0; private set
    private fun status(): Boolean? = try { lock?.isHeld() ?: false } catch(e: Exception) { errors++; null }
    val held: Boolean get() = status() != false
    val safe: Boolean get() = lock == null
    fun tick(requested: Boolean): Boolean {
        if(stopped) return false
        if(!requested) return true
        try {
            val w = lock ?: factory().also { lock = it }
            val now = clock()
            if(!w.isHeld() || now >= renewAt) { w.acquire(120_000L); renewAt = now + 60_000L }
            if(!w.isHeld()) error("WakeLock not held")
            everHeld = true
            return true
        } catch(e: Exception) { errors++; release(); return false }
    }
    fun release(): Boolean { stopped = true; return cleanup() }
    fun cleanup(): Boolean {
        if(!stopped) return false
        if(lock == null) return true
        if(status() == false) { lock = null; return true }
        if(attempts < 4) {
            attempts++
            try { lock?.release() } catch(e: Exception) { errors++; releaseFailed = true }
        }
        if(status() == false) { lock = null; return true }
        releaseFailed = true
        return false
    }
}
