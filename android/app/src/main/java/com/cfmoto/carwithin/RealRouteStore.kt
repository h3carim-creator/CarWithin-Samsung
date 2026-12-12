package com.cfmoto.carwithin

/** In-memory planned road route. Main-thread callers only. Never populated by simulator. */
internal object RealRouteStore {
    var route: MotorcycleRoute? = null
        private set
    var destination: SearchPlace? = null
        private set

    fun updateReal(value: MotorcycleRoute, target: SearchPlace?) {
        check(!NavigationSimulator.isRunning)
        route = value
        destination = target
    }

    fun clear() {
        route = null
        destination = null
    }
}
