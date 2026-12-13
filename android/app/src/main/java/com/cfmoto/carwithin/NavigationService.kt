
package com.cfmoto.carwithin

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.PowerManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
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
        private val _rerouting = MutableStateFlow(ReroutingState())
        val rerouting = _rerouting.asStateFlow()
        private var instance: NavigationService? = null
        private val _gpsObservationRunning = MutableStateFlow(false)
        val gpsObservationRunning = _gpsObservationRunning.asStateFlow()
        private val _gpsObservationReport = MutableStateFlow("Not run")
        val gpsObservationReport = _gpsObservationReport.asStateFlow()
        internal fun startGpsObservation(wakeLock: Boolean = false): Boolean {
            check(Looper.myLooper() == Looper.getMainLooper())
            return instance?.beginGpsObservation(wakeLock) ?: false
        }
        internal fun stopGpsObservation() {
            check(Looper.myLooper() == Looper.getMainLooper())
            instance?.endGpsObservation(GpsObservationStop.USER_STOPPED)
        }
        private var savedGpsHistory = ""
        private val gpsLifecycle = GpsObservationLifecycle()
        private val cleanupHandler = Handler(Looper.getMainLooper())
        private val _gpsCleanupPending = MutableStateFlow(false)
        internal val gpsCleanupPending = _gpsCleanupPending.asStateFlow()
        private var cleanupReport: GpsBackgroundDiagnostics? = null
        private val cleanupTask = object : Runnable {
            override fun run() {
                gpsLifecycle.retry()
                _gpsCleanupPending.value = gpsLifecycle.blocked
                cleanupReport?.let { _gpsObservationReport.value = it.report() }
                if (!gpsLifecycle.blocked) cleanupReport = null
                else if ((cleanupReport?.wake?.attempts ?: 4) < 4) cleanupHandler.postDelayed(this, 1000L)
            }
        }
        internal fun retryGpsCleanup() {
            check(Looper.myLooper() == Looper.getMainLooper())
            cleanupHandler.removeCallbacks(cleanupTask)
            cleanupTask.run()
        }
        internal fun gpsReportNow(): String {
            check(Looper.myLooper() == Looper.getMainLooper())
            return instance?.gpsObservation?.report() ?: _gpsObservationReport.value
        }
        internal fun gpsHistoryNow(): String {
            check(Looper.myLooper() == Looper.getMainLooper())
            return instance?.gpsObservation?.fullHistory() ?: savedGpsHistory
        }
        internal fun clearGpsReport() {
            check(Looper.myLooper() == Looper.getMainLooper())
            if (!_gpsObservationRunning.value && !gpsLifecycle.blocked) { _gpsObservationReport.value = "Not run"; savedGpsHistory = "" }
        }
        internal fun beforeSimulationStart(): Boolean {
            check(Looper.myLooper() == Looper.getMainLooper())
            instance?.endGpsObservation(GpsObservationStop.SIMULATION_STARTED)
            return gpsLifecycle.canStart()
        }
        internal fun beforeGpsServiceStop() {
            check(Looper.myLooper() == Looper.getMainLooper())
            instance?.endGpsObservation(GpsObservationStop.GPS_SERVICE_STOPPED)
        }
        internal fun currentRealRerouting(): ReroutingState? {
            check(Looper.myLooper() == Looper.getMainLooper())
            return instance?.rerouter?.state?.value
        }
        private val _voiceStatus = MutableStateFlow("Voice not started")
        val voiceStatus = _voiceStatus.asStateFlow()
        private val _voiceEnabled = MutableStateFlow(true)
        val voiceEnabled = _voiceEnabled.asStateFlow()
        fun setVoiceEnabled(enabled: Boolean) {
            val service = instance ?: return
            VoicePreferences.save(service, VoicePreferences.state.value.copy(enabled = enabled))
            _voiceEnabled.value = enabled
            service.voice?.applySettings(VoicePreferences.state.value)
        }
        internal fun invalidateVoiceSession() {
            check(Looper.myLooper() == Looper.getMainLooper())
            instance?.voice?.invalidateSession()
        }
        fun testVoice(): Boolean {
            val controller = instance?.voice ?: return false
            controller.applySettings(VoicePreferences.state.value)
            return controller.testVoice()
        }
        private val _instrumentFault = MutableStateFlow(InstrumentFault.NONE)
        val instrumentFault = _instrumentFault.asStateFlow()
        fun setInstrumentFault(value: InstrumentFault) {
            check(Looper.myLooper() == Looper.getMainLooper())
            if (!_instrumentRunning.value || !NavigationSimulator.isRunning) return
            val sync = instance?.instrument ?: return
            sync.setFault(value)
            _instrumentFault.value = value
        }
        private val _instrumentRunning = MutableStateFlow(false)
        val instrumentRunning = _instrumentRunning.asStateFlow()
        private val _instrumentDiagnostics = MutableStateFlow(InstrumentRenderController.Diagnostics())
        val instrumentDiagnostics = _instrumentDiagnostics.asStateFlow()
        private val _instrumentError = MutableStateFlow<String?>(null)
        val instrumentError = _instrumentError.asStateFlow()

        // Main-thread UI calls only. Never starts a new location service implicitly.
        fun startInstrumentRendering(fps: Int = 2, wakeLock: Boolean = false): Boolean {
            check(Looper.myLooper() == Looper.getMainLooper())
            return instance?.startInstrument(fps, wakeLock) ?: false
        }
        fun stopInstrumentRendering() {
            check(Looper.myLooper() == Looper.getMainLooper())
            instance?.stopInstrument()
        }
        // Caller owns this preview-only bitmap. Not a projection source.
        fun hasFreshInstrumentFrame(): Boolean = _instrumentRunning.value && NavigationSimulator.isRunning && instance?.instrument?.hasFreshFrame() == true

        fun copyInstrumentFrame(): android.graphics.Bitmap? {
            check(Looper.myLooper() == Looper.getMainLooper())
            if (!_instrumentRunning.value || !NavigationSimulator.isRunning) return null
            return instance?.instrument?.copyLatestFrame()
        }

        private var originalDestination: org.maplibre.android.geometry.LatLng? = null

        fun setNavigationDestination(destination: org.maplibre.android.geometry.LatLng?) {
            originalDestination = destination
        }

        // UI calls on main thread.
        fun requestReroute(): Boolean {
            val service = instance ?: return false
            if (!_running.value || NavigationSimulator.isRunning) return false
            service.tickRerouter()
            return service.rerouter.requestManual()
        }
    }

    private var gpsObservation: GpsBackgroundDiagnostics? = null
    private var gpsReceiverRegistered = false
    private val gpsScreenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { gpsObservation?.screenChanged() }
    }
    private fun beginGpsObservation(wakeLock: Boolean): Boolean {
        if (!gpsLifecycle.canStart() || !_running.value || NavigationSimulator.isRunning || _instrumentRunning.value || gpsObservation != null) return false
        try {
            val filter = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(gpsScreenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(gpsScreenReceiver, filter)
            gpsReceiverRegistered = true
            val observation = GpsBackgroundDiagnostics(getSystemService(PowerManager::class.java), SystemClock.elapsedRealtimeNanos(), wakeLock)
            gpsObservation = observation
            observation.tick()
            _gpsObservationRunning.value = true
            _gpsObservationReport.value = observation.report()
            return true
        } catch (e: Exception) {
            endGpsObservation(GpsObservationStop.START_FAILED)
            if (!gpsLifecycle.blocked) _gpsObservationReport.value = "Observation start failed: ${e.javaClass.simpleName}"
            return false
        }
    }
    private fun endGpsObservation(reason: GpsObservationStop) {
        val observation = gpsObservation
        gpsObservation = null
        _gpsObservationRunning.value = false
        try { observation?.stop(reason) } catch (e: Exception) { Log.w(TAG, "GPS observation stop failed", e) }
        if (gpsReceiverRegistered) {
            try { unregisterReceiver(gpsScreenReceiver) } catch (e: Exception) { Log.w(TAG, "GPS receiver cleanup failed", e) }
            gpsReceiverRegistered = false
        }
        if (observation != null) {
            gpsLifecycle.retain(observation.wake)
            if (gpsLifecycle.blocked) {
                cleanupReport = observation
                _gpsCleanupPending.value = true
                cleanupHandler.removeCallbacks(cleanupTask)
                cleanupHandler.postDelayed(cleanupTask, 1000L)
            }
            savedGpsHistory = observation.fullHistory()
            _gpsObservationReport.value = observation.report()
        }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val rerouter = NavigationRerouter(serviceScope)
    private var voice: NavigationVoice? = null
    private var voiceJob: Job? = null

    private var instrument: InstrumentStateSynchronizer? = null
    private var instrumentJob: Job? = null

    private var screenReceiverRegistered = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF || intent.action == Intent.ACTION_SCREEN_ON) {
                instrument?.screenChanged(intent.action == Intent.ACTION_SCREEN_OFF)
            }
        }
    }

    private var instrumentWakeLock: PowerManager.WakeLock? = null
    private var wakeRenewAt = 0L
    private fun renewInstrumentWakeLock() {
        val wake = instrumentWakeLock ?: return
        val now = SystemClock.elapsedRealtime()
        if (!wake.isHeld || now >= wakeRenewAt) {
            wake.acquire(120_000L)
            wakeRenewAt = now + 60_000L
        }
    }
    private fun releaseInstrumentWakeLock() {
        val wake = instrumentWakeLock
        instrumentWakeLock = null
        wakeRenewAt = 0L
        try { if (wake?.isHeld == true) wake.release() } catch (e: Exception) { Log.w(TAG, "WakeLock release failed", e) }
    }
    private fun startInstrument(fps: Int, wakeLock: Boolean): Boolean {
        if (!_running.value || !NavigationSimulator.isRunning || fps !in 1..10) return false
        if (instrument != null) return true
        endGpsObservation(GpsObservationStop.INSTRUMENT_STARTED)
        if (!gpsLifecycle.canStart()) return false
        _instrumentError.value = null
        try {
            val sync = InstrumentStateSynchronizer(this)
            instrument = sync
            sync.start(fps)
            if (wakeLock) {
                instrumentWakeLock = getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CarWithin:InstrumentPreview")
                    .apply { setReferenceCounted(false) }
                renewInstrumentWakeLock()
            }
            sync.powerSample(wakeLock, instrumentWakeLock?.isHeld == true)
            val filter = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(screenReceiver, filter)
            screenReceiverRegistered = true
            sync.screenChanged(!getSystemService(PowerManager::class.java).isInteractive)
            _instrumentDiagnostics.value = sync.diagnostics.value
            _instrumentRunning.value = true
            instrumentJob = serviceScope.launch {
                while (isActive) {
                    if (!NavigationSimulator.isRunning || !_running.value) {
                        stopInstrument()
                        break
                    }
                    if (!sync.workerAlive()) {
                        stopInstrument()
                        _instrumentError.value = "Instrument worker stopped"
                        break
                    }
                    try { renewInstrumentWakeLock() } catch (e: Exception) {
                        stopInstrument()
                        _instrumentError.value = "WakeLock renewal failed: ${e.message}"
                        break
                    }
                    sync.powerSample(wakeLock, instrumentWakeLock?.isHeld == true)
                    _instrumentDiagnostics.value = sync.diagnostics.value
                    _instrumentError.value = sync.error.value ?: sync.diagnostics.value.error
                    delay(250L)
                }
            }
            return true
        } catch (e: Exception) {
            stopInstrument()
            _instrumentError.value = e.message ?: "Instrument start failed"
            Log.w(TAG, "Instrument start failed", e)
            return false
        }
    }

    private fun stopInstrument() {
        _instrumentFault.value = InstrumentFault.NONE
        releaseInstrumentWakeLock()
        _instrumentRunning.value = false
        instrumentJob?.cancel()
        instrumentJob = null
        val sync = instrument
        instrument = null
        try { sync?.close() } catch (e: Exception) { Log.w(TAG, "Instrument cleanup failed", e) }
        if (screenReceiverRegistered) {
            unregisterReceiver(screenReceiver)
            screenReceiverRegistered = false
        }
        if (sync != null) _instrumentDiagnostics.value = sync.diagnostics.value
        _instrumentError.value = null
    }

    private fun startVoice() {
        if (voice != null) return
        try {
            val controller = NavigationVoice(this)
            voice = controller
            VoicePreferences.load(this)
            controller.applySettings(VoicePreferences.state.value)
            voiceJob = serviceScope.launch {
                while (isActive) {
                    try {
                        val settings = VoicePreferences.state.value
                        controller.applySettings(settings)
                        _voiceEnabled.value = settings.enabled
                        val simulation = NavigationSimulator.isRunning
                        val engine = if (simulation) NavigationEngines.simulation else NavigationEngines.real
                        controller.update(engine.state.value,
                            engine.getCurrentRoute(),
                            if (simulation) NavigationSimulator.rerouting.value else rerouter.state.value,
                            simulation, engine.sessionId)
                        _voiceStatus.value = controller.voiceStatus
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Voice update failed", e)
                        _voiceStatus.value = "Voice update failed"
                    }
                    delay(200L)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Voice initialization failed", e)
            _voiceStatus.value = "Voice initialization failed"
        }
    }

    private fun tickRerouter() {
        val route = NavigationEngines.real.getCurrentRoute()
        val enabled = _running.value && providerEnabled && !NavigationSimulator.isRunning
        rerouter.tick(_location.value, route?.takeIf { it.points.isNotEmpty() }?.let {
            originalDestination ?: rerouter.destinationFor(it)
        }, enabled)
    }

    private lateinit var locationManager: LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private var lastValidFixNanos = 0L
    private var waitingSinceNanos = 0L
    private var lastNotification = ""
    private var providerEnabled = false

    private val watchdog = object : Runnable {
        override fun run() {
            if (!_running.value) return
            if (gpsObservation != null) {
                if (NavigationSimulator.isRunning) endGpsObservation(GpsObservationStop.SIMULATION_STARTED)
                else if (_instrumentRunning.value) endGpsObservation(GpsObservationStop.INSTRUMENT_STARTED)
                else try { gpsObservation?.tick() } catch (e: Exception) { Log.w(TAG, "GPS diagnostics tick failed", e); endGpsObservation(GpsObservationStop.INTERNAL_ERROR) }
            }
            val now = SystemClock.elapsedRealtimeNanos()
            val reference = maxOf(lastValidFixNanos, waitingSinceNanos)
            if (providerEnabled && now - reference >= 10_000_000_000L) {
                _location.value = null
                _status.value = "GPS 訊號逾時，等待重新定位"
                if (!NavigationSimulator.isRunning) NavigationEngines.real.onLocationUnavailable()
            }
            tickRerouter()
            publishNotification()
            handler.postDelayed(this, 1000L)
        }
    }

    private fun publishNotification() {
        val nav = (if (NavigationSimulator.isRunning) NavigationEngines.simulation else NavigationEngines.real).state.value
        val reroute = if (NavigationSimulator.isRunning) NavigationSimulator.rerouting.value else rerouter.state.value
        val guidance = if (nav.active && reroute.requesting) {
            "正在重新規劃摩托車路線…"
        } else when (nav.status) {
            NavigationStatus.WAITING_GPS -> "導航暫停：等待有效 GPS"
            NavigationStatus.OFF_ROUTE -> if (reroute.message.startsWith("重新規劃失敗")) "重新規劃失敗，保留原路線並等待重試" else "已偏離路線"
            NavigationStatus.ARRIVED -> "已抵達目的地"
            NavigationStatus.NAVIGATING -> String.format(
                Locale.US, "%s | 剩餘 %.1f km",
                nav.instruction, nav.remainingDistanceMeters / 1000.0
            )
            NavigationStatus.IDLE -> _status.value
        }
        val message = (if (NavigationSimulator.isRunning) "【模擬】$guidance" else guidance) +
            if (_instrumentRunning.value) " | Instrument preview" else ""
        if (message == lastNotification) return
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, createNotification(message))
        lastNotification = message
    }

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
        instance = this
        serviceScope.launch {
            rerouter.state.collect { _rerouting.value = it }
        }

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

            lastNotification = ""
            if (!_running.value) {
                startGps()
            }
            if (_running.value) {
                startVoice()
                publishNotification()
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

        providerEnabled = true
        lastValidFixNanos = 0L
        waitingSinceNanos = SystemClock.elapsedRealtimeNanos()
        _running.value = true
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, 1000L)
        _status.value = "正在搜尋 GPS 訊號"

        Log.d(TAG, "GPS service started")
    }

    override fun onLocationChanged(location: Location) {

        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val accuracy = location.accuracy.takeIf { location.hasAccuracy() }
        val reason = GpsInputPolicy.reject(_running.value, providerEnabled, location.provider,
            location.isFromMockProvider, nowNanos, location.elapsedRealtimeNanos, lastValidFixNanos,
            location.latitude, location.longitude, accuracy)
        if (NavigationSimulator.isRunning && gpsObservation != null) endGpsObservation(GpsObservationStop.SIMULATION_STARTED)
        try { gpsObservation?.record(location.elapsedRealtimeNanos, nowNanos, accuracy, location.provider,
            location.isFromMockProvider, reason, NavigationEngines.real.sessionId,
            reason == null && !NavigationSimulator.isRunning) } catch (e: Exception) {
            Log.w(TAG, "GPS diagnostics record failed", e); endGpsObservation(GpsObservationStop.INTERNAL_ERROR)
        }
        if (reason != null) {
            if (reason == GpsRejectionReason.SERVICE_NOT_RUNNING || reason == GpsRejectionReason.PROVIDER_DISABLED ||
                reason == GpsRejectionReason.DUPLICATE_TIMESTAMP || reason == GpsRejectionReason.NON_MONOTONIC_TIMESTAMP) return
            _location.value = null
            _status.value = "GPS 精度不足或定位已過期"
            if (!NavigationSimulator.isRunning) NavigationEngines.real.onLocationUnavailable()
            tickRerouter()
            publishNotification()
            return
        }
        if (location.elapsedRealtimeNanos <= lastValidFixNanos) return
        lastValidFixNanos = location.elapsedRealtimeNanos
        _location.value = location
        if (!NavigationSimulator.isRunning) NavigationEngines.real.updateLocation(location)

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

        tickRerouter()
        publishNotification()

        Log.d(TAG, message)
    }

    override fun onProviderEnabled(provider: String) {
        if (provider != LocationManager.GPS_PROVIDER || !_running.value) return
        providerEnabled = true
        gpsObservation?.providerChanged()
        waitingSinceNanos = SystemClock.elapsedRealtimeNanos()
        _status.value = "GPS 已開啟，等待定位"
        tickRerouter()
        publishNotification()
    }

    override fun onProviderDisabled(provider: String) {
        if (provider != LocationManager.GPS_PROVIDER || !_running.value) return
        providerEnabled = false
        gpsObservation?.providerChanged()
        _location.value = null
        _status.value = "GPS 已關閉"
        if (!NavigationSimulator.isRunning) NavigationEngines.real.onLocationUnavailable()
        tickRerouter()
        publishNotification()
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
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacks(watchdog)
        endGpsObservation(GpsObservationStop.SERVICE_DESTROYED)
        stopInstrument()
        if (instance === this) instance = null
        voiceJob?.cancel()
        voiceJob = null
        try { voice?.close() } catch (e: Exception) { Log.w(TAG, "Voice cleanup failed", e) }
        voice = null
        _voiceStatus.value = "Voice not started"
        rerouter.reset()
        serviceScope.cancel()
        _rerouting.value = ReroutingState()
        providerEnabled = false
        NavigationSimulator.stop()
        NavigationEngines.real.stop()
        originalDestination = null

        if (::locationManager.isInitialized) {
            locationManager.removeUpdates(this)
        }

        _running.value = false
        _location.value = null

        if (_status.value.startsWith("GPS 已定位") ||
            _status.value == "正在搜尋 GPS 訊號" ||
            _status.value.startsWith("GPS 訊號逾時") ||
            _status.value.startsWith("GPS 精度不足") ||
            _status.value == "GPS 已開啟，等待定位"
        ) {
            _status.value = "GPS 已停止"
        }

        stopForeground(STOP_FOREGROUND_REMOVE)

        Log.d(TAG, "GPS service stopped")

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
