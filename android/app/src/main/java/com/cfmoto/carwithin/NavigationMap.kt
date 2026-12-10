
package com.cfmoto.carwithin

import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import org.maplibre.android.annotations.Polyline
import org.maplibre.android.annotations.PolylineOptions
import org.maplibre.android.geometry.LatLngBounds
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import org.maplibre.android.annotations.IconFactory
import java.util.Locale
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.annotations.Marker
import org.maplibre.android.annotations.MarkerOptions

@Composable
fun NavigationMap(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycle = (context as LifecycleOwner).lifecycle

    val location by NavigationService.location.collectAsState()
    val running by NavigationService.running.collectAsState()

    var map by remember {
        mutableStateOf<MapLibreMap?>(null)
    }

    var marker by remember {
        mutableStateOf<Marker?>(null)
    }

    var destination by remember { mutableStateOf<SearchPlace?>(null) }
    var destinationMarker by remember { mutableStateOf<Marker?>(null) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<SearchPlace>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchMessage by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    var mapReady by remember {
        mutableStateOf(false)
    }

    var followLocation by remember {
        mutableStateOf(true)
    }

    var firstFix by remember {
        mutableStateOf(true)
    }

    var route by remember { mutableStateOf<MotorcycleRoute?>(null) }
    var routeLine by remember { mutableStateOf<Polyline?>(null) }
    var routing by remember { mutableStateOf(false) }
    var routeMessage by remember { mutableStateOf("") }
    var arrivalTime by remember { mutableStateOf("") }
    var routeJob by remember { mutableStateOf<Job?>(null) }
    var requestId by remember { mutableStateOf(0L) }

    fun clearRoute() {
        requestId++
        routeJob?.cancel()
        routeJob = null
        routing = false
        route = null
        routeMessage = ""
        arrivalTime = ""
        routeLine?.let { map?.removePolyline(it) }
        routeLine = null
    }

    val mapView = remember {
        MapLibre.getInstance(context)

        MapView(context).apply {
            onCreate(Bundle())
        }
    }

    DisposableEffect(mapView, lifecycle) {
        var started = false
        var resumed = false

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    mapView.onStart()
                    started = true
                }

                Lifecycle.Event.ON_RESUME -> {
                    mapView.onResume()
                    resumed = true
                }

                Lifecycle.Event.ON_PAUSE -> {
                    mapView.onPause()
                    resumed = false
                }

                Lifecycle.Event.ON_STOP -> {
                    mapView.onStop()
                    started = false
                }

                else -> Unit
            }
        }

        lifecycle.addObserver(observer)

        var disposed = false
        mapView.getMapAsync { mapLibreMap ->
            if (disposed) return@getMapAsync
            map = mapLibreMap
            mapLibreMap.addOnMapLongClickListener { point ->
                if (!mapReady) {
                    false
                } else {
                    followLocation = false
                    clearRoute()
                    destination = SearchPlace(
                        name = "地圖選點",
                        displayName = String.format(Locale.US, "%.6f, %.6f", point.latitude, point.longitude),
                        latitude = point.latitude,
                        longitude = point.longitude
                    )
                    results = emptyList()
                    searchMessage = ""
                    true
                }
            }

            mapLibreMap.setStyle(
                Style.Builder().fromUri(
                    "https://tiles.openfreemap.org/styles/liberty"
                )
            ) {
                if (!disposed) {
                mapLibreMap.moveCamera(
                    CameraUpdateFactory.newLatLngZoom(
                        LatLng(1.8548, 102.9325),
                        11.0
                    )
                )

                mapReady = true
                }
            }
        }

        onDispose {
            disposed = true
            lifecycle.removeObserver(observer)

            if (resumed) {
                mapView.onPause()
            }

            if (started) {
                mapView.onStop()
            }

            mapView.onDestroy()
        }
    }

    LaunchedEffect(location, mapReady, followLocation) {
        val currentMap = map
        val fix = location

        if (mapReady && currentMap != null && fix == null) {
            marker?.let { currentMap.removeMarker(it) }
            marker = null
            firstFix = true
        }

        if (mapReady && currentMap != null && fix != null) {
            val position = LatLng(
                fix.latitude,
                fix.longitude
            )

            val currentMarker = marker

            if (currentMarker == null) {
                marker = currentMap.addMarker(
                    MarkerOptions()
                        .position(position)
                        .title("目前位置")
                        .icon(IconFactory.getInstance(context).fromBitmap(gpsMarkerBitmap()))
                )
            } else {
                currentMarker.position = position
            }

            if (followLocation) {
                if (firstFix) {
                    currentMap.moveCamera(
                        CameraUpdateFactory.newLatLngZoom(
                            position,
                            16.0
                        )
                    )

                    firstFix = false
                } else {
                    currentMap.moveCamera(
                        CameraUpdateFactory.newLatLng(
                            position
                        )
                    )
                }
            }
        }
    }

    LaunchedEffect(destination, mapReady, map) {
        val currentMap = map
        if (mapReady && currentMap != null) {
            destinationMarker?.let { currentMap.removeMarker(it) }
            destinationMarker = null
            destination?.let { place ->
                val point = LatLng(place.latitude, place.longitude)
                destinationMarker = currentMap.addMarker(
                    MarkerOptions().position(point).title(place.name)
                )
                currentMap.moveCamera(CameraUpdateFactory.newLatLngZoom(point, 16.0))
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Malaysia Navigation Map",
            style = MaterialTheme.typography.titleMedium
        )

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("搜尋地名、地址或商店") },
            singleLine = true,
            enabled = !searching,
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            enabled = !searching && query.trim().length >= 2 && mapReady,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                val keyword = query.trim()
                searching = true
                results = emptyList()
                searchMessage = "正在搜尋..."
                focusManager.clearFocus()
                scope.launch {
                    try {
                        results = PlaceSearch.search(keyword)
                        searchMessage = if (results.isEmpty()) "找不到地點，請嘗試其他名稱" else "找到 ${results.size} 個地點"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        searchMessage = "搜尋失敗：${e.message ?: "請檢查網路"}"
                    } finally {
                        searching = false
                    }
                }
            }
        ) {
            Text(if (searching) "搜尋中..." else "搜尋目的地")
        }

        if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (searchMessage.isNotBlank()) Text(searchMessage)

        results.forEach { place ->
            Column(
                Modifier.fillMaxWidth().clickable {
                    followLocation = false
                    clearRoute()
                    destination = place
                    results = emptyList()
                    searchMessage = ""
                    focusManager.clearFocus()
                }.padding(12.dp)
            ) {
                Text(place.name, style = MaterialTheme.typography.titleSmall)
                Text(place.displayName, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
        }

        Text("長按地圖可設定目的地", style = MaterialTheme.typography.bodySmall)

        AndroidView(
            factory = { mapView },
            modifier = Modifier
                .fillMaxWidth()
                .height(360.dp)
        )

        Text(
            text = when {
                !mapReady -> "正在載入地圖..."
                location != null -> "GPS 已定位"
                running -> "正在搜尋 GPS 訊號..."
                else -> "請先啟動獨立 GPS"
            },
            style = MaterialTheme.typography.bodySmall
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    followLocation = !followLocation
                },
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    if (followLocation)
                        "停止跟隨"
                    else
                        "跟隨位置"
                )
            }

            OutlinedButton(
                onClick = {
                    val fix = location

                    if (fix != null) {
                        followLocation = true

                        map?.moveCamera(
                            CameraUpdateFactory.newLatLngZoom(
                                LatLng(
                                    fix.latitude,
                                    fix.longitude
                                ),
                                16.0
                            )
                        )
                    }
                },
                enabled = location != null && mapReady,
                modifier = Modifier.weight(1f)
            ) {
                Text("我的位置")
            }
        }

        destination?.let { place ->
            Text("已選擇目的地：${place.name}", style = MaterialTheme.typography.titleMedium)
            Text(place.displayName, style = MaterialTheme.typography.bodySmall)
            Text(String.format(Locale.US, "座標：%.6f, %.6f", place.latitude, place.longitude))
            OutlinedButton(
                onClick = { clearRoute(); destination = null },
                modifier = Modifier.fillMaxWidth()
            ) { Text("清除目的地") }
            Button(
                enabled = mapReady && running && location != null && !routing,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val fix = location
                    if (fix != null) {
                        clearRoute()
                        val id = requestId
                        followLocation = false
                        routing = true
                        routeMessage = "正在規劃摩托車路線..."
                        routeJob = scope.launch {
                            try {
                                val calculated = ValhallaRouting.calculateRoute(
                                    fix.latitude, fix.longitude,
                                    place.latitude, place.longitude
                                )
                                if (id == requestId) {
                                    val currentMap = map ?: error("地圖尚未就緒")
                                    routeLine = currentMap.addPolyline(
                                        PolylineOptions()
                                            .addAll(calculated.points)
                                            .color(Color.rgb(35, 105, 235))
                                            .width(6f)
                                    )
                                    route = calculated
                                    arrivalTime = SimpleDateFormat("HH:mm", Locale.getDefault())
                                        .format(Date(System.currentTimeMillis() +
                                            (calculated.durationSeconds * 1000).toLong()))
                                    followLocation = false
                                    routeMessage = "路線規劃成功"
                                    val points = calculated.points + listOf(
                                        LatLng(fix.latitude, fix.longitude),
                                        LatLng(place.latitude, place.longitude)
                                    )
                                    if (points.distinct().size >= 2 && mapView.width > 0 && mapView.height > 0) {
                                        try {
                                            val bounds = LatLngBounds.Builder().includes(points).build()
                                            val padding = (24 * context.resources.displayMetrics.density).toInt()
                                                .coerceAtMost(minOf(mapView.width, mapView.height) / 4)
                                            currentMap.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, padding))
                                        } catch (_: IllegalArgumentException) {
                                            currentMap.moveCamera(CameraUpdateFactory.newLatLngZoom(points.first(), 15.0))
                                        }
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                if (id == requestId) {
                                    routeLine?.let { map?.removePolyline(it) }
                                    routeLine = null
                                    route = null
                                    arrivalTime = ""
                                    routeMessage = "路線規劃失敗：${e.message ?: "請檢查網路"}"
                                }
                            } finally {
                                if (id == requestId) routing = false
                            }
                        }
                    }
                }
            ) { Text(if (routing) "規劃中..." else "規劃摩托車路線") }
            if (location == null || !running) {
                Text("請先啟動 GPS 並等待定位", style = MaterialTheme.typography.bodySmall)
            }
            if (routing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (routeMessage.isNotBlank()) Text(routeMessage)
            route?.let { currentRoute ->
                val minutes = ceil(currentRoute.durationSeconds / 60.0).toLong()
                Text("Motorcycle · Balanced", style = MaterialTheme.typography.titleSmall)
                Text(String.format(Locale.US, "總距離：%.2f km", currentRoute.distanceKm))
                Text("預計行駛時間：${minutes / 60} 小時 ${minutes % 60} 分鐘")
                Text("預計抵達時間：$arrivalTime（規劃時估算）")
                Text("已取得 ${currentRoute.maneuvers.size} 項路線指示", style = MaterialTheme.typography.bodySmall)
            }
            if (routing || route != null || routeMessage.isNotBlank()) {
                OutlinedButton(
                    onClick = { clearRoute() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (routing) "取消規劃" else "清除路線") }
            }
        }

        Text(
            text = "OpenFreeMap | © OpenMapTiles | © OpenStreetMap contributors",
            style = MaterialTheme.typography.labelSmall
        )
    }
}


private fun gpsMarkerBitmap(): Bitmap {
    val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = Color.WHITE
    canvas.drawCircle(24f, 24f, 19f, paint)
    paint.color = Color.rgb(35, 120, 235)
    canvas.drawCircle(24f, 24f, 15f, paint)
    return bitmap
}
