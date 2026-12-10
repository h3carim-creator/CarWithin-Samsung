
package com.cfmoto.carwithin

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

class NavigationService : Service(), LocationListener {

    companion object {
        private const val TAG = "CarWithinNavigation"
        private const val CHANNEL_ID = "navigation_gps"
        private const val NOTIFICATION_ID = 450

        private val _running = MutableStateFlow(false)
        val running = _running.asStateFlow()

        private val _location = MutableStateFlow<Location?>(null)
        val location = _location.asStateFlow()

        private val _status = MutableStateFlow("GPS 尚未啟動")
        val status = _status.asStateFlow()
    }

    private lateinit var locationManager: LocationManager

    override fun onCreate() {
        super.onCreate()

        locationManager =
            getSystemService(LOCATION_SERVICE) as LocationManager

        val channel = NotificationChannel(
            CHANNEL_ID,
            "CarWithin Navigation",
            NotificationManager.IMPORTANCE_LOW
        )

        channel.description = "CarWithin 背景導航定位服務"

        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {

        if (checkSelfPermission(
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            _status.value = "尚未授予精確定位權限"
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            val notification = createNotification("正在搜尋 GPS 訊號")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }

            if (!_running.value) {
                startGps()
            }

        } catch (e: Exception) {
            _status.value = "GPS 啟動失敗：${e.message}"
            Log.e(TAG, "Navigation service failed", e)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun startGps() {

        _location.value = null

        if (!locationManager.isProviderEnabled(
                LocationManager.GPS_PROVIDER
            )
        ) {
            _status.value = "請開啟手機定位功能"
            stopSelf()
            return
        }

        locationManager.requestLocationUpdates(
            LocationManager.GPS_PROVIDER,
            1000L,
            0f,
            this,
            Looper.getMainLooper()
        )

        _running.value = true
        _status.value = "正在搜尋 GPS 訊號"

        Log.d(TAG, "GPS service started")
    }

    override fun onLocationChanged(location: Location) {

        _location.value = location

        val speed = if (location.hasSpeed()) {
            location.speed * 3.6f
        } else {
            0f
        }

        val message = String.format(
            Locale.US,
            "GPS 已定位 | %.1f km/h | 精度 %.1f m",
            speed,
            location.accuracy
        )

        _status.value = message

        getSystemService(NotificationManager::class.java)
            .notify(
                NOTIFICATION_ID,
                createNotification(message)
            )

        Log.d(TAG, message)
    }

    override fun onProviderEnabled(provider: String) {
        _status.value = "GPS 已開啟，等待定位"
    }

    override fun onProviderDisabled(provider: String) {
        _location.value = null
        _status.value = "GPS 已關閉"

        getSystemService(NotificationManager::class.java)
            .notify(
                NOTIFICATION_ID,
                createNotification("GPS 已關閉")
            )
    }

    private fun createNotification(message: String): Notification {

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("CarWithin Navigation")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {

        if (::locationManager.isInitialized) {
            locationManager.removeUpdates(this)
        }

        _running.value = false
        _location.value = null

        if (_status.value.startsWith("GPS 已定位") ||
            _status.value == "正在搜尋 GPS 訊號"
        ) {
            _status.value = "GPS 已停止"
        }

        stopForeground(STOP_FOREGROUND_REMOVE)

        Log.d(TAG, "GPS service stopped")

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
