
package com.cfmoto.carwithin

import android.os.Bundle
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

    var mapReady by remember {
        mutableStateOf(false)
    }

    var followLocation by remember {
        mutableStateOf(true)
    }

    var firstFix by remember {
        mutableStateOf(true)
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

        mapView.getMapAsync { mapLibreMap ->
            map = mapLibreMap

            mapLibreMap.setStyle(
                Style.Builder().fromUri(
                    "https://demotiles.maplibre.org/style.json"
                )
            ) {
                mapLibreMap.moveCamera(
                    CameraUpdateFactory.newLatLngZoom(
                        LatLng(1.8548, 102.9325),
                        11.0
                    )
                )

                mapReady = true
            }
        }

        onDispose {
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

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Malaysia Navigation Map",
            style = MaterialTheme.typography.titleMedium
        )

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

        Text(
            text = "© OpenStreetMap contributors | MapLibre",
            style = MaterialTheme.typography.labelSmall
        )
    }
}
