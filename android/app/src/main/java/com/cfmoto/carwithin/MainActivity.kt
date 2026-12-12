package com.cfmoto.carwithin

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.media.projection.MediaProjectionManager
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.remember
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.cfmoto.carwithin.ui.theme.CarWithinTheme
import com.cfmoto.carwithin.vendor.VendorDetector
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as UiColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight

class MainActivity : ComponentActivity() {
    private var projection by mutableStateOf<ProjectionService?>(null)
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            projection = (binder as ProjectionService.LocalBinder).service
            projection?.maybeAutoStart()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            projection = null
        }
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasWifiPermission()) {
            projection?.scan()
            projection?.maybeAutoStart()
        } else projection?.record("请授予附近 Wi-Fi 设备或精确位置权限，然后重新扫描")
    }
    private val screenCaptureRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            projection?.startScreenCapture(result.resultCode, data, hasWifiPermission())
        } else {
            projection?.record("已取消 Samsung 螢幕擷取授權")
        }
    }

    private val navigationPermissions =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {
            if (hasNavigationPermission()) {
                startNavigationService()
            } else {
                android.widget.Toast.makeText(
                    this,
                    "請允許精確定位權限",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }

    private fun hasNavigationPermission(): Boolean {
        return checkSelfPermission(
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

        private val notificationPermission =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) {
            // 即使拒絕通知權限，仍允許 GPS 服務運作
        }
    
    private fun requestNavigation() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(
                Manifest.permission.POST_NOTIFICATIONS
            )
            return
        }

        if (hasNavigationPermission()) {
            startNavigationService()
        } else {
            navigationPermissions.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    private fun startNavigationService() {
        try {
            startForegroundService(
                Intent(this, NavigationService::class.java)
            )
        } catch (e: Exception) {
            android.widget.Toast.makeText(
                this,
                "GPS 啟動失敗：${e.message}",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun stopNavigationService() {
        NavigationService.beforeGpsServiceStop()
        stopService(
            Intent(this, NavigationService::class.java)
        )
    }


    private fun requestScreenCapture() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        screenCaptureRequest.launch(manager.createScreenCaptureIntent())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        bound = bindService(Intent(this, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE)
        setContent { CarWithinTheme { Interface() } }
    }

    private enum class Page { HOME, SETTINGS, ABOUT, FULLSCREEN, MARGINS, INSTRUMENT_PREVIEW, INSTRUMENT_SETTINGS, GPS_BACKGROUND }

    @Composable
    private fun Interface() {
        var page by rememberSaveable { mutableStateOf(Page.HOME) }
        fun depth(destination: Page) = when (destination) {
            Page.HOME -> 0
            Page.SETTINGS, Page.FULLSCREEN, Page.INSTRUMENT_PREVIEW, Page.GPS_BACKGROUND -> 1
            Page.ABOUT, Page.MARGINS, Page.INSTRUMENT_SETTINGS -> 2
        }
        val service = projection
        val state = service?.state?.collectAsState()?.value ?: ProjectionState()
        val idle = service != null && !state.carLifeRunning && !state.screenCaptureRunning && !state.outputRunning && !state.connecting
        fun back() {
            page = when (page) {
                Page.ABOUT, Page.MARGINS -> Page.SETTINGS
                Page.INSTRUMENT_SETTINGS -> Page.INSTRUMENT_PREVIEW
                else -> Page.HOME
            }
        }
        BackHandler(page != Page.HOME) { back() }
        if (page == Page.FULLSCREEN && service != null) {
            Box(Modifier.fillMaxSize().background(UiColor(0xFF030819))) {
                AndroidView(
                    modifier = Modifier.align(Alignment.Center).fillMaxWidth()
                        .aspectRatio(state.width.toFloat() / state.height),
                    factory = { PreviewView(it, service) },
                )
                TextButton(onClick = { back() }, modifier = Modifier.align(Alignment.TopStart).statusBarsPadding()) {
                    Text("‹ 完成", color = UiColor.White)
                }
            }
        } else {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                topBar = {
                    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                        .statusBarsPadding().heightIn(min = 58.dp).padding(horizontal = 16.dp)) {
                        val title = when (page) {
                            Page.HOME -> "CarWithin"
                            Page.SETTINGS -> "设置"
                            Page.ABOUT -> "关于"
                            Page.FULLSCREEN -> "CarLife"
                            Page.MARGINS -> "Car+ 画面调节"
                            Page.INSTRUMENT_PREVIEW -> "Instrument Preview"
                            Page.INSTRUMENT_SETTINGS -> "Instrument Settings"
                            Page.GPS_BACKGROUND -> "REAL GPS Background Test"
                        }
                        Text(
                            title,
                            modifier = Modifier.align(if (page == Page.HOME) Alignment.CenterStart else Alignment.Center),
                            style = if (page == Page.HOME) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        if (page != Page.HOME && page != Page.ABOUT) {
                            IconButton(onClick = { back() }, modifier = Modifier.align(Alignment.CenterStart)) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        if (page == Page.ABOUT) {
                            TextButton(onClick = { back() }, modifier = Modifier.align(Alignment.CenterEnd)) { Text("完成") }
                        } else if (page == Page.HOME) {
                            IconButton(onClick = { page = Page.SETTINGS }, modifier = Modifier.align(Alignment.CenterEnd)) {
                                Icon(Icons.Outlined.Settings, "设置", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                },
            ) { padding ->
                AnimatedContent(
                    targetState = page,
                    modifier = Modifier.fillMaxSize().padding(padding).clipToBounds(),
                    transitionSpec = {
                        val direction = if (depth(targetState) >= depth(initialState)) 1 else -1
                        (slideInHorizontally(tween(250, easing = FastOutSlowInEasing)) { direction * it / 5 } +
                            fadeIn(tween(200))) togetherWith
                            (slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -direction * it / 7 } +
                                fadeOut(tween(140)))
                    },
                    label = "CarWithin page transition",
                ) { visiblePage ->
                    Column(
                        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(22.dp),
                    ) {
                        when (visiblePage) {
                            Page.HOME -> {
                                Button(onClick = { page = Page.INSTRUMENT_PREVIEW }, modifier = Modifier.fillMaxWidth(),
                                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary)) {
                                    Text("Instrument Preview", color = MaterialTheme.colorScheme.onPrimary)
                                }
                                Button(onClick = { page = Page.GPS_BACKGROUND }, modifier = Modifier.fillMaxWidth()) { Text("REAL GPS Background Test") }
                                if (service == null) Text("正在启动投屏服务…")
                                else Home(service, state, { page = Page.FULLSCREEN }, visiblePage == page, ::requestScreenCapture)
                            }
                            Page.SETTINGS -> {
                                Group("连接与画面") {
                                    var vendorExpanded by remember { mutableStateOf(false) }
                                    Box(Modifier.fillMaxWidth()) {
                                        Setting(Icons.Outlined.Search, Indigo, "车联品牌",
                                            state.vendorName + (if (state.vendorAuto) " · 自动" else " · 手动"),
                                            enabled = idle,
                                            trailing = {
                                                Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.graphicsLayer(
                                                        rotationZ = if (vendorExpanded) 180f else 0f))
                                            }) { vendorExpanded = true }
                                        Box(Modifier.align(Alignment.TopEnd)) {
                                            DropdownMenu(vendorExpanded, { vendorExpanded = false },
                                                modifier = Modifier.width(190.dp).heightIn(max = 320.dp)) {
                                                DropdownMenuItem(text = { Text("自动检测机型") }, onClick = {
                                                    service?.selectVendor(-1)
                                                    vendorExpanded = false
                                                })
                                                HorizontalDivider()
                                                intArrayOf(VendorDetector.MODE_OPLUS, VendorDetector.MODE_XIAOMI,
                                                    VendorDetector.MODE_VIVO, VendorDetector.MODE_HONOR).forEach { mode ->
                                                    DropdownMenuItem(text = { Text(VendorDetector.name(mode)) }, onClick = {
                                                        service?.selectVendor(mode)
                                                        vendorExpanded = false
                                                    })
                                                }
                                            }
                                        }
                                    }
                                    Rule()
                                    var fpsExpanded by remember { mutableStateOf(false) }
                                    Box(Modifier.fillMaxWidth()) {
                                        Setting(ImageVector.vectorResource(R.drawable.ic_frame_speed), Indigo, "画面帧率", "${state.fps} FPS",
                                            enabled = idle,
                                            trailing = {
                                                Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.graphicsLayer(
                                                        rotationZ = if (fpsExpanded) 180f else 0f))
                                            }) { fpsExpanded = true }
                                        Box(Modifier.align(Alignment.TopEnd)) {
                                            DropdownMenu(fpsExpanded, { fpsExpanded = false },
                                                modifier = Modifier.width(150.dp).heightIn(max = 300.dp)) {
                                                FpsOptions.forEach { fps ->
                                                    DropdownMenuItem(text = { Text("$fps FPS") }, onClick = {
                                                        service?.selectFps(fps)
                                                        fpsExpanded = false
                                                    })
                                                }
                                            }
                                        }
                                    }
                                    Rule()
                                    var bitrateExpanded by remember { mutableStateOf(false) }
                                    Box(Modifier.fillMaxWidth()) {
                                        Setting(ImageVector.vectorResource(R.drawable.ic_frame_speed), Indigo, "推流码率",
                                            bitrateLabel(state.bitrate), enabled = idle,
                                            trailing = {
                                                Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.graphicsLayer(
                                                        rotationZ = if (bitrateExpanded) 180f else 0f))
                                            }) { bitrateExpanded = true }
                                        Box(Modifier.align(Alignment.TopEnd)) {
                                            DropdownMenu(bitrateExpanded, { bitrateExpanded = false },
                                                modifier = Modifier.width(150.dp).heightIn(max = 300.dp)) {
                                                BitrateOptions.forEach { bps ->
                                                    DropdownMenuItem(text = { Text(bitrateLabel(bps)) }, onClick = {
                                                        service?.selectBitrate(bps)
                                                        bitrateExpanded = false
                                                    })
                                                }
                                            }
                                        }
                                    }
                                    Rule()
                                    Setting(Icons.Outlined.Settings, Indigo, "Car+ 画面调节",
                                        "缩放 ${state.zoom}%") { page = Page.MARGINS }
                                    Rule()
                                    Setting(Icons.Outlined.Refresh, Indigo, "自动连接",
                                        if (state.autoConnect) "开 · 启动后 1 分钟内自动连" else "关",
                                        trailing = {
                                            Switch(checked = state.autoConnect,
                                                onCheckedChange = { service?.setAutoConnect(it) })
                                        })
                                }
                                Group("投屏") {
                                    Text(state.output, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                                    Rule()
                                    if (state.outputRunning) {
                                        Setting(ImageVector.vectorResource(R.drawable.ic_stop_screen), Red, "停止仪表投屏") { service?.pauseOutput() }
                                    } else {
                                        Setting(Icons.Outlined.PlayArrow, Blue, "投送手機畫面",
                                            enabled = state.connected && (state.carLifeRunning || state.screenCaptureRunning)) { service?.startOutput() }
                                        Rule()
                                        var testExpanded by remember { mutableStateOf(false) }
                                        Box(Modifier.fillMaxWidth()) {
                                            Setting(ImageVector.vectorResource(R.drawable.ic_test_grid), Orange, "投送测试图",
                                                "动态 / 标定", enabled = state.connected,
                                                trailing = {
                                                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.graphicsLayer(
                                                            rotationZ = if (testExpanded) 180f else 0f))
                                                }) { testExpanded = true }
                                            Box(Modifier.align(Alignment.TopEnd)) {
                                                DropdownMenu(testExpanded, { testExpanded = false },
                                                    modifier = Modifier.width(160.dp).heightIn(max = 200.dp)) {
                                                    DropdownMenuItem(text = { Text("动态测试图") }, onClick = {
                                                        service?.startOutput(MirrorSession.TEST_DYNAMIC)
                                                        testExpanded = false
                                                    })
                                                    DropdownMenuItem(text = { Text("定位标定图") }, onClick = {
                                                        service?.startOutput(MirrorSession.TEST_CALIBRATION)
                                                        testExpanded = false
                                                    })
                                                }
                                            }
                                        }
                                    }
                                }
                                Group("支持") {
                                    Setting(Icons.Outlined.Info, Blue, "关于", BuildConfig.VERSION_NAME) { page = Page.ABOUT }
                                }
                                Group("日志") {
                                    if (service != null) Setting(Icons.AutoMirrored.Outlined.List, Indigo, "一键复制日志", "复制完整日志",
                                        trailing = { Icon(Icons.Outlined.Share, contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp)) }) { copyLogs(service) }
                                    Rule()
                                    if (service != null) Setting(Icons.Outlined.Close, Red, "清空日志", "复现前先清空，日志更短",
                                        trailing = { Icon(Icons.Outlined.Delete, contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp)) }) { clearLogs(service) }
                                    Rule()
                                    if (state.logs.isEmpty()) Text("暂无日志", Modifier.padding(16.dp))
                                    else state.logs.forEach { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                                        style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                            Page.ABOUT -> {
                                Group {
                                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                                        ) {
                                            Image(painterResource(R.drawable.carwithin_ios_icon), null,
                                                Modifier.size(60.dp).clip(RoundedCornerShape(16.dp)))
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text("CarWithin", style = MaterialTheme.typography.titleLarge,
                                                    fontWeight = FontWeight.Bold)
                                                Text("Android ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    style = MaterialTheme.typography.bodyMedium)
                                            }
                                        }
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
                                        Text("在安卓手机上运行本机 CarLife，并把画面投送到兼容仪表。",
                                            style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                            Page.INSTRUMENT_PREVIEW -> InstrumentPreviewPanel(onSettings = { page = Page.INSTRUMENT_SETTINGS })
                            Page.INSTRUMENT_SETTINGS -> InstrumentSettingsPanel()
                            Page.GPS_BACKGROUND -> GpsBackgroundTestPanel()
                            Page.FULLSCREEN -> Unit
                            Page.MARGINS -> if (service != null) Margins(service, state)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Home(
        service: ProjectionService, state: ProjectionState, fullScreen: () -> Unit, showLiveSurface: Boolean,
        requestScreenCapture: () -> Unit,
    ) {
        Group {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(if (state.screenCaptureRunning) "Samsung 原生螢幕投屏" else "本机 CarLife",
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(state.vendorName + (if (state.vendorAuto) " · 自动检测" else " · 手动"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (state.carLifeRunning || state.screenCaptureRunning) TextButton(onClick = fullScreen) { Text("全屏") }
                }
                Box(
                    Modifier.fillMaxWidth().aspectRatio(state.width.toFloat() / state.height)
                        .clip(RoundedCornerShape(14.dp)).background(UiColor(0xFF080F24)),
                    contentAlignment = Alignment.Center,
                ) {
                    if ((state.carLifeRunning || state.screenCaptureRunning) && showLiveSurface) {
                        AndroidView(modifier = Modifier.fillMaxSize(), factory = { PreviewView(it, service) })
                    } else {
                        Image(painterResource(R.drawable.carwithin_ios_icon), null,
                            Modifier.size(62.dp).clip(RoundedCornerShape(14.dp)))
                    }
                }
                Text(state.source, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(
                    onClick = {
                        if (state.carLifeRunning) service.stopCarLife()
                        else {
                            service.startCarLife(withInstrument = true, canReconnect = hasWifiPermission())
                            service.launchVendorApp()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) { Text(if (state.carLifeRunning) "停止 CarLife" else "启动本机 CarLife") }
                Button(
                    onClick = {
                        if (state.screenCaptureRunning) service.stopScreenCapture()
                        else requestScreenCapture()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) { Text(if (state.screenCaptureRunning) "停止 Samsung 原生投屏" else "啟動 Samsung 原生投屏") }
                Text("啟動後允許螢幕擷取，再把 Google Maps 切到前景。建議手機橫向使用，完整畫面會縮放到儀表圓屏。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        NavigationPanel()

        NavigationMap()

        Group("输出") {

            Setting(Icons.Outlined.Share, Indigo, "当前输出", state.model.title, enabled = false)
            Rule()
            Setting(Icons.Outlined.CheckCircle, Blue, state.connection, enabled = false)
            if (!state.connected && !state.connecting) {
                Rule()
                Setting(Icons.Outlined.Refresh, Blue, "扫描仪表", onClick = ::scan)
                state.peers.filter { state.model.matches(it.deviceName) }
                    .sortedBy { it.deviceName.orEmpty() }.forEach { device ->
                        Rule()
                        Setting(ImageVector.vectorResource(R.drawable.ic_output_screen), Indigo,
                            device.deviceName.orEmpty(), device.deviceAddress.orEmpty()) {
                            service.connect(device)
                        }
                    }
            }
            if (state.connected || state.connecting) {
                Rule()
                Setting(Icons.Outlined.Close, Red, "断开仪表", onClick = service::disconnect)
            }
        }
    }

    
    @Composable
    private fun NavigationPanel() {

        val running by NavigationService.running.collectAsState()
        val location by NavigationService.location.collectAsState()
        val status by NavigationService.status.collectAsState()

        Group("Malaysia Navigation") {

            Column(
                Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {

                Text(
                    "獨立 GPS 導航",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )

                Text(
                    status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (running) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )

                HorizontalDivider()

                val fix = location

                if (fix != null) {

                    Text(
                        "最後定位：" +
                            java.text.SimpleDateFormat(
                                "HH:mm:ss",
                                java.util.Locale.getDefault()
                            ).format(java.util.Date(fix.time))
                    )

                    val speed = if (fix.hasSpeed()) {
                        fix.speed * 3.6f
                    } else {
                        0f
                    }

                    Text(
                        "目前速度：%.1f km/h".format(speed),
                        style = MaterialTheme.typography.titleMedium
                    )

                    Text(
                        "定位精度：%.1f m".format(fix.accuracy)
                    )

                    Text(
                        "緯度：%.6f".format(fix.latitude)
                    )

                    Text(
                        "經度：%.6f".format(fix.longitude)
                    )

                    if (fix.hasAltitude()) {
                        Text(
                            "海拔：%.1f m".format(fix.altitude)
                        )
                    }

                    if (fix.hasBearing()) {
                        Text(
                            "移動方向：%.1f°".format(fix.bearing)
                        )
                    }

                } else {

                    Text(
                        if (running) {
                            "等待 GPS 定位訊號..."
                        } else {
                            "尚未啟動 GPS"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Button(
                    onClick = { requestNavigation() },
                    enabled = !running,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("啟動獨立 GPS")
                }

                Button(
                    onClick = { stopNavigationService() },
                    enabled = running,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("停止 GPS")
                }

                Text(
                    "使用手機原生 GPS，不依賴 Google Maps。此階段僅測試背景定位，尚未加入地圖及路線規劃。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }


    /** 一键复制日志到剪贴板：后台抓取，主线程提示，方便直接粘贴发我排查。 */
    private fun copyLogs(service: ProjectionService) {
        Thread {
            val text = runCatching { service.collectLogs() }.getOrDefault("收集日志失败")
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("CarWithin 日志", text))
            mainHandler.post {
                android.widget.Toast.makeText(this, "日志已复制到剪贴板（${text.length} 字），可直接粘贴", android.widget.Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    /** 清空日志缓冲：复现问题前先清空，再复制就是本次干净的短日志。 */
    private fun clearLogs(service: ProjectionService) {
        service.clearLogs()
        android.widget.Toast.makeText(this, "日志已清空，重新操作后再复制即可", android.widget.Toast.LENGTH_SHORT).show()
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun hasWifiPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun scan() {
        if (hasWifiPermission()) projection?.scan()
        else permissions.launch(
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        super.onDestroy()
    }

}


private val Blue = UiColor(0xFF1575D4)
private val Indigo = UiColor(0xFF5759D4)
private val Orange = UiColor(0xFFAC5314)
private val Red = UiColor(0xFFBE3854)

/** 春风 450CL-C 圆屏仪表投屏画布（投送时由 PXC 协商为 544×512）。边距值就是此画布上的像素。 */
private const val PANEL_W = 544f
private const val PANEL_H = 512f

/** Car+ 画面调节：圆形仪表预览（所见即所得）+ 三个可折叠调节项（四边边距/画面缩放/画面位移）。 */
@Composable
private fun Margins(service: ProjectionService, state: ProjectionState) {
    val ml = state.marginLeft; val mt = state.marginTop
    val mr = state.marginRight; val mb = state.marginBottom
    val zoom = state.zoom
    val ox = state.offsetX; val oy = state.offsetY
    Group("圆屏预览（真实投屏画面，随边距/缩放/位移变化）") {
        Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            // 整个预览框用与真实投屏完全相同的裁切算法：Car+ 画面按边距内缩 + 缩放 + 位移、四周填黑（被遮挡），
            // 圆只是仪表观察窗参考线。拖动滑块，Car+ 画面本身实时变化。
            AndroidView(
                modifier = Modifier.fillMaxWidth().aspectRatio(PANEL_W / PANEL_H)
                    .clip(RoundedCornerShape(10.dp)),
                factory = { MarginCanvasView(it, service) },
            )
        }
    }

    // 三个调节项的展开状态，默认全部收纳。
    var marginExpanded by remember { mutableStateOf(false) }
    var zoomExpanded by remember { mutableStateOf(false) }
    var offsetExpanded by remember { mutableStateOf(false) }

    CollapsibleGroup("四边边距", "$ml/$mt/$mr/$mb", marginExpanded, { marginExpanded = !marginExpanded }) {
        fun apply(l: Int = ml, t: Int = mt, r: Int = mr, b: Int = mb) = service.setMargins(l, t, r, b)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            @Composable
            fun margin(label: String, value: Int, range: ClosedFloatingPointRange<Float>, change: (Int) -> Unit) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$label $value", Modifier.width(58.dp), style = MaterialTheme.typography.bodySmall)
                    Slider(value = value.toFloat(), onValueChange = { change(it.toInt()) },
                        valueRange = range, modifier = Modifier.height(36.dp))
                }
            }
            margin("左", ml, 0f..240f) { apply(l = it) }
            margin("上", mt, 0f..240f) { apply(t = it) }
            margin("右", mr, 0f..240f) { apply(r = it) }
            margin("下", mb, 0f..240f) { apply(b = it) }
            TextButton(onClick = { apply(0, 0, 0, 0) }, modifier = Modifier.height(34.dp)) { Text("重置为 0") }
        }
    }

    CollapsibleGroup("画面缩放", "$zoom%", zoomExpanded, { zoomExpanded = !zoomExpanded }) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("缩放 $zoom%", Modifier.width(58.dp), style = MaterialTheme.typography.bodySmall)
                Slider(value = zoom.toFloat(), onValueChange = { service.setZoom(it.toInt()) },
                    valueRange = 50f..200f, modifier = Modifier.height(36.dp))
            }
            Text("100% = 恰好填满边距安全区；调大放大画面，调小则画面缩小、四周留黑。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { service.setZoom(100) }, modifier = Modifier.height(34.dp)) { Text("重置为 100%") }
        }
    }

    CollapsibleGroup("画面位移", "左右 $ox / 上下 $oy", offsetExpanded, { offsetExpanded = !offsetExpanded }) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            @Composable
            fun axis(label: String, value: Int, change: (Int) -> Unit) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$label $value", Modifier.width(58.dp), style = MaterialTheme.typography.bodySmall)
                    Slider(value = value.toFloat(), onValueChange = { change(it.toInt()) },
                        valueRange = -100f..100f, modifier = Modifier.height(36.dp))
                }
            }
            axis("左右", ox) { service.setOffset(it, oy) }
            axis("上下", oy) { service.setOffset(ox, it) }
            Text("正值=画面往右/往下移动，负值相反；0=居中不偏移。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { service.setOffset(0, 0) }, modifier = Modifier.height(34.dp)) { Text("重置为 0") }
        }
    }

    Text("按 544×512 仪表画布预览真实投屏画面：Car+ 画面先按四边边距内缩，再按缩放比例显示，最后按位移偏移，四周填黑（被遮挡区域）；圆圈只是仪表观察窗参考线。点开上面三项调节，滑块实时改变投屏画面，所见即所得。",
        Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** 可折叠调节组：标题行右侧箭头，未展开为「>」，展开为向下；点击标题切换，滑块内容默认收纳。 */
@Composable
private fun CollapsibleGroup(
    title: String, summary: String, expanded: Boolean, onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyMedium)
                    Text(summary, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(
                    if (expanded) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (expanded) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), content = content)
            }
        }
    }
}

@Composable
private fun Group(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) Text(title, Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun Rule() = HorizontalDivider(Modifier.padding(start = 66.dp, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))

@Composable
private fun Setting(
    icon: ImageVector, accent: UiColor, label: String, detail: String? = null,
    enabled: Boolean = true, trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null,
) {
    val action = if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, onClick = onClick)
    Row(
        Modifier.fillMaxWidth().then(action).heightIn(min = 62.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tileColor = if (enabled) accent else accent.copy(alpha = .48f)
        Box(Modifier.size(36.dp).background(tileColor, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = UiColor.White, modifier = Modifier.size(22.dp))
        }
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, softWrap = false,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall,
            maxLines = 1, softWrap = false,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (trailing != null) trailing()
        else if (onClick != null && enabled) Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * 边距页所见即所得预览：整个预览框都用与真实投屏【完全相同】的裁切算法绘制 Car+ 画面
 * （边距内缩 + 等比裁切填满 + 四周黑=被遮挡区域），不再画圆外完整画面对比。
 * 圆只作为仪表观察窗参考线叠加在最上层。逐帧刷新，拖动滑块时画面本身实时变大变小。
 */
private class MarginCanvasView(context: Context, private val service: ProjectionService) : android.view.View(context) {
    private val circleStroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF9FB0C0.toInt(); style = android.graphics.Paint.Style.STROKE; strokeWidth = 4f
    }
    private var invalidateScheduled = false

    private val tick = object : Runnable {
        override fun run() {
            invalidateScheduled = false
            invalidate()
        }
    }

    init { setWillNotDraw(false) }

    private fun schedule() {
        if (invalidateScheduled) return
        invalidateScheduled = true
        postOnAnimation(tick)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        schedule()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        // 整个预览框统一显示真实投屏效果：Car+ 画面按边距内缩缩放、四周填黑（被遮挡区域）。
        service.renderPreviewFrame(canvas, w, h, withMargins = true)
        // 仪表观察窗（圆）参考线叠加在最上层，圆内外都是同一幅真实投屏画面。
        val r = minOf(w, h) / 2f
        canvas.drawCircle(w / 2f, h / 2f, r, circleStroke)
        // 只要挂着就持续刷新，跟随实时解码画面。
        schedule()
    }
}

private class PreviewView(context: Context, private val service: ProjectionService) :
    SurfaceView(context), SurfaceHolder.Callback {
    private var surface: android.view.Surface? = null
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f

    init {
        holder.addCallback(this)
        contentDescription = "CarLife 画面与触控区域"
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surface = holder.surface
        service.attachPreview(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        cancelTouch()
        surface?.let(service::detachPreview)
        surface = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = send(event, MotionEvent.ACTION_DOWN)
                if (dragging) parent.requestDisallowInterceptTouchEvent(true)
                return dragging
            }
            MotionEvent.ACTION_MOVE -> if (dragging) send(event, MotionEvent.ACTION_MOVE)
            MotionEvent.ACTION_UP -> {
                if (!dragging) return false
                send(event, MotionEvent.ACTION_UP)
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTouch()
                return true
            }
        }
        return dragging
    }

    override fun performClick(): Boolean = super.performClick()

    private fun send(event: MotionEvent, action: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        lastX = (event.x / width).coerceIn(0f, 1f)
        lastY = (event.y / height).coerceIn(0f, 1f)
        return service.touch(action, lastX, lastY)
    }

    private fun cancelTouch() {
        if (dragging) {
            service.touch(MotionEvent.ACTION_UP, lastX, lastY)
            parent?.requestDisallowInterceptTouchEvent(false)
            dragging = false
        }
    }
}
