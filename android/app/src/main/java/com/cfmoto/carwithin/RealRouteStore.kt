package com.cfmoto.carwithin

/** In-memory planned road route. Main-thread callers only. Never populated by simulator. */
internal object RealRouteStore {
    var route: MotorcycleRoute? = null
        private set
    var destination: SearchPlace? = null
        private set

    fun updateReal(value: MotorcycleRoute, target: SearchPlace?) {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        check(!NavigationSimulator.isRunning)
        requireRealOrigin(value)
        route = value
        destination = target
    }

    internal fun requireRealOrigin(value: MotorcycleRoute) {
        require(value.origin == NavigationRouteOrigin.REAL)
    }

    fun clear() {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        route = null
        destination = null
    }
}
