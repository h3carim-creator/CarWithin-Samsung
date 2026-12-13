package com.cfmoto.carwithin

internal interface GpsWakeLockBackend {
    fun isHeld(): Boolean
    fun acquire(timeoutMs: Long)
    fun release()
}
