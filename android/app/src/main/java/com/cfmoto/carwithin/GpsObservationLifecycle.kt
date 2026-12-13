package com.cfmoto.carwithin

// Process-owned, main-thread confined. Never replaces an unresolved owner.
internal class GpsObservationLifecycle {
    private var pending: GpsWakeLockController? = null
    val blocked get() = pending != null
    fun retain(controller: GpsWakeLockController) {
        if(controller.safe) return
        check(pending == null || pending === controller)
        pending = controller
    }
    fun retry(): Boolean {
        val owner = pending ?: return true
        if(owner.cleanup()) pending = null
        return !blocked
    }
    fun canStart(): Boolean = !blocked
}
