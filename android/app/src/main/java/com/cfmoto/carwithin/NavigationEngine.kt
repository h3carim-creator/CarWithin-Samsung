
package com.cfmoto.carwithin

import android.location.Location
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.maplibre.android.geometry.LatLng
import kotlin.math.*

enum class NavigationStatus {
    IDLE,
    WAITING_GPS,
    NAVIGATING,
    OFF_ROUTE,
    ARRIVED
}

data class NavigationState(
    val status: NavigationStatus = NavigationStatus.IDLE,
    val active: Boolean = false,
    val instruction: String = "",
    val streetName: String = "",
    val maneuverType: Int = 0,
    val maneuverIndex: Int = 0,
    val distanceToNextTurnMeters: Double = 0.0,
    val remainingDistanceMeters: Double = 0.0,
    val remainingTimeSeconds: Double = 0.0,
    val etaMillis: Long = 0L,
    val speedKmh: Double = 0.0,
    val bearing: Float? = null,
    val accuracyMeters: Float = 0f,
    val distanceFromRouteMeters: Double = 0.0,
    val progressPercent: Double = 0.0,
    val currentPosition: LatLng? = null,
    val matchedPosition: LatLng? = null,
    val offRoute: Boolean = false,
    val arrived: Boolean = false,
    val gpsReliable: Boolean = false
)

class NavigationEngineCore internal constructor() {

    private val EARTH_RADIUS = 6371000.0

    private val MAX_GPS_ACCURACY = 50f

    private val MAX_FIX_AGE_MS = 10000L

    private val OFF_ROUTE_DISTANCE = 45.0

    private val OFF_ROUTE_CONFIRMATIONS = 4

    private val ARRIVAL_DISTANCE = 25.0

    private val ARRIVAL_CONFIRMATIONS = 3

    private val SEARCH_BEHIND = 30

    private val SEARCH_AHEAD = 250

    private val _state =
        MutableStateFlow(NavigationState())

    val state = _state.asStateFlow()

    private var route: MotorcycleRoute? = null

    private var cumulativeDistances =
        DoubleArray(0)

    private var totalGeometryDistance = 0.0

    private var lastSegmentIndex = 0

    private var lastProgressMeters = 0.0

    private var offRouteCount = 0

    private var arrivalCount = 0

    private var lastFixNanos = 0L

    private var hasMatched = false

    private data class RouteMatch(
        val segmentIndex: Int,
        val distanceFromRoute: Double,
        val progressMeters: Double,
        val position: LatLng
    )

    @Synchronized
    fun start(newRoute: MotorcycleRoute) {

        require(newRoute.points.size >= 2)

        require(newRoute.distanceKm.isFinite())

        require(newRoute.durationSeconds.isFinite())

        require(newRoute.distanceKm >= 0.0)

        require(newRoute.durationSeconds >= 0.0)

        route = newRoute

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

        totalGeometryDistance =
            cumulativeDistances.last()

        lastSegmentIndex = 0

        lastProgressMeters = 0.0

        offRouteCount = 0

        arrivalCount = 0

        lastFixNanos = 0L

        hasMatched = false

        val firstManeuver =
            newRoute.maneuvers.firstOrNull()

        _state.value = NavigationState(
            status = NavigationStatus.WAITING_GPS,
            active = true,
            instruction =
                firstManeuver?.instruction
                    ?: "Waiting for GPS",
            streetName =
                firstManeuver?.streetNames
                    ?.firstOrNull() ?: "",
            maneuverType =
                firstManeuver?.type ?: 0,
            remainingDistanceMeters =
                newRoute.distanceKm * 1000.0,
            remainingTimeSeconds =
                newRoute.durationSeconds,
            etaMillis =
                System.currentTimeMillis() +
                    (newRoute.durationSeconds *
                        1000.0).toLong()
        )
    }

    @Synchronized
    fun stop() {

        route = null

        cumulativeDistances =
            DoubleArray(0)

        totalGeometryDistance = 0.0

        lastSegmentIndex = 0

        lastProgressMeters = 0.0

        offRouteCount = 0

        arrivalCount = 0

        lastFixNanos = 0L

        hasMatched = false

        _state.value = NavigationState()
    }

    @Synchronized
    fun getCurrentRoute(): MotorcycleRoute? {
        return route
    }

    @Synchronized
    fun onLocationUnavailable() {

        val previous = _state.value

        if (!previous.active) return

        offRouteCount = 0

        arrivalCount = 0

        _state.value = previous.copy(
            status = NavigationStatus.WAITING_GPS,
            gpsReliable = false,
            speedKmh = 0.0
        )
    }

    @Synchronized
    fun updateLocation(location: Location) {

        val currentRoute = route ?: return

        val previous = _state.value

        if (!previous.active || previous.arrived) {
            return
        }

        val fixNanos =
            location.elapsedRealtimeNanos

        if (fixNanos <= lastFixNanos) {
            return
        }

        lastFixNanos = fixNanos

        val fixAgeMs =
            (SystemClock.elapsedRealtimeNanos() -
                fixNanos) / 1000000L

        if (!location.hasAccuracy() ||
            location.accuracy > MAX_GPS_ACCURACY ||
            fixAgeMs > MAX_FIX_AGE_MS ||
            fixAgeMs < 0L
        ) {

            onLocationUnavailable()

            return
        }

        val position = LatLng(
            location.latitude,
            location.longitude
        )

        val speedKmh =
            if (location.hasSpeed()) {
                location.speed
                    .toDouble()
                    .coerceAtLeast(0.0) * 3.6
            } else {
                0.0
            }

        val bearing =
            if (location.hasBearing() &&
                speedKmh >= 5.0
            ) {
                location.bearing
            } else {
                previous.bearing
            }

        val match =
            findBestMatch(
                position,
                currentRoute
            ) ?: return

        val offRouteThreshold =
            max(
                OFF_ROUTE_DISTANCE,
                location.accuracy.toDouble() * 1.5
            )

        if (match.distanceFromRoute >
            offRouteThreshold
        ) {
            offRouteCount++
        } else {
            offRouteCount = 0
        }

        val offRoute =
            offRouteCount >=
                OFF_ROUTE_CONFIRMATIONS

        val usableMatch =
            match.distanceFromRoute <=
                offRouteThreshold

        if (usableMatch) {

            val candidateProgress =
                match.progressMeters

            val allowedAdvance =
                if (!hasMatched) {
                    Double.POSITIVE_INFINITY
                } else {
                    max(
                        60.0,
                        speedKmh / 3.6 * 10.0 +
                            location.accuracy * 2.0
                    )
                }

            if (candidateProgress >=
                    lastProgressMeters - 20.0 &&
                candidateProgress <=
                    lastProgressMeters + allowedAdvance
            ) {

                lastProgressMeters =
                    max(
                        lastProgressMeters,
                        candidateProgress
                    )

                lastSegmentIndex =
                    match.segmentIndex

                hasMatched = true
            }
        }

        val progress =
            lastProgressMeters.coerceIn(
                0.0,
                totalGeometryDistance
            )

        val progressRatio =
            if (totalGeometryDistance > 0.0) {
                (progress /
                    totalGeometryDistance)
                    .coerceIn(0.0, 1.0)
            } else {
                0.0
            }

        val remainingDistance =
            currentRoute.distanceKm *
                1000.0 *
                (1.0 - progressRatio)

        val remainingTime =
            calculateRemainingTime(
                currentRoute,
                progress,
                progressRatio
            )

        val nextIndex =
            findNextManeuver(
                currentRoute,
                progress
            )

        val nextManeuver =
            currentRoute.maneuvers
                .getOrNull(nextIndex)

        val turnDistance =
            nextManeuver?.let {

                val shapeIndex =
                    it.beginShapeIndex.coerceIn(
                        0,
                        cumulativeDistances.lastIndex
                    )

                max(
                    0.0,
                    cumulativeDistances[shapeIndex] -
                        progress
                )

            } ?: max(
                0.0,
                totalGeometryDistance - progress
            )

        val distanceToDestination =
            distanceBetween(
                position,
                currentRoute.points.last()
            )

        val nearDestination =
            !offRoute &&
                usableMatch &&
                location.accuracy <= 25f &&
                distanceToDestination <=
                    ARRIVAL_DISTANCE &&
                totalGeometryDistance - progress <=
                    ARRIVAL_DISTANCE &&
                speedKmh <= 15.0

        if (nearDestination) {
            arrivalCount++
        } else {
            arrivalCount = 0
        }

        val arrived =
            arrivalCount >= ARRIVAL_CONFIRMATIONS

        val status = when {

            arrived ->
                NavigationStatus.ARRIVED

            offRoute ->
                NavigationStatus.OFF_ROUTE

            else ->
                NavigationStatus.NAVIGATING
        }

        _state.value = NavigationState(

            status = status,

            active = !arrived,

            instruction = when {

                arrived ->
                    "You have arrived"

                offRoute ->
                    "Off route"

                else ->
                    nextManeuver?.instruction
                        ?: "Continue to destination"
            },

            streetName =
                nextManeuver?.streetNames
                    ?.firstOrNull() ?: "",

            maneuverType =
                nextManeuver?.type ?: 0,

            maneuverIndex = nextIndex,

            distanceToNextTurnMeters =
                if (arrived) 0.0
                else turnDistance,

            remainingDistanceMeters =
                if (arrived) 0.0
                else remainingDistance,

            remainingTimeSeconds =
                if (arrived) 0.0
                else remainingTime,

            etaMillis =
                System.currentTimeMillis() +
                    if (arrived) 0L
                    else (remainingTime *
                        1000.0).toLong(),

            speedKmh = speedKmh,

            bearing = bearing,

            accuracyMeters =
                location.accuracy,

            distanceFromRouteMeters =
                match.distanceFromRoute,

            progressPercent =
                if (arrived) 100.0
                else progressRatio * 100.0,

            currentPosition = position,

            matchedPosition =
                if (usableMatch) match.position
                else previous.matchedPosition,

            offRoute = offRoute,

            arrived = arrived,

            gpsReliable = true
        )
    }

    private fun findNextManeuver(
        currentRoute: MotorcycleRoute,
        progress: Double
    ): Int {

        val maneuvers =
            currentRoute.maneuvers

        if (maneuvers.isEmpty()) {
            return 0
        }

        for (i in maneuvers.indices) {

            val maneuver = maneuvers[i]

            val shapeIndex =
                maneuver.beginShapeIndex
                    .coerceIn(
                        0,
                        cumulativeDistances.lastIndex
                    )

            val maneuverPosition =
                cumulativeDistances[shapeIndex]

            if (maneuverPosition >
                progress + 5.0
            ) {
                return i
            }
        }

        return maneuvers.lastIndex
    }

    private fun calculateRemainingTime(
        currentRoute: MotorcycleRoute,
        progress: Double,
        progressRatio: Double
    ): Double {

        val maneuvers =
            currentRoute.maneuvers

        if (maneuvers.isEmpty()) {

            return currentRoute.durationSeconds *
                (1.0 - progressRatio)
        }

        var remaining = 0.0

        var totalManeuverTime = 0.0

        for (maneuver in maneuvers) {

            val duration =
                maneuver.durationSeconds
                    .takeIf { it.isFinite() }
                    ?.coerceAtLeast(0.0)
                    ?: 0.0

            totalManeuverTime += duration

            val begin =
                maneuver.beginShapeIndex
                    .coerceIn(
                        0,
                        cumulativeDistances.lastIndex
                    )

            val end =
                maneuver.endShapeIndex
                    .coerceIn(
                        begin,
                        cumulativeDistances.lastIndex
                    )

            val startDistance =
                cumulativeDistances[begin]

            val endDistance =
                cumulativeDistances[end]

            if (progress >= endDistance) {
                continue
            }

            if (progress <= startDistance) {

                remaining += duration

            } else {

                val length =
                    endDistance - startDistance

                if (length > 0.0) {

                    val fraction =
                        (endDistance - progress) /
                            length

                    remaining += duration *
                        fraction.coerceIn(0.0, 1.0)
                }
            }
        }

        return if (totalManeuverTime > 0.0) {

            remaining *
                currentRoute.durationSeconds /
                totalManeuverTime

        } else {

            currentRoute.durationSeconds *
                (1.0 - progressRatio)
        }
    }

    private fun findBestMatch(
        position: LatLng,
        currentRoute: MotorcycleRoute
    ): RouteMatch? {

        val points = currentRoute.points

        if (points.size < 2) {
            return null
        }

        val startIndex =
            if (!hasMatched) {
                0
            } else {
                max(
                    0,
                    lastSegmentIndex - SEARCH_BEHIND
                )
            }

        val endIndex =
            if (!hasMatched) {
                points.size - 2
            } else {
                min(
                    points.size - 2,
                    lastSegmentIndex + SEARCH_AHEAD
                )
            }

        var bestMatch: RouteMatch? = null

        var bestScore =
            Double.POSITIVE_INFINITY

        for (i in startIndex..endIndex) {

            val candidate =
                projectOntoSegment(
                    position,
                    points[i],
                    points[i + 1],
                    i
                )

            val backwardPenalty =
                if (hasMatched &&
                    candidate.progressMeters <
                        lastProgressMeters - 20.0
                ) {
                    25.0
                } else {
                    0.0
                }

            val score =
                candidate.distanceFromRoute +
                    backwardPenalty

            if (score < bestScore) {

                bestScore = score

                bestMatch = candidate
            }
        }

        return bestMatch
    }

    private fun projectOntoSegment(
        position: LatLng,
        start: LatLng,
        end: LatLng,
        segmentIndex: Int
    ): RouteMatch {

        val referenceLatitude =
            Math.toRadians(position.latitude)

        val longitudeScale =
            EARTH_RADIUS *
                cos(referenceLatitude)

        val ax =
            Math.toRadians(
                start.longitude -
                    position.longitude
            ) * longitudeScale

        val ay =
            Math.toRadians(
                start.latitude -
                    position.latitude
            ) * EARTH_RADIUS

        val bx =
            Math.toRadians(
                end.longitude -
                    position.longitude
            ) * longitudeScale

        val by =
            Math.toRadians(
                end.latitude -
                    position.latitude
            ) * EARTH_RADIUS

        val dx = bx - ax

        val dy = by - ay

        val lengthSquared =
            dx * dx + dy * dy

        val fraction =
            if (lengthSquared > 0.0) {

                (-(ax * dx + ay * dy) /
                    lengthSquared)
                    .coerceIn(0.0, 1.0)

            } else {

                0.0
            }

        val matchedX =
            ax + fraction * dx

        val matchedY =
            ay + fraction * dy

        val distance =
            sqrt(
                matchedX * matchedX +
                    matchedY * matchedY
            )

        val segmentLength =
            cumulativeDistances[segmentIndex + 1] -
                cumulativeDistances[segmentIndex]

        val progress =
            cumulativeDistances[segmentIndex] +
                segmentLength * fraction

        val matchedPosition = LatLng(

            start.latitude +
                (end.latitude -
                    start.latitude) * fraction,

            start.longitude +
                (end.longitude -
                    start.longitude) * fraction
        )

        return RouteMatch(
            segmentIndex = segmentIndex,
            distanceFromRoute = distance,
            progressMeters = progress,
            position = matchedPosition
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
            asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}

/** Legacy entry point remains unchanged until callers are migrated together. */
object NavigationEngine {
    internal val legacy = NavigationEngineCore()
    val state = legacy.state
    fun start(newRoute: MotorcycleRoute) = legacy.start(newRoute)
    fun stop() = legacy.stop()
    fun getCurrentRoute(): MotorcycleRoute? = legacy.getCurrentRoute()
    fun onLocationUnavailable() = legacy.onLocationUnavailable()
    fun updateLocation(location: Location) = legacy.updateLocation(location)
}

/** Independent cores; not wired to production callers in this stage. */
internal object NavigationEngines {
    val real = NavigationEngineCore()
    val simulation = NavigationEngineCore()
}
