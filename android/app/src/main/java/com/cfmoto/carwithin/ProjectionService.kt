package com.cfmoto.carwithin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.util.DisplayMetrics
import android.os.Build
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import com.cfmoto.carwithin.vendor.carlife.CarLifeLink
import com.cfmoto.carwithin.vendor.CarPlusLauncher
import com.cfmoto.carwithin.vendor.VendorDetector
import com.cfmoto.carwithin.vendor.media.H264Decoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** 帧率选项：按 5 递增到 60。 */
internal val FpsOptions = listOf(5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60)
/** 推流码率选项（bps）：低端手机可选更低码率换取稳定。 */
internal val BitrateOptions = listOf(1_000_000, 1_500_000, 2_000_000, 2_500_000, 3_000_000, 4_000_000, 5_000_000)
internal fun bitrateLabel(bps: Int) = "%.1f Mbps".format(bps / 1_000_000f)

internal data class ProjectionState(
    val source: String = "CarLife 未连接",
    val connection: String = "仪表未连接",
    val output: String = "投屏未开始",
    val peers: List<WifiP2pDevice> = emptyList(),
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val carLifeRunning: Boolean = false,
    val screenCaptureRunning: Boolean = false,
    val width: Int = InstrumentOutput.WIDTH,
    val height: Int = InstrumentOutput.HEIGHT,
    val outputRunning: Boolean = false,
    val testPattern: Boolean = false,
    val fps: Int = 20,
    val bitrate: Int = 2_500_000,
    val model: InstrumentModel = InstrumentModel.CFMOTO_CLC,
    // 车联档位：由机型自动检测得出，用户也可手动覆盖（-1 表示自动）。
    val vendorMode: Int = VendorDetector.MODE_OPLUS,
    val vendorName: String = VendorDetector.name(VendorDetector.MODE_OPLUS),
    val vendorAuto: Boolean = true,
    val logs: List<String> = emptyList(),
    // Car+ 画面四边边距（输出坐标像素），用于春风圆屏等需要往里缩画面的场景。
    val marginLeft: Int = 0,
    val marginTop: Int = 0,
    val marginRight: Int = 0,
    val marginBottom: Int = 0,
    // Car+ 画面缩放（50–200，100=恰好填满边距安全区）。
    val zoom: Int = 100,
    // Car+ 画面位移（-100–100，正值=画面往右/往下移动）。
    val offsetX: Int = 0,
    val offsetY: Int = 0,
    // 自动连接：开启后 App 启动自动开 CarLife、扫描并连接仪表（60 秒窗口）。
    val autoConnect: Boolean = false,
)

class ProjectionService : Service() {
    internal inner class LocalBinder : Binder() {
        val service get() = this@ProjectionService
    }

    private val main = Handler(Looper.getMainLooper())
    private val receiver = Executors.newSingleThreadExecutor()
    private val captureThread = HandlerThread("CarWithin-ScreenCapture").apply { start() }
    private val captureHandler = Handler(captureThread.looper)
    private val sender = Executors.newSingleThreadExecutor()
    private val mutableState = MutableStateFlow(ProjectionState())
    internal val state = mutableState.asStateFlow()
    private val preview = VideoPreview()
    private var previewSurface: Surface? = null
    private lateinit var p2p: P2pController
    private var route: P2pController.Route? = null
    private var source: CarLifeSession? = null
    private var mediaProjection: MediaProjection? = null
    private var screenReader: ImageReader? = null
    private var screenDisplay: VirtualDisplay? = null
    private var lastScreenFrameAt = 0L
    private var output: InstrumentOutput? = null
    private var foreground = false
    private var autoOutput = false
    // 投屏会话异常中断后的自动重连：退避 2/4/8/15 秒，成功稳定运行后清零。
    private var reconnectAttempts = 0
    private var reconnectRunnable: Runnable? = null
    private var sessionGeneration = 0L
    private var sessionStartedAt = 0L
    // 仅 CarLife 自动投屏会话允许断线重连；测试图、用户主动停止均不重连。
    private var reconnectEnabled = false
    private val settings by lazy { getSharedPreferences("projection", MODE_PRIVATE) }
    // 自动连接：本次冷启动是否已触发、1 分钟省电窗口是否已过期。
    private var autoStartDone = false
    private var autoConnectDeadline = 0L
    private val autoConnectTimeout = Runnable {
        if (SystemClock.elapsedRealtime() >= autoConnectDeadline && autoConnectDeadline > 0) {
            record("自动连接：1 分钟未连上仪表，已停止自动尝试（省电）")
        }
    }

    override fun onCreate() {
        super.onCreate()

        val savedModel = InstrumentModel.entries.find { it.name == settings.getString("model", null) }
        val savedMargins = intArrayOf(
            settings.getInt("margin_l", 0), settings.getInt("margin_t", 0),
            settings.getInt("margin_r", 0), settings.getInt("margin_b", 0))
        val savedZoom = settings.getInt("zoom", 100).takeIf { it in 50..200 } ?: 100
        val savedOffsetX = settings.getInt("offset_x", 0).takeIf { it in -100..100 } ?: 0
        val savedOffsetY = settings.getInt("offset_y", 0).takeIf { it in -100..100 } ?: 0
        mutableState.update {
            it.copy(fps = settings.getInt("fps", 20).takeIf { fps -> fps in FpsOptions } ?: 20,
                bitrate = settings.getInt("bitrate", 2_500_000).takeIf { it in BitrateOptions } ?: 2_500_000,
                model = savedModel ?: it.model,
                marginLeft = savedMargins[0],
                marginTop = savedMargins[1],
                marginRight = savedMargins[2],
                marginBottom = savedMargins[3],
                zoom = savedZoom,
                offsetX = savedOffsetX,
                offsetY = savedOffsetY,
                autoConnect = settings.getBoolean("auto_connect", false))
        }
        // 边距、缩放与位移必须同时写入预览渲染器，否则投送画面里的值恒为默认（旧版 bug）。
        preview.setMargins(savedMargins[0], savedMargins[1], savedMargins[2], savedMargins[3])
        preview.setZoom(savedZoom)
        preview.setOffset(savedOffsetX, savedOffsetY)

        // 机型自动检测：读取用户手动覆盖档位，否则按 Build.MANUFACTURER / BRAND 猜一家。
        // -1 = 自动；>=0 = 用户手动选的档位。识别不了默认 OPPO（历史行为）。
        val detected = VendorDetector.detect(Build.MANUFACTURER, Build.BRAND)
                ?: VendorDetector.MODE_OPLUS
        val savedMode = settings.getInt("vendor_mode", -1)
        val autoMode = savedMode < 0
        val effectiveMode = if (autoMode) detected else savedMode
        mutableState.update {
            it.copy(vendorMode = effectiveMode, vendorName = VendorDetector.name(effectiveMode),
                vendorAuto = autoMode)
        }
        // 车联拉起日志汇入本应用日志缓冲，便于「一键复制日志」排查。
        CarPlusLauncher.setSink { message -> record(message) }
        record("车联档位：" + (if (autoMode) "自动检测 → " else "手动 → ") + VendorDetector.name(effectiveMode)
                + "（" + Build.MANUFACTURER + " / " + Build.BRAND + "）" + CarPlusLauncher.describe(this))
        p2p = P2pController(this, object : P2pController.Listener {
            override fun log(message: String) = record(message)
            override fun peers(peers: List<WifiP2pDevice>) {
                mutableState.update { it.copy(peers = peers) }
                maybeAutoConnect(peers)
            }
            override fun route(next: P2pController.Route?) {
                if (next != route) {
                    stopOutput()
                    if (next == null) { cancelReconnect(); reconnectAttempts = 0 }
                }
                route = next
                mutableState.update { it.copy(
                    connected = next != null,
                    connecting = false,
                    connection = next?.let { "已连接 " + it.target().name() } ?: it.connection,
                    output = if (next == null && autoOutput) "等待连接仪表" else it.output,
                ) }
                if (next != null) {
                    val key = state.value.model.name
                    settings.edit().putString("target_name_" + key, next.target().name())
                        .putString("target_mac_" + key, next.target().mac()).apply()
                    if (autoOutput) startOutput()
                }
            }
            override fun connectionStatus(message: String, connecting: Boolean) {
                mutableState.update { it.copy(connection = message, connecting = connecting) }
            }
        })
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "投屏会话", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopOutput()
            stopCarLife()
            if (state.value.screenCaptureRunning) stopScreenCapture()
        }
        return START_NOT_STICKY
    }

    internal fun scan() = p2p.scan()

    private fun hasNearbyPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    /** 设置自动连接开关（持久化）。开启时若当前空闲，立即启动一次自动流程。 */
    internal fun setAutoConnect(enabled: Boolean) {
        mutableState.update { it.copy(autoConnect = enabled) }
        settings.edit().putBoolean("auto_connect", enabled).apply()
        record("自动连接已" + if (enabled) "开启" else "关闭")
        if (enabled && !state.value.carLifeRunning && route == null && !autoStartDone) {
            maybeAutoStart()
        }
    }

    /**
     * 冷启动自动连接入口：由 MainActivity 在服务绑定后调用一次。
     * 开启开关时自动拉起本机 CarLife + 厂商车联 App、扫描仪表，并开启 1 分钟省电窗口。
     */
    internal fun maybeAutoStart() {
        if (!state.value.autoConnect || autoStartDone) return
        autoStartDone = true
        autoConnectDeadline = SystemClock.elapsedRealtime() + 60_000L
        main.postDelayed(autoConnectTimeout, 60_000L)
        record("自动连接：正在自动开启 CarLife、扫描并连接仪表（1 分钟内）")
        if (!state.value.carLifeRunning && source == null) {
            startCarLife(withInstrument = true, canReconnect = hasNearbyPermission())
            launchVendorApp()
        }
        if (hasNearbyPermission()) scan()
        else record("自动连接：缺少附近 Wi-Fi / 定位权限，请在设置授予")
    }

    /** 扫描到设备时自动挑选仪表连接：优先上次连过的那台，否则第一台符合当前车型的。 */
    private fun maybeAutoConnect(peers: List<WifiP2pDevice>) {
        if (!state.value.autoConnect) return
        if (autoConnectDeadline <= 0 || SystemClock.elapsedRealtime() >= autoConnectDeadline) return
        if (route != null || state.value.connecting ||
            (!state.value.carLifeRunning && !state.value.screenCaptureRunning)) return
        val model = state.value.model
        val candidates = peers.filter { model.matches(it.deviceName) }
        if (candidates.isEmpty()) return
        val key = model.name
        val lastName = settings.getString("target_name_" + key, null)
        val lastMac = settings.getString("target_mac_" + key, null)
        val chosen = candidates.firstOrNull { d ->
            !lastMac.isNullOrBlank() && d.deviceAddress.equals(lastMac, ignoreCase = true)
                    || !lastName.isNullOrBlank() && d.deviceName == lastName
        } ?: candidates.first()
        val isLast = !lastMac.isNullOrBlank() && chosen.deviceAddress.equals(lastMac, ignoreCase = true)
        record("自动连接：发现仪表 " + (chosen.deviceName ?: "?") + (if (isLast) "（上次连接）" else "") + "，正在连接")
        runCatching { Target(chosen.deviceName.orEmpty(), chosen.deviceAddress.orEmpty()) }
            .onSuccess { p2p.connect(it, false) }
            .onFailure { record("自动连接：仪表信息不完整，跳过") }
    }

    internal fun selectModel(model: InstrumentModel) {
        if (state.value.connecting || route != null) return
        mutableState.update { it.copy(model = model) }
        settings.edit().putString("model", model.name).apply()
    }

    /** 手动选择车联档位（-1 = 回到自动检测）；会话进行中不允许切换。 */
    internal fun selectVendor(mode: Int) {
        if (state.value.carLifeRunning) {
            record("请先停止 CarLife 再切换车联品牌")
            return
        }
        val auto = mode < 0
        val effective = if (auto) {
            VendorDetector.detect(Build.MANUFACTURER, Build.BRAND) ?: VendorDetector.MODE_OPLUS
        } else mode
        mutableState.update { it.copy(vendorMode = effective, vendorName = VendorDetector.name(effective), vendorAuto = auto) }
        settings.edit().putInt("vendor_mode", if (auto) -1 else mode).apply()
        record("车联档位已设为 " + (if (auto) "自动检测（" + VendorDetector.name(effective) + "）"
                else VendorDetector.name(effective)))
    }

    /** 拉起当前档位对应的厂商车联 App（手机端画面源）。返回是否发出 Intent。 */
    internal fun launchVendorApp(): Boolean {
        val mode = state.value.vendorMode
        val launched = CarPlusLauncher.launchVendor(this, mode)
        if (VendorDetector.needsManualConnect(mode)) {
            record("请在 " + VendorDetector.name(mode) + " 页面点一次「连接」，端口开启后本应用会自动接上")
        } else if (launched) {
            record("已拉起 " + VendorDetector.name(mode) + "，请进入 CarLife / 互联界面")
        } else {
            record("无法直接拉起 " + VendorDetector.name(mode) + "，请在系统车联界面手动进入 CarLife")
        }
        return launched
    }

    internal fun connect(device: WifiP2pDevice) {
        if (!state.value.model.matches(device.deviceName)) return
        runCatching { Target(device.deviceName.orEmpty(), device.deviceAddress.orEmpty()) }
            .onSuccess { p2p.connect(it, false) }
            .onFailure { record("设备缺少完整名称或地址") }
    }

    internal fun disconnect() = p2p.disconnect()

    internal fun selectFps(fps: Int) {
        if (source != null || output != null || fps !in FpsOptions) return
        mutableState.update { it.copy(fps = fps) }
        settings.edit().putInt("fps", fps).apply()
    }

    internal fun selectBitrate(bitrate: Int) {
        if (source != null || output != null || bitrate !in BitrateOptions) return
        mutableState.update { it.copy(bitrate = bitrate) }
        settings.edit().putInt("bitrate", bitrate).apply()
    }

    /** 设置 Car+ 画面四边边距（0–400 像素）。即使正在投屏也可实时调整。 */
    internal fun setMargins(l: Int, t: Int, r: Int, b: Int) {
        val clamp = { v: Int -> v.coerceIn(0, 400) }
        val left = clamp(l); val top = clamp(t); val right = clamp(r); val bottom = clamp(b)
        mutableState.update { it.copy(marginLeft = left, marginTop = top, marginRight = right, marginBottom = bottom) }
        settings.edit().putInt("margin_l", left).putInt("margin_t", top)
            .putInt("margin_r", right).putInt("margin_b", bottom).apply()
        // 把边距真正写入预览渲染器，投送画面才会按四边内缩（旧版只做了 invalidate，值没生效）。
        preview.setMargins(left, top, right, bottom)
    }

    /** 设置 Car+ 画面缩放（50–200%，100=恰好填满边距安全区）。投屏中也可实时调整。 */
    internal fun setZoom(zoom: Int) {
        val value = zoom.coerceIn(50, 200)
        mutableState.update { it.copy(zoom = value) }
        settings.edit().putInt("zoom", value).apply()
        preview.setZoom(value)
    }

    /** 设置 Car+ 画面位移（-100–100%，正值=往右/往下）。投屏中也可实时调整。 */
    internal fun setOffset(x: Int, y: Int) {
        val vx = x.coerceIn(-100, 100)
        val vy = y.coerceIn(-100, 100)
        mutableState.update { it.copy(offsetX = vx, offsetY = vy) }
        settings.edit().putInt("offset_x", vx).putInt("offset_y", vy).apply()
        preview.setOffset(vx, vy)
    }

    /**
     * 边距页实时预览：用与真实投屏【完全相同】的裁切算法把当前帧画到 canvas。
     * 边距是 544×512 仪表画布坐标像素，按预览画布比例换算，做到所见即所得。
     * @param withMargins true=圆内仪表观察窗（画面随边距内缩缩放）；false=圆外完整 Car+ 画面参照
     */
    internal fun renderPreviewFrame(canvas: android.graphics.Canvas, width: Int, height: Int, withMargins: Boolean = true) {
        val s = state.value
        val sx = width.toFloat() / PANEL_W
        val sy = height.toFloat() / PANEL_H
        val ml = if (withMargins) (s.marginLeft * sx).toInt() else 0
        val mt = if (withMargins) (s.marginTop * sy).toInt() else 0
        val mr = if (withMargins) (s.marginRight * sx).toInt() else 0
        val mb = if (withMargins) (s.marginBottom * sy).toInt() else 0
        preview.renderFrame(canvas, ml, mt, mr, mb, width, height)
    }

    internal fun startCarLife(withInstrument: Boolean = false, canReconnect: Boolean = false) {
        if (state.value.screenCaptureRunning) stopScreenCapture()
        if (source != null) return
        if (state.value.testPattern) stopOutput()
        keepRunning()
        val session = CarLifeSession(state.value.fps, state.value.vendorMode)
        source = session
        autoOutput = withInstrument
        session.attach(previewSurface)
        mutableState.update { it.copy(carLifeRunning = true,
            source = "等待 " + state.value.vendorName + " 的本机 CarLife 连接") }
        receiver.execute { session.link.connect(45_000) }
        if (autoOutput) prepareInstrument(canReconnect)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                receiver.execute { session.link.requestKeyframe() }
            }
        }, 50_000)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                finishSource(session, "等待 CarLife 首帧超时，请检查 " + state.value.vendorName
                        + " 版本和车联界面（vivo/荣耀需在厂商页面点一次连接）")
            }
        }, 75_000)
    }

    private fun prepareInstrument(canReconnect: Boolean) {
        if (route != null) {
            startOutput()
            return
        }
        val model = state.value.model
        val key = model.name
        val name = settings.getString("target_name_" + key, null)
        val mac = settings.getString("target_mac_" + key, null)
        val target = if (name != null && mac != null && model.matches(name)) {
            runCatching { Target(name, mac) }.getOrNull()
        } else null
        val message = when {
            state.value.connecting -> "等待连接仪表"
            target == null -> "请在当前输出中选择仪表"
            !canReconnect -> "请在当前输出中授权并连接仪表"
            else -> "正在重连上次的仪表"
        }
        mutableState.update { it.copy(output = message) }
        record("CarLife 自动输出 · " + message)
        if (target != null && canReconnect && !state.value.connecting) p2p.connect(target, true)
    }

    internal fun stopCarLife() {
        source?.let { finishSource(it, "CarLife 已停止") }
    }

    /** Start a user-approved Android MediaProjection session (Samsung / generic Android source). */
    internal fun startScreenCapture(resultCode: Int, resultData: Intent, canReconnect: Boolean = false) {
        if (source != null) stopCarLife()
        if (state.value.screenCaptureRunning) stopScreenCapture()
        if (state.value.testPattern) stopOutput()
        try {
            // Android 14+ requires the foreground service to declare/start with the
            // mediaProjection type before getMediaProjection() is called.
            keepRunning(mediaProjection = true)
            val manager = getSystemService(MediaProjectionManager::class.java)
            val projection = manager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("系统没有授予螢幕擷取权限")
            mediaProjection = projection

            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager)
                .defaultDisplay.getRealMetrics(metrics)
            val maxSide = maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1)
            val scale = minOf(1f, 720f / maxSide)
            val width = (metrics.widthPixels * scale).toInt().coerceAtLeast(2)
            val height = (metrics.heightPixels * scale).toInt().coerceAtLeast(2)
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
            screenReader = reader
            preview.setFitSource(true)
            lastScreenFrameAt = 0L
            reader.setOnImageAvailableListener({ sourceReader ->
                val image = sourceReader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = SystemClock.elapsedRealtime()
                    // Keep the capture workload bounded; the instrument stream is 20–30 FPS.
                    if (now - lastScreenFrameAt < 50L) return@setOnImageAvailableListener
                    lastScreenFrameAt = now
                    val plane = image.planes[0]
                    val pixelStride = plane.pixelStride
                    if (pixelStride != 4) throw IllegalStateException("不支援的螢幕像素格式：pixelStride=$pixelStride")
                    val rowStride = plane.rowStride
                    val paddedWidth = rowStride / pixelStride
                    val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
                    val input = plane.buffer
                    input.rewind()
                    val rowBytes = paddedWidth * pixelStride
                    val bytes = ByteArray(rowBytes * image.height)
                    for (row in 0 until image.height) {
                        val available = minOf(rowBytes, input.remaining())
                        if (available <= 0) break
                        input.get(bytes, row * rowBytes, available)
                    }
                    padded.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
                    val frame = if (paddedWidth == image.width) padded
                        else Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { padded.recycle() }
                    try { preview.update(frame) } finally { frame.recycle() }
                } catch (error: Exception) {
                    record("Samsung 螢幕畫面讀取失敗：" + (error.message ?: error.javaClass.simpleName))
                } finally {
                    image.close()
                }
            }, captureHandler)

            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    main.post { stopScreenCapture("系統已停止螢幕擷取") }
                }
            }, main)
            screenDisplay = projection.createVirtualDisplay(
                "CarWithin-Samsung-Screen", width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, main,
            ) ?: throw IllegalStateException("無法建立螢幕擷取顯示器")

            mutableState.update { it.copy(screenCaptureRunning = true, width = width, height = height,
                source = "Samsung 原生螢幕擷取中") }
            autoOutput = true
            record("已啟動 Android MediaProjection：${width}×${height}；請把 Google Maps 切到前景")
            prepareInstrument(canReconnect)
        } catch (error: Exception) {
            record("Samsung 原生投屏啟動失敗：" + (error.message ?: error.javaClass.simpleName))
            stopScreenCapture("螢幕擷取未啟動")
        }
    }

    internal fun stopScreenCapture(message: String = "Samsung 螢幕擷取已停止") {
        screenDisplay?.release()
        screenDisplay = null
        screenReader?.setOnImageAvailableListener(null, null)
        screenReader?.close()
        screenReader = null
        val projection = mediaProjection
        mediaProjection = null
        runCatching { projection?.stop() }
        preview.setFitSource(false)
        preview.clear()
        autoOutput = false
        mutableState.update { it.copy(screenCaptureRunning = false, source = message) }
        record(message)
        if (output != null) stopOutput("螢幕擷取已停止")
        releaseForegroundIfIdle()
    }


    private fun finishSource(session: CarLifeSession, message: String) {
        if (source !== session) return
        source = null
        autoOutput = false
        cancelReconnect()
        reconnectAttempts = 0
        if (!state.value.testPattern) {
            stopOutput()
            mutableState.update { it.copy(output = "投屏已停止") }
        }
        session.close()
        mutableState.update { it.copy(carLifeRunning = false, source = message) }
        record(message)
        releaseForegroundIfIdle()
    }

    internal fun startOutput(testMode: Int = MirrorSession.TEST_NONE) {
        val target = route ?: return
        val testPattern = testMode != MirrorSession.TEST_NONE
        if ((!testPattern && source == null && !state.value.screenCaptureRunning) || output != null) return
        keepRunning()
        cancelReconnect()
        val generation = ++sessionGeneration
        sessionStartedAt = SystemClock.elapsedRealtime()
        // 只要是基于 CarLife 画面的投屏（非测试图），异常中断都自动重连；
        // 测试图是一次性诊断用途，用户主动停止由 pauseOutput/finishSource 取消重连。
        reconnectEnabled = !testPattern && source != null
        lateinit var session: InstrumentOutput
        val settings = state.value
        val model = settings.model
        val profile = model.profile.withBitrate(settings.bitrate)
        record("推流码率 " + settings.bitrate / 1000 + " kbps")
        var failed: String? = null
        session = InstrumentOutput(
            this, target, profile, if (testPattern) null else preview, testMode,
            onStatus = { status ->
                main.post {
                    if (output === session) {
                        // 收到逐帧反馈说明会话真的在推流，视为稳定，清空断线退避计数。
                        if (status.startsWith("投屏中")) reconnectAttempts = 0
                        mutableState.update { it.copy(output = status) }
                    }
                }
            },
            onLog = { message ->
                main.post {
                    if (output === session) {
                        if (message.contains("失败")) failed = message
                        record(message)
                    }
                }
            },
            onFinished = {
                main.post {
                    if (output === session) {
                        val reason = failed ?: "仪表投屏会话已结束"
                        stopOutput(reason)
                        if (reconnectEnabled && failed != null) {
                            scheduleReconnect(generation, reason)
                        }
                    }
                }
            },
        )
        output = session
        if (!testPattern) source?.enableInstrument(true)
        mutableState.update { it.copy(
            outputRunning = true,
            testPattern = testPattern,
            output = when (testMode) {
                MirrorSession.TEST_DYNAMIC -> "正在发送动态测试图"
                MirrorSession.TEST_CALIBRATION -> "正在发送定位标定图（拍照发我可精确定位遮挡）"
                else -> if (state.value.screenCaptureRunning) "等待 Samsung 手機畫面" else "等待 CarLife 画面"
            },
        ) }
        sender.execute { session.run() }
    }

    internal fun pauseOutput() {
        autoOutput = false
        cancelReconnect()
        reconnectAttempts = 0
        stopOutput()
    }

    private fun stopOutput(message: String = "投屏已停止") {
        val session = output ?: return
        output = null
        session.stop()
        // 不再关闭软解：边距页仍需 Car+ 实时画面做所见即所得预览。
        mutableState.update { it.copy(outputRunning = false, testPattern = false, output = message) }
        releaseForegroundIfIdle()
    }

    /** 取消排队中的自动重连；用户主动停止、CarLife/Car+ 断开、仪表断开时调用。 */
    private fun cancelReconnect() {
        reconnectRunnable?.let { main.removeCallbacks(it) }
        reconnectRunnable = null
        reconnectEnabled = false
    }

    /**
     * 投屏会话异常中断后自动重连。退避 2/4/8/15 秒（封顶 15 秒），
     * 一旦会话稳定推流（onStatus 收到逐帧反馈）计数即清零。
     * 仅在 CarLife 自动投屏、且 Car+ 与仪表都还在时生效；generation 防止旧会话回调误触发。
     */
    private fun scheduleReconnect(generation: Long, reason: String) {
        if (generation != sessionGeneration || !reconnectEnabled) return
        if (source == null || route == null || output != null) return
        cancelScheduledReconnectOnly()
        val delays = longArrayOf(2_000L, 4_000L, 8_000L, 15_000L)
        val delay = delays[reconnectAttempts.coerceAtMost(delays.lastIndex)]
        reconnectAttempts++
        mutableState.update { it.copy(output = "$reason · ${delay / 1000} 秒后自动重连") }
        record("投屏中断，${delay / 1000} 秒后自动重连（第 $reconnectAttempts 次）：$reason")
        val task = Runnable {
            reconnectRunnable = null
            if (generation != sessionGeneration || !reconnectEnabled) return@Runnable
            if (output != null || source == null || route == null) return@Runnable
            record("正在自动重连仪表投屏")
            startOutput()
        }
        reconnectRunnable = task
        main.postDelayed(task, delay)
    }

    /** 只移除待执行的重连任务，不改 reconnectEnabled（供 scheduleReconnect 内部去重）。 */
    private fun cancelScheduledReconnectOnly() {
        reconnectRunnable?.let { main.removeCallbacks(it) }
        reconnectRunnable = null
    }

    internal fun attachPreview(surface: Surface) {
        previewSurface = surface
        source?.let { session ->
            session.attach(surface)
            receiver.execute { session.requestFrame() }
        }
    }

    internal fun detachPreview(surface: Surface) {
        if (previewSurface !== surface) return
        previewSurface = null
        source?.attach(null)
    }

    internal fun touch(action: Int, x: Float, y: Float): Boolean {
        val session = source ?: return false
        val width = session.link.canvasWidth
        val height = session.link.canvasHeight
        if (!session.hasPicture || width <= 0 || height <= 0) return false
        return session.link.touch(action, (x * width).toInt(), (y * height).toInt())
    }

    // 一键复制日志用的完整环形缓冲（带时间戳），与 UI 展示的 30 条分开。
    private val logBook = ArrayDeque<String>()
    private val logBookLock = Any()
    private var logCatCleared = false

    /** 清空日志：复现问题前先点一次，复制出来的就是本次干净的日志，不会被历史记录撑爆。 */
    internal fun clearLogs() {
        synchronized(logBookLock) { logBook.clear() }
        mutableState.update { it.copy(logs = emptyList()) }
        logCatCleared = true
    }

    internal fun record(message: String) {
        if (message.isBlank()) return
        android.util.Log.i("CarWithin", message)
        val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        synchronized(logBookLock) {
            logBook.addLast("[$stamp] $message")
            while (logBook.size > 600) logBook.removeFirst()
        }
        mutableState.update { it.copy(logs = (listOf(message) + it.logs).take(30)) }
    }

    /** 收集完整诊断日志文本（供一键复制）：设备/版本/状态 + 会话日志 + logcat 崩溃栈补充。 */
    internal fun collectLogs(): String {
        val sb = StringBuilder()
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        sb.append("===== CarWithin 诊断日志 ").append(now).append(" =====\n")
        sb.append("机型: ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n')
        sb.append("系统: Android ").append(android.os.Build.VERSION.RELEASE)
            .append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n")
        sb.append("应用: ").append(packageName).append(" v").append(BuildConfig.VERSION_NAME).append('\n')
        val s = state.value
        sb.append("输出: ").append(s.model.title).append("  连接: ").append(s.connection).append('\n')
        sb.append("会话: ").append(s.output).append("  CarLife: ").append(s.source)
            .append("  MediaProjection: ").append(s.screenCaptureRunning).append('\n')
        sb.append("画面: ").append(s.width).append('x').append(s.height).append('\n')
        sb.append("边距 L/T/R/B: ").append(s.marginLeft).append('/').append(s.marginTop)
            .append('/').append(s.marginRight).append('/').append(s.marginBottom)
            .append("  缩放: ").append(s.zoom).append('%')
            .append("  位移 X/Y: ").append(s.offsetX).append('/').append(s.offsetY).append("\n\n")
        sb.append("----- 会话日志（含时间戳）-----\n")
        synchronized(logBookLock) { logBook.forEach { sb.append(it).append('\n') } }
        // 尽力补充 logcat：性能日志与崩溃栈（无权限时忽略，不影响内存日志）。
        // 用户点过"清空日志"后不再追加历史 logcat，避免复制内容过长；只保留本次会话日志。
        val extra = if (logCatCleared) "" else try {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "threadtime"))
            val text = p.inputStream.bufferedReader().use { it.readText() }
            p.destroy()
            text.lineSequence().filter {
                it.contains("CarWithin") || it.contains("carwithin") ||
                it.contains("FATAL EXCEPTION") || it.contains("AndroidRuntime") || it.contains("DEBUG")
            }.toList().takeLast(120).joinToString("\n")
        } catch (t: Throwable) { "" }
        if (extra.isNotBlank()) sb.append("\n----- logcat 补充（性能/崩溃）-----\n").append(extra).append('\n')
        return sb.toString()
    }

    private fun keepRunning(mediaProjection: Boolean = false) {
        if (foreground && !mediaProjection) return
        startService(Intent(this, ProjectionService::class.java))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, ProjectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("CarWithin")
            .setContentText("车联会话运行中")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            val type = if (mediaProjection) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            startForeground(1, notification, type)
        } else if (Build.VERSION.SDK_INT >= 29 && mediaProjection) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(1, notification)
        foreground = true
    }

    private fun releaseForegroundIfIdle() {
        if (source == null && !state.value.screenCaptureRunning && output == null && foreground) {
            foreground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        reconnectEnabled = false
        reconnectRunnable?.let { main.removeCallbacks(it) }
        reconnectRunnable = null
        output?.stop()
        output = null
        screenDisplay?.release()
        screenDisplay = null
        screenReader?.setOnImageAvailableListener(null, null)
        screenReader?.close()
        screenReader = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        captureThread.quitSafely()
        val session = source
        source = null
        session?.close()
        p2p.close()
        receiver.shutdownNow()
        sender.shutdown()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private inner class CarLifeSession(fps: Int, vendorMode: Int) : CarLifeLink.Callback, H264Decoder.Listener {
        val link = CarLifeLink(this, InstrumentOutput.WIDTH, InstrumentOutput.HEIGHT, fps, vendorMode)
        private val surfaceDecoder = SurfaceAvcDecoder(main)
        private var instrumentDecoder: H264Decoder? = null
        private var instrumentWaitingForKey = false
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null
        private var received = 0L
        private var lastReceived = 0L
        private var lastRendered = 0L
        private var lastRequested = 0L
        private var width = InstrumentOutput.WIDTH
        private var height = InstrumentOutput.HEIGHT
        private var lastPts = 0L
        private var lastReport = 0L
        private var closed = false
        @Volatile var hasPicture = false
            private set

        override fun onState(message: String) = dispatch {
            mutableState.update { it.copy(source = message) }
            record(message)
        }

        @Synchronized
        override fun onVideoInit(width: Int, height: Int, fps: Int) {
            if (width !in 16..3840 || height !in 16..2160) {
                dispatch { finishSource(this, "收到不支持的 CarLife 画布 " + width + "×" + height) }
                return
            }
            this.width = width
            this.height = height
            dispatch { mutableState.update { it.copy(width = width, height = height) } }
            onState("CarLife 已协商 " + width + "×" + height + " · " + fps + " FPS，等待画面")
        }

        @Synchronized
        override fun onVideoFrame(data: ByteArray, timestampSec: Long) {
            if (closed) return
            try {
                val bytes = Avc.annexB(data)
                lastPts = maxOf(lastPts + 1, SystemClock.elapsedRealtimeNanos() / 1000)
                received++
                val key = Avc.hasNal(bytes, 5)
                sps = Avc.parameterSet(bytes, 7) ?: sps
                pps = Avc.parameterSet(bytes, 8) ?: pps
                if (key && sps != null && pps != null && !hasPicture) {
                    hasPicture = true
                    dispatch { record("CarLife 已接收首个完整关键帧") }
                    // Car+ 一连上就开启常驻软解，边距页随时能看到实时画面并随边距缩放。
                    ensurePreviewDecoder()
                }
                surfaceDecoder.feed(bytes, key, sps, pps, lastPts, width, height)
                feedInstrument(bytes, key)
                report()
            } catch (error: Exception) {
                dispatch { finishSource(this, "CarLife 视频格式异常 · " + error.message) }
            }
        }

        override fun onClosed(reason: String) = dispatch { finishSource(this, reason) }
        override fun onDecoderReady(width: Int, height: Int) = Unit
        override fun onDecoderError(message: String) = dispatch {
            // 解码失败也当作投屏异常中断：停止当前会话并调度自动重连，
            // 避免画面定格在那里再也恢复不了（旧版只 stopOutput，卡死后只能手动重连）。
            val wasRunning = output != null
            stopOutput("仪表转码失败 · " + message)
            record(message)
            if (wasRunning && reconnectEnabled) {
                scheduleReconnect(sessionGeneration, "仪表转码失败")
            }
        }

        override fun onBitmap(bitmap: Bitmap) = preview.update(bitmap)
        override fun onFrameRendered(totalFrames: Long, luminance: Int) = Unit

        @Synchronized
        fun attach(surface: Surface?) {
            if (!closed) surfaceDecoder.attach(surface)
        }

        fun requestFrame() {
            if (!link.isClosed) link.requestKeyframe()
        }

        /**
         * 软解一路 CarLife 帧到 bitmap，投屏编码与边距页预览共用同一份，只跑一路软解。
         * Car+ 一连上就常驻（不再随投屏停止而释放），边距页随时能看到实时画面随边距缩放。
         */
        @Synchronized
        fun ensurePreviewDecoder() {
            if (closed || instrumentDecoder != null) return
            instrumentDecoder = H264Decoder(this)
            instrumentWaitingForKey = true
            receiver.execute { requestFrame() }
        }

        /** 兼容原调用点：true=确保软解常驻；false 不再释放，边距页仍需实时画面。 */
        @Synchronized
        fun enableInstrument(enabled: Boolean) {
            if (enabled) ensurePreviewDecoder()
        }

        private fun feedInstrument(bytes: ByteArray, key: Boolean) {
            val decoder = instrumentDecoder ?: return
            var frame = bytes
            if (instrumentWaitingForKey) {
                if (!key) return
                val serial = sps ?: return
                val picture = pps ?: return
                frame = Avc.join(Avc.join(serial, picture), bytes)
                instrumentWaitingForKey = false
            }
            decoder.feed(frame, 0, frame.size, lastPts, width, height)
        }

        private fun report() {
            val now = SystemClock.elapsedRealtime()
            if (lastReport == 0L) {
                lastReport = now
                return
            }
            val duration = now - lastReport
            if (duration < 1000) return
            val rendered = surfaceDecoder.framesRendered
            val actualWidth = surfaceDecoder.width.takeIf { it > 0 } ?: width
            val actualHeight = surfaceDecoder.height.takeIf { it > 0 } ?: height
            val description = String.format(
                java.util.Locale.ROOT,
                "CarLife %d×%d · 接收 %.1f / 预览 %.1f FPS",
                actualWidth, actualHeight,
                (received - lastReceived) * 1000.0 / duration,
                (rendered - lastRendered) * 1000.0 / duration,
            )
            lastReport = now
            lastReceived = received
            lastRendered = rendered
            android.util.Log.i("CarWithinPreview", description + " · 解码输入丢帧 " + surfaceDecoder.dropped)
            dispatch { mutableState.update { it.copy(source = description, width = actualWidth, height = actualHeight) } }
            if (surfaceDecoder.needsKeyFrame && now - lastRequested >= 3000) {
                lastRequested = now
                receiver.execute { requestFrame() }
            }
        }

        private fun dispatch(block: () -> Unit) {
            main.post { if (source === this) block() }
        }

        @Synchronized
        fun close() {
            closed = true
            link.stop()
            surfaceDecoder.closeCodec()
            instrumentDecoder?.release()
            instrumentDecoder = null
            preview.clear()
        }
    }

    companion object {
        const val PANEL_W = 544
        const val PANEL_H = 512
        private const val CHANNEL = "projection"
        private const val STOP = "com.cfmoto.carwithin.STOP_PROJECTION"
    }
}
