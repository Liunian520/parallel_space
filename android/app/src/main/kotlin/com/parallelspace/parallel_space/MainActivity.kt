package com.parallelspace.parallel_space

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import java.io.File

/**
 * Flutter ↔ Android 通道。
 * 使用 FlutterFragmentActivity：local_auth（BiometricPrompt）要求 FragmentActivity。
 */
class MainActivity : FlutterFragmentActivity() {
    private var channel: MethodChannel? = null
    private var pendingCloneId: String? = null
    private var pendingOpenVault: Boolean = false
    private var pendingVaultPkg: String? = null
    private var pendingOpenUpdate: Boolean = false
    private var pendingInstallApkPath: String? = null

    /** 等待 Activity 结果的 Flutter 调用（每个请求码最多一个）。 */
    private val pending = HashMap<Int, MethodChannel.Result>()
    private var pendingSaveContent: String? = null
    private var pendingSavePath: String? = null
    private var pendingWorkOp: Triple<String, String, Boolean>? = null // op, pkg, flag
    private var mockCallback: (() -> Unit)? = null
    private var joystickCallback: ((Map<String, Any?>) -> Unit)? = null
    private var routeCallback: ((Map<String, Any?>) -> Unit)? = null
    private var toolboxScopeCallback: ((Boolean) -> Unit)? = null
    private var wirelessAdbCallback: ((Map<String, Any?>) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // 从“最近任务”重新进入时系统会重放旧 Intent，不应再次打开分身。
        val fromHistory = ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (savedInstanceState != null || fromHistory) pendingCloneId = null
        requestHighRefreshRate()
        // 工作资料中的实例：确保跨资料入口已就绪（幂等）
        try {
            CloneAdminReceiver.setup(this)
        } catch (_: Exception) {
        }
        // 资料内：若只是被拉起做初始化且带了 NO_ANIMATION 标记的 setup，可直接退出
        if (intent?.getBooleanExtra("ps_setup_only", false) == true && WorkProfile.dpm(this).isProfileOwnerApp(packageName)) {
            finish()
            overridePendingTransition(0, 0)
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val fromHistory = ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        pendingCloneId = if (fromHistory) null else intent?.getStringExtra(EXTRA_CLONE_ID)
        if (!fromHistory) {
            pendingOpenVault = intent?.getBooleanExtra(EXTRA_OPEN_VAULT, false) == true
            pendingVaultPkg = intent?.getStringExtra(EXTRA_VAULT_PKG)
            pendingOpenUpdate = intent?.getBooleanExtra(EXTRA_OPEN_UPDATE, false) == true
            val nonceOk = intent?.getStringExtra(EXTRA_INTERNAL_NONCE) == INTERNAL_INTENT_NONCE
            pendingInstallApkPath = if (nonceOk) intent?.getStringExtra(EXTRA_INSTALL_APK_PATH) else null
        } else {
            pendingOpenVault = false
            pendingVaultPkg = null
            pendingOpenUpdate = false
            pendingInstallApkPath = null
        }
        intent?.removeExtra(EXTRA_OPEN_VAULT)
        intent?.removeExtra(EXTRA_VAULT_PKG)
        intent?.removeExtra(EXTRA_OPEN_UPDATE)
        intent?.removeExtra(EXTRA_INSTALL_APK_PATH)
        intent?.removeExtra(EXTRA_INTERNAL_NONCE)
        val ch = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL)
        channel = ch
        EventChannel(flutterEngine.dartExecutor.binaryMessenger, PROGRESS_CHANNEL).setStreamHandler(
            object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    CloneDataBackup.progressListener = { ev -> events?.success(ev) }
                }
                override fun onCancel(arguments: Any?) {
                    CloneDataBackup.progressListener = null
                }
            },
        )
        EventChannel(flutterEngine.dartExecutor.binaryMessenger, UPDATE_PROGRESS_CHANNEL).setStreamHandler(
            object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    UpdateDownloadService.progressListener = { ev -> events?.success(ev) }
                    events?.success(UpdateDownloadService.latestSnapshot(this@MainActivity))
                }
                override fun onCancel(arguments: Any?) {
                    UpdateDownloadService.progressListener = null
                }
            },
        )
        val cb: () -> Unit = { runOnUiThread { channel?.invokeMethod("mockChanged", null) } }
        mockCallback = cb
        MockLocationService.onStateChanged = cb
        val jcb: (Map<String, Any?>) -> Unit = { st -> runOnUiThread { channel?.invokeMethod("joystickChanged", st) } }
        joystickCallback = jcb
        LocationJoystickService.onStateChanged = jcb
        val rcb: (Map<String, Any?>) -> Unit = { st -> runOnUiThread { channel?.invokeMethod("routePlaybackChanged", st) } }
        routeCallback = rcb
        LocationRouteService.onStateChanged = rcb
        val tscb: (Boolean) -> Unit = { onlyInClone ->
            runOnUiThread { channel?.invokeMethod("toolboxScopeChanged", onlyInClone) }
        }
        toolboxScopeCallback = tscb
        ToolboxController.onOnlyInCloneChangedListener = tscb
        val wcb: (Map<String, Any?>) -> Unit = { st ->
            runOnUiThread { channel?.invokeMethod("wirelessAdbChanged", st) }
        }
        wirelessAdbCallback = wcb
        WirelessAdbEngine.onStateChanged = wcb
        Shortcuts.onPinned = { sid -> runOnUiThread { channel?.invokeMethod("pinResult", sid) } }
        ch.setMethodCallHandler { call, result ->
            try {
                when (call.method) {
                    "a11yKeepStatus" -> result.success(A11yKeeper.status(this))
                    "a11yGrantRoot" -> Thread {
                        val r = A11yKeeper.grantViaRoot(this)
                        runOnUiThread { result.success(r) }
                    }.start()
                    "openShizukuDownload" -> result.success(A11yKeeper.openDownload(this))
                    "a11yGrantShizuku" -> grantViaPrivilegedBackend(
                        result = result,
                        shizukuCallbackMethod = "a11yShizukuResult",
                        viaWirelessAdb = { A11yKeeper.grantViaWirelessAdb(this) },
                        viaShizuku = { cb -> A11yKeeper.grantViaShizuku(this, cb) },
                    )
                    "getLaunchCloneId" -> {
                        result.success(pendingCloneId)
                        pendingCloneId = null
                    }
                    "getLaunchVault" -> {
                        val open = pendingOpenVault
                        val pkg = pendingVaultPkg
                        pendingOpenVault = false
                        pendingVaultPkg = null
                        result.success(if (open) mapOf("open" to true, "pkg" to (pkg ?: "")) else null)
                    }
                    "getLaunchUpdateAction" -> {
                        val open = pendingOpenUpdate
                        val apkPath = pendingInstallApkPath
                        pendingOpenUpdate = false
                        pendingInstallApkPath = null
                        result.success(if (open) mapOf("open" to true, "installPath" to (apkPath ?: "")) else null)
                    }
                    "pinShortcut" -> result.success(
                        Shortcuts.pin(
                            this, call.argument<String>("id")!!, call.argument<String>("pkg")!!,
                            call.argument<String>("label")!!, call.argument<Boolean>("force") ?: false,
                        )
                    )
                    "pinLegacy" -> result.success(
                        Shortcuts.pinLegacy(this, call.argument<String>("id")!!, call.argument<String>("pkg")!!, call.argument<String>("label")!!)
                    )
                    "isPinned" -> result.success(Shortcuts.isPinned(this, call.argument<String>("sid")!!))
                    "openShortcutPermission" -> result.success(Shortcuts.openShortcutPermission(this))
                    // ---- 厂商适配 ----
                    "romInfo" -> result.success(
                        mapOf(
                            "rom" to OemAdapter.rom,
                            "romLabel" to OemAdapter.label,
                            "shortcutPerm" to OemAdapter.shortcutPermission(this),
                            "shortcutNeedsPermission" to OemAdapter.shortcutNeedsPermission,
                            "legacyShortcut" to OemAdapter.supportsLegacyShortcut,
                            "hasAutoStart" to OemAdapter.hasAutoStartPage(this),
                            "ignoringBattery" to OemAdapter.isIgnoringBattery(this),
                        )
                    )
                    "openAutoStart" -> result.success(OemAdapter.launchFirst(this, OemAdapter.autoStartIntents(this)))
                    "requestIgnoreBattery" -> result.success(OemAdapter.requestIgnoreBattery(this))
                    "isIgnoringBattery" -> result.success(OemAdapter.isIgnoringBattery(this))
                    "highRefreshRate" -> {
                        requestHighRefreshRate()
                        result.success(null)
                    }
                    // ---- 虚拟定位 ----
                    "startMock" -> result.success(
                        startMock(
                            call.argument<Double>("lat")!!,
                            call.argument<Double>("lng")!!,
                            call.argument<Number>("altitude")?.toDouble() ?: 35.0,
                            call.argument<Number>("accuracy")?.toFloat() ?: 5f,
                            call.argument<Number>("jitterMeters")?.toFloat() ?: 0f,
                        ),
                    )
                    "updateMock" -> {
                        val lat = call.argument<Double>("lat")!!
                        val lng = call.argument<Double>("lng")!!
                        val bearing = (call.argument<Double>("bearing") ?: 0.0).toFloat()
                        val speed = (call.argument<Double>("speed") ?: 0.0).toFloat()
                        val alt = call.argument<Number>("altitude")?.toDouble()
                        val acc = call.argument<Number>("accuracy")?.toFloat()
                        val jitter = call.argument<Number>("jitterMeters")?.toFloat()
                        MockLocationService.update(this, lat, lng, bearing, speed, alt, acc, jitter)
                        LocationJoystickService.updatePosition(
                            mode = "global",
                            lat = lat,
                            lng = lng,
                            altitude = alt,
                            accuracy = acc,
                            jitterMeters = jitter,
                        )
                        LocationRouteService.updateParams(
                            mode = "global",
                            altitude = alt,
                            accuracy = acc,
                            jitterMeters = jitter,
                        )
                        result.success(null)
                    }
                    "stopMock" -> {
                        if (LocationRouteService.running && LocationRouteService.currentState()["mode"] == "global") {
                            stopService(Intent(this, LocationRouteService::class.java))
                        }
                        if (LocationJoystickService.running && LocationJoystickService.currentState()["mode"] == "global") {
                            stopService(Intent(this, LocationJoystickService::class.java))
                        }
                        MockLocationService.markStopping(this)
                        stopService(Intent(this, MockLocationService::class.java))
                        result.success("ok")
                    }
                    "isMocking" -> result.success(MockLocationService.isActive())
                    "getMockEnvStatus" -> result.success(MockLocationHelper.mockEnvironmentStatus(this))
                    "verifyMockLocation" -> {
                        val lat = call.argument<Number>("lat")?.toDouble() ?: Double.NaN
                        val lng = call.argument<Number>("lng")?.toDouble() ?: Double.NaN
                        background(result) { MockLocationHelper.verifyMockLocation(this, lat, lng) }
                    }
                    "grantMockShizuku" -> grantViaPrivilegedBackend(
                        result = result,
                        shizukuCallbackMethod = "mockShizukuResult",
                        viaWirelessAdb = { MockLocationHelper.grantMockViaWirelessAdb(this) },
                        viaShizuku = { cb -> MockLocationHelper.grantMockViaShizuku(this, cb) },
                    )
                    "grantMockRoot" -> Thread {
                        val r = MockLocationHelper.grantMockViaRoot(this)
                        runOnUiThread { result.success(r) }
                    }.start()
                    "getCurrentLocation" -> {
                        val reqPerm = call.argument<Boolean>("requestPermission") != false
                        requestCurrentRealLocation(reqPerm, result)
                    }
                    "geocodeSearch" -> {
                        val q = call.argument<String>("query") ?: ""
                        background(result) { MockLocationHelper.geocodeSearch(this, q) }
                    }
                    "reverseGeocode" -> {
                        val lat = call.argument<Number>("lat")?.toDouble() ?: Double.NaN
                        val lng = call.argument<Number>("lng")?.toDouble() ?: Double.NaN
                        background(result) { MockLocationHelper.reverseGeocode(this, lat, lng) }
                    }
                    "openLocationSettings" -> {
                        openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                        result.success(null)
                    }
                    "getCloneLocation" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val rec = CloneLocationFile.get(filesDir, pkg, userId)
                        result.success(
                            mapOf(
                                "enabled" to rec.enabled,
                                "lat" to rec.lat,
                                "lng" to rec.lng,
                                "bearing" to rec.bearing.toDouble(),
                                "speed" to rec.speed.toDouble(),
                                "accuracy" to rec.accuracy.toDouble(),
                                "altitude" to rec.altitude,
                                "jitterMeters" to rec.jitterMeters.toDouble(),
                                "isolateSideChannels" to rec.isolateSideChannels,
                            )
                        )
                    }
                    "setCloneLocation" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val enabled = call.argument<Boolean>("enabled") == true
                        val lat = call.argument<Number>("lat")?.toDouble() ?: 0.0
                        val lng = call.argument<Number>("lng")?.toDouble() ?: 0.0
                        val bearing = call.argument<Number>("bearing")?.toFloat() ?: 0f
                        val speed = call.argument<Number>("speed")?.toFloat() ?: 0f
                        val accuracy = (call.argument<Number>("accuracy")?.toFloat() ?: 8f).coerceIn(1f, 200f)
                        val altitude = call.argument<Number>("altitude")?.toDouble() ?: 35.0
                        val jitterMeters = (call.argument<Number>("jitterMeters")?.toFloat() ?: 0f).coerceIn(0f, 50f)
                        val isolateSideChannels = call.argument<Boolean>("isolateSideChannels") != false
                        if (pkg.trim().isEmpty() || (enabled && !CloneLocationPolicy.isValidCoords(lat, lng))) {
                            result.success("error")
                        } else {
                            if (!enabled) {
                                LocationRouteService.stopForDisable(this, pkg.trim(), userId)
                                LocationJoystickService.stopForDisable(this, pkg.trim(), userId)
                            }
                            runSerializedCloneLocation(result) {
                                val rec = CloneLocationPolicy.Record(
                                    enabled, lat, lng, bearing, speed, accuracy, altitude,
                                    System.currentTimeMillis(), jitterMeters, isolateSideChannels,
                                )
                                CloneLocationFile.set(filesDir, pkg, userId, rec)
                                if (!enabled) {
                                    CloneLocationStatsFile.reset(filesDir, pkg, userId)
                                } else {
                                    LocationJoystickService.updatePosition(
                                        mode = "clone",
                                        pkg = pkg,
                                        userId = userId,
                                        lat = lat,
                                        lng = lng,
                                        altitude = altitude,
                                        accuracy = accuracy,
                                        jitterMeters = jitterMeters,
                                        isolateSideChannels = isolateSideChannels,
                                    )
                                    LocationRouteService.updateParams(
                                        mode = "clone",
                                        pkg = pkg,
                                        userId = userId,
                                        altitude = altitude,
                                        accuracy = accuracy,
                                        jitterMeters = jitterMeters,
                                        isolateSideChannels = isolateSideChannels,
                                    )
                                }
                                "ok"
                            }
                        }
                    }
                    "startLocationJoystick" -> {
                        if (!OemAdapter.canDrawOverlay(this)) {
                            result.success("no_overlay")
                        } else {
                            val mode = if (call.argument<String>("mode") == "global") "global" else "clone"
                            val pkg = call.argument<String>("pkg")?.trim().orEmpty()
                            val userId = (call.argument<Int>("userId") ?: 0).coerceAtLeast(0)
                            val label = call.argument<String>("label")?.trim().orEmpty()
                            val lat = call.argument<Number>("lat")?.toDouble() ?: Double.NaN
                            val lng = call.argument<Number>("lng")?.toDouble() ?: Double.NaN
                            val altitude = call.argument<Number>("altitude")?.toDouble() ?: 35.0
                            val accuracy = (call.argument<Number>("accuracy")?.toFloat() ?: 5f).coerceIn(1f, 200f)
                            val jitterMeters = (call.argument<Number>("jitterMeters")?.toFloat() ?: 0f).coerceIn(0f, 50f)
                            val isolateSideChannels = call.argument<Boolean>("isolateSideChannels") != false
                            val speedPreset = call.argument<Int>("speedPreset") ?: 0
                            if (!CloneLocationPolicy.isValidCoords(lat, lng) || (mode == "clone" && pkg.isEmpty())) {
                                result.success("error")
                            } else {
                                if (LocationRouteService.running) {
                                    val rSnap = LocationRouteService.currentState()
                                    val sameTarget = rSnap["mode"] == mode &&
                                        (mode == "global" ||
                                            (rSnap["pkg"] == pkg && (rSnap["userId"] as? Number)?.toInt() == userId))
                                    if (sameTarget) {
                                        if (mode == "clone") {
                                            LocationRouteService.stopForDisable(this, pkg, userId)
                                        } else {
                                            stopService(Intent(this, LocationRouteService::class.java))
                                        }
                                    }
                                }
                                if (mode == "global") {
                                    val sr = if (!MockLocationService.isActive()) {
                                        startMock(lat, lng, altitude, accuracy, jitterMeters)
                                    } else {
                                        MockLocationService.update(this, lat, lng, 0f, 0f, altitude, accuracy, jitterMeters)
                                        "ok"
                                    }
                                    if (sr != "ok") {
                                        result.success(sr)
                                    } else {
                                        launchJoystickService(
                                            mode = mode,
                                            pkg = pkg,
                                            userId = userId,
                                            label = label,
                                            lat = lat,
                                            lng = lng,
                                            altitude = altitude,
                                            accuracy = accuracy,
                                            jitterMeters = jitterMeters,
                                            isolateSideChannels = isolateSideChannels,
                                            speedPreset = speedPreset,
                                        )
                                        result.success("ok")
                                    }
                                } else {
                                    requestNotifPermIfNeeded()
                                    runSerializedCloneLocation(result) {
                                        val rec = CloneLocationPolicy.Record(
                                            true, lat, lng, 0f, 0f, accuracy, altitude,
                                            System.currentTimeMillis(), jitterMeters, isolateSideChannels,
                                        )
                                        CloneLocationFile.set(filesDir, pkg, userId, rec)
                                        launchJoystickService(
                                            mode = mode,
                                            pkg = pkg,
                                            userId = userId,
                                            label = label,
                                            lat = lat,
                                            lng = lng,
                                            altitude = altitude,
                                            accuracy = accuracy,
                                            jitterMeters = jitterMeters,
                                            isolateSideChannels = isolateSideChannels,
                                            speedPreset = speedPreset,
                                        )
                                        "ok"
                                    }
                                }
                            }
                        }
                    }
                    "stopLocationJoystick" -> {
                        stopService(Intent(this, LocationJoystickService::class.java))
                        result.success("ok")
                    }
                    "getLocationJoystickState" -> result.success(LocationJoystickService.currentState())
                    "startRoutePlayback" -> {
                        val mode = if (call.argument<String>("mode") == "global") "global" else "clone"
                        val cloneUid = call.argument<String>("cloneUid")?.trim().orEmpty()
                        val pkg = call.argument<String>("pkg")?.trim().orEmpty()
                        val userId = (call.argument<Int>("userId") ?: 0).coerceAtLeast(0)
                        val routeId = call.argument<String>("routeId")?.trim().orEmpty()
                        val routeName = call.argument<String>("routeName")?.trim().orEmpty().ifBlank { "路线模拟" }
                        val lats = (call.argument<Any>("lats") as? DoubleArray)
                            ?: (call.argument<List<Number>>("lats")?.map { it.toDouble() }?.toDoubleArray())
                            ?: DoubleArray(0)
                        val lngs = (call.argument<Any>("lngs") as? DoubleArray)
                            ?: (call.argument<List<Number>>("lngs")?.map { it.toDouble() }?.toDoubleArray())
                            ?: DoubleArray(0)
                        val altsRaw = (call.argument<Any>("alts") as? DoubleArray)
                            ?: call.argument<List<Number>>("alts")?.map { it.toDouble() }?.toDoubleArray()
                        val loop = call.argument<Boolean>("loop") == true
                        val baseSpeedMps = call.argument<Number>("baseSpeedMps")?.toDouble() ?: 1.4
                        val speedMultiplier = (call.argument<Number>("speedMultiplier")?.toDouble() ?: 1.0).coerceIn(0.25, 4.0)
                        val realisticPhysics = call.argument<Boolean>("realisticPhysics") != false
                        val altitude = call.argument<Number>("altitude")?.toDouble() ?: 35.0
                        val accuracy = (call.argument<Number>("accuracy")?.toFloat() ?: 5f).coerceIn(1f, 200f)
                        val jitterMeters = (call.argument<Number>("jitterMeters")?.toFloat() ?: 0f).coerceIn(0f, 50f)
                        val isolateSideChannels = call.argument<Boolean>("isolateSideChannels") != false

                        if (lats.size < 2 || lats.size != lngs.size ||
                            !CloneLocationPolicy.isValidCoords(lats[0], lngs[0]) ||
                            (mode == "clone" && pkg.isEmpty())
                        ) {
                            result.success("error")
                        } else {
                            requestNotifPermIfNeeded()
                            val sr = if (mode == "global") {
                                if (!MockLocationService.isActive()) {
                                    startMock(lats[0], lngs[0], altitude, accuracy, jitterMeters)
                                } else {
                                    MockLocationService.update(this, lats[0], lngs[0], 0f, 0f, altitude, accuracy, jitterMeters)
                                    "ok"
                                }
                            } else {
                                "ok"
                            }
                            if (sr != "ok") {
                                result.success(sr)
                            } else {
                                if (LocationJoystickService.running) {
                                    val joySnap = LocationJoystickService.currentState()
                                    val sameTarget = joySnap["mode"] == mode &&
                                        (mode == "global" ||
                                            (joySnap["pkg"] == pkg && (joySnap["userId"] as? Number)?.toInt() == userId))
                                    if (sameTarget) {
                                        stopService(Intent(this, LocationJoystickService::class.java))
                                    }
                                }
                                val i = Intent(this, LocationRouteService::class.java)
                                    .setAction(LocationRouteService.ACTION_START)
                                    .putExtra("mode", mode)
                                    .putExtra("cloneUid", cloneUid)
                                    .putExtra("pkg", pkg)
                                    .putExtra("userId", userId)
                                    .putExtra("routeId", routeId)
                                    .putExtra("routeName", routeName)
                                    .putExtra("lats", lats)
                                    .putExtra("lngs", lngs)
                                    .putExtra("loop", loop)
                                    .putExtra("baseSpeedMps", baseSpeedMps)
                                    .putExtra("speedMultiplier", speedMultiplier)
                                    .putExtra("realisticPhysics", realisticPhysics)
                                    .putExtra("altitude", altitude)
                                    .putExtra("accuracy", accuracy)
                                    .putExtra("jitterMeters", jitterMeters)
                                    .putExtra("isolateSideChannels", isolateSideChannels)
                                if (altsRaw != null && altsRaw.size == lats.size) {
                                    i.putExtra("alts", altsRaw)
                                }
                                if (mode == "clone") {
                                    runSerializedCloneLocation(result) {
                                        val rec = CloneLocationPolicy.Record(
                                            true, lats[0], lngs[0], 0f, 0f, accuracy, altitude,
                                            System.currentTimeMillis(), jitterMeters, isolateSideChannels,
                                        )
                                        CloneLocationFile.set(filesDir, pkg, userId, rec)
                                        ContextCompat.startForegroundService(this, i)
                                        "ok"
                                    }
                                } else {
                                    ContextCompat.startForegroundService(this, i)
                                    result.success("ok")
                                }
                            }
                        }
                    }
                    "updateRoutePlayback" -> {
                        val baseSpeedMps = call.argument<Number>("baseSpeedMps")?.toDouble()
                        val speedMultiplier = call.argument<Number>("speedMultiplier")?.toDouble()
                        val loop = call.argument<Boolean>("loop")
                        val realisticPhysics = call.argument<Boolean>("realisticPhysics")
                        val seekProgress = call.argument<Number>("seekProgress")?.toDouble()
                        LocationRouteService.updatePlayback(
                            baseSpeedMps = baseSpeedMps,
                            speedMultiplier = speedMultiplier,
                            loop = loop,
                            realisticPhysics = realisticPhysics,
                            seekProgress = seekProgress,
                        )
                        result.success("ok")
                    }
                    "updateLocationParams" -> {
                        val mode = if (call.argument<String>("mode") == "global") "global" else "clone"
                        val pkg = call.argument<String>("pkg")?.trim().orEmpty()
                        val userId = (call.argument<Int>("userId") ?: 0).coerceAtLeast(0)
                        val altitude = call.argument<Number>("altitude")?.toDouble()
                        val accuracy = call.argument<Number>("accuracy")?.toFloat()
                        val jitterMeters = call.argument<Number>("jitterMeters")?.toFloat()
                        val isolateSideChannels = call.argument<Boolean>("isolateSideChannels")
                        LocationRouteService.updateParams(
                            mode = mode,
                            pkg = pkg,
                            userId = userId,
                            altitude = altitude,
                            accuracy = accuracy,
                            jitterMeters = jitterMeters,
                            isolateSideChannels = isolateSideChannels,
                        )
                        LocationJoystickService.updateParams(
                            mode = mode,
                            pkg = pkg,
                            userId = userId,
                            altitude = altitude,
                            accuracy = accuracy,
                            jitterMeters = jitterMeters,
                            isolateSideChannels = isolateSideChannels,
                        )
                        if (mode == "global") {
                            MockLocationService.updateParams(
                                this,
                                altitude = altitude,
                                accuracy = accuracy,
                                jitterMeters = jitterMeters,
                            )
                            result.success("ok")
                        } else if (pkg.isEmpty()) {
                            result.success("error")
                        } else {
                            runSerializedCloneLocation(result) {
                                val cur = CloneLocationFile.get(filesDir, pkg, userId)
                                if (cur.enabled) {
                                    val next = CloneLocationPolicy.Record(
                                        true,
                                        cur.lat,
                                        cur.lng,
                                        cur.bearing,
                                        cur.speed,
                                        accuracy?.coerceIn(1f, 200f) ?: cur.accuracy,
                                        altitude?.coerceIn(-100.0, 6000.0) ?: cur.altitude,
                                        System.currentTimeMillis(),
                                        jitterMeters?.coerceIn(0f, 50f) ?: cur.jitterMeters,
                                        isolateSideChannels ?: cur.isolateSideChannels,
                                    )
                                    CloneLocationFile.set(filesDir, pkg, userId, next)
                                }
                                "ok"
                            }
                        }
                    }
                    "getCloneLocationStats" -> {
                        val pkg = call.argument<String>("pkg")?.trim().orEmpty()
                        val userId = (call.argument<Int>("userId") ?: 0).coerceAtLeast(0)
                        if (pkg.isEmpty()) {
                            result.success(mapOf("wifiBlocked" to 0L, "cellBlocked" to 0L, "locationServed" to 0L, "updatedAtMs" to 0L))
                        } else {
                            background(result) {
                                val st = CloneLocationStatsFile.get(filesDir, pkg, userId)
                                mapOf(
                                    "wifiBlocked" to st.wifiBlocked,
                                    "cellBlocked" to st.cellBlocked,
                                    "locationServed" to st.locationServed,
                                    "updatedAtMs" to st.updatedAtMs,
                                )
                            }
                        }
                    }
                    "pauseRoutePlayback" -> {
                        if (LocationRouteService.running) {
                            startService(Intent(this, LocationRouteService::class.java).setAction(LocationRouteService.ACTION_PAUSE))
                        }
                        result.success("ok")
                    }
                    "resumeRoutePlayback" -> {
                        if (LocationRouteService.running) {
                            startService(Intent(this, LocationRouteService::class.java).setAction(LocationRouteService.ACTION_RESUME))
                        }
                        result.success("ok")
                    }
                    "stopRoutePlayback" -> {
                        stopService(Intent(this, LocationRouteService::class.java))
                        result.success("ok")
                    }
                    "getRoutePlaybackState" -> result.success(LocationRouteService.currentState())
                    "listCloneLocations" -> background(result) {
                        val all = CloneLocationFile.listAll(filesDir)
                        val out = linkedMapOf<String, Map<String, Any>>()
                        for ((k, rec) in all) {
                            out[k] = mapOf(
                                "enabled" to rec.enabled,
                                "lat" to rec.lat,
                                "lng" to rec.lng,
                                "bearing" to rec.bearing.toDouble(),
                                "speed" to rec.speed.toDouble(),
                            )
                        }
                        out
                    }
                    "openDevSettings" -> {
                        openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                        result.success(null)
                    }
                    // ---- 工作资料 ----
                    "workStatus" -> result.success(WorkProfile.status(this))
                    "provisionWork" -> provisionWork(result)
                    "repairWorkLink" -> result.success(WorkProfile.repairLink(this, this))
                    "virtualStatus" -> result.success(VirtualEngine.status())
                    "retryVirtualEngine" -> result.success(VirtualEngine.retry(this))
                    "virtualGmsStatus", "installVirtualGms" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: -1
                        val install = call.method == "installVirtualGms"
                        background(result) {
                            if (VirtualEngine.available) VirtualGms.configure(packageManager, pkg, userId, install)
                            else mapOf("r" to "unavailable")
                        }
                    }
                    "listVirtualClones" -> background(result) {
                        val restored = VirtualEngine.reconcileDiskOrphans(this)
                        val rep = VirtualEngine.listReport()
                        if (restored > 0 || (rep["apps"] as? List<*>)?.isEmpty() == true) {
                            try {
                                ToolboxCrashLog.append(
                                    this,
                                    "INFO",
                                    "listVirtualClones restored=$restored complete=${rep["complete"]} count=${(rep["apps"] as? List<*>)?.size ?: 0} err=${rep["error"] ?: "none"}",
                                )
                            } catch (_: Throwable) {
                            }
                        }
                        rep
                    }
                    "recoverableClones" -> result.success(CloneRecovery.scan(this))
                    "cloneVirtual" -> result.success(VirtualEngine.clone(call.argument<String>("pkg")!!, call.argument<Int>("userId") ?: 0))
                    "cameraSelfTest" -> {
                        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQ_CLONE_PERMS + 1)
                            result.success("Alter Ego 还没有相机权限，已弹出系统授权窗，允许后再点一次自检。")
                        } else Thread {
                            val r = try { CameraDiag.selfTest(applicationContext) } catch (t: Throwable) { "自检异常: $t" }
                            runOnUiThread { result.success(r) }
                        }.start()
                    }
                    "cameraDiagLog" -> result.success(CameraDiag.read(this))
                    "clearCameraDiag" -> { CameraDiag.clear(this); result.success(true) }
                    "launchVirtual" -> launchVirtualWithPerms(call.argument<String>("pkg")!!, call.argument<Int>("userId") ?: 0, result)
                    "launchVirtualFreeform" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val mode = call.argument<String>("mode") ?: CloneWindowLaunchPolicy.MODE_FREEFORM
                        background(result) { CloneFreeformLauncher.launchFreeform(this, pkg, userId, mode) }
                    }
                    "syncCloneNames" -> result.success(CloneNames.sync(this, call.argument<List<Map<String, Any?>>>("items") ?: emptyList()))
                    "deleteVirtual" -> {
                        val pkg = call.argument<String>("pkg")!!
                        val userId = call.argument<Int>("userId") ?: 0
                        LocationRouteService.stopForDisable(this, pkg, userId)
                        if (LocationJoystickService.running) {
                            val joySnap = LocationJoystickService.currentState()
                            if (joySnap["mode"] == "clone" &&
                                joySnap["pkg"] == pkg &&
                                (joySnap["userId"] as? Number)?.toInt() == userId
                            ) {
                                stopService(Intent(this, LocationJoystickService::class.java))
                            }
                        }
                        val deleted = VirtualEngine.delete(pkg, userId)
                        if (deleted["r"] == "ok") {
                            CloneIdentityFile.remove(filesDir, pkg, userId)
                            CloneLocationFile.remove(filesDir, pkg, userId)
                            CloneLocationStatsFile.reset(filesDir, pkg, userId)
                            ClonePrivacyFile.remove(filesDir, pkg, userId)
                            CloneEnvFile.remove(filesDir, pkg, userId)
                            CloneCompatModeFile.remove(filesDir, pkg, userId)
                            CloneCrashGuardFile.clear(filesDir, pkg, userId)
                            CloneNotificationRuleFile.removeRule(filesDir, pkg, userId)
                            CloneNotificationRuleFile.clearHistory(filesDir, pkg, userId)
                            CloneSnapshotStore.deleteAllForClone(filesDir, pkg, userId)
                            CloneNotificationCompat.cancelPosted(this, pkg, userId)
                        }
                        result.success(deleted)
                    }
                    "stopVirtual" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        background(result) { VirtualEngine.stop(pkg, userId) }
                    }
                    "listCloneSnapshots" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        background(result) { CloneSnapshotStore.list(this, pkg, userId) }
                    }
                    "createCloneSnapshot" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val appName = call.argument<String>("appName") ?: pkg
                        val customLabel = call.argument<String>("customLabel")
                        val name = call.argument<String>("name")
                        val appVersion = call.argument<String>("appVersion") ?: ""
                        background(result) {
                            CloneSnapshotStore.create(this, pkg, userId, appName, customLabel, name, appVersion)
                        }
                    }
                    "restoreCloneSnapshot" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val snapId = call.argument<String>("snapId") ?: ""
                        background(result) { CloneSnapshotStore.restore(this, pkg, userId, snapId) }
                    }
                    "renameCloneSnapshot" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val snapId = call.argument<String>("snapId") ?: ""
                        val name = call.argument<String>("name") ?: ""
                        background(result) { CloneSnapshotStore.rename(this, pkg, userId, snapId, name) }
                    }
                    "deleteCloneSnapshot" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val snapId = call.argument<String>("snapId") ?: ""
                        background(result) { CloneSnapshotStore.delete(this, pkg, userId, snapId) }
                    }
                    "getClonePrivacy" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val rec = ClonePrivacyFile.get(filesDir, pkg, userId)
                        result.success(privacyRecordToMap(rec))
                    }
                    "setClonePrivacy" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val shield = call.argument<Boolean>("clipboardShield") == true
                        val netBlocked = call.argument<Boolean>("networkBlocked") == true
                        val albumArg = call.argument<Boolean>("albumIsolation")
                        background(result) {
                            val rec = if (albumArg != null) {
                                ClonePrivacyFile.set(
                                    filesDir,
                                    pkg,
                                    userId,
                                    shield,
                                    netBlocked,
                                    albumArg,
                                    System.currentTimeMillis(),
                                )
                            } else {
                                ClonePrivacyFile.set(
                                    filesDir,
                                    pkg,
                                    userId,
                                    shield,
                                    netBlocked,
                                    System.currentTimeMillis(),
                                )
                            }
                            mapOf("r" to "ok") + privacyRecordToMap(rec)
                        }
                    }
                    "setCloneProxy" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val mode = call.argument<String>("proxyMode") ?: ClonePrivacyPolicy.PROXY_NONE
                        val host = call.argument<String>("proxyHost") ?: ""
                        val port = call.argument<Int>("proxyPort") ?: 0
                        val user = call.argument<String>("proxyUser") ?: ""
                        val pass = call.argument<String>("proxyPass") ?: ""
                        val bypass = call.argument<Boolean>("proxyBypassLan") != false
                        background(result) {
                            try {
                                val rec = ClonePrivacyFile.setProxy(
                                    filesDir,
                                    pkg,
                                    userId,
                                    mode,
                                    host,
                                    port,
                                    user,
                                    pass,
                                    bypass,
                                    System.currentTimeMillis(),
                                )
                                mapOf("r" to "ok") + privacyRecordToMap(rec)
                            } catch (e: IllegalArgumentException) {
                                mapOf("r" to "invalid", "detail" to (e.message ?: "无效代理参数"))
                            }
                        }
                    }
                    "testCloneProxy" -> {
                        val mode = call.argument<String>("proxyMode") ?: ClonePrivacyPolicy.PROXY_NONE
                        val host = call.argument<String>("proxyHost") ?: ""
                        val port = call.argument<Int>("proxyPort") ?: 0
                        background(result) { ClonePrivacyFix.testProxy(mode, host, port) }
                    }
                    "grantClipboardWindow" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val durationMs = (call.argument<Number>("durationMs")?.toLong() ?: 15_000L).coerceAtLeast(1000L)
                        background(result) {
                            val rec = ClonePrivacyFile.grantClipboardWindow(
                                filesDir,
                                pkg,
                                userId,
                                durationMs,
                                System.currentTimeMillis(),
                            )
                            mapOf("r" to "ok") + privacyRecordToMap(rec)
                        }
                    }
                    "listClonePrivacy" -> background(result) {
                        val all = ClonePrivacyFile.listAll(filesDir)
                        val out = linkedMapOf<String, Map<String, Any>>()
                        for ((k, rec) in all) {
                            out[k] = privacyRecordToMap(rec)
                        }
                        out
                    }
                    "getCloneRunningStates" -> {
                        @Suppress("UNCHECKED_CAST")
                        val raw = call.argument<List<Map<String, Any?>>>("items") ?: emptyList()
                        val clones = raw.mapNotNull { m ->
                            val pkg = m["pkg"] as? String ?: return@mapNotNull null
                            val uid = (m["userId"] as? Number)?.toInt() ?: 0
                            pkg to uid
                        }
                        background(result) { CloneProcessMonitor.runningSummary(this, clones) }
                    }
                    "getCloneRuntimeStats" -> {
                        @Suppress("UNCHECKED_CAST")
                        val raw = call.argument<List<Map<String, Any?>>>("items") ?: emptyList()
                        val clones = raw.mapNotNull { m ->
                            val pkg = m["pkg"] as? String ?: return@mapNotNull null
                            val uid = (m["userId"] as? Number)?.toInt() ?: 0
                            pkg to uid
                        }
                        background(result) { CloneProcessMonitor.statsAll(this, clones) }
                    }
                    "stopAllVirtualClones" -> {
                        @Suppress("UNCHECKED_CAST")
                        val raw = call.argument<List<Map<String, Any?>>>("items") ?: emptyList()
                        val clones = raw.mapNotNull { m ->
                            val pkg = m["pkg"] as? String ?: return@mapNotNull null
                            val uid = (m["userId"] as? Number)?.toInt() ?: 0
                            pkg to uid
                        }
                        background(result) { CloneProcessMonitor.stopAllRunning(this, clones) }
                    }
                    "lanStartSend" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val snapId = call.argument<String>("snapId")
                        val includeApk = call.argument<Boolean>("includeApk") != false
                        val appName = call.argument<String>("appName") ?: pkg
                        val customLabel = call.argument<String>("customLabel")
                        val appVersion = call.argument<String>("appVersion") ?: ""
                        background(result) {
                            CloneLanTransfer.startSend(
                                this, pkg, userId, snapId, includeApk, appName, customLabel, appVersion,
                            )
                        }
                    }
                    "lanStopSend" -> background(result) { CloneLanTransfer.stopSend() }
                    "lanSendStatus" -> result.success(CloneLanTransfer.status())
                    "lanReceive" -> {
                        val input = call.argument<String>("input") ?: ""
                        background(result) { CloneLanTransfer.receive(this, input) }
                    }
                    "cloneUiDump" -> background(result) { CloneViewBridge.dumpUiFromHost(this) }
                    "cloneUiClick" -> {
                        val text = call.argument<String>("text") ?: ""
                        val viewId = call.argument<String>("viewId") ?: ""
                        background(result) { CloneViewBridge.clickFromHost(this, text, viewId) }
                    }
                    "cloneUiType" -> {
                        val text = call.argument<String>("text") ?: ""
                        val target = call.argument<String>("target") ?: ""
                        background(result) { CloneViewBridge.typeFromHost(this, text, target) }
                    }
                    "cloneUiBack" -> background(result) { CloneViewBridge.backFromHost(this) }
                    "sandboxServerStart" -> {
                        val port = call.argument<Int>("port") ?: CloneSandboxMcpPolicy.DEFAULT_PORT
                        background(result) { CloneSandboxServer.start(this, port) }
                    }
                    "sandboxServerStop" -> background(result) { CloneSandboxServer.stop() }
                    "sandboxServerStatus" -> result.success(CloneSandboxServer.status(this))
                    "sandboxServerRotateToken" -> background(result) { CloneSandboxServer.rotateToken(this) }
                    "getAutoMacroConfig" -> {
                        background(result) {
                            val cfg = CloneAutoMacroFile.get(filesDir)
                            val stats = CloneAutoMacroStatsFile.get(filesDir)
                            autoMacroToMap(cfg, stats)
                        }
                    }
                    "setAutoMacroConfig" -> {
                        val hasSkip = call.hasArgument("autoSkipSplash")
                        val argSkip = call.argument<Boolean>("autoSkipSplash")
                        val hasLogin = call.hasArgument("autoLogin")
                        val argLogin = call.argument<Boolean>("autoLogin")
                        val hasCustom = call.hasArgument("autoClickCustom")
                        val argCustom = call.argument<Boolean>("autoClickCustom")
                        val hasText = call.hasArgument("customClickText")
                        val argText = call.argument<String>("customClickText")
                        val argDismissUpdate = call.argument<Boolean>("autoDismissUpdate")
                        val argDismissTeen = call.argument<Boolean>("autoDismissTeenMode")
                        val argDismissReview = call.argument<Boolean>("autoDismissReview")
                        val argAgreeLogin = call.argument<Boolean>("autoAgreeLogin")
                        val argSwitchPwd = call.argument<Boolean>("autoSwitchPasswordLogin")
                        val argFillTotp = call.argument<Boolean>("autoFillTotp")
                        val argOncePerDay = call.argument<Boolean>("customClickOncePerDay")
                        val argSkipHongguoAds = call.argument<Boolean>("autoSkipHongguoAds")
                        val hasExcluded = call.hasArgument("excludedCloneUids")
                        val argExcluded = call.argument<List<*>>("excludedCloneUids")?.mapNotNull { it?.toString() }
                        val argHostEnabled = call.argument<Boolean>("hostMacroEnabled")
                        val argHostScope = call.argument<String>("hostMacroScope")
                        val argHostAutoLogin = call.argument<Boolean>("hostMacroAutoLogin")
                        val hasHostPackages = call.hasArgument("hostMacroPackages")
                        val argHostPackages = call.argument<List<*>>("hostMacroPackages")?.mapNotNull { it?.toString() }
                        val hasHostExcluded = call.hasArgument("hostMacroExcludedPackages")
                        val argHostExcluded = call.argument<List<*>>("hostMacroExcludedPackages")?.mapNotNull { it?.toString() }
                        background(result) {
                            val cur = CloneAutoMacroFile.get(filesDir)
                            val curHost = cur.hostConfig
                            val nextHost = HostAutoMacroPolicy.HostConfig(
                                argHostEnabled ?: curHost.enabled,
                                argHostScope ?: curHost.scope,
                                argHostAutoLogin ?: curHost.allowAutoLogin,
                                if (hasHostPackages) (argHostPackages ?: emptyList()) else curHost.selectedPackages,
                                if (hasHostExcluded) (argHostExcluded ?: emptyList()) else curHost.excludedPackages,
                            )
                            val nextCfg = CloneAutoMacroPolicy.Config(
                                if (hasSkip) argSkip != false else cur.autoSkipSplash,
                                if (hasLogin) argLogin != false else cur.autoLogin,
                                if (hasCustom) argCustom == true else cur.autoClickCustom,
                                if (hasText) (argText ?: "") else cur.customClickText,
                                argDismissUpdate ?: cur.autoDismissUpdate,
                                argDismissTeen ?: cur.autoDismissTeenMode,
                                argDismissReview ?: cur.autoDismissReview,
                                argAgreeLogin ?: cur.autoAgreeLogin,
                                argSwitchPwd ?: cur.autoSwitchPasswordLogin,
                                argFillTotp ?: cur.autoFillTotp,
                                argOncePerDay ?: cur.customClickOncePerDay,
                                if (hasExcluded) (argExcluded ?: emptyList()) else cur.excludedCloneUids,
                                argSkipHongguoAds ?: cur.autoSkipHongguoAds,
                                System.currentTimeMillis(),
                                nextHost,
                            )
                            val saved = CloneAutoMacroFile.save(filesDir, nextCfg)
                            HostAutoMacroRunner.invalidateConfig()
                            val stats = CloneAutoMacroStatsFile.get(filesDir)
                            mapOf("r" to "ok") + autoMacroToMap(saved, stats)
                        }
                    }
                    "resetAutoMacroStats" -> {
                        background(result) {
                            val stats = CloneAutoMacroStatsFile.reset(filesDir)
                            mapOf("r" to "ok", "stats" to autoMacroStatsToMap(stats))
                        }
                    }
                    "getHostMacroDiagnostics" -> {
                        background(result) {
                            HostAutoMacroRunner.diagnosticSnapshot(this)
                        }
                    }
                    "webdavGetConfig" -> result.success(WebDavBackupClient.getConfig(this))
                    "webdavSaveConfig" -> {
                        val url = call.argument<String>("serverUrl") ?: ""
                        val user = call.argument<String>("username") ?: ""
                        val pass = call.argument<String>("password") ?: ""
                        val path = call.argument<String>("remotePath") ?: WebDavBackupPolicy.DEFAULT_REMOTE_PATH
                        background(result) { WebDavBackupClient.saveConfig(this, url, user, pass, path) }
                    }
                    "webdavTest" -> {
                        val url = call.argument<String>("serverUrl") ?: ""
                        val user = call.argument<String>("username") ?: ""
                        val pass = call.argument<String>("password") ?: ""
                        background(result) { WebDavBackupClient.testConnection(url, user, pass) }
                    }
                    "webdavUpload" -> {
                        val content = call.argument<String>("content") ?: ""
                        val passphrase = call.argument<String>("passphrase") ?: ""
                        background(result) { WebDavBackupClient.uploadEncryptedBackup(this, content, passphrase) }
                    }
                    "webdavDownload" -> {
                        val passphrase = call.argument<String>("passphrase") ?: ""
                        background(result) { WebDavBackupClient.downloadEncryptedBackup(this, passphrase) }
                    }
                    "wirelessAdbStatus" -> background(result) { WirelessAdbEngine.status(this) }
                    "wirelessAdbStartPairing" -> {
                        requestNotifPermIfNeeded()
                        WirelessAdbPairingService.start(this)
                        result.success(WirelessAdbEngine.status(this))
                    }
                    "wirelessAdbStopPairing" -> {
                        WirelessAdbPairingService.stop(this)
                        result.success(WirelessAdbEngine.status(this))
                    }
                    "wirelessAdbPair" -> {
                        val host = call.argument<String>("host")
                        val port = call.argument<Int>("port") ?: -1
                        val code = call.argument<String>("code")
                        background(result) { WirelessAdbEngine.pair(this, host, port, code) }
                    }
                    "wirelessAdbConnect" -> {
                        val host = call.argument<String>("host")
                        val port = call.argument<Int>("port") ?: -1
                        background(result) { WirelessAdbEngine.connect(this, host, port) }
                    }
                    "wirelessAdbDisconnect" -> background(result) { WirelessAdbEngine.disconnect(this) }
                    "openWirelessDebuggingSettings" -> result.success(WirelessAdbEngine.openWirelessDebuggingSettings(this))
                    "shizukuCloneStatus" -> background(result) { ShizukuCloneEngine.status(this) }
                    "shizukuCloneRequestPermission" -> {
                        val immediate = ShizukuCloneEngine.requestPermission { code ->
                            runOnUiThread { channel?.invokeMethod("shizukuClonePerm", code) }
                        }
                        result.success(immediate)
                    }
                    "shizukuCloneEnsureUser" -> background(result) { ShizukuCloneEngine.ensureCloneUser(this) }
                    "shizukuCloneListApps" -> {
                        val userId = call.argument<Int>("userId") ?: -1
                        background(result) { ShizukuCloneEngine.listUserApps(this, userId) }
                    }
                    "shizukuCloneInstall" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: -1
                        background(result) { ShizukuCloneEngine.installApp(this, pkg, userId) }
                    }
                    "shizukuCloneLaunch" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: -1
                        background(result) { ShizukuCloneEngine.launchApp(this, pkg, userId) }
                    }
                    "shizukuCloneUninstall" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: -1
                        background(result) { ShizukuCloneEngine.uninstallApp(this, pkg, userId) }
                    }
                    "syncOemCompatRules" -> {
                        val rawJson = call.argument<String>("rulesJson") ?: ""
                        background(result) {
                            val saved = OemCompatRuleFile.save(filesDir, rawJson)
                            mapOf("r" to "ok", "version" to saved.version, "families" to saved.families.size)
                        }
                    }
                    "getOemCompatRulesStatus" -> result.success(
                        mapOf("version" to OemCompatRuleFile.getVersion(filesDir)),
                    )
                    "syncAppCompatRules" -> {
                        val rawJson = call.argument<String>("rulesJson") ?: ""
                        background(result) {
                            val saved = AppCompatRuleFile.save(filesDir, rawJson)
                            mapOf("r" to "ok", "version" to saved.version, "apps" to saved.apps.size)
                        }
                    }
                    "getDeviceMeta" -> result.success(DiagnosticCollector.deviceMeta(this))
                    "collectDiagnosticPayload" -> background(result) { DiagnosticCollector.collect(this) }
                    "runLinkGate" -> launchLinkGate(
                        result = result,
                        embedUrl = call.argument<String>("embedUrl") ?: "",
                        sessionToken = call.argument<String>("sessionToken") ?: "",
                        title = call.argument<String>("title") ?: "安全验证",
                    )
                    "getCloneEnv" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val rec = CloneEnvFile.get(filesDir, pkg, userId)
                        result.success(
                            mapOf(
                                "secureScreen" to rec.secureScreen,
                                "localeTag" to rec.localeTag,
                                "timeZoneId" to rec.timeZoneId,
                                "updatedAtMs" to rec.updatedAtMs,
                            ),
                        )
                    }
                    "setCloneEnv" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val sec = call.argument<Boolean>("secureScreen") == true
                        val loc = call.argument<String>("localeTag") ?: ""
                        val tz = call.argument<String>("timeZoneId") ?: ""
                        background(result) {
                            val rec = CloneEnvFile.set(
                                filesDir,
                                pkg,
                                userId,
                                sec,
                                loc,
                                tz,
                                System.currentTimeMillis(),
                            )
                            mapOf(
                                "r" to "ok",
                                "secureScreen" to rec.secureScreen,
                                "localeTag" to rec.localeTag,
                                "timeZoneId" to rec.timeZoneId,
                                "updatedAtMs" to rec.updatedAtMs,
                            )
                        }
                    }
                    "getCloneCompatMode" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val rec = CloneCompatModeFile.getEffective(filesDir, pkg, userId)
                        val guard = CloneCrashGuardFile.get(filesDir, pkg, userId)
                        val cloudRule = AppCompatRuleFile.getRule(filesDir, pkg)
                        val hasLocalOverride = CloneCompatModeFile.hasLocalOverride(filesDir, pkg, userId)
                        result.success(
                            mapOf(
                                "compatMode" to rec.compatMode,
                                "universalBinderGuard" to rec.universalBinderGuard,
                                "skipWindowInsets" to rec.skipWindowInsets,
                                "updatedAtMs" to rec.updatedAtMs,
                                "crashCount" to guard.consecutiveCrashes,
                                "lastCrashReason" to guard.lastReason,
                                "autoRescued" to guard.autoRescued,
                                "recommendShizuku" to (guard.recommendShizuku || (cloudRule?.recommendShizuku == true)),
                                "cloudNote" to (cloudRule?.note ?: ""),
                                "fromCloudRule" to (!hasLocalOverride && cloudRule != null),
                            ),
                        )
                    }
                    "clearCloneCrashGuard" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        background(result) {
                            CloneCrashGuardFile.clear(filesDir, pkg, userId)
                            mapOf("r" to "ok")
                        }
                    }
                    "setCloneCompatMode" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val compatMode = call.argument<Boolean>("compatMode") == true
                        val universalBinderGuard = call.argument<Boolean>("universalBinderGuard") != false
                        val skipWindowInsets = call.argument<Boolean>("skipWindowInsets") == true
                        background(result) {
                            try {
                                val rec = CloneCompatModeFile.set(
                                    filesDir,
                                    pkg,
                                    userId,
                                    compatMode,
                                    universalBinderGuard,
                                    skipWindowInsets,
                                    System.currentTimeMillis(),
                                )
                                mapOf(
                                    "r" to "ok",
                                    "compatMode" to rec.compatMode,
                                    "universalBinderGuard" to rec.universalBinderGuard,
                                    "skipWindowInsets" to rec.skipWindowInsets,
                                    "updatedAtMs" to rec.updatedAtMs,
                                )
                            } catch (t: Throwable) {
                                mapOf(
                                    "r" to "error",
                                    "detail" to (t.message ?: t.javaClass.simpleName),
                                )
                            }
                        }
                    }
                    "getCloneNotificationRule" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val rule = CloneNotificationRuleFile.getRule(filesDir, pkg, userId)
                        result.success(
                            mapOf(
                                "mute" to rule.mute,
                                "redact" to rule.redact,
                                "recordHistory" to rule.recordHistory,
                                "mutedCount" to rule.mutedCount,
                                "updatedAtMs" to rule.updatedAtMs,
                            ),
                        )
                    }
                    "setCloneNotificationRule" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val mute = call.argument<Boolean>("mute") == true
                        val redact = call.argument<Boolean>("redact") == true
                        val recHist = call.argument<Boolean>("recordHistory") == true
                        background(result) {
                            val rule = CloneNotificationRuleFile.setRule(
                                filesDir,
                                pkg,
                                userId,
                                mute,
                                redact,
                                recHist,
                                System.currentTimeMillis(),
                            )
                            mapOf(
                                "r" to "ok",
                                "mute" to rule.mute,
                                "redact" to rule.redact,
                                "recordHistory" to rule.recordHistory,
                                "mutedCount" to rule.mutedCount,
                                "updatedAtMs" to rule.updatedAtMs,
                            )
                        }
                    }
                    "listCloneNotificationHistory" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: -1
                        val limit = call.argument<Int>("limit") ?: 100
                        background(result) {
                            val items = CloneNotificationRuleFile.listHistory(filesDir, pkg, userId, limit)
                            mapOf(
                                "r" to "ok",
                                "items" to items.map { h ->
                                    mapOf(
                                        "tsMs" to h.tsMs,
                                        "pkg" to h.pkg,
                                        "userId" to h.userId,
                                        "cloneName" to h.cloneName,
                                        "title" to h.title,
                                        "text" to h.text,
                                        "muted" to h.muted,
                                        "redacted" to h.redacted,
                                    )
                                },
                            )
                        }
                    }
                    "clearCloneNotificationHistory" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: -1
                        background(result) {
                            CloneNotificationRuleFile.clearHistory(filesDir, pkg, userId)
                            mapOf("r" to "ok")
                        }
                    }
                    "getCloneIdentity" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val rec = CloneIdentityFile.get(filesDir, pkg, userId)
                        result.success(mapOf("enabled" to rec.enabled, "androidId" to (rec.androidId ?: "")))
                    }
                    "setCloneIdentityEnabled" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        val enabled = call.argument<Boolean>("enabled") == true
                        background(result) {
                            val rec = CloneIdentityFile.setEnabled(filesDir, pkg, userId, enabled, java.security.SecureRandom())
                            mapOf("r" to "ok", "enabled" to rec.enabled, "androidId" to (rec.androidId ?: ""))
                        }
                    }
                    "regenerateCloneIdentity" -> {
                        val pkg = call.argument<String>("pkg") ?: ""
                        val userId = call.argument<Int>("userId") ?: 0
                        background(result) {
                            val rec = CloneIdentityFile.regenerate(filesDir, pkg, userId, java.security.SecureRandom())
                            mapOf("r" to "ok", "enabled" to rec.enabled, "androidId" to (rec.androidId ?: ""))
                        }
                    }
                    "isVirtualCloned" -> result.success(VirtualEngine.isCloned(call.argument<String>("pkg")!!))
                    "canInstallPackages" -> result.success(canInstallPackages())
                    "openUnknownAppSources" -> result.success(openUnknownAppSources())
                    "installApk" -> installApk(result, call.argument<String>("path")!!)
                    "startUpdateDownload" -> {
                        val url = call.argument<String>("url") ?: ""
                        val versionCode = (call.argument<Number>("versionCode"))?.toInt() ?: 0
                        val versionName = call.argument<String>("versionName") ?: ""
                        val size = (call.argument<Number>("size"))?.toLong() ?: -1L
                        val sha256 = call.argument<String>("sha256") ?: ""
                        val silent = call.argument<Boolean>("silent") == true
                        val cfAuto = call.argument<Boolean>("cfAuto") != false
                        val cfCustomHost = call.argument<String>("cfCustomHost") ?: ""
                        val cfThreads = (call.argument<Number>("cfThreads"))?.toInt() ?: 4
                        val snap = UpdateDownloadService.start(
                            context = this,
                            url = url,
                            versionCode = versionCode,
                            versionName = versionName,
                            size = size,
                            sha256 = sha256,
                            silent = silent,
                            cfAuto = cfAuto,
                            cfCustomHost = cfCustomHost,
                            cfThreads = cfThreads,
                        )
                        result.success(mapOf("r" to "ok", "snapshot" to snap))
                    }
                    "cancelUpdateDownload" -> {
                        val deletePart = call.argument<Boolean>("deletePart") == true
                        UpdateDownloadService.cancel(this, deletePart = deletePart)
                        result.success("ok")
                    }
                    "getUpdateDownloadStatus" -> {
                        val checkCode = (call.argument<Number>("versionCode"))?.toInt() ?: 0
                        val checkSize = (call.argument<Number>("size"))?.toLong() ?: -1L
                        val checkSha = call.argument<String>("sha256") ?: ""
                        background(result) {
                            UpdateDownloadService.latestSnapshot(this, checkCode, checkSize, checkSha)
                        }
                    }
                    "probeCfEdges" -> {
                        val url = call.argument<String>("url") ?: ""
                        val customHost = call.argument<String>("customHost")
                        background(result) {
                            val summary = CloudflareEdgeOptimizer.probeForUi(url, customHost)
                            mapOf(
                                "r" to "ok",
                                "host" to summary.host,
                                "isCloudflare" to summary.isCloudflare,
                                "rangeSupported" to summary.rangeSupported,
                                "contentLength" to summary.contentLength,
                                "error" to summary.error,
                                "edges" to summary.edges.map { e ->
                                    mapOf(
                                        "ip" to e.ip,
                                        "colo" to e.colo,
                                        "rttMs" to e.rttMs,
                                        "speedKbps" to (e.bytesPerSec / 1024L),
                                        "score" to e.score,
                                    )
                                },
                            )
                        }
                    }
                    "isWifiConnected" -> result.success(isWifiConnectedNow())
                    "isInsideWorkProfile" -> result.success(WorkProfile.dpm(this).isProfileOwnerApp(packageName))
                    "fetchUpdateManifestViaWeb" -> ManifestWebFetcher.fetch(this, call.argument<String>("url") ?: "", result)

                    "requestInteractAcrossProfiles" -> result.success(WorkProfile.requestInteract(this))
                    "openPersonalSpace" -> result.success(openPersonalSpace())
                    "openWorkProfileSettings" -> result.success(openWorkProfileSettings())
                    "wipeWorkProfile" -> wipeWorkProfile(result)
                    "listWorkApps" -> background(result) { WorkProfile.workApps(this) }
                    "listPersonalApps" -> background(result) { WorkProfile.personalApps(this) }
                    "launchWorkApp" -> result.success(WorkProfile.launch(this, call.argument<String>("pkg")!!))
                    "isInWork" -> result.success(WorkProfile.isInWork(this, call.argument<String>("pkg")!!))
                    "unpauseWork" -> result.success(unpauseWork())
                    "icons" -> {
                        val pkgs = call.argument<List<String>>("pkgs") ?: emptyList()
                        val work = call.argument<Boolean>("work") ?: false
                        val size = (call.argument<Int>("size") ?: 144).coerceIn(48, 256)
                        background(result) { pkgs.associateWith { WorkProfile.iconPng(this, it, work, size) } }
                    }
                    "cloneIntoWork" -> workOp(result, WorkOpActivity.OP_CLONE, call.argument<String>("pkg")!!, false)
                    "hideWorkApp" -> workOp(result, WorkOpActivity.OP_HIDE, call.argument<String>("pkg")!!, false)
                    "suspendWorkApp" -> workOp(result, WorkOpActivity.OP_SUSPEND, call.argument<String>("pkg")!!, call.argument<Boolean>("suspended") == true)
                    // ---- 用量 ----
                    "hasUsageAccess" -> result.success(UsageHelper.hasAccess(this))
                    "openUsageSettings" -> {
                        openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                        result.success(null)
                    }
                    "usageToday" -> background(result) {
                        UsageHelper.today(this, WorkProfile.personalApps(this).map { m -> mapOf("pkg" to m["pkg"] as String, "label" to m["label"] as String) })
                    }
                    // ---- 文件 ----
                    "saveFile" -> saveFile(
                        result,
                        call.argument<String>("name")!!,
                        call.argument<String>("content")!!,
                        call.argument<String>("mimeType"),
                    )
                    "shareFile" -> result.success(
                        shareFile(
                            call.argument<String>("name")!!,
                            call.argument<String>("content")!!,
                            call.argument<String>("mimeType"),
                        ),
                    )
                    "openFile" -> openFile(result, call.argument<List<String>>("mimeTypes"))
                    "packCloneData" -> {
                        @Suppress("UNCHECKED_CAST")
                        val raw = call.argument<List<Map<String, Any?>>>("items") ?: emptyList()
                        val items = raw.mapNotNull { m ->
                            val pkg = m["pkg"] as? String ?: return@mapNotNull null
                            CloneDataBackup.Item(
                                packageName = pkg,
                                userId = (m["userId"] as? Number)?.toInt() ?: 0,
                                customLabel = m["customLabel"] as? String,
                                appName = m["appName"] as? String ?: pkg,
                            )
                        }
                        val name = (call.argument<String>("name") ?: "alter_ego_data.aebak").replace(Regex("[^A-Za-z0-9._-]"), "_")
                        val appVer = call.argument<String>("appVersion") ?: ""
                        background(result) {
                            val dir = File(cacheDir, "backup").apply { mkdirs() }
                            val out = File(dir, name)
                            CloneDataBackup.cleanupBackupCache(this, listOf(out))
                            CloneDataBackup.pack(this, items, out, appVer)
                        }
                    }
                    "saveBinaryFile" -> saveBinaryFile(result, call.argument<String>("path")!!, call.argument<String>("name") ?: "alter_ego_data.aebak")
                    "shareBinaryFile" -> result.success(shareBinaryFile(call.argument<String>("path")!!, call.argument<String>("name") ?: "alter_ego_data.aebak"))
                    "openBinaryFile" -> openBinaryFile(result)
                    "previewCloneData" -> {
                        val path = call.argument<String>("path") ?: ""
                        background(result) { CloneDataBackup.preview(File(path)) }
                    }
                    "restoreCloneData" -> {
                        val path = call.argument<String>("path") ?: ""
                        val mode = call.argument<String>("mode") ?: "overwrite"
                        val labels = call.argument<List<String>>("existingLabels") ?: emptyList()
                        background(result) { CloneDataBackup.restore(this, File(path), mode, labels) }
                    }
                    // ---- 小组件 ----
                    "updateWidget" -> {
                        @Suppress("UNCHECKED_CAST")
                        CloneWidgetProvider.save(this, (call.argument<List<Map<String, Any?>>>("items") ?: emptyList()))
                        result.success(null)
                    }
                    else -> if (!ToolboxController.handle(this, call, result)) result.notImplemented()
                }
            } catch (e: Exception) {
                result.error("native_error", e.message, null)
            }
        }
    }

    /**
     * 高刷新率：选择与当前分辨率相同、刷新率最高的显示模式（部分 ROM 默认把第三方应用限制在 60Hz）。
     */
    private fun requestHighRefreshRate() {
        try {
            @Suppress("DEPRECATION")
            val d = if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay
            d ?: return
            val cur = d.mode
            val best = d.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                .maxByOrNull { it.refreshRate } ?: return
            if (best.modeId != window.attributes.preferredDisplayModeId) {
                window.attributes = window.attributes.also { it.preferredDisplayModeId = best.modeId }
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        if (MockLocationService.onStateChanged === mockCallback) MockLocationService.onStateChanged = null
        if (LocationJoystickService.onStateChanged === joystickCallback) LocationJoystickService.onStateChanged = null
        if (LocationRouteService.onStateChanged === routeCallback) LocationRouteService.onStateChanged = null
        if (ToolboxController.onOnlyInCloneChangedListener === toolboxScopeCallback) {
            ToolboxController.onOnlyInCloneChangedListener = null
        }
        if (WirelessAdbEngine.onStateChanged === wirelessAdbCallback) {
            WirelessAdbEngine.onStateChanged = null
        }
        Shortcuts.onPinned = null
        io.shutdown()
        cloneLocationIo.shutdown()
        pendingLaunch?.third?.success(mapOf("r" to "error", "detail" to "cancelled"))
        pendingLaunch = null
        pendingLocationResult?.success(mapOf("r" to "cancelled"))
        pendingLocationResult = null
        // 未完成的请求：返回取消，避免 Dart 端 Future 永不完成
        for (r in pending.values) r.success(null)
        pending.clear()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_CLONE_ID)?.let { channel?.invokeMethod("openClone", it) }
        handleOpenVault(intent)
        handleOpenUpdate(intent)
        handleOpenCompat(intent)
    }

    override fun onResume() {
        super.onResume()
        ToolboxController.setHostUiForeground(this, true)
        // 从系统权限页返回时，通知 Flutter 刷新悬浮窗 / 无障碍状态
        channel?.invokeMethod(
            "permPossiblyChanged",
            mapOf(
                "overlay" to OemAdapter.canDrawOverlay(this),
                "accessibility" to OemAdapter.accessibilityOn(this),
            ),
        )
        channel?.invokeMethod("toolboxScopeChanged", ToolboxController.onlyInClone(this))
        handleOpenVault(intent)
        handleOpenUpdate(intent)
        handleOpenCompat(intent)
    }

    override fun onPause() {
        ToolboxController.setHostUiForeground(this, false)
        super.onPause()
    }

    private fun handleOpenVault(intent: Intent?) {
        if (((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        if (intent?.getBooleanExtra(EXTRA_OPEN_VAULT, false) != true) return
        val pkg = intent.getStringExtra(EXTRA_VAULT_PKG).orEmpty()
        intent.removeExtra(EXTRA_OPEN_VAULT)
        intent.removeExtra(EXTRA_VAULT_PKG)
        window.decorView.post {
            channel?.invokeMethod("openVault", mapOf("pkg" to pkg))
        }
    }

    private fun handleOpenUpdate(intent: Intent?) {
        if (((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        if (intent?.getBooleanExtra(EXTRA_OPEN_UPDATE, false) != true) return
        val nonceOk = intent.getStringExtra(EXTRA_INTERNAL_NONCE) == INTERNAL_INTENT_NONCE
        val installPath = if (nonceOk) intent.getStringExtra(EXTRA_INSTALL_APK_PATH).orEmpty() else ""
        intent.removeExtra(EXTRA_OPEN_UPDATE)
        intent.removeExtra(EXTRA_INSTALL_APK_PATH)
        intent.removeExtra(EXTRA_INTERNAL_NONCE)
        window.decorView.post {
            channel?.invokeMethod("openUpdate", mapOf("installPath" to installPath))
        }
    }

    private fun isWifiConnectedNow(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (_: Exception) {
            false
        }
    }

    private fun handleOpenCompat(intent: Intent?) {
        val id = intent?.getStringExtra("open_compat") ?: return
        intent.removeExtra("open_compat")
        window.decorView.post {
            try {
                OemAdapter.openCheck(this, id)
            } catch (_: Throwable) {
            }
        }
    }

    // ---------------- 后台执行（图标渲染 / 应用列表不阻塞 UI 线程） ----------------
    private val io = java.util.concurrent.Executors.newFixedThreadPool(2)
    private val cloneLocationIo = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "ae-clone-loc-io").apply { isDaemon = true }
    }

    private fun runSerializedCloneLocation(result: MethodChannel.Result, work: () -> Any?) {
        try {
            cloneLocationIo.execute {
                val r = try {
                    Result.success(work())
                } catch (e: Exception) {
                    Result.failure(e)
                }
                runOnUiThread {
                    r.fold({ result.success(it) }, { result.error("native_error", it.message, null) })
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            runOnUiThread {
                result.error("shutdown", "activity destroyed", null)
            }
        }
    }

    private fun grantViaPrivilegedBackend(
        result: MethodChannel.Result,
        shizukuCallbackMethod: String,
        viaWirelessAdb: () -> String,
        viaShizuku: ((String) -> Unit) -> String,
    ) {
        val wirelessReady = WirelessAdbEngine.isConnected() || WirelessAdbEngine.isPaired(this)
        if (wirelessReady && !A11yKeeper.shizukuGranted()) {
            background(result) {
                val r = viaWirelessAdb()
                if (r == "ok" || !A11yKeeper.shizukuRunning()) {
                    r
                } else {
                    viaShizuku { res ->
                        runOnUiThread { channel?.invokeMethod(shizukuCallbackMethod, res) }
                    }
                }
            }
        } else {
            val r = viaShizuku { res ->
                runOnUiThread { channel?.invokeMethod(shizukuCallbackMethod, res) }
            }
            result.success(r)
        }
    }

    private fun background(result: MethodChannel.Result, work: () -> Any?) {
        try {
            io.execute {
                val r = try {
                    Result.success(work())
                } catch (e: Exception) {
                    Result.failure(e)
                }
                runOnUiThread {
                    r.fold({ result.success(it) }, { result.error("native_error", it.message, null) })
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            runOnUiThread {
                result.error("shutdown", "activity destroyed", null)
            }
        }
    }

    // ---------------- 虚拟定位 ----------------
    private fun startMock(
        lat: Double,
        lng: Double,
        altitude: Double = 35.0,
        accuracy: Float = 5f,
        jitterMeters: Float = 0f,
    ): String {
        if (!lat.isFinite() || !lng.isFinite() || Math.abs(lat) > 90 || Math.abs(lng) > 180) return "error"
        // 先同步尝试注册测试 Provider，以便立即识别“未被选为模拟位置应用”，并立即推送首帧坐标。
        try {
            MockLocationService.ensureProviders(this)
            MockLocationService.push(this, lat, lng, 0f, 0f, altitude, accuracy, jitterMeters)
        } catch (e: SecurityException) {
            return "not_mock_app"
        } catch (t: Throwable) {
            MockLocationService.lastError = t.message?.takeIf { it.isNotBlank() } ?: "测试定位通道注册失败"
            return "error"
        }
        MockLocationService.prepareStart(this, lat, lng, altitude, accuracy, jitterMeters)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val i = Intent(this, MockLocationService::class.java)
            .putExtra("lat", lat)
            .putExtra("lng", lng)
            .putExtra("altitude", altitude)
            .putExtra("accuracy", accuracy)
            .putExtra("jitterMeters", jitterMeters)
        try {
            ContextCompat.startForegroundService(this, i)
        } catch (t: Throwable) {
            MockLocationService.clearPendingStart()
            MockLocationService.lastError = t.message?.takeIf { it.isNotBlank() } ?: "无法启动前台定位服务"
            return "error"
        }
        return "ok"
    }

    private fun requestNotifPermIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun launchJoystickService(
        mode: String,
        pkg: String,
        userId: Int,
        label: String,
        lat: Double,
        lng: Double,
        altitude: Double,
        accuracy: Float,
        jitterMeters: Float,
        isolateSideChannels: Boolean,
        speedPreset: Int,
    ) {
        val i = Intent(this, LocationJoystickService::class.java)
            .setAction(LocationJoystickService.ACTION_START)
            .putExtra("mode", mode)
            .putExtra("pkg", pkg)
            .putExtra("userId", userId)
            .putExtra("label", label)
            .putExtra("lat", lat)
            .putExtra("lng", lng)
            .putExtra("altitude", altitude)
            .putExtra("accuracy", accuracy)
            .putExtra("jitterMeters", jitterMeters)
            .putExtra("isolateSideChannels", isolateSideChannels)
            .putExtra("speedPreset", speedPreset)
        ContextCompat.startForegroundService(this, i)
    }

    private fun openSettings(action: String) {
        try {
            startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    // ---------------- 工作资料 ----------------
    private val um get() = getSystemService(Context.USER_SERVICE) as UserManager

    /**
     * 'started'（结果稍后通过同一次调用返回 'ok' / 'cancelled'）不再使用：直接等待向导结果。
     * 返回 'ok' | 'cancelled' | 'exists' | 'unsupported' | 'not_allowed' | 'foreign' | 'error'
     */
    private fun provisionWork(result: MethodChannel.Result) {
        val st = WorkProfile.status(this)
        when (st["state"]) {
            "ready", "paused", "inside" -> return result.success("exists")
            "foreign" -> return result.success("foreign")
            "unsupported" -> return result.success("unsupported")
        }
        val dpm = WorkProfile.dpm(this)
        if (!dpm.isProvisioningAllowed(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)) return result.success("not_allowed")
        val i = Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE).putExtra(
            DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME,
            ComponentName(this, CloneAdminReceiver::class.java),
        )
        if (i.resolveActivity(packageManager) == null) return result.success("unsupported")
        pending.remove(REQ_PROVISION)?.success("cancelled")
        try {
            pending[REQ_PROVISION] = result
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_PROVISION)
        } catch (e: Exception) {
            pending.remove(REQ_PROVISION)
            result.success("error")
        }
    }

    private fun unpauseWork(): String {
        val u = WorkProfile.ourUser(this) ?: return "no_profile"
        if (!um.isQuietModeEnabled(u)) return "ok"
        if (Build.VERSION.SDK_INT < 28) return "unsupported"
        return try {
            um.requestQuietModeEnabled(false, u)
            "requested"
        } catch (_: Exception) {
            "error"
        }
    }

        /**
     * 在工作资料中执行操作。优先 CrossProfileApps → ProfileOpActivity（不依赖 IntentFilter），
     * 再回退旧版 WORK_OP 转发；都以系统实际状态（isInWork 等）轮询核对，不再卡在「请稍后重试」。
     */
    private fun workOp(result: MethodChannel.Result, op: String, pkg: String, flag: Boolean) {
        if (WorkProfile.ourUser(this) == null) {
            result.success("no_profile")
            return
        }
        if (op == WorkOpActivity.OP_CLONE && Build.VERSION.SDK_INT < 28) {
            result.success("unsupported")
            return
        }
        val profileOp = when (op) {
            WorkOpActivity.OP_CLONE -> ProfileOpActivity.OP_CLONE
            WorkOpActivity.OP_HIDE -> ProfileOpActivity.OP_HIDE
            WorkOpActivity.OP_SUSPEND -> ProfileOpActivity.OP_SUSPEND
            WorkOpActivity.OP_WIPE -> ProfileOpActivity.OP_WIPE
            else -> op
        }
        val apk = if (op == WorkOpActivity.OP_CLONE) WorkProfile.apkPath(this, pkg) else null
        // 1) CrossProfileApps（主路径）
        if (WorkProfile.startOpOk(this, profileOp, pkg, flag, apk)) {
            pendingWorkOp = Triple(op, pkg, flag)
            pollWorkOp(result, Triple(op, pkg, flag), 0)
            return
        }
        // 2) 旧版跨资料 IntentFilter
        val i = Intent(WorkOpActivity.ACTION).putExtra(WorkOpActivity.EXTRA_OP, op)
            .putExtra(WorkOpActivity.EXTRA_PKG, pkg).putExtra(WorkOpActivity.EXTRA_FLAG, flag)
        val req = when (op) {
            WorkOpActivity.OP_CLONE -> REQ_WORK_CLONE
            WorkOpActivity.OP_HIDE -> REQ_WORK_HIDE
            else -> REQ_WORK_SUSPEND
        }
        pending.remove(req)?.success("error")
        try {
            pendingWorkOp = Triple(op, pkg, flag)
            pending[req] = result
            @Suppress("DEPRECATION")
            startActivityForResult(i, req)
        } catch (e: ActivityNotFoundException) {
            pending.remove(req)
            // 禁止再 startMainActivity！只再试一次静默 ProfileOpActivity
            if (WorkProfile.startOpOk(this, profileOp, pkg, flag, apk)) {
                pendingWorkOp = Triple(op, pkg, flag)
                pollWorkOp(result, Triple(op, pkg, flag), 0)
            } else {
                result.success("need_setup")
            }
        } catch (e: SecurityException) {
            pending.remove(req)
            result.success("not_owner")
        }
    }

    /** 轮询工作资料实际状态；started=false 表示操作可能没发出去。 */
    private fun pollWorkOp(result: MethodChannel.Result, op: Triple<String, String, Boolean>, attempt: Int, started: Boolean = true) {
        window.decorView.postDelayed({
            if (verifyWorkOp(op)) {
                pendingWorkOp = null
                result.success("ok")
                return@postDelayed
            }
            if (attempt >= 20) { // ~10s
                pendingWorkOp = null
                result.success(
                    when {
                        !started -> "need_setup"
                        op.first == WorkOpActivity.OP_CLONE -> "rejected"
                        else -> "error"
                    },
                )
                return@postDelayed
            }
            pollWorkOp(result, op, attempt + 1, started)
        }, 500)
    }

    /** 工作资料内实例：切回个人空间的 Alter Ego（CrossProfileApps，同包名跨资料启动）。 */
    private fun openPersonalSpace(): String {
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                val cpa = getSystemService(android.content.pm.CrossProfileApps::class.java)
                val target = cpa.targetUserProfiles.firstOrNull()
                if (target != null) {
                    cpa.startMainActivity(ComponentName(this, MainActivity::class.java), target)
                    finish()
                    return "ok"
                }
            } catch (_: Exception) {
            }
        }
        finish()
        return "closed"
    }

    /** 系统“账号 / 工作资料”设置页（删除其他工作资料）。 */
    private fun openWorkProfileSettings(): String {
        for (a in listOf(Settings.ACTION_SYNC_SETTINGS, "android.settings.MANAGED_PROFILE_SETTINGS", Settings.ACTION_SETTINGS)) {
            try {
                val i = Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (i.resolveActivity(packageManager) != null) {
                    startActivity(i)
                    return a
                }
            } catch (_: Exception) {
            }
        }
        return "error"
    }

    /** 删除工作资料：由资料内的资料所有者执行 wipeData；入口不可用时打开系统设置。 */
    private fun wipeWorkProfile(result: MethodChannel.Result) {
        if (WorkProfile.ourUser(this) == null) return result.success("no_profile")
        if (WorkProfile.startOpOk(this, ProfileOpActivity.OP_WIPE)) {
            pending[REQ_WIPE] = result
            window.decorView.postDelayed({
                WorkProfile.invalidate()
                val r = pending.remove(REQ_WIPE) ?: return@postDelayed
                r.success(if (WorkProfile.ourUser(this) == null) "ok" else "pending")
            }, 3000)
            return
        }
        val i = Intent(WorkOpActivity.ACTION).putExtra(WorkOpActivity.EXTRA_OP, WorkOpActivity.OP_WIPE)
        pending.remove(REQ_WIPE)?.success("error")
        try {
            pending[REQ_WIPE] = result
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_WIPE)
        } catch (_: Exception) {
            pending.remove(REQ_WIPE)
            WorkProfile.repairLink(this, this)
            openWorkProfileSettings()
            result.success("settings")
        }
    }

    /** 部分系统的跨资料转发不回传结果：直接核对工作资料中的实际状态。 */
    private fun verifyWorkOp(op: Triple<String, String, Boolean>): Boolean = try {
        when (op.first) {
            WorkOpActivity.OP_CLONE -> WorkProfile.isInWork(this, op.second)
            WorkOpActivity.OP_HIDE -> !WorkProfile.isInWork(this, op.second)
            WorkOpActivity.OP_SUSPEND -> WorkProfile.isSuspendedInWork(this, op.second) == op.third
            else -> false
        }
    } catch (_: Exception) {
        false
    }

    // ---------------- 文件 ----------------
    private fun inferMimeType(name: String, explicit: String? = null): String {
        val raw = explicit?.trim().orEmpty()
        if (raw.isNotEmpty()) return raw
        val lower = name.lowercase(java.util.Locale.ROOT)
        return when {
            lower.endsWith(".gpx") -> "application/gpx+xml"
            lower.endsWith(".kml") -> "application/vnd.google-earth.kml+xml"
            lower.endsWith(".xml") -> "application/xml"
            else -> "application/json"
        }
    }

    private fun saveFile(result: MethodChannel.Result, name: String, content: String, mimeType: String? = null) {
        pending.remove(REQ_SAVE)?.success("cancelled")
        val resolvedMime = inferMimeType(name, mimeType)
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(resolvedMime).putExtra(Intent.EXTRA_TITLE, name)
        try {
            pendingSaveContent = content
            pending[REQ_SAVE] = result
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_SAVE)
        } catch (e: ActivityNotFoundException) {
            pending.remove(REQ_SAVE)
            pendingSaveContent = null
            result.success("error")
        }
    }

    private fun shareFile(name: String, content: String, mimeType: String? = null): String {
        val dir = File(cacheDir, "backup").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // 只保留最新一份
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val f = File(dir, safe).apply { writeText(content, Charsets.UTF_8) }
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        val resolvedMime = inferMimeType(safe, mimeType)
        val title = if (safe.endsWith(".gpx", true) || safe.endsWith(".kml", true)) "分享轨迹" else "分享备份"
        val send = Intent(Intent.ACTION_SEND).setType(resolvedMime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, safe)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        return "ok"
    }

    private fun openFile(result: MethodChannel.Result, mimeTypes: List<String>? = null) {
        pending.remove(REQ_OPEN)?.success(null)
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        val clean = mimeTypes?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        when {
            clean.contains("*/*") -> {
                // 不限制 EXTRA_MIME_TYPES，避免 Android SAF 将 .gpx / .kml 置灰
            }
            clean.isNotEmpty() -> {
                i.putExtra(Intent.EXTRA_MIME_TYPES, clean.toTypedArray())
            }
            else -> {
                i.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
            }
        }
        try {
            pending[REQ_OPEN] = result
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_OPEN)
        } catch (e: ActivityNotFoundException) {
            pending.remove(REQ_OPEN)
            result.success(null)
        }
    }


    private fun saveBinaryFile(result: MethodChannel.Result, path: String, name: String) {
        pending.remove(REQ_SAVE_BIN)?.success("cancelled")
        val src = File(path)
        if (!src.isFile) {
            result.success("error")
            return
        }
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name)
        try {
            pendingSavePath = path
            pending[REQ_SAVE_BIN] = result
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_SAVE_BIN)
        } catch (e: ActivityNotFoundException) {
            pending.remove(REQ_SAVE_BIN)
            pendingSavePath = null
            result.success("error")
        }
    }

    private fun shareBinaryFile(path: String, name: String): String {
        val src = File(path)
        if (!src.isFile) return "error"
        val dir = File(cacheDir, "backup").apply { mkdirs() }
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val f = if (src.parentFile?.canonicalPath == dir.canonicalPath) src else src.copyTo(File(dir, safe), overwrite = true)
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        val send = Intent(Intent.ACTION_SEND).setType("application/octet-stream")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, safe)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "分享分身数据备份").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        return "ok"
    }

    private fun openBinaryFile(result: MethodChannel.Result) {
        pending.remove(REQ_OPEN_BIN)?.success(null)
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/octet-stream", "application/zip", "*/*"))
        try {
            pending[REQ_OPEN_BIN] = result
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_OPEN_BIN)
        } catch (e: ActivityNotFoundException) {
            pending.remove(REQ_OPEN_BIN)
            result.success(null)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val r = pending.remove(requestCode) ?: return
        try {
            when (requestCode) {
                REQ_SAVE -> {
                    val content = pendingSaveContent
                    pendingSaveContent = null
                    val uri = data?.data
                    if (resultCode != Activity.RESULT_OK || uri == null || content == null) {
                        r.success("cancelled")
                    } else {
                        contentResolver.openOutputStream(uri, "wt")?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                            ?: throw IllegalStateException("无法写入")
                        r.success("ok")
                    }
                }
                REQ_OPEN -> {
                    val uri = data?.data
                    if (resultCode != Activity.RESULT_OK || uri == null) {
                        r.success(null)
                    } else {
                        val bytes = contentResolver.openInputStream(uri)?.use { s ->
                            val buf = ByteArray(MAX_IMPORT + 1)
                            var n = 0
                            while (n < buf.size) {
                                val k = s.read(buf, n, buf.size - n)
                                if (k < 0) break
                                n += k
                            }
                            buf.copyOf(n)
                        } ?: ByteArray(0)
                        // 超过上限时返回截断内容，Dart 端校验会判定为无效
                        r.success(String(bytes, Charsets.UTF_8))
                    }
                }
                REQ_SAVE_BIN -> {
                    val srcPath = pendingSavePath
                    pendingSavePath = null
                    val uri = data?.data
                    if (resultCode != Activity.RESULT_OK || uri == null || srcPath.isNullOrEmpty()) {
                        r.success("cancelled")
                    } else {
                        io.execute {
                            val code = try {
                                val src = File(srcPath)
                                if (!src.isFile) "error"
                                else {
                                    contentResolver.openOutputStream(uri, "w")?.use { out ->
                                        src.inputStream().use { it.copyTo(out) }
                                    } ?: throw IllegalStateException("无法写入")
                                    CloneDataBackup.deleteIfInBackupCache(this@MainActivity, src)
                                    "ok"
                                }
                            } catch (e: Exception) {
                                "error"
                            }
                            runOnUiThread { r.success(code) }
                        }
                    }
                }
                REQ_OPEN_BIN -> {
                    val uri = data?.data
                    if (resultCode != Activity.RESULT_OK || uri == null) {
                        r.success(null)
                    } else {
                        io.execute {
                            val path = try {
                                val dir = File(cacheDir, "backup").apply { mkdirs() }
                                val dest = File(dir, "import_${System.currentTimeMillis()}.aebak")
                                CloneDataBackup.cleanupBackupCache(this@MainActivity, listOf(dest))
                                contentResolver.openInputStream(uri)?.use { input ->
                                    dest.outputStream().use { input.copyTo(it) }
                                } ?: throw IllegalStateException("无法读取")
                                dest.absolutePath
                            } catch (e: Exception) {
                                null
                            }
                            runOnUiThread { r.success(path) }
                        }
                    }
                }
                REQ_PROVISION -> {
                    WorkProfile.invalidate()
                    if (resultCode == Activity.RESULT_OK) WorkProfile.rememberOwned(this)
                    r.success(if (resultCode == Activity.RESULT_OK) "ok" else "cancelled")
                }
                REQ_WIPE -> {
                    WorkProfile.invalidate()
                    r.success(if (WorkProfile.ourUser(this) == null) "ok" else "pending")
                }
                REQ_WORK_CLONE, REQ_WORK_SUSPEND, REQ_WORK_HIDE -> {
                    val op = pendingWorkOp
                    pendingWorkOp = null
                    val explicit = data?.getStringExtra(WorkOpActivity.EXTRA_RESULT)
                    // 以系统实际状态为准（安装是异步的，结果 "ok" 后再核对一次）
                    r.success(
                        when {
                            op != null && verifyWorkOp(op) -> "ok"
                            explicit != null && explicit != "ok" -> explicit
                            explicit == "ok" || resultCode == Activity.RESULT_OK -> "ok"
                            else -> "not_owner"
                        }
                    )
                }
                REQ_LINK_GATE -> {
                    val token = data?.getStringExtra(LinkGateActivity.EXTRA_GATE_TOKEN)?.trim().orEmpty()
                    val err = data?.getStringExtra(LinkGateActivity.EXTRA_ERROR)?.trim().orEmpty()
                    if (resultCode == Activity.RESULT_OK && token.isNotEmpty()) {
                        r.success(mapOf("r" to "ok", "gateToken" to token))
                    } else {
                        r.success(mapOf("r" to "cancelled", "error" to err.ifBlank { "用户取消验证" }))
                    }
                }
                else -> r.success(null)
            }
        } catch (e: Exception) {
            r.success(if (requestCode == REQ_OPEN || requestCode == REQ_OPEN_BIN) null else "error")
        }
    }


    private fun canInstallPackages(): Boolean =
        if (Build.VERSION.SDK_INT >= 26) packageManager.canRequestPackageInstalls() else true

    private fun openUnknownAppSources(): String {
        return try {
            if (Build.VERSION.SDK_INT >= 26) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:$packageName".toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                "ok"
            } else "unsupported"
        } catch (e: Exception) {
            "error:${e.message}"
        }
    }

    private fun launchLinkGate(
        result: MethodChannel.Result,
        embedUrl: String,
        sessionToken: String,
        title: String,
    ) {
        pending.remove(REQ_LINK_GATE)?.success(mapOf("r" to "cancelled", "error" to "验证已被新请求替代"))
        try {
            pending[REQ_LINK_GATE] = result
            val i = LinkGateActivity.createIntent(this, embedUrl = embedUrl, sessionToken = sessionToken, title = title)
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_LINK_GATE)
        } catch (e: Exception) {
            pending.remove(REQ_LINK_GATE)
            result.success(mapOf("r" to "error", "error" to (e.message ?: "无法启动验证页")))
        }
    }

    private fun installApk(result: MethodChannel.Result, path: String) {
        try {
            val canonical = File(path).canonicalFile
            val updatesRoot = UpdateDownloadService.updatesDir(this).canonicalFile
            if (!canonical.path.startsWith(updatesRoot.path + File.separator) ||
                !canonical.name.endsWith(".apk", ignoreCase = true)
            ) {
                result.success("invalid_path")
                return
            }
            if (!canonical.isFile) {
                result.success("missing")
                return
            }
            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                result.success("need_permission")
                return
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.files", canonical)
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
            result.success("ok")
        } catch (e: Exception) {
            result.success("error:${e.javaClass.simpleName}:${e.message}")
        }
    }


    companion object {
        private const val REQ_CLONE_PERMS = 7301
        private const val REQ_LOCATION_PERM = 4092
        const val CHANNEL = "parallel_space/native"
        const val EXTRA_CLONE_ID = "clone_id"
        const val EXTRA_OPEN_VAULT = "open_vault"
        const val EXTRA_VAULT_PKG = "vault_pkg"
        const val EXTRA_OPEN_UPDATE = "open_update"
        const val EXTRA_INSTALL_APK_PATH = "install_apk_path"
        private const val EXTRA_INTERNAL_NONCE = "internal_nonce"
        private val INTERNAL_INTENT_NONCE = java.util.UUID.randomUUID().toString()
        private const val REQ_PROVISION = 41
        private const val REQ_SAVE = 42
        private const val REQ_OPEN = 43
        private const val REQ_WORK_CLONE = 44
        private const val REQ_WORK_SUSPEND = 45
        private const val REQ_WORK_HIDE = 46
        private const val REQ_WIPE = 47
        private const val REQ_SAVE_BIN = 48
        private const val REQ_OPEN_BIN = 49
        private const val REQ_LINK_GATE = 50
        private const val MAX_IMPORT = 2 * 1024 * 1024
        const val PROGRESS_CHANNEL = "parallel_space/clone_data_progress"
        const val UPDATE_PROGRESS_CHANNEL = "parallel_space/update_download_progress"

        /** 从通知栏点回应用内更新（可选直接携带已校验 APK 路径唤起安装）。 */
        fun updateLaunchIntent(ctx: Context, installPath: String = ""): Intent =
            Intent(ctx, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = "parallelspace://update".toUri()
                putExtra(EXTRA_OPEN_UPDATE, true)
                putExtra(EXTRA_INTERNAL_NONCE, INTERNAL_INTENT_NONCE)
                if (installPath.isNotEmpty()) {
                    putExtra(EXTRA_INSTALL_APK_PATH, installPath)
                }
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
            }

        /** 快捷方式 / 小组件共用的分身深链 Intent。 */
        fun cloneLaunchIntent(ctx: Context, id: String): Intent =
            Intent(ctx, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = "parallelspace://clone/$id".toUri() // 让每个分身的 PendingIntent 互不覆盖
                putExtra(EXTRA_CLONE_ID, id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }

        /** 从工具箱打开主应用密码本页（可预填当前分身包名）。 */
        fun vaultLaunchIntent(ctx: Context, pkg: String = ""): Intent =
            Intent(ctx, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = "parallelspace://vault".toUri()
                putExtra(EXTRA_OPEN_VAULT, true)
                putExtra(EXTRA_VAULT_PKG, pkg)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
            }
    }

    // ---- 1.3.28：分身危险权限由宿主向系统真实申请 ----
    private var pendingLaunch: Triple<String, Int, MethodChannel.Result>? = null
    private var pendingLocationResult: MethodChannel.Result? = null

    private fun requestCurrentRealLocation(requestPermission: Boolean, result: MethodChannel.Result) {
        if (MockLocationHelper.hasLocationPermission(this)) {
            background(result) { MockLocationHelper.getCurrentRealLocation(this) }
            return
        }
        if (!requestPermission || pendingLocationResult != null) {
            result.success(mapOf("r" to "need_permission"))
            return
        }
        pendingLocationResult = result
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            REQ_LOCATION_PERM,
        )
    }

    private fun missingHostPerms(pkg: String): Array<String> {
        val requested = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS).requestedPermissions?.toSet()
        } catch (_: Throwable) { null } ?: try {
            top.niunaijun.blackbox.BlackBoxCore.getBPackageManager()
                .getPackageInfo(pkg, PackageManager.GET_PERMISSIONS, 0)?.requestedPermissions?.toSet()
        } catch (_: Throwable) { null } ?: setOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        return requested.filter { p ->
            p in ClonePermissionFix.REQUESTABLE &&
                (Build.VERSION.SDK_INT >= 33 || !p.startsWith("android.permission.READ_MEDIA_")) &&
                (Build.VERSION.SDK_INT < 33 || (p != Manifest.permission.READ_EXTERNAL_STORAGE && p != Manifest.permission.WRITE_EXTERNAL_STORAGE)) &&
                (Build.VERSION.SDK_INT >= 31 || !p.startsWith("android.permission.BLUETOOTH_")) &&
                ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
    }

    private fun launchVirtualWithPerms(pkg: String, userId: Int, result: MethodChannel.Result) {
        val missing = try { missingHostPerms(pkg) } catch (_: Throwable) { emptyArray() }
        if (missing.isEmpty() || pendingLaunch != null) {
            background(result) { VirtualEngine.launch(pkg, userId) }; return
        }
        pendingLaunch = Triple(pkg, userId, result)
        ActivityCompat.requestPermissions(this, missing, REQ_CLONE_PERMS)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION_PERM) {
            val res = pendingLocationResult ?: return
            pendingLocationResult = null
            if (MockLocationHelper.hasLocationPermission(this)) {
                background(res) { MockLocationHelper.getCurrentRealLocation(this) }
            } else {
                res.success(mapOf("r" to "need_permission"))
            }
            return
        }
        if (requestCode != REQ_CLONE_PERMS) return
        val p = pendingLaunch ?: return
        pendingLaunch = null
        background(p.third) { VirtualEngine.launch(p.first, p.second) }
    }

    private fun privacyRecordToMap(rec: ClonePrivacyPolicy.Record): Map<String, Any> = mapOf(
        "clipboardShield" to rec.clipboardShield,
        "networkBlocked" to rec.networkBlocked,
        "albumIsolation" to rec.albumIsolation,
        "allowClipUntilMs" to rec.allowClipboardUntilMs,
        "blockedClipCount" to rec.blockedClipCount,
        "blockedMediaCount" to rec.blockedMediaCount,
        "proxyMode" to rec.proxyMode,
        "proxyHost" to rec.proxyHost,
        "proxyPort" to rec.proxyPort,
        "proxyUser" to rec.proxyUser,
        "proxyPass" to rec.proxyPass,
        "proxyBypassLan" to rec.proxyBypassLan,
    )

    private fun autoMacroStatsToMap(stats: CloneAutoMacroStatsFile.Stats): Map<String, Any> = mapOf(
        "splashSkipped" to stats.splashSkipped,
        "popupsDismissed" to stats.popupsDismissed,
        "autoLogins" to stats.autoLogins,
        "totpFilled" to stats.totpFilled,
        "customClicked" to stats.customClicked,
        "hongguoAdsSkipped" to stats.hongguoAdsSkipped,
        "lastHitAtMs" to stats.lastHitAtMs,
    )

    private fun autoMacroToMap(
        cfg: CloneAutoMacroPolicy.Config,
        stats: CloneAutoMacroStatsFile.Stats,
    ): Map<String, Any> = mapOf(
        "autoSkipSplash" to cfg.autoSkipSplash,
        "autoLogin" to cfg.autoLogin,
        "autoClickCustom" to cfg.autoClickCustom,
        "customClickText" to cfg.customClickText,
        "autoDismissUpdate" to cfg.autoDismissUpdate,
        "autoDismissTeenMode" to cfg.autoDismissTeenMode,
        "autoDismissReview" to cfg.autoDismissReview,
        "autoAgreeLogin" to cfg.autoAgreeLogin,
        "autoSwitchPasswordLogin" to cfg.autoSwitchPasswordLogin,
        "autoFillTotp" to cfg.autoFillTotp,
        "customClickOncePerDay" to cfg.customClickOncePerDay,
        "autoSkipHongguoAds" to cfg.autoSkipHongguoAds,
        "excludedCloneUids" to cfg.excludedCloneUids.toList(),
        "hostMacroEnabled" to cfg.hostConfig.enabled,
        "hostMacroScope" to cfg.hostConfig.scope,
        "hostMacroAutoLogin" to cfg.hostConfig.allowAutoLogin,
        "hostMacroPackages" to cfg.hostConfig.selectedPackages.toList(),
        "hostMacroExcludedPackages" to cfg.hostConfig.excludedPackages.toList(),
        "updatedAtMs" to cfg.updatedAtMs,
        "stats" to autoMacroStatsToMap(stats),
    )

}
