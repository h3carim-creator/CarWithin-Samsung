
package com.cfmoto.carwithin

import android.location.Location
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.maplibre.android.geometry.LatLng
import kotlin.math.*
import kotlin.random.Random

enum class SimulatorRerouteMode { OFF, LOCAL, ONLINE, FAILURE }

enum class SimulatorMode {
    NORMAL,
    OFF_ROUTE,
    GPS_DRIFT,
    GPS_LOST
}

data class SimulatorState(
    val running: Boolean = false,
    val paused: Boolean = false,
    val speedKmh: Int = 60,
    val timeMultiplier: Int = 1,
    val progressPercent: Double = 0.0,
    val traveledMeters: Double = 0.0,
    val totalMeters: Double = 0.0,
    val simulatedSeconds: Double = 0.0,
    val mode: SimulatorMode = SimulatorMode.NORMAL,
    val position: LatLng? = null,
    val finished: Boolean = false,
    val rerouteMode: SimulatorRerouteMode = SimulatorRerouteMode.LOCAL
)

object NavigationSimulator {

    private const val EARTH_RADIUS = 6371000.0

    private const val UPDATE_INTERVAL_MS = 100L

    private const val OFF_ROUTE_OFFSET_METERS = 150.0

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate
    )

    private val _state =
        MutableStateFlow(SimulatorState())

    val state = _state.asStateFlow()

    private val _location =
        MutableStateFlow<Location?>(null)

    val location = _location.asStateFlow()

    val isRunning: Boolean
        get() = _state.value.running

    private val rerouter = NavigationRerouter(scope, simulation = true)
    val rerouting = rerouter.state
    private var destination: LatLng? = null
    fun setRerouteMode(mode: SimulatorRerouteMode) {
        if (isRunning) return
        _state.value = _state.value.copy(rerouteMode = mode)
    }
    fun requestReroute(): Boolean = isRunning && _state.value.rerouteMode != SimulatorRerouteMode.OFF && rerouter.requestManual()
    fun localReroute(fix: Location, old: MotorcycleRoute): MotorcycleRoute {
        val points = listOf(LatLng(fix.latitude, fix.longitude), old.points.last())
        val km = distanceBetween(points.first(), points.last()) / 1000.0
        val seconds = km / 60.0 * 3600.0
        return MotorcycleRoute(points, km, seconds, listOf(
            RouteManeuver(1, "TEST ONLY: continue", "", emptyList(), km, seconds, 0, 1),
            RouteManeuver(4, "TEST ONLY: arrive", "", emptyList(), 0.0, 0.0, 1, 1)), NavigationRouteOrigin.SIMULATION)
    }
    fun adoptRoute(newRoute: MotorcycleRoute) {
        check(isRunning)
        require(newRoute.origin == NavigationRouteOrigin.SIMULATION)
        val distances = DoubleArray(newRoute.points.size)
        for (i in 1 until distances.size) distances[i] = distances[i-1] + distanceBetween(newRoute.points[i-1], newRoute.points[i])
        require(distances.last().isFinite() && distances.last() > 0)
        NavigationEngines.simulation.start(newRoute, preserveSession = true)
        route = newRoute
        cumulativeDistances = distances
        totalDistance = distances.last()
        traveledDistance = 0.0
        _state.value = _state.value.copy(mode = SimulatorMode.NORMAL, progressPercent = 0.0,
            traveledMeters = 0.0, totalMeters = totalDistance, position = newRoute.points.first())
    }

    private var simulationJob: Job? = null

    private var route: MotorcycleRoute? = null

    private var cumulativeDistances =
        DoubleArray(0)

    private var totalDistance = 0.0

    private var traveledDistance = 0.0

    private var simulatedTime = 0.0

    private var lastLocationNanos = 0L

    private data class RoutePosition(
        val position: LatLng,
        val bearing: Float
    )

    // Call public control methods on the main thread.

    fun start(plannedRoute: MotorcycleRoute, target: LatLng = plannedRoute.points.last()) {
        require(plannedRoute.origin == NavigationRouteOrigin.REAL)
        val newRoute = plannedRoute.copy(
            points = plannedRoute.points.map { LatLng(it.latitude, it.longitude) },
            maneuvers = plannedRoute.maneuvers.map { it.copy(streetNames = it.streetNames.toList()) },
            origin = NavigationRouteOrigin.SIMULATION)

        check(NavigationService.running.value) { "請先啟動獨立 GPS" }
        require(newRoute.points.size >= 2)
        check(NavigationEngines.real.state.value.status == NavigationStatus.IDLE) { "Stop real navigation first" }

        check(NavigationService.beforeSimulationStart()) { "GPS WakeLock cleanup pending" }
        stop()

        route = newRoute
        destination = target

        cumulativeDistances =
            DoubleArray(newRoute.points.size)

        for (i in 1 until newRoute.points.size) {

            cumulativeDistances[i] =
                cumulativeDistances[i - 1] +
                    distanceBetween(
                        newRoute.points[i - 1],
                        newRoute.points[i]
                    )
        }

        totalDistance =
            cumulativeDistances.last()

        if (!totalDistance.isFinite() ||
            totalDistance <= 0.0
        ) {
            route = null
            return
        }

        traveledDistance = 0.0

        simulatedTime = 0.0

        lastLocationNanos = 0L

        val previous = _state.value

        NavigationService.invalidateVoiceSession()
        NavigationEngines.simulation.start(newRoute)

        _state.value = SimulatorState(
            running = true,
            speedKmh = previous.speedKmh,
            timeMultiplier = previous.timeMultiplier,
            rerouteMode = previous.rerouteMode,
            totalMeters = totalDistance,
            position = newRoute.points.first()
        )

        simulationJob = scope.launch {

            runSimulation()
        }
    }

    fun pause() {

        if (!isRunning || _state.value.finished) return

        _state.value = _state.value.copy(
            paused = true
        )
    }

    fun resume() {

        if (!isRunning || _state.value.finished) return

        _state.value = _state.value.copy(
            paused = false
        )
    }

    fun stop() {

        val wasRunning = isRunning
        if (wasRunning) {
            NavigationService.invalidateVoiceSession()
            NavigationService.stopInstrumentRendering()
        }
        rerouter.reset()
        destination = null

        simulationJob?.cancel()

        simulationJob = null

        route = null

        cumulativeDistances =
            DoubleArray(0)

        totalDistance = 0.0

        traveledDistance = 0.0

        simulatedTime = 0.0

        lastLocationNanos = 0L

        _location.value = null

        val previous = _state.value

        if (wasRunning || previous.finished) {

            NavigationEngines.simulation.stop()
        }

        _state.value = SimulatorState(
            speedKmh = previous.speedKmh,
            timeMultiplier = previous.timeMultiplier,
            rerouteMode = previous.rerouteMode
        )
    }

    fun setSpeed(speedKmh: Int) {

        _state.value = _state.value.copy(
            speedKmh = speedKmh.coerceIn(10, 130)
        )
    }

    fun setTimeMultiplier(multiplier: Int) {

        val allowed =
            listOf(1, 5, 10, 20)

        if (multiplier !in allowed) return

        _state.value = _state.value.copy(
            timeMultiplier = multiplier
        )
    }

    fun setMode(mode: SimulatorMode) {

        if (!isRunning || _state.value.finished) return

        _state.value = _state.value.copy(
            mode = mode
        )
    }

    fun simulateOffRoute() {

        setMode(SimulatorMode.OFF_ROUTE)
    }

    fun simulateGpsDrift() {

        setMode(SimulatorMode.GPS_DRIFT)
    }

    fun simulateGpsLoss() {

        setMode(SimulatorMode.GPS_LOST)
    }

    fun returnToRoute() {

        setMode(SimulatorMode.NORMAL)
    }

    private suspend fun runSimulation() {

        var previousTick =
            SystemClock.elapsedRealtimeNanos()

        var lastValidFix =
            previousTick

        while (
            currentCoroutineContext().isActive &&
            isRunning
        ) {

            val now =
                SystemClock.elapsedRealtimeNanos()

            val elapsedSeconds =
                ((now - previousTick) /
                    1_000_000_000.0)
                    .coerceIn(0.0, 0.25)

            previousTick = now

            val current = _state.value

            val simulatedDelta =
                elapsedSeconds *
                    current.timeMultiplier

            val moving =
                !current.paused &&
                    current.mode ==
                        SimulatorMode.NORMAL &&
                    traveledDistance < totalDistance

            if (moving) {

                val speedMetersPerSecond =
                    current.speedKmh / 3.6

                val distanceStep =
                    speedMetersPerSecond *
                        simulatedDelta

                // Limit each position jump to keep
                // route matching within safe bounds.

                val previousDistance = traveledDistance
                traveledDistance =
                    (traveledDistance +
                        distanceStep.coerceAtMost(25.0))
                        .coerceAtMost(totalDistance)

                simulatedTime += (traveledDistance - previousDistance) / speedMetersPerSecond
            }

            val routePosition =
                getPositionAtDistance(
                    traveledDistance
                ) ?: break

            val reachedEnd =
                traveledDistance >= totalDistance

            val actualSpeed =
                if (moving && !reachedEnd) {
                    current.speedKmh / 3.6f
                } else {
                    0f
                }

            when (current.mode) {

                SimulatorMode.NORMAL -> {

                    emitLocation(
                        position =
                            routePosition.position,
                        bearing =
                            routePosition.bearing,
                        speed =
                            actualSpeed,
                        accuracy =
                            5f
                    )

                    lastValidFix = now
                }

                SimulatorMode.OFF_ROUTE -> {

                    val offsetPosition =
                        offsetCoordinate(
                            routePosition.position,
                            routePosition.bearing + 90f,
                            OFF_ROUTE_OFFSET_METERS
                        )

                    emitLocation(
                        position =
                            offsetPosition,
                        bearing =
                            routePosition.bearing,
                        speed =
                            0f,
                        accuracy =
                            5f
                    )

                    lastValidFix = now
                }

                SimulatorMode.GPS_DRIFT -> {

                    val randomBearing =
                        Random.nextDouble(
                            0.0,
                            360.0
                        ).toFloat()

                    val randomDistance =
                        Random.nextDouble(
                            30.0,
                            100.0
                        )

                    val driftPosition =
                        offsetCoordinate(
                            routePosition.position,
                            randomBearing,
                            randomDistance
                        )

                    emitLocation(
                        position =
                            driftPosition,
                        bearing =
                            routePosition.bearing,
                        speed =
                            0f,
                        accuracy =
                            80f
                    )
                }

                SimulatorMode.GPS_LOST -> {

                    // No new location is delivered.
                    // Simulate a real GPS timeout.

                    if (
                        now - lastValidFix >=
                        10_000_000_000L
                    ) {

                        _location.value = null

                        NavigationEngines.simulation
                            .onLocationUnavailable()
                    }
                }
            }

            rerouter.tick(if (current.mode == SimulatorMode.GPS_LOST || current.mode == SimulatorMode.GPS_DRIFT) null else _location.value,
                destination, current.rerouteMode != SimulatorRerouteMode.OFF)
            val progress =
                if (totalDistance > 0.0) {

                    traveledDistance /
                        totalDistance * 100.0

                } else {

                    0.0
                }

            _state.value = _state.value.copy(
                progressPercent =
                    progress.coerceIn(0.0, 100.0),
                traveledMeters =
                    traveledDistance,
                simulatedSeconds =
                    simulatedTime,
                position =
                    _location.value?.let {
                        LatLng(
                            it.latitude,
                            it.longitude
                        )
                    }
            )

            if (
                reachedEnd &&
                NavigationEngines.simulation.state.value.arrived
            ) {

                _state.value = _state.value.copy(
                    paused = true,
                    finished = true,
                    progressPercent = 100.0
                )

                rerouter.reset()
                // Keep simulation mode active until
                // the user explicitly presses Stop.

                return
            }

            delay(UPDATE_INTERVAL_MS)
        }
    }

    private fun emitLocation(
        position: LatLng,
        bearing: Float,
        speed: Float,
        accuracy: Float
    ) {

        val nowNanos =
            SystemClock.elapsedRealtimeNanos()

        val timestamp =
            max(
                nowNanos,
                lastLocationNanos + 1L
            )

        lastLocationNanos = timestamp

        val simulatedLocation =
            Location("CarWithinSimulator").apply {

                latitude =
                    position.latitude

                longitude =
                    position.longitude

                this.speed =
                    speed.coerceAtLeast(0f)

                this.bearing =
                    ((bearing % 360f) + 360f) %
                        360f

                this.accuracy =
                    accuracy

                time =
                    System.currentTimeMillis()

                elapsedRealtimeNanos =
                    timestamp
            }

        _location.value =
            simulatedLocation

        NavigationEngines.simulation.updateLocation(
            simulatedLocation
        )
    }

    private fun getPositionAtDistance(
        distance: Double
    ): RoutePosition? {

        val currentRoute =
            route ?: return null

        val points =
            currentRoute.points

        if (points.size < 2) return null

        val target =
            distance.coerceIn(
                0.0,
                totalDistance
            )

        var low = 0

        var high =
            cumulativeDistances.lastIndex

        while (low < high) {

            val mid =
                (low + high) / 2

            if (
                cumulativeDistances[mid] <
                target
            ) {

                low = mid + 1

            } else {

                high = mid
            }
        }

        val segmentIndex =
            (low - 1).coerceIn(
                0,
                points.size - 2
            )

        val start =
            points[segmentIndex]

        val end =
            points[segmentIndex + 1]

        val segmentStart =
            cumulativeDistances[segmentIndex]

        val segmentEnd =
            cumulativeDistances[segmentIndex + 1]

        val segmentLength =
            segmentEnd - segmentStart

        val fraction =
            if (segmentLength > 0.0) {

                ((target - segmentStart) /
                    segmentLength)
                    .coerceIn(0.0, 1.0)

            } else {

                0.0
            }

        val position = LatLng(

            start.latitude +
                (end.latitude -
                    start.latitude) * fraction,

            start.longitude +
                (end.longitude -
                    start.longitude) * fraction
        )

        return RoutePosition(
            position = position,
            bearing = calculateBearing(
                start,
                end
            )
        )
    }

    private fun distanceBetween(
        first: LatLng,
        second: LatLng
    ): Double {

        val lat1 =
            Math.toRadians(first.latitude)

        val lat2 =
            Math.toRadians(second.latitude)

        val deltaLat =
            lat2 - lat1

        val deltaLon =
            Math.toRadians(
                second.longitude -
                    first.longitude
            )

        val a =
            sin(deltaLat / 2.0).pow(2.0) +
                cos(lat1) *
                cos(lat2) *
                sin(deltaLon / 2.0).pow(2.0)

        return 2.0 *
            EARTH_RADIUS *
            asin(
                sqrt(a.coerceIn(0.0, 1.0))
            )
    }

    private fun calculateBearing(
        first: LatLng,
        second: LatLng
    ): Float {

        val lat1 =
            Math.toRadians(first.latitude)

        val lat2 =
            Math.toRadians(second.latitude)

        val deltaLon =
            Math.toRadians(
                second.longitude -
                    first.longitude
            )

        val y =
            sin(deltaLon) * cos(lat2)

        val x =
            cos(lat1) * sin(lat2) -
                sin(lat1) * cos(lat2) *
                    cos(deltaLon)

        return (
            (Math.toDegrees(atan2(y, x)) +
                360.0) % 360.0
            ).toFloat()
    }

    private fun offsetCoordinate(
        origin: LatLng,
        bearing: Float,
        distanceMeters: Double
    ): LatLng {

        val angularDistance =
            distanceMeters / EARTH_RADIUS

        val direction =
            Math.toRadians(
                bearing.toDouble()
            )

        val lat1 =
            Math.toRadians(origin.latitude)

        val lon1 =
            Math.toRadians(origin.longitude)

        val lat2 =
            asin(
                sin(lat1) *
                    cos(angularDistance) +
                    cos(lat1) *
                    sin(angularDistance) *
                    cos(direction)
            )

        val lon2 =
            lon1 + atan2(
                sin(direction) *
                    sin(angularDistance) *
                    cos(lat1),
                cos(angularDistance) -
                    sin(lat1) * sin(lat2)
            )

        return LatLng(
            Math.toDegrees(lat2),
            (Math.toDegrees(lon2) +
                540.0) % 360.0 - 180.0
        )
    }
}
