package com.example.carwithin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.net.wifi.p2p.WifiP2pDevice
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.io.File
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import com.example.carwithin.vendor.carlife.CarLifeLink
import com.example.carwithin.vendor.media.H264Decoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

internal val carLifeFrameRates = listOf(20, 30, 60)
private const val DEFAULT_CARLIFE_FPS = 60

internal enum class CarLifeResolutionMode(val title: String, val note: String) {
    INSTRUMENT_PROPORTIONAL("车机等比高清", "默认·按当前仪表比例放大"),
    PHONE_PROPORTIONAL("手机等比横屏", "按手机屏幕比例自动适配"),
    HD_1080("1920×1080", "16:9 1080p"),
    HD_900("1600×900", "16:9 超清"),
    HD_720("1280×720", "16:9 偏大字"),
    SD_480("848×480", "原版小屏大字"),
}

private val DEFAULT_CARLIFE_RESOLUTION_MODE = CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL

internal fun proportionalCanvasSize(
    sourceWidth: Int,
    sourceHeight: Int,
    forceLandscape: Boolean,
    maxLong: Int = 1920,
    maxShort: Int = 1080,
): Pair<Int, Int> {
    val rawW = sourceWidth.coerceAtLeast(1)
    val rawH = sourceHeight.coerceAtLeast(1)
    val (w, h) = if (forceLandscape && rawH > rawW) rawH to rawW else rawW to rawH
    val landscape = w >= h
    val limitW = if (landscape) maxLong else maxShort
    val limitH = if (landscape) maxShort else maxLong
    val scale = minOf(limitW.toDouble() / w, limitH.toDouble() / h)
    fun align8(value: Double, limit: Int): Int {
        val rounded = ((value / 8.0) + 0.5).toInt() * 8
        return rounded.coerceIn(320, limit and -8)
    }
    return align8(w * scale, limitW) to align8(h * scale, limitH)
}

internal fun resolveCarLifeCanvas(
    mode: CarLifeResolutionMode,
    model: InstrumentModel,
    phoneWidth: Int,
    phoneHeight: Int,
): Pair<Int, Int> = when (mode) {
    CarLifeResolutionMode.PHONE_PROPORTIONAL ->
        proportionalCanvasSize(phoneWidth, phoneHeight, forceLandscape = true)
    CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL -> {
        val profile = model.profile
        if (profile != null) proportionalCanvasSize(profile.width(), profile.height(), forceLandscape = false)
        else proportionalCanvasSize(phoneWidth, phoneHeight, forceLandscape = true)
    }
    CarLifeResolutionMode.HD_1080 -> 1920 to 1080
    CarLifeResolutionMode.HD_900 -> 1600 to 900
    CarLifeResolutionMode.HD_720 -> 1280 to 720
    CarLifeResolutionMode.SD_480 -> InstrumentOutput.WIDTH to InstrumentOutput.HEIGHT
}

internal fun browserCanvasSize(width: Int, height: Int): Pair<Int, Int>? {
    if (width !in 320..8192 || height !in 320..8192) return null
    val scale = minOf(1.0, 1920.0 / width, 1080.0 / height)
    val fittedWidth = (width * scale).toInt() and -2
    val fittedHeight = (height * scale).toInt() and -2
    return (fittedWidth to fittedHeight).takeIf { fittedWidth >= 320 && fittedHeight >= 320 }
}

/**
 * CarLife canvas requested for an instrument output.
 *
 * Qianjiang 5-inch negotiates an 800×352 media canvas (every 0x10 since 2026-12-09). Requesting the
 * same canvas from CarLife lets the map lay out for the wide screen (no FIT letterboxing) and maps
 * pixels 1:1 into the instrument encoder. CarLife answers VIDEO_INIT_DONE with the size it really
 * uses, so a host that ignores the request falls back to the previous scaled path. Other models keep
 * 848×480 until verified on their own hardware.
 */
internal fun instrumentCarLifeCanvas(model: InstrumentModel): Pair<Int, Int> = when (model) {
    InstrumentModel.QJ_SAISAI450_5 -> 800 to 352
    else -> InstrumentOutput.WIDTH to InstrumentOutput.HEIGHT
}

/**
 * 钱江 赛450（5寸）CarLife 宽屏画布试验。
 *
 * 2026-12-13 实测：OPPO Car+ 把 800×352 改成 848×480、把 1920×960 改成 1920×1080/1140，
 * FIT 缩放进 800×352 后两边各约 87 px 黑边。这里提供几个与仪表同为约 2.27:1 的申请尺寸，
 * 用来验证手机是否接受其中某一个。[CURRENT] 保持 1.0.28 的申请逻辑，是无法显示时的还原项。
 */
internal enum class QjWideCanvas(val title: String, val note: String, val width: Int, val height: Int) {
    CURRENT("当前尺寸", "与 1.0.28 相同；宽屏无法显示时选回这一项", 0, 0),
    W1600_704("1600×704", "仪表比例 ×2", 1600, 704),
    W1920_848("1920×848", "仪表比例 1080p 宽度", 1920, 848),
    W1280_560("1280×560", "仪表比例 较小", 1280, 560),
    ;

    companion object {
        fun decode(name: String?): QjWideCanvas = entries.find { it.name == name } ?: CURRENT
    }
}

/** 返回宽屏试验要申请的 CarLife 画布；null 表示沿用原有逻辑（其他车型或选了 [QjWideCanvas.CURRENT]）。 */
internal fun qianjiangWideCanvasRequest(choice: QjWideCanvas, model: InstrumentModel): Pair<Int, Int>? =
    if (model == InstrumentModel.QJ_SAISAI450_5 && choice != QjWideCanvas.CURRENT) choice.width to choice.height else null

internal data class ProjectionState(
    val source: String = "CarLife 未连接",
    val connection: String = "仪表未连接",
    val output: String = "投屏未开始",
    val peers: List<WifiP2pDevice> = emptyList(),
    val showAllP2pDevices: Boolean = false,
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val carLifeRunning: Boolean = false,
    val pictureReady: Boolean = false,
    /** Kept here rather than in the activity, which the system may recreate while the user is in the car host. */
    val fullAmapPending: Boolean = false,
    val width: Int = InstrumentOutput.WIDTH,
    val height: Int = InstrumentOutput.HEIGHT,
    val outputRunning: Boolean = false,
    val instrumentStartup: InstrumentStartupProgress? = null,
    val testPattern: Boolean = false,
    val fps: Int = DEFAULT_CARLIFE_FPS,
    val resolutionMode: CarLifeResolutionMode = DEFAULT_CARLIFE_RESOLUTION_MODE,
    val qjWideCanvas: QjWideCanvas = QjWideCanvas.CURRENT,
    val resolvedCanvasWidth: Int = InstrumentOutput.WIDTH,
    val resolvedCanvasHeight: Int = InstrumentOutput.HEIGHT,
    val model: InstrumentModel = InstrumentModel.BROWSER,
    val logs: List<String> = emptyList(),
    val logPersist: Boolean = true,
    /** 诊断页“实时性能面板”开关，默认关闭；只影响手机界面，不进入仪表画面。数据见 [ProjectionService.perfState]。 */
    val perfPanel: Boolean = false,
    /** 诊断页“仪表转码方式”（仅赛450 生效，下次开始投屏生效）。 */
    val transcodeMode: InstrumentTranscodeMode = InstrumentTranscodeMode.AUTO,
    val browserUrl: String? = null,
    val browserSound: Boolean = false,
    val browserScreens: List<String> = emptyList(),
    val vehicleLabel: String = "",
    val thinkerRideDevice: ThinkerRideBle.Device? = null,
    val easyConnBleDevice: EasyConnBleLink.Device? = null,
)

class ProjectionService : Service() {
    internal inner class LocalBinder : Binder() {
        val service get() = this@ProjectionService
    }

    private val main = Handler(Looper.getMainLooper())
    private val receiver = Executors.newSingleThreadExecutor()
    private val sender = Executors.newSingleThreadExecutor()
    private val mutableState = MutableStateFlow(ProjectionState())
    internal val state = mutableState.asStateFlow()
    private val preview = VideoPreview()
    private val batteryPrefs by lazy { getSharedPreferences("bms_connection", MODE_PRIVATE) }
    private val batteryEnabledState by lazy { MutableStateFlow(batteryPrefs.getBoolean("enabled", false)) }
    internal val batteryEnabled get() = batteryEnabledState.asStateFlow()
    private val batteryDeviceState by lazy {
        val id = batteryPrefs.getString("id", null)
        val name = batteryPrefs.getString("name", null)
        val remembered = if (id != null && name != null) {
            RememberedBattery(id, name, batteryPrefs.getString("protocol", null))
        } else {
            getSharedPreferences("xiaoha_battery", MODE_PRIVATE).getString("device", null)
                ?.let { RememberedBattery("xiaoha/$it", it, null) }
        }
        MutableStateFlow(remembered)
    }
    internal val rememberedBattery get() = batteryDeviceState.asStateFlow()

    private val stopBatteryDiscoveryTask = Runnable { stopBatteryDiscovery() }
    private var antRetryDelay = 2000L
    private val retryAntBattery = Runnable { reconnectRememberedAnt() }

    private fun reconnectRememberedAnt() {
        val device = batteryDeviceState.value ?: return
        if (batteryEnabledState.value && device.protocol == ReadOnlyBms.ANT.name) {
            bms.reconnectAnt(device.id, device.name)
        }
    }

    internal fun resumeAntBattery() {
        main.removeCallbacks(retryAntBattery)
        antRetryDelay = 2000L
        reconnectRememberedAnt()
    }

    private fun scheduleAntRetry() {
        if (!batteryEnabledState.value || batteryDeviceState.value?.protocol != ReadOnlyBms.ANT.name) return
        main.removeCallbacks(retryAntBattery)
        main.postDelayed(retryAntBattery, antRetryDelay)
        antRetryDelay = (antRetryDelay * 2).coerceAtMost(30000L)
    }

    internal fun findBatteryDevices() {
        if (!batteryEnabledState.value) return
        main.removeCallbacks(retryAntBattery)
        bms.stopScan()
        bms.start()
        xiaoha.start()
        main.removeCallbacks(stopBatteryDiscoveryTask)
        main.postDelayed(stopBatteryDiscoveryTask, 15000)
    }

    internal fun stopBatteryDiscovery() {
        main.removeCallbacks(stopBatteryDiscoveryTask)
        bms.stopScan()
        if (batteryDeviceState.value?.id?.startsWith("xiaoha/") != true) xiaoha.stop(clearResults = false)
    }

    internal fun setBatteryReading(enabled: Boolean) {
        batteryPrefs.edit().putBoolean("enabled", enabled).apply()
        batteryEnabledState.value = enabled
        batteryCard.setReadingEnabled(enabled, batteryDeviceState.value?.name)
        if (!enabled) {
            main.removeCallbacks(retryAntBattery)
            main.removeCallbacks(stopBatteryDiscoveryTask)
            bms.stopScan()
            bms.disconnect()
            xiaoha.stop()
        }
    }

    internal fun rememberBattery(device: BmsDevice) {
        rememberBattery(RememberedBattery(device.device.address, device.label, device.protocol.name))
        xiaoha.stop()
        batteryCard.read(device.label, null)
        bms.connect(device)
    }

    internal fun rememberXiaoha(identity: String) {
        rememberBattery(RememberedBattery("xiaoha/$identity", identity, null))
        bms.stopScan()
        bms.disconnect()
        batteryCard.read(identity, null)
        xiaoha.select(identity)
        xiaoha.start()
    }

    private fun rememberBattery(device: RememberedBattery) {
        main.removeCallbacks(retryAntBattery)
        antRetryDelay = 2000L
        batteryDeviceState.value = device
        batteryPrefs.edit().putString("id", device.id).putString("name", device.name)
            .putString("protocol", device.protocol).apply()
    }

    internal fun resumeRememberedBattery(): Boolean {
        val device = batteryDeviceState.value ?: return false
        if (!batteryEnabledState.value) return false
        if (device.protocol == ReadOnlyBms.ANT.name) resumeAntBattery()
        else if (device.protocol == null) xiaoha.start()
        else bms.start { candidate ->
            if (candidate.device.address == device.id && candidate.protocol.name == device.protocol) rememberBattery(candidate)
        }
        return true
    }
    internal val batteryCard by lazy { BatteryCard(this, preview::setBatteryCard) }
    internal val batteryHistory by lazy { BatteryRideHistory(this) }
    internal val xiaoha: XiaohaBattery by lazy {
        XiaohaBattery(this) {
            val source = xiaoha.state.value
            val id = source.selected?.let { id -> "xiaoha/$id" }.orEmpty()
            if (batteryEnabledState.value && batteryDeviceState.value?.id == id) {
                batteryCard.read("小哈", it)
                batteryHistory.read(id, it)
            }
        }
    }
    internal val bms: BmsBattery by lazy {
        BmsBattery(this, ::scheduleAntRetry) {
            if (it != null && batteryDeviceState.value?.protocol == ReadOnlyBms.ANT.name) {
                antRetryDelay = 2000L
            }
            val source = bms.state.value
            if (batteryEnabledState.value && batteryDeviceState.value?.id == source.address) {
                batteryCard.read(source.connected.orEmpty(), it)
                batteryHistory.read(source.address.orEmpty(), it)
            }
        }
    }
    private var previewSurface: Surface? = null
    private lateinit var p2p: P2pController
    internal lateinit var vehicleBle: NinebotVehicleBle
        private set
    internal val thinkerRideScanner by lazy { ThinkerRideBle.Scanner(this) }
    internal val easyConnBleScanner by lazy { EasyConnBleLink.Scanner(this) }
    private var easyConnBleLink: EasyConnBleLink? = null
    private var route: P2pController.Route? = null
    private var apRoute = false
    /** Volatile：赛450 显卡转码时编码线程会经 gpuBridge 读取当前 CarLife 会话。 */
    @Volatile private var source: CarLifeSession? = null
    @Volatile private var output: InstrumentOutput? = null
    private var browser: LanPreviewServer? = null
    @Volatile private var browserAvc: BrowserAvcFeed? = null
    private var browserUsesJpeg = false
    private var browserSizingViewer: String? = null
    private var foreground = false
    private var autoOutput = false
    private var ninebotRecoveryAttempts = 0
    private val qjRecovery = QjRouteRecovery()
    private val instrumentStartup = InstrumentStartup()

    private fun beginInstrumentStartup() {
        if (state.value.model != InstrumentModel.QJ_SAISAI450_5 || instrumentStartup.progress != null) return
        val id = instrumentStartup.begin(SystemClock.elapsedRealtime())
        mutableState.update { it.copy(instrumentStartup = instrumentStartup.progress) }
        record("赛450 启动进展 #$id 开始，elapsed=${SystemClock.elapsedRealtime()}ms")
        main.postDelayed({
            val current = instrumentStartup.progress
            if (current?.id == id) startupStage(current.message + "，用时较长，可停止后重试", id)
        }, 15_000)
    }

    private fun startupStage(message: String, id: Long? = instrumentStartup.progress?.id) {
        val current = instrumentStartup.progress ?: return
        if (current.id != id) return
        instrumentStartup.stage(current.id, message)
        mutableState.update { it.copy(instrumentStartup = instrumentStartup.progress) }
        record("赛450 启动进展 #${current.id} +${SystemClock.elapsedRealtime() - current.startedAt}ms $message")
    }

    private fun endInstrumentStartup(reason: String) {
        instrumentStartup.progress?.let { startupStage(reason, it.id) }
        instrumentStartup.end()
        mutableState.update { it.copy(instrumentStartup = null) }
    }
    private val retryQjRoute = Runnable {
        if (source != null && autoOutput && !manualInstrumentDisconnect && route == null &&
            state.value.model == InstrumentModel.QJ_SAISAI450_5 && !state.value.connecting) {
            prepareInstrument(canReconnectVehicleWifi, retry = true)
        }
    }

    private fun cancelQjRecovery() {
        main.removeCallbacks(retryQjRoute)
        if (qjRecovery.searching) p2p.cancelSearch()
        qjRecovery.reset()
    }

    private fun scheduleQjRetry(delayMs: Long?) {
        if (delayMs == null) {
            endInstrumentStartup("自动重连次数已达上限")
            val message = "赛450 自动重连已达上限，请手动连接仪表"
            mutableState.update { it.copy(output = message) }
            record(LogLevel.WARN, message)
            return
        }
        main.removeCallbacks(retryQjRoute)
        beginInstrumentStartup()
        startupStage("等待自动重连，${delayMs}ms后查找仪表")
        record(LogLevel.WARN, "赛450 P2P 自动重连，${delayMs}ms 后尝试（第${qjRecovery.attempts}/${AutomaticReconnectPolicy.MAX_ATTEMPTS}次）")
        main.postDelayed(retryQjRoute, delayMs)
    }
    private var manualInstrumentDisconnect = false
    private var needsVehicleNavigation = false
    private var vehicleNavigationReady = false
    private var canReconnectVehicleWifi = false
    private var pendingVehicleTarget: Target? = null
    private val settings by lazy { getSharedPreferences("projection", MODE_PRIVATE) }

    private val screenStateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            if (source == null && output == null) return
            val event = when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> "已熄灭"
                Intent.ACTION_SCREEN_ON -> "已点亮"
                Intent.ACTION_USER_PRESENT -> "已解锁"
                else -> return
            }
            runtimeDiagnostics.sample(PowerDiagnostics.runtimeSample(this@ProjectionService))?.let {
                record(LogLevel.INFO, "屏幕$event · $it")
            }
        }
    }

    private var screenWakeLock: android.os.PowerManager.WakeLock? = null
    private var wifiPerfLock: android.net.wifi.WifiManager.WifiLock? = null
    private val sessionLocks: SessionLocks by lazy { createSessionLocks() }

    private fun createSessionLocks(): SessionLocks {
        val power = getSystemService(android.os.PowerManager::class.java)
        @Suppress("DEPRECATION")
        val wake = power?.newWakeLock(
            android.os.PowerManager.SCREEN_DIM_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "CarWithin:projection",
        )?.apply { setReferenceCounted(false) }
        val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
            ?.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "CarWithin:projection")
            ?.apply { setReferenceCounted(false) }
        screenWakeLock = wake
        wifiPerfLock = wifi
        return SessionLocks(
            object : LockHandle {
                override fun acquire() {
                    wake?.acquire()
                    record("会话锁定：屏幕保持常亮（与官方实现一致）")
                }
                override fun release() {
                    if (wake?.isHeld == true) wake.release()
                    record("会话解锁：已释放屏幕常亮")
                }
            },
            object : LockHandle {
                override fun acquire() {
                    wifi?.acquire()
                    record("会话锁定：Wi-Fi 高性能模式")
                }
                override fun release() {
                    if (wifi?.isHeld == true) wifi.release()
                    record("会话解锁：已释放 Wi-Fi 高性能模式")
                }
            },
        )
    }

    override fun onCreate() {
        super.onCreate()
        DiagnosticLog.attach(this)
        // 必须在首条日志前设置，关闭时启动阶段的日志也不写盘。
        DiagnosticLog.setPersistEnabled(settings.getBoolean("persist_logs", true))
        mutableState.update { it.copy(logPersist = DiagnosticLog.persistEnabled()) }
        setPerfPanel(settings.getBoolean(PERF_PANEL_KEY, false), persist = false)
        val screenFilter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // 12-08～12-11 的日志里从未出现过屏幕状态行，这里记录注册结果以排除监听未生效。
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenStateReceiver, screenFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(screenStateReceiver, screenFilter)
        }.onSuccess { record("屏幕状态监听已注册 · " + PowerDiagnostics.snapshot(this)) }
            .onFailure { record(LogLevel.ERROR, "屏幕状态监听注册失败：" + Errors.text(it)) }

        val savedName = settings.getString("model", null)
        val savedModel = if (savedName == "PHONE") InstrumentModel.BROWSER
            else InstrumentModel.entries.find { it.name == savedName }
        val savedResKey = settings.getString("carlife_resolution_mode", null)
        val savedResMode = CarLifeResolutionMode.entries.find { it.name == savedResKey } ?: DEFAULT_CARLIFE_RESOLUTION_MODE
        val initialModel = savedModel ?: state.value.model
        val (phoneW, phoneH) = phoneScreenSize()
        val (canvasW, canvasH) = resolveCarLifeCanvas(savedResMode, initialModel, phoneW, phoneH)
        mutableState.update {
            it.copy(fps = settings.getInt("fps", DEFAULT_CARLIFE_FPS).takeIf { fps -> fps in carLifeFrameRates } ?: DEFAULT_CARLIFE_FPS,
                resolutionMode = savedResMode,
                qjWideCanvas = QjWideCanvas.decode(settings.getString("qj_carlife_wide_canvas", null)),
                transcodeMode = InstrumentTranscodeMode.decode(settings.getString(InstrumentTranscodeMode.KEY, null)),
                resolvedCanvasWidth = canvasW,
                resolvedCanvasHeight = canvasH,
                model = initialModel, browserScreens = savedBrowserScreens(),
                browserSound = settings.getBoolean("browser_sound", false),
                showAllP2pDevices = settings.getBoolean("show_all_p2p_devices", false),
                vehicleLabel = settings.getString("vehicle_label", "").orEmpty(),
                thinkerRideDevice = settings.getString("thinkerride_address", null)?.let { address ->
                    ThinkerRideBle.Device(address, settings.getString("thinkerride_name", "ThinkerRide") ?: "ThinkerRide")
                },
                easyConnBleDevice = settings.getString("easyconn_ble_address", null)?.let { address ->
                    EasyConnBleLink.Device(address, settings.getString("easyconn_ble_name", "EasyConn") ?: "EasyConn")
                })
        }
        vehicleBle = NinebotVehicleBle(this, ::record, ::vehicleNavigationChanged)
        vehicleBle.useSize(state.value.model)
        p2p = P2pController(this, object : P2pController.Listener {
            override fun protectOtherGroups() = state.value.model == InstrumentModel.QJ_SAISAI450_5
            override fun advanceOnPeerEvent() = state.value.model == InstrumentModel.QJ_SAISAI450_5
            override fun log(message: String) = record(message)
            override fun peers(peers: List<WifiP2pDevice>) = mutableState.update { it.copy(peers = peers) }
            override fun route(next: P2pController.Route?) {
                if (apRoute || state.value.model.usesEasyConnBle || !state.value.model.isInstrument) return
                val routeWasLost = next == null && route != null
                if (next != route) stopOutput()
                route = next
                mutableState.update { it.copy(
                    connected = next != null,
                    connecting = false,
                    connection = next?.let { "已连接 " + it.target().name() } ?: it.connection,
                    output = if (next == null && autoOutput) "等待连接仪表" else it.output,
                ) }
                if (next != null) {
                    startupStage("Wi-Fi 路由已核对，正在协商仪表")
                    manualInstrumentDisconnect = false
                    main.removeCallbacks(retryQjRoute)
                    qjRecovery.connected()
                    val key = state.value.model.name
                    settings.edit().putString("target_name_" + key, next.target().name())
                        .putString("target_mac_" + key, next.target().mac()).apply()
                    if (needsVehicleNavigation && vehicleNavigationReady && pendingVehicleTarget == next.target()) {
                        bindVehicleTarget(next.target())
                    }
                    pendingVehicleTarget = null
                    if (autoOutput) startOutput(false)
                } else if (routeWasLost && state.value.model == InstrumentModel.QJ_SAISAI450_5 &&
                    AutomaticReconnectPolicy.canRecoverRoute(
                        qianjiang450 = true,
                        carLifeRunning = source != null,
                        autoOutput = autoOutput,
                        routeWasLost = true,
                        userOperation = manualInstrumentDisconnect,
                        canReconnect = canReconnectVehicleWifi,
                    )) {
                    scheduleQjRetry(qjRecovery.lost())
                } else if (routeWasLost && state.value.model == InstrumentModel.QJ_SAISAI450_5) {
                    record(LogLevel.INFO, "赛450 P2P 路由已丢失，未自动重连（CarLife=" + (source != null) +
                        "，自动输出=" + autoOutput + "，用户断开=" + manualInstrumentDisconnect +
                        "，可重连=" + canReconnectVehicleWifi + "，已尝试=" + qjRecovery.attempts + "）")
                }
            }
            override fun connectionFailed() {
                if (state.value.model != InstrumentModel.QJ_SAISAI450_5 || route != null) return
                if (!qjRecovery.searching || !autoOutput || source == null || manualInstrumentDisconnect) {
                    endInstrumentStartup("P2P 连接未完成，${state.value.connection}")
                    return
                }
                scheduleQjRetry(qjRecovery.searchFailed())
            }
            override fun connectionStatus(message: String, connecting: Boolean) {
                if (apRoute || state.value.model.usesEasyConnBle || !state.value.model.isInstrument) return
                mutableState.update { it.copy(connection = message, connecting = connecting) }
                if (connecting) startupStage(message)
            }
        })
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "投屏会话", NotificationManager.IMPORTANCE_LOW))
        batteryCard.setReadingEnabled(batteryEnabledState.value, batteryDeviceState.value?.name)
        if (batteryEnabledState.value && NinebotVehicleBle.permissions(true).all {
                checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }) resumeRememberedBattery()
    }

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopOutput()
            stopCarLife()
        }
        return START_NOT_STICKY
    }

    internal fun scan() {
        if (state.value.model.isInstrument && !apRoute) p2p.scan()
    }

    internal fun setShowAllP2pDevices(enabled: Boolean) {
        settings.edit().putBoolean("show_all_p2p_devices", enabled).apply()
        mutableState.update { it.copy(showAllP2pDevices = enabled) }
    }

    internal fun selectModel(model: InstrumentModel) {
        if (source != null || state.value.connecting || route != null || output != null) return
        if (state.value.model == model) return
        if (state.value.model.usesThinkerRide) thinkerRideScanner.stop()
        if (state.value.model.usesEasyConnBle) easyConnBleScanner.stop()
        val (canvasW, canvasH) = resolvedCanvasFor(state.value.resolutionMode, model)
        mutableState.update {
            it.copy(model = model, resolvedCanvasWidth = canvasW, resolvedCanvasHeight = canvasH,
                peers = emptyList(), connection = "仪表未连接", output = "投屏未开始")
        }
        vehicleBle.useSize(model)
        settings.edit().putString("model", model.name).apply()
    }

    internal fun scanThinkerRide() {
        if (state.value.model.usesThinkerRide && output == null) thinkerRideScanner.start()
    }

    internal fun selectThinkerRideDevice(device: ThinkerRideBle.Device) {
        if (!state.value.model.usesThinkerRide || output != null || device !in thinkerRideScanner.state.value.devices) return
        thinkerRideScanner.stop()
        settings.edit().putString("thinkerride_address", device.address).putString("thinkerride_name", device.name).apply()
        mutableState.update { it.copy(thinkerRideDevice = device) }
        if (autoOutput) prepareInstrument(canReconnectVehicleWifi)
    }

    internal fun scanEasyConnBle(includeAllNamed: Boolean = false) {
        if (state.value.model.usesEasyConnBle && !state.value.connecting && !state.value.connected) {
            easyConnBleScanner.start(includeAllNamed)
        }
    }

    internal fun connectEasyConnBle(device: EasyConnBleLink.Device) {
        if (!state.value.model.usesEasyConnBle || state.value.connecting || route != null) return
        easyConnBleScanner.stop()
        settings.edit()
            .putString("easyconn_ble_address", device.address)
            .putString("easyconn_ble_name", device.name)
            .apply()
        val phoneId = settings.getString("easyconn_ble_phone_id", null)
            ?: java.util.UUID.randomUUID().toString().also { id ->
                settings.edit().putString("easyconn_ble_phone_id", id).apply()
            }
        mutableState.update { it.copy(easyConnBleDevice = device, connecting = true, connected = false) }
        easyConnBleLink?.close()
        lateinit var link: EasyConnBleLink
        link = EasyConnBleLink(
            context = applicationContext,
            device = device,
            phoneId = phoneId,
            onStatus = { message, connecting ->
                if (easyConnBleLink === link) {
                    mutableState.update { it.copy(connection = message, connecting = connecting) }
                }
            },
            onLog = ::record,
            onRoute = { next ->
                if (easyConnBleLink !== link) return@EasyConnBleLink
                if (next != route) stopOutput()
                apRoute = false
                route = next
                mutableState.update {
                    it.copy(
                        connected = true,
                        connecting = false,
                        connection = "已连接 ${device.name} (${next.remote().hostAddress})",
                    )
                }
                if (autoOutput) startOutput(false)
            },
            onFailed = { reason ->
                if (easyConnBleLink !== link) return@EasyConnBleLink
                easyConnBleLink = null
                stopOutput()
                route = null
                mutableState.update {
                    it.copy(
                        connected = false,
                        connecting = false,
                        connection = reason,
                        output = if (autoOutput) "等待连接仪表" else it.output,
                    )
                }
            },
        )
        easyConnBleLink = link
        link.start()
    }

    internal fun connect(device: WifiP2pDevice) {
        val current = state.value
        if (!current.model.matchesP2p(device.deviceName, current.showAllP2pDevices)) return
        runCatching { Target(device.deviceName.orEmpty(), device.deviceAddress.orEmpty()) }
            .onSuccess {
                if (current.model == InstrumentModel.QJ_SAISAI450_5 && !current.connecting) cancelQjRecovery()
                if (needsVehicleNavigation && vehicleNavigationReady) pendingVehicleTarget = it
                p2p.connect(it, false)
            }
            .onFailure { record("设备缺少完整名称或地址") }
    }

    internal fun disconnect() {
        endInstrumentStartup("用户断开仪表")
        cancelQjRecovery()
        if (state.value.model == InstrumentModel.QJ_SAISAI450_5) autoOutput = false
        manualInstrumentDisconnect = true
        val bleLink = easyConnBleLink
        if (bleLink != null) {
            easyConnBleLink = null
            bleLink.close()
            stopOutput()
            apRoute = false
            route = null
            mutableState.update { it.copy(connected = false, connecting = false, connection = "仪表未连接") }
            return
        }
        if (!apRoute) {
            p2p.disconnect()
            return
        }
        stopOutput()
        apRoute = false
        route = null
        mutableState.update { it.copy(connected = false, connection = "仪表未连接") }
    }

    internal fun connectInstrumentAp() {
        val model = state.value.model
        if (!model.supportsAp || route != null || state.value.connecting) return
        val address = model.apGateway
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val candidates = connectivity.allNetworks.mapNotNull { network ->
            if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return@mapNotNull null
            val properties = connectivity.getLinkProperties(network) ?: return@mapNotNull null
            val gateway = if (model.usesThinkerRide) null else {
                properties.routes.firstNotNullOfOrNull { candidate ->
                    val ip = candidate.gateway as? Inet4Address
                    ip?.takeIf { candidate.isDefaultRoute && (address == null || ip.hostAddress == address) }
                } ?: return@mapNotNull null
            }
            if (model.usesNamedAp) {
                val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                val ssid = runCatching { wifi.connectionInfo.ssid }.getOrNull()?.removeSurrounding("\"")
                if (!model.matches(ssid)) return@mapNotNull null
            }
            val local = properties.linkAddresses.firstNotNullOfOrNull { it.address as? Inet4Address } ?: return@mapNotNull null
            P2pController.Route(null, properties.interfaceName.orEmpty(), local, gateway, network)
        }
        val target = if (model.usesThinkerRide) {
            val active = connectivity.activeNetwork
            candidates.firstOrNull { it.network() == active } ?: candidates.singleOrNull()
        } else candidates.singleOrNull()
        if (target == null) {
            val hint = when {
                model.usesThinkerRide -> "请先在系统设置中加入仪表所在的 Wi-Fi 热点"
                address == null -> "请先加入当前档位对应的仪表 Wi-Fi，并允许系统读取 Wi-Fi 名称"
                else -> "请先在系统 Wi-Fi 中加入对应仪表热点（网关 $address）"
            }
            mutableState.update { it.copy(connection = hint) }
            return
        }
        apRoute = true
        route = target
        mutableState.update { it.copy(connected = true, connection = "已连接仪表热点 · AP") }
        if (autoOutput) startOutput(false)
    }

    private fun vehicleTargetKey(): String? = vehicleBle.state.value.saved?.let {
        "vehicle_route_${it.address}_${state.value.model.name}"
    }

    private fun pairedVehicleTarget(): Target? {
        val key = vehicleTargetKey() ?: return null
        val name = settings.getString(key + "_name", null) ?: return null
        val mac = settings.getString(key + "_mac", null) ?: return null
        return runCatching { Target(name, mac) }.getOrNull()
    }

    internal fun bindConnectedVehicleTarget() {
        val active = route?.target() ?: return
        if (!state.value.model.supportsVehicleBle || source != null) return
        bindVehicleTarget(active)
        record("已为当前车辆保存仪表 ${active.name()}")
    }

    private fun bindVehicleTarget(target: Target) {
        val key = vehicleTargetKey() ?: return
        settings.edit().putString(key + "_name", target.name()).putString(key + "_mac", target.mac()).apply()
    }

    internal fun selectSound(browser: Boolean) {
        if (source != null) return
        settings.edit().putBoolean("browser_sound", browser).apply()
        mutableState.update { it.copy(browserSound = browser) }
    }

    internal fun selectFps(fps: Int) {
        if (source != null || output != null || fps !in carLifeFrameRates) return
        mutableState.update { it.copy(fps = fps) }
        settings.edit().putInt("fps", fps).apply()
    }

    internal fun selectResolutionMode(mode: CarLifeResolutionMode) {
        if (source != null || output != null) return
        val (phoneW, phoneH) = phoneScreenSize()
        val (canvasW, canvasH) = resolveCarLifeCanvas(mode, state.value.model, phoneW, phoneH)
        mutableState.update {
            it.copy(resolutionMode = mode, resolvedCanvasWidth = canvasW, resolvedCanvasHeight = canvasH)
        }
        settings.edit().putString("carlife_resolution_mode", mode.name).apply()
    }

    internal fun selectQjWideCanvas(choice: QjWideCanvas) {
        if (source != null || output != null) return
        mutableState.update { it.copy(qjWideCanvas = choice) }
        settings.edit().putString("qj_carlife_wide_canvas", choice.name).apply()
    }

    internal fun resolvedCanvasFor(mode: CarLifeResolutionMode, model: InstrumentModel = state.value.model): Pair<Int, Int> {
        val (phoneW, phoneH) = phoneScreenSize()
        return resolveCarLifeCanvas(mode, model, phoneW, phoneH)
    }

    private fun phoneScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(android.view.WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) return bounds.width() to bounds.height()
        }
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    internal fun displayArea(model: InstrumentModel) =
        requireNotNull(model.profile).let { profile ->
            val saved = settings.getString("output_area_${model.name}", null)
            if (saved == null && model == InstrumentModel.KOVE_800X_HARD) OutputDisplayArea(bottom = 30)
            else OutputDisplayArea.decode(saved)
                .bounded(profile.width(), profile.height())
        }

    internal fun saveDisplayArea(model: InstrumentModel, area: OutputDisplayArea) {
        if (output != null || state.value.model != model) return
        val profile = model.profile ?: return
        val bounded = area.bounded(profile.width(), profile.height())
        settings.edit().putString("output_area_${model.name}", bounded.encode()).apply()
    }

    internal fun startCarLife(
        withInstrument: Boolean = false,
        canReconnect: Boolean = false,
        host: LocalCarLifeHost? = null,
    ): Boolean {
        if (source != null) return false
        if (state.value.testPattern) stopOutput()
        keepRunning()
        autoOutput = withInstrument && state.value.model.isInstrument
        ninebotRecoveryAttempts = 0
        cancelQjRecovery()
        manualInstrumentDisconnect = false
        needsVehicleNavigation = autoOutput && state.value.model.supportsVehicleBle && vehicleBle.state.value.saved != null
        vehicleNavigationReady = false
        canReconnectVehicleWifi = canReconnect
        pendingVehicleTarget = null
        if (autoOutput) beginInstrumentStartup()
        val retryStarterRestart = host == LocalCarLifeHost.BAIDU_CARLIFE && Build.MANUFACTURER.equals("samsung", ignoreCase = true)
        connectCarLifeSource(host, retryStarterRestart)
        if (needsVehicleNavigation) {
            if (vehicleBle.startNavigation()) mutableState.update { it.copy(output = "正在通过蓝牙唤醒九号仪表…") }
            else mutableState.update { it.copy(output = vehicleBle.state.value.status) }
        } else if (autoOutput) prepareInstrument(canReconnect)
        return true
    }

    private fun connectCarLifeSource(host: LocalCarLifeHost?, retryStarterRestart: Boolean) {
        val browserSize = if (state.value.model == InstrumentModel.BROWSER) {
            settings.getString("browser_preferred_size", null)?.split('×')?.let { parts ->
                val width = parts.getOrNull(0)?.toIntOrNull() ?: return@let null
                val height = parts.getOrNull(1)?.toIntOrNull() ?: return@let null
                browserCanvasSize(width, height)
            }
        } else null
        val model = state.value.model
        val decoderBitmapFps = instrumentBitmapDecodeFps(model)
        val fullAmap = Build.VERSION.SDK_INT >= 29 &&
            getSharedPreferences("android_navigation", MODE_PRIVATE).getBoolean("full_amap", false)
        // 钱江 赛450 宽屏试验优先；选“当前尺寸”时为 null，沿用下面的原有逻辑。
        val wideCanvas = if (browserSize == null) qianjiangWideCanvasRequest(state.value.qjWideCanvas, model) else null
        // 用户开启高德完整地图时沿用原作者的分辨率选择；否则仪表按车型请求画布（目前仅钱江 赛450 与默认不同）。
        val canvas = browserSize ?: wideCanvas ?: when {
            fullAmap -> resolvedCanvasFor(state.value.resolutionMode)
            model.isInstrument -> instrumentCarLifeCanvas(model)
            else -> InstrumentOutput.WIDTH to InstrumentOutput.HEIGHT
        }
        if (wideCanvas != null) {
            record("CarLife 宽屏画布试验：请求 ${canvas.first}×${canvas.second}（${model.name}，设置=${state.value.qjWideCanvas.name}，高德完整地图=$fullAmap；实际以手机 VIDEO_INIT_DONE 应答为准）")
        } else if (!fullAmap && model.isInstrument && canvas != (InstrumentOutput.WIDTH to InstrumentOutput.HEIGHT)) {
            record("CarLife 画布按仪表比例请求 ${canvas.first}×${canvas.second}（${model.name}；实际以手机 VIDEO_INIT_DONE 应答为准）")
        }
        val session = CarLifeSession(fps = state.value.fps, requestedWidth = canvas.first, requestedHeight = canvas.second,
            wifiSound = state.value.model == InstrumentModel.BROWSER && state.value.browserSound, host = host,
            retryStarterRestart = retryStarterRestart, instrumentDecodeFps = decoderBitmapFps)
        source = session
        session.attach(previewSurface)
        val hostLabel = host?.title ?: "车联组件"
        val connectTimeout = if (host == LocalCarLifeHost.VIVO_JOVI) 60_000L else 45_000L
        mutableState.update { it.copy(carLifeRunning = true, pictureReady = false, fullAmapPending = false, source = "等待 ${hostLabel} 的本机 CarLife 连接") }
        receiver.execute { session.link.connect(connectTimeout) }
        if (state.value.model == InstrumentModel.BROWSER) startBrowser()
        if (output != null && !state.value.testPattern) session.enableInstrument(true)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                receiver.execute { session.requestFrame("首帧超时补发") }
            }
        }, connectTimeout + 5_000)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                finishSource(session, "等待 CarLife 首帧超时，请检查 ${hostLabel} 版本和连接界面")
            }
        }, connectTimeout + 30_000)
    }

    private fun vehicleNavigationChanged(ready: Boolean, message: String) {
        if (!needsVehicleNavigation || !autoOutput || source == null) return
        vehicleNavigationReady = ready
        if (ready) {
            prepareInstrument(canReconnectVehicleWifi)
        } else {
            stopOutput(message)
            mutableState.update { it.copy(output = message) }
        }
    }

    private fun prepareInstrument(canReconnect: Boolean, retry: Boolean = false) {
        if (state.value.model.usesEasyConnBle) {
            if (route != null) {
                startOutput(false)
                return
            }
            val saved = state.value.easyConnBleDevice
            val canBleReconnect = canReconnect && EasyConnBleLink.hasPermissions(this, scan = false)
            val message = when {
                state.value.connecting -> "正在通过蓝牙与仪表建网…"
                saved == null -> "请先在输出设置中扫描并连接亿连仪表蓝牙"
                !canBleReconnect -> "请在输出设置中授权蓝牙与 Wi-Fi 权限后连接仪表"
                else -> "正在自动通过蓝牙重连 ${saved.name}…"
            }
            mutableState.update { it.copy(output = message) }
            record("CarLife 自动输出 · $message")
            if (saved != null && canBleReconnect && !state.value.connecting) connectEasyConnBle(saved)
            return
        }
        if (state.value.model.usesThinkerRide && state.value.thinkerRideDevice == null) {
            mutableState.update { it.copy(output = "请先扫描并选择仪表蓝牙") }
            return
        }
        val vehicleTarget = if (needsVehicleNavigation) pairedVehicleTarget() else null
        if (route != null && (!needsVehicleNavigation || route?.target() == vehicleTarget)) {
            if (state.value.model == InstrumentModel.QJ_SAISAI450_5 && !apRoute) {
                record("赛450复用缓存路由，" + p2p.cachedRouteDiagnostics(route))
            }
            startOutput(false)
            return
        }
        val target = if (needsVehicleNavigation) vehicleTarget
        else rememberedInstrumentTarget()
        val message = when {
            needsVehicleNavigation && route != null -> "当前 Wi-Fi 仪表未与此车辆关联，请断开后重新选择仪表"
            state.value.connecting -> "等待连接仪表"
            target == null && needsVehicleNavigation -> "导航已开启，请扫描并选择这辆车的 Wi-Fi 仪表"
            target == null -> "请在当前输出中选择仪表"
            !canReconnect -> "请在当前输出中授权并连接仪表"
            else -> "正在重连上次的仪表"
        }
        mutableState.update { it.copy(output = message) }
        record("CarLife 自动输出 · " + message)
        if (state.value.model == InstrumentModel.QJ_SAISAI450_5) {
            if (target == null || !canReconnect) endInstrumentStartup(message) else startupStage(message)
        }
        if (route == null && target != null && canReconnect && !state.value.connecting) {
            if (state.value.model == InstrumentModel.QJ_SAISAI450_5 && !p2p.ready()) {
                endInstrumentStartup("P2P 服务不可用")
                return
            }
            if (retry && !p2p.ready()) return
            if (state.value.model == InstrumentModel.QJ_SAISAI450_5) qjRecovery.searchStarted()
            p2p.connect(target, true)
        }
    }

    internal fun stopCarLife() {
        source?.let { finishSource(it, "CarLife 已停止") }
    }

    private fun rememberedInstrumentTarget(): Target? {
        val model = state.value.model
        val name = settings.getString("target_name_${model.name}", null) ?: return null
        val mac = settings.getString("target_mac_${model.name}", null) ?: return null
        if (!model.matchesP2p(name, state.value.showAllP2pDevices)) return null
        return runCatching { Target(name, mac) }.getOrNull()
    }

    internal fun canResumeInstrumentOutput(): Boolean = state.value.carLifeRunning &&
        (route != null || state.value.model == InstrumentModel.QJ_SAISAI450_5 && rememberedInstrumentTarget() != null)

    /** A user request persists through route loss until explicitly stopped. Main thread only. */
    internal fun requestInstrumentOutput() {
        if (state.value.model != InstrumentModel.QJ_SAISAI450_5) {
            startOutput(false)
            return
        }
        if (source == null) return
        if (route == null && rememberedInstrumentTarget() == null) {
            mutableState.update { it.copy(output = "请先在输出设置中选择仪表") }
            return
        }
        val permission = if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.NEARBY_WIFI_DEVICES
            else android.Manifest.permission.ACCESS_FINE_LOCATION
        canReconnectVehicleWifi = checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (route == null && !canReconnectVehicleWifi) {
            mutableState.update { it.copy(output = "请在应用权限中允许附近 Wi-Fi / 定位后重试") }
            return
        }
        if (autoOutput && (output != null || state.value.connecting)) return
        cancelQjRecovery()
        manualInstrumentDisconnect = false
        autoOutput = true
        beginInstrumentStartup()
        record("赛450 用户请求投送：路由=${route != null}，可重连=$canReconnectVehicleWifi")
        prepareInstrument(canReconnectVehicleWifi)
    }

    private fun finishSource(session: CarLifeSession, message: String) {
        if (source !== session) return
        endInstrumentStartup(message)
        cancelQjRecovery()
        // Surface detach must still find this session until its decoder has been released.
        stopBrowser()
        autoOutput = false
        endVehicleNavigation()
        if (!state.value.testPattern) {
            stopOutput()
            mutableState.update { it.copy(output = "投屏已停止") }
        }
        session.close()
        source = null
        mutableState.update { it.copy(carLifeRunning = false, pictureReady = false, fullAmapPending = false, source = message) }
        record(message)
        releaseForegroundIfIdle()
    }

    internal fun startOutput(testPattern: Boolean) {
        val target = route ?: return
        if (apRoute) {
            val link = getSystemService(ConnectivityManager::class.java).getLinkProperties(target.network())
            if (link == null || state.value.model.usesThinkerRide && link.linkAddresses.none { it.address == target.local() }) {
                disconnect()
                return
            }
        }
        if (needsVehicleNavigation && (!vehicleNavigationReady || target.target() != pairedVehicleTarget())) return
        if ((!testPattern && source == null) || output != null) return
        val settings = state.value
        val model = settings.model
        val preset = model.profile ?: return
        val thinkerRideBle = if (model.usesThinkerRide) {
            val device = settings.thinkerRideDevice
            val message = when {
                device == null -> "请先扫描并选择仪表蓝牙"
                !ThinkerRideBle.hasPermissions(this, scan = false) -> "请允许蓝牙权限后重新连接仪表"
                else -> null
            }
            if (device == null || message != null) {
                mutableState.update { it.copy(output = message.orEmpty()) }
                return
            }
            thinkerRideScanner.stop()
            ThinkerRideBle(applicationContext, device.address, model.byteCatBLE)
        } else null
        keepRunning()
        lateinit var session: InstrumentOutput
        val profile = if (model == InstrumentModel.NINEBOT_FIVE) {
            StreamProfile(preset.width(), preset.height(), settings.fps.coerceAtMost(30),
                preset.bitrate(), 0, StreamProfile.Scale.FIT)
        } else preset
        var failed: String? = null
        val gpuTranscode = !testPattern && usesGpuTranscode(model, settings.transcodeMode)
        if (!testPattern && model == InstrumentModel.QJ_SAISAI450_5) beginInstrumentStartup()
        val startupId = instrumentStartup.progress?.id
        if (model == InstrumentModel.QJ_SAISAI450_5 && !testPattern) {
            record("仪表转码方式设置：${settings.transcodeMode.title}" + if (gpuTranscode) "（先用显卡，失败自动改用兼容）" else "（CPU 位图）")
        }
        session = InstrumentOutput(
            this, target, profile, if (testPattern) null else preview, displayArea(model),
            thinkerRideBle = thinkerRideBle,
            gpuTranscode = gpuTranscode,
            onDecodePathChanged = { source?.refreshInstrumentPath(session) },
            onProbeConnectTimeouts = { stillWaiting ->
                main.post {
                    if (output === session && !apRoute && route === target && model == InstrumentModel.QJ_SAISAI450_5) {
                        p2p.inspectRoute(target, { output === session && route === target && stillWaiting.asBoolean }) { snapshot ->
                            record(LogLevel.INFO, "output=${System.identityHashCode(session)}，$snapshot")
                        }
                    }
                }
            },
            onStartupStage = { stage ->
                main.post { if (output === session) startupStage(stage, startupId) }
            },
            onFirstFrameSent = {
                val completedAt = SystemClock.elapsedRealtime()
                main.post {
                    if (output === session && startupId != null && instrumentStartup.progress?.id == startupId) {
                        record("仪表首帧flush事件elapsed=${completedAt}ms，通知延迟=${SystemClock.elapsedRealtime() - completedAt}ms")
                        startupStage("首个非空画面已写入并 flush 完成", startupId)
                        instrumentStartup.firstFrame(startupId)
                        mutableState.update { it.copy(instrumentStartup = instrumentStartup.progress) }
                    }
                }
            },
            onStatus = { status ->
                main.post {
                    if (output === session) mutableState.update { it.copy(output = status) }
                }
            },
            onPerf = { perf ->
                val sent = !testPattern && model == InstrumentModel.QJ_SAISAI450_5 && perf.instrumentFps > 0
                if (perfPanelEnabled || sent) {
                    val now = SystemClock.elapsedRealtime()
                    main.post {
                        if (output !== session) return@post
                        if (sent) qjRecovery.sentFrames(now)
                        if (perfPanelEnabled) perfMonitor.reportOutput(perf, now)
                    }
                }
            },
            onLog = { message ->
                main.post {
                    if (output === session) finalInstrumentFailure(message)?.let { failed = it }
                    // 会话停止后的收尾日志（结束统计、失败原因）也要写入，便于排查断开。
                    record(message)
                }
            },
            onFinished = { reason ->
                main.post {
                    if (output === session) {
                        stopOutput(reason ?: failed ?: "仪表投屏会话已结束")
                        if (needsVehicleNavigation) {
                            autoOutput = false
                            endVehicleNavigation()
                        }
                    }
                }
            },
            onTransportLost = { reason ->
                main.post {
                    if (output !== session) return@post
                    val activeSource = source
                    val recover = !testPattern && autoOutput && activeSource != null &&
                        (model == InstrumentModel.NINEBOT_FIVE || model == InstrumentModel.NINEBOT_SEVEN) &&
                        route == target && ninebotRecoveryAttempts < 5
                    stopOutput(reason)
                    if (recover) {
                        val delayMs = (1000L shl ninebotRecoveryAttempts++).coerceAtMost(8000L)
                        main.postDelayed({
                            if (source === activeSource && autoOutput && route == target &&
                                state.value.model == model && output == null) {
                                startOutput(false)
                            }
                        }, delayMs)
                    }
                }
            },
        )
        output = session
        perfMonitor.clearOutput()
        sessionLocks.acquire()
        record("仪表输出开始：${model.name} · ${sessionDiagnostics()}")
        if (!testPattern) source?.enableInstrument(true)
        mutableState.update { it.copy(
            outputRunning = true,
            testPattern = testPattern,
            output = when {
                model == InstrumentModel.NINEBOT_JPEG -> "等待九号 4.3 寸仪表回应…"
                model.usesThinkerRide -> "正在连接仪表蓝牙，请在仪表上确认配对并长按向上键（UP）"
                testPattern -> "正在发送动态测试图"
                else -> "等待 CarLife 画面"
            },
        ) }
        sender.execute { session.run() }
    }

    internal fun pauseOutput() {
        endInstrumentStartup("用户停止仪表投屏")
        cancelQjRecovery()
        autoOutput = false
        endVehicleNavigation()
        stopOutput()
    }

    private fun endVehicleNavigation() {
        if (needsVehicleNavigation) vehicleBle.stopNavigation()
        needsVehicleNavigation = false
        vehicleNavigationReady = false
        pendingVehicleTarget = null
    }

    private fun stopOutput(message: String = "投屏已停止") {
        val session = output ?: return
        endInstrumentStartup(message)
        // 诊断：此前只写进界面状态，日志里看不到是谁、因为什么停止了仪表输出。
        val caller = Throwable().stackTrace.drop(1).firstOrNull { it.methodName != "stopOutput\$default" }
            ?.let { "${it.methodName}:${it.lineNumber}" } ?: "?"
        record(LogLevel.WARN, "仪表输出停止：原因=$message，调用=$caller · ${sessionDiagnostics()}")
        output = null
        perfMonitor.clearOutput()
        session.stop()
        sessionLocks.release()
        source?.enableInstrument(browserUsesJpeg)
        mutableState.update { it.copy(outputRunning = false, testPattern = false, output = message) }
        releaseForegroundIfIdle()
    }

    /** One line covering screen/power policy, session locks, instrument output and the CarLife source. */
    private fun sessionDiagnostics(): String =
        PowerDiagnostics.snapshot(this) + "，会话锁=" + sessionLocks.isHeld() +
            "（亮屏锁=" + (screenWakeLock?.isHeld ?: "无") + "，Wi-Fi锁=" + (wifiPerfLock?.isHeld ?: "无") + "）" +
            "，前台服务=" + foreground + "，仪表输出=" + (output != null) +
            "，CarLife=" + (source?.diagnostics() ?: "未运行")

    private var diagnosticsTicking = false
    private var tickRealtime = 0L
    private var tickUptime = 0L
    private var tickCount = 0L
    private var runtimeDiagnostics = RuntimeDiagnostics()
    private var uiVisible: Boolean? = null
    internal fun setUiVisible(visible: Boolean) {
        if (uiVisible == visible) return
        uiVisible = visible
        if (source != null || output != null) record(LogLevel.INFO,
            "应用界面${if (visible) "进入前台" else "进入后台"}，elapsed=${SystemClock.elapsedRealtime()}ms")
    }
    @Volatile private var runtimeWindow: RuntimeDiagnostics.Window? = null
    private val diagnosticsTick = object : Runnable {
        override fun run() {
            if (source == null && output == null) {
                diagnosticsTicking = false
                stopWatchdog()
                return
            }
            val real = SystemClock.elapsedRealtime()
            val up = SystemClock.uptimeMillis()
            PowerDiagnostics.describeTick(real - tickRealtime, up - tickUptime, DIAG_TICK_MS)?.let {
                record(LogLevel.WARN, "运行计时异常：$it · ${sessionDiagnostics()}")
            }
            tickRealtime = real
            tickUptime = up
            val runtime = PowerDiagnostics.runtimeSample(this@ProjectionService)
            runtimeDiagnostics.sample(runtime)?.let { record(LogLevel.INFO, it) }
            if (++tickCount % 2 == 0L) {
                val window = RuntimeDiagnostics.Window(runtime, runtimeDiagnostics.window(runtime))
                runtimeWindow = window
                record("运行状态（每 10 秒）：${sessionDiagnostics()}，${PowerDiagnostics.processSnapshot(this@ProjectionService)}" +
                    "；${window.text}" +
                    "，主线程最大延迟 ${mainLag.drain()}" + (source?.let { "；" + it.drainTimings() } ?: ""))
            }
            main.postDelayed(this, DIAG_TICK_MS)
        }
    }

    /** Main-thread heartbeat lag (ms) per 10 s window; a stalled main thread delays UI and session control. */
    private val mainLag = LatencyStats()
    @Volatile private var mainBeatAt = 0L
    private var mainBeatDue = 0L
    private val mainBeat = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            if (mainBeatDue > 0) mainLag.add(now - mainBeatDue)
            mainBeatAt = SystemClock.elapsedRealtime()
            if (!diagnosticsTicking) return
            mainBeatDue = now + WATCHDOG_MS
            main.postAtTime(this, mainBeatDue)
        }
    }

    @Volatile private var watchdog: Thread? = null

    /**
     * This thread measures its own wake delay independently of the main-thread tick.
     */
    private fun startWatchdog() {
        if (watchdog != null) return
        val thread = Thread({
            var real = SystemClock.elapsedRealtime()
            var up = SystemClock.uptimeMillis()
            var lastExtraSampleAt = 0L
            while (watchdog === Thread.currentThread()) {
                try { Thread.sleep(WATCHDOG_MS) } catch (_: InterruptedException) { break }
                val nowReal = SystemClock.elapsedRealtime()
                val nowUp = SystemClock.uptimeMillis()
                PowerDiagnostics.describeStall(nowReal - real, nowUp - up, WATCHDOG_MS)?.let { stall ->
                    val mainAge = nowReal - mainBeatAt
                    val window = runtimeWindow
                    val extra = if (nowReal - lastExtraSampleAt >= 10000) {
                        lastExtraSampleAt = nowReal
                        PowerDiagnostics.runtimeSample(this)
                    } else null
                    if (watchdog !== Thread.currentThread()) return@Thread
                    record(LogLevel.WARN, "看门狗：$stall；恢复采样elapsed=${nowReal}ms；主线程上次心跳 $mainAge ms 前 · ${PowerDiagnostics.snapshot(this)}；" +
                        (window?.describe(nowReal) ?: "运行时窗口待采样") +
                        (extra?.let { "；晚醒独立快照（未推进常规窗口）" + RuntimeDiagnostics.describeDelta(window?.sample, it) } ?: "；独立快照10秒限频") +
                        (source?.let { "；" + it.boundaryDiagnostics() } ?: ""))
                }
                val mainAge = nowReal - mainBeatAt
                if (mainBeatAt > 0 && mainAge >= 2000 && mainAge < 2000 + WATCHDOG_MS) {
                    record(LogLevel.WARN, "看门狗：主线程已 $mainAge ms 未更新心跳，本次看门狗线程已运行")
                }
                real = nowReal
                up = nowUp
            }
        }, "CarWithin-watchdog").apply { isDaemon = true }
        watchdog = thread
        thread.start()
    }

    private fun stopWatchdog() {
        val thread = watchdog ?: return
        watchdog = null
        thread.interrupt()
    }

    private fun startDiagnosticsTick() {
        if (diagnosticsTicking) return
        diagnosticsTicking = true
        runtimeDiagnostics = RuntimeDiagnostics()
        val initial = PowerDiagnostics.runtimeSample(this)
        runtimeWindow = RuntimeDiagnostics.Window(initial, "运行时数据待采样")
        runtimeDiagnostics.sample(initial)?.let { record(LogLevel.INFO, it) }
        mainBeatDue = 0L
        mainBeatAt = SystemClock.elapsedRealtime()
        main.post(mainBeat)
        startWatchdog()
        tickRealtime = SystemClock.elapsedRealtime()
        tickUptime = SystemClock.uptimeMillis()
        main.postDelayed(diagnosticsTick, DIAG_TICK_MS)
    }

    internal fun attachPreview(surface: Surface) {
        record("手机预览 Surface 已连接（CarLife " + (if (source != null) "运行中" else "未运行") + "）")
        previewSurface = surface
        source?.let { session ->
            session.attach(surface)
            receiver.execute { session.requestFrame("手机预览Surface连接") }
        }
    }

    internal fun setVehicleLabel(value: String) {
        val label = value.trim().take(40)
        settings.edit().putString("vehicle_label", label).apply()
        mutableState.update { it.copy(vehicleLabel = label) }
    }

    private fun savedBrowserScreens() = settings.all.entries.filter { it.key.startsWith("browser_screen_") }
        .sortedBy { it.key }.mapNotNull { it.value as? String }

    private fun recordBrowserScreen(id: String, width: Int, height: Int) {
        val canvas = browserCanvasSize(width, height)
        if (canvas != null && (browserSizingViewer == null || browserSizingViewer == id)) {
            browserSizingViewer = id
            val preferred = "${canvas.first}×${canvas.second}"
            if (settings.getString("browser_preferred_size", null) != preferred) {
                settings.edit().putString("browser_preferred_size", preferred).apply()
                record("浏览器尺寸 ${width}×${height}，下次启动 CarLife 请求 $preferred")
            }
        }
        val key = "browser_screen_$id"
        if (!settings.contains(key) && savedBrowserScreens().size >= 20) return
        val size = "${width}×${height}"
        if (settings.getString(key, null) == size) return
        settings.edit().putString(key, size).apply()
        mutableState.update { it.copy(browserScreens = savedBrowserScreens()) }
    }

    internal fun browserAddress(): Inet4Address? {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val networks = listOfNotNull(connectivity.activeNetwork) + connectivity.allNetworks
        return networks.distinct().firstNotNullOfOrNull { network ->
            if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) null
            else connectivity.getLinkProperties(network)?.linkAddresses?.map { it.address }
                ?.filterIsInstance<Inet4Address>()?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        }
    }

    internal fun startBrowser() {
        val current = source ?: return
        if (state.value.model != InstrumentModel.BROWSER || browser != null) return
        val address = browserAddress()
        if (address == null) {
            record("请先加入 Wi-Fi，再启动局域网接收")
            mutableState.update { it.copy(output = "请先加入 Wi-Fi，再启动局域网接收") }
            return
        }
        try {
            val avc = BrowserAvcFeed()
            val browserBattery = BrowserBatteryCard { batteryCard.frame.value }
            lateinit var session: LanPreviewServer
            session = LanPreviewServer(address, preview::browserFrame,
                touch = { action, x, y -> main.post { if (browser === session) touch(action, x, y) } },
                viewport = { id, w, h -> main.post { if (browser === session) recordBrowserScreen(id, w, h) } },
                frameIntervalMs = 1000L / state.value.fps,
                avc = avc,
                audio = current.browserAudio,
                batteryOverlay = browserBattery::png,
                requestKeyframe = { current.requestFrame() },
                enableJpeg = { main.post {
                    if (browser === session && !browserUsesJpeg) {
                        browserUsesJpeg = true
                        current.enableInstrument(true)
                        record("浏览器回退到 MJPEG")
                    }
                } },
            )
            browser = session
            browserSizingViewer = null
            browserAvc = avc
            mutableState.update { it.copy(browserUrl = session.url, output = "局域网接收已开启") }
        } catch (failure: java.io.IOException) {
            record("局域网接收启动失败：${failure.message}")
            mutableState.update { it.copy(output = "局域网接收启动失败，请检查端口 9888") }
        }
    }

    private fun stopBrowser() {
        val session = browser ?: return
        browser = null
        browserAvc = null
        browserUsesJpeg = false
        session.close()
        source?.enableInstrument(output != null && !state.value.testPattern)
        mutableState.update { it.copy(browserUrl = null) }
    }

    internal fun detachPreview(surface: Surface) {
        if (previewSurface !== surface) return
        record("手机预览 Surface 已分离（界面不可见；仪表输出=" + (output != null) + "）")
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

    internal fun setFullAmapPending(pending: Boolean) {
        mutableState.update { it.copy(fullAmapPending = pending && it.carLifeRunning) }
    }

    internal fun record(message: String) = record(LogLevel.of(message), message)

    internal fun record(level: LogLevel, message: String) {
        if (message.isBlank()) return
        android.util.Log.i("CarWithin", level.label + " " + message)
        val snapshot = DiagnosticLog.record(level, message)
        mutableState.update { it.copy(logs = snapshot) }
    }

    internal fun exportLogs(): File = DiagnosticLog.export(this)

    internal fun clearLogs() {
        DiagnosticLog.clear()
        mutableState.update { it.copy(logs = emptyList()) }
    }

    /** 日志页开关：关闭后只在界面保留最近日志，不再写入本地文件。 */
    internal fun setLogPersist(enabled: Boolean) {
        if (DiagnosticLog.persistEnabled() == enabled) return
        // 关闭前先写一行、打开后再写一行，导出的文件里能看出中间缺了哪段时间。
        if (!enabled) record(LogLevel.INFO, "本地日志记录已关闭（界面仍显示最近日志）")
        DiagnosticLog.setPersistEnabled(enabled)
        if (enabled) record(LogLevel.INFO, "本地日志记录已打开")
        settings.edit().putBoolean("persist_logs", enabled).apply()
        mutableState.update { it.copy(logPersist = enabled) }
    }

    /**
     * 诊断页“实时性能面板”。关闭时不采样、不刷新界面；打开时主线程每秒读一次已有计数，
     * 不进入解码、编码、发帧或写盘路径，也不写日志。
     */
    /** 诊断页“仪表转码方式”：自动 → 显卡 → 兼容 循环切换；下次开始投屏生效。 */
    internal fun cycleTranscodeMode() {
        val next = state.value.transcodeMode.next()
        settings.edit().putString(InstrumentTranscodeMode.KEY, next.name).apply()
        mutableState.update { it.copy(transcodeMode = next) }
        record("仪表转码方式：${next.title}（仅钱江 赛450 5 寸，下次开始投屏生效）")
    }

    internal fun setPerfPanel(enabled: Boolean, persist: Boolean = true) {
        perfPanelEnabled = enabled
        main.removeCallbacks(perfTick)
        perfMonitor.reset()
        perfSource = null
        perfFlow.value = PerfPanelState()
        if (persist) settings.edit().putBoolean(PERF_PANEL_KEY, enabled).apply()
        mutableState.update { it.copy(perfPanel = enabled) }
        if (enabled) main.post(perfTick)
    }

    // 以下字段只在主线程读写；perfPanelEnabled 还会被编码线程读取，所以是 volatile。
    private val perfMonitor = PerformanceMonitor()
    private val perfFlow = MutableStateFlow(PerfPanelState())
    /** 面板数据单独成流，每秒更新时只重组面板本身，不触发整个界面重组。 */
    internal val perfState = perfFlow.asStateFlow()
    @Volatile private var perfPanelEnabled = false
    /** 上一次采样的 CarLife 会话；换会话（含三星重连）时重置，避免新旧会话的帧计数相减。 */
    private var perfSource: CarLifeSession? = null
    private val perfTick = object : Runnable {
        override fun run() {
            if (!perfPanelEnabled) return
            val active = source
            if (active !== perfSource) {
                perfSource = active
                perfMonitor.reset()
                perfFlow.value = PerfPanelState()
            }
            if (active != null) {
                perfMonitor.sample(SystemClock.elapsedRealtime(), active.receivedFrames, active.lastFrameAtMs,
                    state.value.fps, outputRunning = output != null && !state.value.testPattern)
                perfFlow.value = perfMonitor.state()
            }
            main.postDelayed(this, 1000)
        }
    }

    internal fun logFiles(): List<File> = DiagnosticLog.files()

    private fun keepRunning() {
        startDiagnosticsTick()
        if (foreground) return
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
        startForeground(1, notification)
        foreground = true
    }

    private fun releaseForegroundIfIdle() {
        if (source == null && output == null && foreground) {
            foreground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(retryAntBattery)
        main.removeCallbacks(stopBatteryDiscoveryTask)
        thinkerRideScanner.stop()
        easyConnBleScanner.stop()
        easyConnBleLink?.close()
        easyConnBleLink = null
        batteryHistory.stop()
        runCatching { unregisterReceiver(screenStateReceiver) }
        diagnosticsTicking = false
        stopWatchdog()
        sessionLocks.release()
        stopBrowser()
        xiaoha.stop()
        bms.stopScan()
        bms.disconnect()
        output?.stop()
        output = null
        val session = source
        session?.close()
        source = null
        vehicleBle.close()
        p2p.close()
        receiver.shutdownNow()
        sender.shutdown()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun carWithPhysicalOutput(respectSystemRoute: Boolean = false): android.media.AudioDeviceInfo? {
        val audio = getSystemService(android.media.AudioManager::class.java)
        val outputs = audio.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        if (respectSystemRoute) return qjPhysicalOutputIndex(outputs.map { it.type })?.let { outputs[it] }
        val externalTypes = setOf(
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
            android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
        )
        return outputs.firstOrNull { it.type in externalTypes }
            ?: outputs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    private inner class CarLifeSession(fps: Int, requestedWidth: Int, requestedHeight: Int, wifiSound: Boolean,
                                       private val host: LocalCarLifeHost?,
                                       private val retryStarterRestart: Boolean,
                                       private val instrumentDecodeFps: Int) : CarLifeLink.Callback, H264Decoder.Listener {
        val browserAudio = if (wifiSound) BrowserAudioFeed() else null
        private val qj450 = state.value.model == InstrumentModel.QJ_SAISAI450_5
        // CarWith can capture USAGE_MEDIA through a privileged mix despite capture exclusion.
        // Use its navigation usage for QJ450 replay and let the system choose the physical route.
        private val xiaomiQj = qj450 && host == LocalCarLifeHost.XIAOMI
        private val physicalOutput: (() -> android.media.AudioDeviceInfo?)? =
            if (host == LocalCarLifeHost.XIAOMI && !xiaomiQj || host == LocalCarLifeHost.VIVO_JOVI ||
                (qj450 && host == LocalCarLifeHost.OPPO)) ({ carWithPhysicalOutput(qj450) }) else null
        private val excludeFromCapture = xiaomiQj || physicalOutput != null
        private val mediaAudio = CarLifeAudio(browserAudio, navigation = false, excludeFromCapture = excludeFromCapture,
            physicalOutput = physicalOutput, qj450 = qj450,
            phoneUsage = if (xiaomiQj) android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                else android.media.AudioAttributes.USAGE_MEDIA)
        private val navigationAudio = CarLifeAudio(null, navigation = true, excludeFromCapture = excludeFromCapture,
            physicalOutput = physicalOutput, qj450 = qj450)

        override fun onAudioFormat(navigation: Boolean, rate: Int, channels: Int, format: Int) {
            (if (navigation) navigationAudio else mediaAudio).configure(rate, channels, format)
        }

        override fun onAudioFrame(navigation: Boolean, data: ByteArray, aac: Boolean) {
            (if (navigation) navigationAudio else mediaAudio).accept(data, aac)
        }

        override fun onAudioStopped(navigation: Boolean, pause: Boolean) {
            val audio = if (navigation) navigationAudio else mediaAudio
            when {
                pause -> audio.pause()
                navigation -> audio.endPrompt()
                else -> audio.reset()
            }
        }
        val link = CarLifeLink(this, requestedWidth, requestedHeight, fps).apply {
            // Xiaomi CarWith announces 4.1 and keeps the media channels closed until the version
            // handshake; OPPO Car+ keeps the verified 4.0 / open-everything-first behaviour.
            // Ported from upstream bebf729: independent Baidu otherwise replaces custom canvases.
            if (host == LocalCarLifeHost.BAIDU_CARLIFE &&
                (requestedWidth != InstrumentOutput.WIDTH || requestedHeight != InstrumentOutput.HEIGHT)) {
                preferExactCanvas()
            }
            host?.let { configureHost(it.protocolMinor, it.defersChannels, it.officialDeviceInfo) }
        }
        private val surfaceDecoder = SurfaceAvcDecoder(main)
        @Volatile private var instrumentDecoder: H264Decoder? = null
        private var instrumentDecoderOwner: InstrumentOutput? = null
        private var instrumentDecoderRecoveries = 0
        private var instrumentWaitingForKey = false
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null
        private val requestedCanvas = requestedWidth to requestedHeight
        /** CarLife inter-frame arrival gaps (diagnostics window drained by the 10 s status line). */
        private val arrivalGap = LatencyStats()
        private val sessionLockWait = LatencyStats()
        private val sessionLockHeld = LatencyStats()
        private val instrumentFeedTime = LatencyStats()
        @Volatile private var callbackEnteredAt = 0L
        @Volatile private var sessionLockAcquiredAt = 0L
        @Volatile private var sessionLockReleasedAt = 0L
        @Volatile private var instrumentFeedStartedAt = 0L
        @Volatile private var instrumentFeedCompletedAt = 0L
        @Volatile private var received = 0L
        @Volatile private var lastFrameAt = 0L
        @Volatile private var receiveFps = 0.0
        /** 实时性能面板每秒读取一次（只读已有的 volatile 计数）。 */
        val receivedFrames: Long get() = received
        val lastFrameAtMs: Long get() = lastFrameAt
        private var lastReceived = 0L
        private var lastRendered = 0L
        private var lastRequested = 0L
        /** CarLife 协商的画布尺寸。CMD 读线程写、接收线程读，成对存放避免重新协商时读到新宽旧高。 */
        @Volatile private var canvas = requestedWidth to requestedHeight
        private var lastPts = 0L
        private var lastReport = 0L
        @Volatile private var closed = false
        private val devices = object : android.media.AudioDeviceCallback() {
            private fun refresh() {
                if (source !== this@CarLifeSession || closed) return
                mediaAudio.refreshRoute()
                navigationAudio.refreshRoute()
            }
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>) = refresh()
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>) = refresh()
        }
        private val routing = if (!qj450 || physicalOutput == null) null else runCatching {
            getSystemService(android.media.AudioManager::class.java).also { it.registerAudioDeviceCallback(devices, main) }
        }.getOrNull()
        @Volatile var hasPicture = false
            private set

        override fun onState(message: String) = dispatch {
            mutableState.update { it.copy(source = message) }
            record(message)
        }

        /**
         * CarLifeLink 在 CMD 读线程上持 link 锁调用本方法，这里不能取会话锁：
         * close() 持会话锁调用 link.stop()，后者需要 link 锁。
         */
        override fun onVideoInit(width: Int, height: Int, fps: Int) {
            if (closed) {
                // 停止与握手交叠的时间窗：会话已关闭，dispatch 会被丢弃，所以直接写日志。
                record(LogLevel.INFO, "CarLife 画布协商（${width}×${height}）在会话关闭后到达，已忽略")
                return
            }
            if (width !in 16..3840 || height !in 16..2160) {
                dispatch { finishSource(this, "收到不支持的 CarLife 画布 " + width + "×" + height) }
                return
            }
            canvas = width to height
            preview.gpuSourceSize = width to height
            val (askedW, askedH) = requestedCanvas
            val honoured = askedW == width && askedH == height
            dispatch {
                record(if (honoured) LogLevel.OK else LogLevel.WARN,
                    "CarLife 画布：请求 ${askedW}×${askedH}，手机实际 ${width}×${height} @${fps}fps（" + (if (honoured) "已按请求" else "未按请求，仪表将按比例缩放") + "）")
            }
            dispatch { mutableState.update { it.copy(width = width, height = height) } }
            onState("CarLife 已协商 " + width + "×" + height + " · " + fps + " FPS，等待画面")
        }

        override fun onVideoFrame(data: ByteArray, timestampSec: Long) {
            val entered = SystemClock.elapsedRealtime()
            callbackEnteredAt = entered
            synchronized(this) {
                val acquired = SystemClock.elapsedRealtime()
                sessionLockAcquiredAt = acquired
                sessionLockWait.add(acquired - entered)
                if (closed) return
                val (width, height) = canvas
                try {
                    val bytes = Avc.annexB(data)
                    lastPts = maxOf(lastPts + 1, SystemClock.elapsedRealtimeNanos() / 1000)
                    val arrived = SystemClock.elapsedRealtime()
                    val gap = if (lastFrameAt > 0) arrived - lastFrameAt else 0
                    if (gap >= 1000) {
                        val total = received
                        dispatch { record(LogLevel.WARN, "CarLife 画面中断 $gap ms 后恢复（此前已收 $total 帧）· ${PowerDiagnostics.snapshot(this@ProjectionService)}") }
                    }
                    if (lastFrameAt > 0) arrivalGap.add(gap)
                    if (received < 3) {
                        // 诊断：记录 CarLife 帧头时间戳与本机时钟，判断宿主用哪个时钟（可用来测宿主侧延迟）。
                        val n = received + 1
                        val wall = System.currentTimeMillis()
                        val up = SystemClock.uptimeMillis()
                        dispatch { record("CarLife 帧时间戳：第${n}帧 帧头=$timestampSec，本机 wall=$wall，uptime=$up，elapsed=$arrived，${bytes.size} 字节") }
                    }
                    lastFrameAt = arrived
                    received++
                    val key = Avc.hasNal(bytes, 5)
                    sps = Avc.parameterSet(bytes, 7) ?: sps
                    pps = Avc.parameterSet(bytes, 8) ?: pps
                    if (key && sps != null && pps != null && !hasPicture) {
                        hasPicture = true
                        dispatch {
                            mutableState.update { it.copy(pictureReady = true) }
                            record("CarLife 已接收首个完整关键帧，事件elapsed=${arrived}ms，通知延迟=${SystemClock.elapsedRealtime() - arrived}ms")
                            startupStage("CarLife 首个完整关键帧已收到")
                        }
                    }
                    browserAvc?.offer(bytes, key, sps, pps, width, height, lastPts)
                    surfaceDecoder.feed(bytes, key, sps, pps, lastPts, width, height)?.let { error ->
                        // 停用后 feed 直接返回 null，这条日志每个预览 Surface 最多 3 条。
                        dispatch { record(LogLevel.WARN, "手机预览解码失败，仪表投屏继续 · $error") }
                    }
                    feedInstrument(bytes, key, width, height)
                    report(width, height)
                } catch (error: Exception) {
                    dispatch { finishSource(this, "CarLife 视频格式异常 · " + error.message) }
                } finally {
                    val released = SystemClock.elapsedRealtime()
                    sessionLockReleasedAt = released
                    sessionLockHeld.add(released - acquired)
                }
            }
        }

        private val startedAt = SystemClock.elapsedRealtime()

        override fun onClosed(reason: String) = dispatch {
            val starterRestarted = retryStarterRestart && SystemClock.elapsedRealtime() - startedAt < 15000 &&
                reason.startsWith("视频通道断开")
            if (starterRestarted) {
                record("三星 CarLife 启动后重置连接，正在重连一次")
                stopBrowser()
                close()
                connectCarLifeSource(host, retryStarterRestart = false)
            } else finishSource(this, reason)
        }
        /** 显卡转码：解码器给出的实际画面尺寸，用于计算画面位置（CPU 路径不读取此值）。 */
        override fun onDecoderReady(width: Int, height: Int) {
            if (width > 0 && height > 0) preview.gpuSourceSize = width to height
        }
        override fun onDecoderError(message: String) {
            // H264Decoder 在 CarLife 接收线程上、持会话锁时回调，instrumentDecoder 就是出错的解码器。
            val decoder = instrumentDecoder
            val surface = decoder?.outputSurface
            val progress = decoder?.let { "已送 ${it.queuedFrames}/已解 ${it.decodedFrames}" } ?: "解码器已释放"
            if (surface != null) {
                val accepted = output?.gpuBridge?.reportFailure(surface, message) == true
                dispatch {
                    record(LogLevel.WARN, "仪表显卡解码器失败（$progress），" +
                        (if (accepted) "等待编码线程退回兼容方式" else "显卡 Surface 已撤回或已有待处理的失败，本次不再登记") + " · $message")
                }
                return
            }
            dispatch {
                // 同一个 CarLife 会话可能已重建仪表解码器，旧位图错误不能关闭新输出。
                if (synchronized(this) { decoder !== instrumentDecoder }) return@dispatch
                record(LogLevel.ERROR, "仪表位图解码器失败（$progress），停止仪表输出 · $message")
                stopOutput("仪表转码失败 · " + message)
            }
        }

        override fun bitmapTarget() = output?.bitmapTarget
        override fun onBitmap(bitmap: Bitmap) = preview.update(bitmap)
        // 解码器 pts 就是 CarLife 帧到达时刻（elapsedRealtime µs），传给预览用于测延迟。
        override fun onBitmap(bitmap: Bitmap, ptsUs: Long) = preview.update(bitmap, ptsUs * 1000)
        override fun onFrameRendered(totalFrames: Long, luminance: Int) {
            if (instrumentFirstRendered) return
            instrumentFirstRendered = true
            decoderEvent("首次解出（尚未确认仪表显示）", SystemClock.elapsedRealtime())
        }

        private val keyFrameRecovery = KeyFrameRecovery()
        private var instrumentDecoderGeneration = 0L
        private var instrumentDecoderStartedAt = 0L
        private var instrumentFirstQueued = false
        private var instrumentFirstRendered = false
        private var instrumentDecoderLabel = "decoder=未启用"
        private var deferredInstrumentFrames = 0L

        private fun finishInstrumentDeferral(reason: String) {
            if (deferredInstrumentFrames == 0L) return
            decoderEvent("显卡决策等待结束，原因=$reason，暂缓位图送帧=${deferredInstrumentFrames}帧", SystemClock.elapsedRealtime())
            deferredInstrumentFrames = 0
        }

        private fun decoderEvent(message: String, at: Long, retainAfterClose: Boolean = false) {
            val label = instrumentDecoderLabel
            val elapsed = at - instrumentDecoderStartedAt
            main.post {
                if (source === this || retainAfterClose) record(LogLevel.INFO,
                    "仪表解码 $message，$label，decoder已用=${elapsed}ms，事件elapsed=${at}ms，通知延迟=${SystemClock.elapsedRealtime() - at}ms")
            }
        }

        private fun beginDecoderWait(reason: String) {
            val decoder = instrumentDecoder ?: return
            instrumentDecoderStartedAt = SystemClock.elapsedRealtime()
            instrumentDecoderLabel = "source=${System.identityHashCode(this)}，output=${output?.let { System.identityHashCode(it) }}，" +
                "decoder=${++instrumentDecoderGeneration}/${System.identityHashCode(decoder)}，转码=" +
                if (decoder.outputSurface != null) "显卡" else "兼容"
            instrumentFirstQueued = false
            instrumentFirstRendered = false
            decoderEvent("等待首个完整IDR，起因=$reason", instrumentDecoderStartedAt)
        }

        private fun interruptDecoderWait(reason: String) {
            val now = SystemClock.elapsedRealtime()
            keyFrameRecovery.interrupt(now)?.let {
                decoderEvent("饥饿等待中止，原因=$reason，已等待=${it.waitedMs}ms", now, retainAfterClose = true)
            }
            if (instrumentDecoder != null && instrumentWaitingForKey) {
                decoderEvent("首IDR等待中止，原因=$reason", now, retainAfterClose = true)
            }
        }

        /** H264Decoder.feed 内部、持会话锁时回调：解码器已重置，之后丢弃非关键帧直到下一个 IDR。 */
        override fun onInputStarved(recoveries: Int) {
            val at = SystemClock.elapsedRealtime()
            keyFrameRecovery.onStarved(at)
            instrumentFirstQueued = false
            instrumentFirstRendered = false
            decoderEvent("输入饥饿（第 $recoveries 次），已重置并等待关键帧", at)
        }

        override fun onDecoderWarning(message: String) {
            dispatch { record(LogLevel.WARN, "仪表解码器 · $message") }
        }

        @Synchronized
        fun attach(surface: Surface?) {
            if (!closed && surfaceDecoder.attach(surface)) {
                dispatch { record(LogLevel.INFO, "手机预览画面已更换，预览解码从停用状态恢复") }
            }
        }

        fun requestFrame(reason: String = "显式请求") {
            val startedAt = SystemClock.elapsedRealtime()
            val sent = !link.isClosed && link.requestKeyframe()
            val returnedAt = SystemClock.elapsedRealtime()
            if (qj450) dispatch {
                val notifiedAt = SystemClock.elapsedRealtime()
                record(LogLevel.INFO,
                    "CarLife 既有关键帧请求，起因=$reason，已发送=$sent，source=${System.identityHashCode(this)}，" +
                        "请求开始elapsed=${startedAt}ms，请求返回elapsed=${returnedAt}ms，通知处理elapsed=${notifiedAt}ms，" +
                        "请求调用耗时=${returnedAt - startedAt}ms，通知延迟=${notifiedAt - returnedAt}ms")
            }
        }

        @Synchronized
        fun enableInstrument(enabled: Boolean) {
            if ((instrumentDecoder != null) == enabled) return
            finishInstrumentDeferral(if (enabled) "启用输出" else "停用输出")
            interruptDecoderWait(if (enabled) "启用输出" else "停用输出")
            instrumentDecoder?.release()
            instrumentDecoder = decoderForEnabledOutput(enabled) { newInstrumentDecoder() }
            if (!enabled) instrumentDecoderOwner = null
            instrumentDecoder?.let { instrumentDecoderRecoveries = it.inputStarvationRecoveries }
            instrumentWaitingForKey = enabled
            if (enabled) beginDecoderWait("启用输出")
            preview.clear()
            if (enabled) receiver.execute { requestFrame("仪表解码启用") }
        }

        /** 赛450 显卡转码时解码到编码线程提供的 Surface；否则为原 CPU 位图解码器。 */
        private fun newInstrumentDecoder(): H264Decoder {
            val owner = output
            instrumentDecoderOwner = owner
            return H264Decoder(this, instrumentDecodeFps, owner?.gpuBridge?.surface, qj450)
        }

        @Synchronized
        private fun recreateInstrumentDecoder(clearPreview: Boolean) {
            if (closed || instrumentDecoder == null) return
            finishInstrumentDeferral("Surface重绑")
            interruptDecoderWait("Surface重绑")
            instrumentDecoder?.release()
            instrumentDecoder = newInstrumentDecoder()
            instrumentDecoder?.let { instrumentDecoderRecoveries = it.inputStarvationRecoveries }
            instrumentWaitingForKey = true
            beginDecoderWait("Surface重绑")
            if (clearPreview) preview.clear()
            receiver.execute { requestFrame("仪表Surface重绑") }
        }

        /**
         * 编码线程 attach/detach 显卡 Surface 时同步调用（持本会话锁，与 onVideoFrame 互斥）：
         * 解码器改用新 Surface 或改回位图。返回后旧解码器已释放，不再写入旧 Surface。
         */
        @Synchronized
        fun rebindInstrument() {
            if (closed || instrumentDecoder?.outputSurface === output?.gpuBridge?.surface) return
            // 清掉位图预览：切到显卡时释放旧位图；运行中退回兼容时，不会把投屏开始前残留的旧画面发给仪表。
            // 锁顺序与 onVideoFrame→onBitmap→preview.update 相同（会话锁 → VideoPreview 锁），不会死锁。
            recreateInstrumentDecoder(clearPreview = true)
        }

        /** Encoder thread only takes the existing session monitor. It never waits for the main thread. */
        @Synchronized
        fun refreshInstrumentPath(expected: InstrumentOutput) {
            if (closed || source !== this) return
            if (output !== expected) {
                // stopOutput clears output before the encoder detaches. Release that old Surface
                // synchronously, but never let stale output events replace a new output's decoder.
                if (instrumentDecoderOwner === expected && expected.gpuBridge.surface == null && instrumentDecoder?.outputSurface != null) {
                    rebindInstrument()
                }
                return
            }
            rebindInstrument()
            if (!expected.gpuDecisionPending) finishInstrumentDeferral("输出路径已确定")
        }

        private fun feedInstrument(bytes: ByteArray, key: Boolean, width: Int, height: Int) {
            val decoder = instrumentDecoder ?: return
            if (qj450 && decoder.outputSurface == null && output?.gpuDecisionPending == true && !browserUsesJpeg) {
                if (++deferredInstrumentFrames == 1L) decoderEvent("显卡路径待决策，暂缓临时位图实际送帧", SystemClock.elapsedRealtime())
                return
            }
            finishInstrumentDeferral("已有画面消费者")
            // 饥饿回调发生在 decoder.feed 内部，所以引发饥饿的那一帧不会被当作恢复用的关键帧。
            if (key) keyFrameRecovery.onKeyFrame(SystemClock.elapsedRealtime())?.let {
                decoderEvent("饥饿后IDR到达，等待=${it.waitedMs}ms（尚未确认入队）", SystemClock.elapsedRealtime())
            }
            var frame = bytes
            if (instrumentWaitingForKey) {
                if (!key) return
                val serial = sps ?: return
                val picture = pps ?: return
                frame = Avc.join(Avc.join(serial, picture), bytes)
                instrumentWaitingForKey = false
                decoderEvent("首个完整IDR到达（尚未确认入队）", SystemClock.elapsedRealtime())
            }
            val feedStarted = SystemClock.elapsedRealtime()
            val queuedBefore = decoder.queuedFrames
            instrumentFeedStartedAt = feedStarted
            decoder.feed(frame, 0, frame.size, lastPts, width, height)
            instrumentFeedCompletedAt = SystemClock.elapsedRealtime()
            instrumentFeedTime.add(instrumentFeedCompletedAt - feedStarted)
            if (!instrumentFirstQueued && decoder.queuedFrames > queuedBefore) {
                instrumentFirstQueued = true
                decoderEvent("首次入队已确认，feed区间起点=${feedStarted}ms", SystemClock.elapsedRealtime())
            }
        }

        private fun report(width: Int, height: Int) {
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
            receiveFps = (received - lastReceived) * 1000.0 / duration
            lastReport = now
            lastReceived = received
            lastRendered = rendered
            android.util.Log.i("CarWithinPreview", description + " · 解码输入丢帧 " + surfaceDecoder.dropped)
            dispatch { mutableState.update { it.copy(source = description, width = actualWidth, height = actualHeight) } }
            if (surfaceDecoder.needsKeyFrame && now - lastRequested >= 3000) {
                lastRequested = now
                receiver.execute { requestFrame("手机预览等待关键帧") }
            }
        }

        /** Receive state for the diagnostic log (FPS is the last 1-second window while frames still arrive). */
        fun diagnostics(): String {
            val last = lastFrameAt
            val age = if (last == 0L) "无" else "${SystemClock.elapsedRealtime() - last} ms"
            val decoder = instrumentDecoder?.let {
                val out = it.lastOutputAtMs
                "，仪表转码 已送 ${it.queuedFrames}/已解 ${it.decodedFrames}，距上次解出 " +
                    (if (out == 0L) "无" else "${SystemClock.elapsedRealtime() - out} ms")
            } ?: "，仪表转码未启用"
            return String.format(java.util.Locale.ROOT, "已收 %d 帧，接收 %.1f FPS，距上帧 %s", received, receiveFps, age) + decoder
        }

        fun drainTimings(): String {
            val decoder = instrumentDecoder
            val now = SystemClock.elapsedRealtime()
            val recovery = if (decoder != null && decoder.inputStarvationRecoveries > instrumentDecoderRecoveries) {
                instrumentDecoderRecoveries = decoder.inputStarvationRecoveries
                "；解码器输入队列恢复 ${decoder.inputStarvationRecoveries} 次，跳过增量帧 ${decoder.getSkippedFramesWaitingForKey()} 帧，等待关键帧=${decoder.isWaitingForKeyFrame()}"
            } else ""
            return "CarLife 帧间隔 ${arrivalGap.drain()}，链路=" + (if (link.isClosed) "已关闭" else "在线") +
                "；${boundaryDiagnostics()}，会话锁等待 ${sessionLockWait.drain()}，持锁 ${sessionLockHeld.drain()}，仪表feed ${instrumentFeedTime.drain()}；${link.drainVideoTimings()}" +
                "，累计 ${link.videoFrames} 帧" +
                (decoder?.let {
                    val out = it.lastOutputAtMs
                    val age = if (out == 0L) "无" else "${now - out} ms"
                    "，仪表转码 已送 ${it.queuedFrames}/已解 ${it.decodedFrames}，距上次解出 $age，" +
                        it.drainTimings() + (if (it.outputSurface != null) "，转码=显卡" else "，位图转换限制 ${instrumentDecodeFps} FPS") + recovery
                } ?: "，仪表转码未启用") +
                (if (qj450) "；音乐音频 " + mediaAudio.drainTimings() + "；导航音频 " + navigationAudio.drainTimings() else "")
        }

        private fun dispatch(block: () -> Unit) {
            main.post { if (source === this) block() }
        }

        fun boundaryDiagnostics(): String =
            "回调入口elapsed=${callbackEnteredAt}ms，取得会话锁elapsed=${sessionLockAcquiredAt}ms，释放前elapsed=${sessionLockReleasedAt}ms，" +
                "仪表feed前/后elapsed=${instrumentFeedStartedAt}/${instrumentFeedCompletedAt}ms，" +
                "codec累计入队=${instrumentDecoder?.queuedFrames}，最后解出elapsed=${instrumentDecoder?.lastOutputAtMs}ms，" +
                link.videoBoundarySnapshot()

        @Synchronized
        fun close() {
            val started = SystemClock.elapsedRealtime()
            closed = true
            finishInstrumentDeferral("会话关闭")
            interruptDecoderWait("会话关闭")
            runCatching { routing?.unregisterAudioDeviceCallback(devices) }
            link.stop()
            val linkStopped = SystemClock.elapsedRealtime()
            mediaAudio.close()
            navigationAudio.close()
            if (qj450) record(LogLevel.INFO, "CarLife 音频结束统计；音乐 " + mediaAudio.drainTimings() +
                "；导航 " + navigationAudio.drainTimings())
            surfaceDecoder.closeCodec()
            instrumentDecoder?.release()
            instrumentDecoder = null
            instrumentDecoderOwner = null
            preview.clear()
            val total = SystemClock.elapsedRealtime() - started
            val stopMs = linkStopped - started
            // 停止卡顿定位：link.stop() 需要 link 锁，耗时长说明 CMD 读线程持锁未放。
            record(if (total >= 500) LogLevel.WARN else LogLevel.INFO,
                "CarLife 会话已关闭，耗时 $total ms（其中断开链路 $stopMs ms，已收 $received 帧）")
        }
    }

    companion object {
        private const val CHANNEL = "projection"
        private const val DIAG_TICK_MS = 5_000L
        private const val WATCHDOG_MS = 500L
        private const val STOP = "com.example.carwithin.STOP_PROJECTION"
    }
}
