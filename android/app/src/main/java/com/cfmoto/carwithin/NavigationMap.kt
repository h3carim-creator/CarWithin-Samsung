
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

    val realLocation by NavigationService.location.collectAsState()
    val simulatedLocation by NavigationSimulator.location.collectAsState()
    val sim by NavigationSimulator.state.collectAsState()
    val location = if (sim.running) simulatedLocation?.takeIf { it.hasAccuracy() && it.accuracy <= 50f } else realLocation
    var simulatorExpanded by remember { mutableStateOf(NavigationSimulator.isRunning) }
    var simulatorError by remember { mutableStateOf("") }
    val running by NavigationService.running.collectAsState()
    val realNav by NavigationEngines.real.state.collectAsState()
    val simNav by NavigationEngines.simulation.state.collectAsState()
    val nav = if (sim.running) simNav else realNav
    val realReroute by NavigationService.rerouting.collectAsState()
    val simReroute by NavigationSimulator.rerouting.collectAsState()
    val reroute = if (sim.running) simReroute else realReroute
    var manualMessage by remember { mutableStateOf("") }
    val navigationLocked = nav.active || sim.running

    var map by remember {
        mutableStateOf<MapLibreMap?>(null)
    }

    var marker by remember {
        mutableStateOf<Marker?>(null)
    }

    var destination by remember { mutableStateOf<SearchPlace?>(RealRouteStore.destination) }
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

    var route by remember { mutableStateOf<MotorcycleRoute?>(if (NavigationSimulator.isRunning) NavigationEngines.simulation.getCurrentRoute() else RealRouteStore.route) }
    var routeLine by remember { mutableStateOf<Polyline?>(null) }
    var routing by remember { mutableStateOf(false) }
    var routeMessage by remember { mutableStateOf("") }
    var arrivalTime by remember { mutableStateOf("") }
    var routeJob by remember { mutableStateOf<Job?>(null) }
    var requestId by remember { mutableStateOf(0L) }

    fun clearRoute() {
        NavigationSimulator.stop()
        NavigationService.setNavigationDestination(null)
        NavigationService.invalidateVoiceSession()
        NavigationEngines.real.stop()
        requestId++
        routeJob?.cancel()
        routeJob = null
        routing = false
        RealRouteStore.clear()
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
                if (!mapReady || NavigationEngines.real.state.value.active || NavigationSimulator.isRunning) {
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

    LaunchedEffect(nav, sim.running, reroute.successfulRequests, mapReady, map) {
        if (sim.running != NavigationSimulator.isRunning) return@LaunchedEffect
        val latest = (if (sim.running) NavigationEngines.simulation else NavigationEngines.real).getCurrentRoute()
        if (latest != null && (nav.active || nav.arrived) && latest !== route) {
            route = latest
            arrivalTime = SimpleDateFormat("HH:mm", Locale.getDefault())
                .format(Date(System.currentTimeMillis() + (latest.durationSeconds * 1000).toLong()))
            routeMessage = "導航路線已更新"
            routeLine?.let { map?.removePolyline(it) }
            routeLine = null
            if (mapReady) routeLine = map?.addPolyline(
                PolylineOptions().addAll(latest.points).color(Color.rgb(35, 105, 235)).width(6f)
            )
        }
    }

    LaunchedEffect(mapReady, map) {
        val restored = route
        if (mapReady && restored != null && routeLine == null) {
            routeLine = map?.addPolyline(
                PolylineOptions().addAll(restored.points)
                    .color(Color.rgb(35, 105, 235)).width(6f)
            )
        }
    }

    var previousSimulation by remember { mutableStateOf(sim.running) }
    LaunchedEffect(sim.running) {
        if (previousSimulation == sim.running) return@LaunchedEffect
        previousSimulation = sim.running
        if (!sim.running) {
            route = RealRouteStore.route
            destination = RealRouteStore.destination
            routeMessage = if (route != null) "已恢復真實規劃路線" else ""
            arrivalTime = route?.let { SimpleDateFormat("HH:mm", Locale.getDefault())
                .format(Date(System.currentTimeMillis() + (it.durationSeconds * 1000).toLong())) } ?: ""
            routeLine?.let { map?.removePolyline(it) }
            routeLine = null
            if (mapReady) route?.let { restored ->
                routeLine = map?.addPolyline(PolylineOptions().addAll(restored.points)
                    .color(Color.rgb(35, 105, 235)).width(6f))
            }
        }
        marker?.let { map?.removeMarker(it) }
        marker = null
        followLocation = true
        firstFix = true
        if (sim.running) simulatorExpanded = true
    }

    LaunchedEffect(location, mapReady, followLocation, sim.running) {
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
                        .title(if (sim.running) "模擬位置" else "目前位置")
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
                if (!NavigationSimulator.isRunning && !NavigationEngines.real.state.value.active) {
                    currentMap.moveCamera(CameraUpdateFactory.newLatLngZoom(point, 16.0))
                }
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
            enabled = !searching && !navigationLocked,
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            enabled = !navigationLocked && !searching && query.trim().length >= 2 && mapReady,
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
                Modifier.fillMaxWidth().clickable(enabled = !navigationLocked) {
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

        if (sim.running) Text("【模擬導航】非真實行駛", color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.titleMedium)
        if (nav.status != NavigationStatus.IDLE) {
            NavigationLivePanel(nav)
            if (nav.active && (!sim.running || sim.rerouteMode != SimulatorRerouteMode.OFF)) {
                if (reroute.message.isNotBlank()) Text(reroute.message)
                if (reroute.requesting) LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(
                    enabled = nav.gpsReliable && nav.accuracyMeters <= 30f && !reroute.requesting,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        manualMessage = if (if (sim.running) NavigationSimulator.requestReroute() else NavigationService.requestReroute()) "" else "暫時無法重新規劃，請等待冷卻或有效 GPS"
                    }
                ) { Text("手動重新規劃（停車後操作）") }
                if (manualMessage.isNotBlank()) Text(manualMessage)
            }
            OutlinedButton(
                onClick = { if (NavigationSimulator.isRunning) NavigationSimulator.stop() else { NavigationService.invalidateVoiceSession(); NavigationEngines.real.stop(); NavigationService.setNavigationDestination(null) } },
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (sim.running) "停止模擬" else "結束導航") }
        }

        Text(if (navigationLocked) "導航中，結束導航後可更換目的地" else "長按地圖可設定目的地", style = MaterialTheme.typography.bodySmall)

        AndroidView(
            factory = { mapView },
            modifier = Modifier
                .fillMaxWidth()
                .height(360.dp)
        )

        Text(
            text = when {
                !mapReady -> "正在載入地圖..."
                sim.running -> if (location == null) "模擬 GPS 無訊號" else "模擬 GPS 定位（非真實位置）"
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
                Text(if (sim.running) "模擬位置" else "我的位置")
            }
        }

        NavigationVoicePanel()

        destination?.let { place ->
            Text("已選擇目的地：${place.name}", style = MaterialTheme.typography.titleMedium)
            Text(place.displayName, style = MaterialTheme.typography.bodySmall)
            Text(String.format(Locale.US, "座標：%.6f, %.6f", place.latitude, place.longitude))
            OutlinedButton(
                enabled = !sim.running,
                onClick = { clearRoute(); destination = null },
                modifier = Modifier.fillMaxWidth()
            ) { Text("清除目的地") }
            Button(
                enabled = !navigationLocked && mapReady && running && location != null && !routing,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val fix = NavigationService.location.value
                    if (fix != null && !NavigationSimulator.isRunning && NavigationService.running.value) {
                        clearRoute()
                        val id = requestId
                        val realSession = NavigationEngines.real.sessionId
                        val simSession = NavigationEngines.simulation.sessionId
                        followLocation = false
                        routing = true
                        routeMessage = "正在規劃摩托車路線..."
                        routeJob = scope.launch {
                            try {
                                val calculated = ValhallaRouting.calculateRoute(
                                    fix.latitude, fix.longitude,
                                    place.latitude, place.longitude, NavigationRouteOrigin.REAL
                                )
                                if (id == requestId && realSession == NavigationEngines.real.sessionId && simSession == NavigationEngines.simulation.sessionId && !NavigationSimulator.isRunning && NavigationService.running.value) {
                                    val currentMap = map ?: error("地圖尚未就緒")
                                    routeLine = currentMap.addPolyline(
                                        PolylineOptions()
                                            .addAll(calculated.points)
                                            .color(Color.rgb(35, 105, 235))
                                            .width(6f)
                                    )
                                    RealRouteStore.updateReal(calculated, place)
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
                                if (id == requestId && realSession == NavigationEngines.real.sessionId && simSession == NavigationEngines.simulation.sessionId) {
                                    routeLine?.let { map?.removePolyline(it) }
                                    routeLine = null
                                    RealRouteStore.clear()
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
                    enabled = !sim.running,
                    onClick = { clearRoute() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (routing) "取消規劃" else "清除路線") }
            }
        }

        if (route != null && !routing && !sim.running && nav.status == NavigationStatus.IDLE) {
            Button(
                enabled = running && location != null && mapReady,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val selectedRoute = RealRouteStore.route
                    val fix = NavigationService.location.value
                    if (selectedRoute != null && fix != null && !fix.isFromMockProvider && fix.provider != "CarWithinSimulator" && NavigationService.running.value && !NavigationSimulator.isRunning && NavigationEngines.real.state.value.status == NavigationStatus.IDLE) {
                        NavigationService.setNavigationDestination(RealRouteStore.destination?.let { LatLng(it.latitude, it.longitude) } ?: selectedRoute.points.last())
                        manualMessage = ""
                        NavigationService.invalidateVoiceSession()
                        NavigationEngines.real.start(selectedRoute)
                        NavigationEngines.real.updateLocation(fix)
                        followLocation = true
                        firstFix = true
                    }
                }
            ) { Text("開始導航") }
        }
        if (destination == null && route != null) {
            OutlinedButton(
                enabled = !sim.running,
                    onClick = { clearRoute() },
                modifier = Modifier.fillMaxWidth()
            ) { Text("清除路線") }
        }

        OutlinedButton(
            onClick = { simulatorExpanded = !simulatorExpanded },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (simulatorExpanded) "收合模擬控制面板" else "展開模擬控制面板（測試用）") }
        if (simulatorExpanded) {
            SimulatorPanel(sim, route != null && !routing && running && mapReady &&
                nav.status == NavigationStatus.IDLE && !searching,
                onStart = {
                    simulatorError = ""
                    val selected = RealRouteStore.route
                    if (selected != null && !NavigationSimulator.isRunning &&
                        NavigationService.running.value && NavigationEngines.real.state.value.status == NavigationStatus.IDLE) {
                        try {
                            NavigationSimulator.start(selected, RealRouteStore.destination?.let { LatLng(it.latitude, it.longitude) } ?: selected.points.last())
                            if (!NavigationSimulator.isRunning) simulatorError = "無法啟動模擬：路線無效"
                            followLocation = true
                            firstFix = true
                        } catch (e: Exception) {
                            NavigationSimulator.stop()
                            simulatorError = "模擬啟動失敗：${e.message ?: "未知錯誤"}"
                        }
                    }
                })
            if (simulatorError.isNotBlank()) Text(simulatorError, color = MaterialTheme.colorScheme.error)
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

@Composable
private fun NavigationLivePanel(nav: NavigationState) {
    val reliable = nav.gpsReliable && nav.status != NavigationStatus.WAITING_GPS
    val guidance = reliable && nav.status == NavigationStatus.NAVIGATING
    val arrow = when (nav.maneuverType) {
        1, 8, 17, 22 -> "↑"
        2, 9, 10, 11, 18, 20, 23 -> "↱"
        3, 14, 15, 16, 19, 21, 24 -> "↰"
        12 -> "↷"
        13 -> "↶"
        else -> ""
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(when (nav.status) {
                NavigationStatus.IDLE -> "尚未導航"
                NavigationStatus.WAITING_GPS -> "等待有效 GPS，導航暫停"
                NavigationStatus.NAVIGATING -> "導航中"
                NavigationStatus.OFF_ROUTE -> "已偏離路線，等待重新規劃"
                NavigationStatus.ARRIVED -> "已抵達目的地"
            }, style = MaterialTheme.typography.titleMedium)
            if (guidance) {
                Text("$arrow ${navDistance(nav.distanceToNextTurnMeters)}",
                    style = MaterialTheme.typography.headlineSmall)
                Text(nav.instruction)
                if (nav.streetName.isNotBlank()) Text(nav.streetName)
            }
            Text("目前速度：" + if (reliable && !nav.arrived)
                String.format(Locale.US, "%.0f km/h", nav.speedKmh) else "—")
            Text("剩餘距離：${navDistance(nav.remainingDistanceMeters)}")
            val minutes = ceil(nav.remainingTimeSeconds / 60.0).toLong()
            Text("剩餘時間：${minutes / 60} 小時 ${minutes % 60} 分鐘")
            val eta = if (guidance || nav.arrived)
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(nav.etaMillis))
                else "—"
            Text("預計抵達：$eta")
            if (!guidance && !nav.arrived) Text("剩餘距離及時間為最後估算值")
            Text(String.format(Locale.US, "導航進度：%.1f%%", nav.progressPercent))
            LinearProgressIndicator(
                progress = (nav.progressPercent / 100.0).toFloat().coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth()
            )
            Text(if (reliable) String.format(Locale.US, "GPS 精度：%.1f m", nav.accuracyMeters)
                else "GPS 資料不可用")
        }
    }
}

private fun navDistance(meters: Double): String =
    if (meters >= 1000.0) String.format(Locale.US, "%.2f km", meters / 1000.0)
    else String.format(Locale.US, "%.0f m", meters)


@Composable
private fun SimulatorPanel(sim: SimulatorState, canStart: Boolean, onStart: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Navigation Simulator · 測試模式", style = MaterialTheme.typography.titleMedium)
            Text("僅供停車或室內測試，不可用於實際道路導航。")
            Text("重新規劃測試模式（啟動前選擇）")
            listOf(SimulatorRerouteMode.OFF to "關閉（原測試）", SimulatorRerouteMode.LOCAL to "本地假路線", SimulatorRerouteMode.ONLINE to "真實 API（傳送模擬座標）", SimulatorRerouteMode.FAILURE to "模擬網路失敗").forEach { (mode, label) ->
                FilterChip(selected = sim.rerouteMode == mode, enabled = !sim.running,
                    onClick = { NavigationSimulator.setRerouteMode(mode) }, label = { Text(label) })
            }
            Text("本地假路線不代表真實道路，僅供測試。")
            Text("模擬速度：${sim.speedKmh} km/h")
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(30, 60, 90, 110).forEach { speed ->
                    FilterChip(selected = sim.speedKmh == speed,
                        onClick = { NavigationSimulator.setSpeed(speed) },
                        label = { Text(speed.toString()) }, enabled = !sim.finished)
                }
            }
            Text("時間倍率設定：${sim.timeMultiplier}×")
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(1, 5, 10, 20).forEach { rate ->
                    FilterChip(selected = sim.timeMultiplier == rate,
                        onClick = { NavigationSimulator.setTimeMultiplier(rate) },
                        label = { Text("${rate}×") }, enabled = !sim.finished)
                }
            }
            if (sim.running) {
                Text(when {
                    sim.finished -> "模擬已抵達目的地"
                    sim.mode == SimulatorMode.GPS_LOST -> "模擬 GPS 中斷"
                    sim.mode == SimulatorMode.GPS_DRIFT -> "模擬 GPS 漂移"
                    sim.mode == SimulatorMode.OFF_ROUTE -> "模擬偏離路線"
                    sim.paused -> "模擬已暫停"
                    else -> "模擬行駛中"
                })
                Text(String.format(Locale.US, "模擬路線進度：%.1f%%", sim.progressPercent))
                LinearProgressIndicator(progress = (sim.progressPercent / 100.0).toFloat().coerceIn(0f, 1f),
                    modifier = Modifier.fillMaxWidth())
                Text("模擬行駛距離：${navDistance(sim.traveledMeters)} / ${navDistance(sim.totalMeters)}")
                listOf(
                    listOf(SimulatorMode.NORMAL to "正常路線", SimulatorMode.OFF_ROUTE to "偏離路線"),
                    listOf(SimulatorMode.GPS_DRIFT to "GPS 漂移", SimulatorMode.GPS_LOST to "GPS 中斷")
                ).forEach { modes ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        modes.forEach { (mode, label) ->
                            FilterChip(selected = sim.mode == mode, enabled = !sim.finished,
                                onClick = { NavigationSimulator.setMode(mode) },
                                label = { Text(label) }, modifier = Modifier.weight(1f))
                        }
                    }
                }
                OutlinedButton(enabled = !sim.finished, modifier = Modifier.fillMaxWidth(),
                    onClick = { if (sim.paused) NavigationSimulator.resume() else NavigationSimulator.pause() }) {
                    Text(if (sim.paused) "繼續模擬" else "暫停模擬")
                }
                Button(onClick = { NavigationSimulator.stop() }, modifier = Modifier.fillMaxWidth()) { Text("停止模擬") }
            } else {
                Button(enabled = canStart, onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text("開始模擬") }
                if (!canStart) Text("請先啟動 GPS、完成路線規劃並結束真實導航。")
            }
            Text("加速倍率受定位更新及路線匹配限制；ETA 為道路行駛估算。", style = MaterialTheme.typography.bodySmall)
        }
    }
}
