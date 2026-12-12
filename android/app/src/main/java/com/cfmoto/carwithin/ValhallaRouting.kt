
package com.cfmoto.carwithin

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.geometry.LatLng
import java.net.HttpURLConnection
import java.net.URL
import java.io.IOException

data class RouteManeuver(
    val type: Int,
    val instruction: String,
    val verbalInstruction: String,
    val streetNames: List<String>,
    val distanceKm: Double,
    val durationSeconds: Double,
    val beginShapeIndex: Int,
    val endShapeIndex: Int
)

enum class NavigationRouteOrigin { REAL, SIMULATION, UNKNOWN }

data class MotorcycleRoute(
    val points: List<LatLng>,
    val distanceKm: Double,
    val durationSeconds: Double,
    val maneuvers: List<RouteManeuver>,
    val origin: NavigationRouteOrigin = NavigationRouteOrigin.UNKNOWN
)

object ValhallaRouting {

    private const val BASE_URL =
        "https://valhalla1.openstreetmap.de"

    private const val USER_AGENT =
        "CarWithin-Samsung/1.3.1 (https://github.com/h3carim-creator/CarWithin-Samsung)"

    private val requestMutex = Mutex()

    private var lastRequestTime = 0L

    suspend fun calculateRoute(
        startLatitude: Double,
        startLongitude: Double,
        endLatitude: Double,
        endLongitude: Double,
        origin: NavigationRouteOrigin
    ): MotorcycleRoute = withContext(Dispatchers.IO) {

        require(origin != NavigationRouteOrigin.UNKNOWN)
        require(startLatitude in -90.0..90.0)
        require(endLatitude in -90.0..90.0)
        require(startLongitude in -180.0..180.0)
        require(endLongitude in -180.0..180.0)

        requestMutex.withLock {

            val elapsed =
                SystemClock.elapsedRealtime() - lastRequestTime

            if (elapsed < 2000L) {
                delay(2000L - elapsed)
            }

            val locations = JSONArray()
                .put(
                    JSONObject()
                        .put("lat", startLatitude)
                        .put("lon", startLongitude)
                        .put("type", "break")
                )
                .put(
                    JSONObject()
                        .put("lat", endLatitude)
                        .put("lon", endLongitude)
                        .put("type", "break")
                )

            val motorcycleOptions = JSONObject()
                .put("use_highways", 0.55)
                .put("use_tolls", 0.60)
                .put("use_trails", 0.05)
                .put("use_tracks", 0.05)
                .put("exclude_unpaved", true)
                .put("ignore_access", false)
                .put("ignore_restrictions", false)
                .put("ignore_closures", false)

            val costingOptions = JSONObject()
                .put("motorcycle", motorcycleOptions)

            val request = JSONObject()
                .put("locations", locations)
                .put("costing", "motorcycle")
                .put("costing_options", costingOptions)
                .put("units", "kilometers")
                .put("language", "en-US")
                .put("shape_format", "polyline6")
                .put("directions_type", "instructions")

            val connection =
                URL("$BASE_URL/route")
                    .openConnection() as HttpURLConnection

            try {

                connection.requestMethod = "POST"
                connection.connectTimeout = 20000
                connection.readTimeout = 30000
                connection.doOutput = true

                connection.setRequestProperty(
                    "Content-Type",
                    "application/json"
                )

                connection.setRequestProperty(
                    "Accept",
                    "application/json"
                )

                connection.setRequestProperty(
                    "User-Agent",
                    USER_AGENT
                )

                lastRequestTime =
                    SystemClock.elapsedRealtime()

                connection.outputStream.use { output ->
                    output.write(
                        request.toString()
                            .toByteArray(Charsets.UTF_8)
                    )
                }

                val responseCode =
                    connection.responseCode

                if (responseCode == 429) {
                    throw IOException(
                        "路線服務使用頻率過高，請稍後再試"
                    )
                }

                if (responseCode != 200) {

                    val errorBody =
                        connection.errorStream
                            ?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() }

                    val errorMessage = try {
                        JSONObject(errorBody ?: "{}")
                            .optString("error")
                    } catch (e: Exception) {
                        ""
                    }

                    throw IOException(
                        "路線規劃失敗：HTTP $responseCode " +
                            errorMessage
                    )
                }

                val response =
                    connection.inputStream
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }

                parseRoute(response, origin)

            } finally {

                connection.disconnect()
            }
        }
    }

    private fun parseRoute(
        response: String,
        origin: NavigationRouteOrigin
    ): MotorcycleRoute {

        val json = JSONObject(response)

        val trip = json.getJSONObject("trip")

        val summary = trip.getJSONObject("summary")

        val distanceKm =
            summary.getDouble("length")

        val durationSeconds =
            summary.getDouble("time")

        val legs = trip.getJSONArray("legs")

        val routePoints = mutableListOf<LatLng>()

        val routeManeuvers =
            mutableListOf<RouteManeuver>()

        for (legIndex in 0 until legs.length()) {

            val leg = legs.getJSONObject(legIndex)

            val shape = leg.getString("shape")

            val decodedPoints =
                decodePolyline6(shape)

            val shapeOffset = routePoints.size

            routePoints.addAll(decodedPoints)

            val maneuvers =
                leg.optJSONArray("maneuvers")
                    ?: JSONArray()

            for (i in 0 until maneuvers.length()) {

                val item = maneuvers.getJSONObject(i)

                val streetNames =
                    mutableListOf<String>()

                val streets =
                    item.optJSONArray("street_names")
                        ?: JSONArray()

                for (j in 0 until streets.length()) {
                    streetNames.add(
                        streets.getString(j)
                    )
                }

                routeManeuvers.add(
                    RouteManeuver(
                        type = item.getInt("type"),

                        instruction =
                            item.optString("instruction"),

                        verbalInstruction =
                            item.optString(
                                "verbal_pre_transition_instruction"
                            ),

                        streetNames =
                            streetNames.toList(),

                        distanceKm =
                            item.optDouble("length", 0.0),

                        durationSeconds =
                            item.optDouble("time", 0.0),

                        beginShapeIndex =
                            shapeOffset +
                                item.getInt("begin_shape_index"),

                        endShapeIndex =
                            shapeOffset +
                                item.getInt("end_shape_index")
                    )
                )
            }
        }

        if (routePoints.size < 2) {
            throw IOException(
                "沒有取得有效的道路路線"
            )
        }

        return MotorcycleRoute(
            points = routePoints.toList(),
            distanceKm = distanceKm,
            durationSeconds = durationSeconds,
            maneuvers = routeManeuvers.toList(),
            origin = origin
        )
    }

    private fun decodePolyline6(
        encoded: String
    ): List<LatLng> {

        val points = mutableListOf<LatLng>()

        var index = 0
        var latitude = 0L
        var longitude = 0L

        fun decodeValue(): Long {

            var result = 0L
            var shift = 0

            while (true) {

                if (index >= encoded.length || shift > 35) {
                    throw IOException(
                        "路線座標格式錯誤"
                    )
                }

                val value =
                    encoded[index++].code - 63

                if (value !in 0..63) {
                    throw IOException(
                        "路線座標包含無效字元"
                    )
                }

                result = result or
                    ((value and 0x1F).toLong() shl shift)

                shift += 5

                if (value < 0x20) {
                    break
                }
            }

            return if ((result and 1L) != 0L) {
                (result shr 1).inv()
            } else {
                result shr 1
            }
        }

        while (index < encoded.length) {

            latitude += decodeValue()
            longitude += decodeValue()

            val lat = latitude / 1000000.0
            val lon = longitude / 1000000.0

            if (lat !in -90.0..90.0 ||
                lon !in -180.0..180.0
            ) {
                throw IOException(
                    "路線座標超出有效範圍"
                )
            }

            points.add(LatLng(lat, lon))
        }

        return points.toList()
    }
}
