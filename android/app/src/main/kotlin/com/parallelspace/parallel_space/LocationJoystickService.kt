package com.parallelspace.parallel_space

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.hypot

/**
 * 全屏悬浮定位摇杆服务。
 *
 * 支持「分身独立模式」（直写 CloneLocationFile，无需系统开发者选项）与「系统全局模式」（推送给 MockLocationService）。
 * 提供 360° 摇杆、四档速度（步行/跑步/骑行/驾车）、方向巡航锁、回原点与可收起气泡，
 * 展开/收起切换采用 removeViewImmediate + addView 重建窗口以兼容 HyperOS 触控热区刷新。
 */
class LocationJoystickService : Service() {

    private data class PendingCloneWrite(
        val pkg: String,
        val userId: Int,
        val rec: CloneLocationPolicy.Record,
    )

    private val handler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ae-loc-joystick").apply { isDaemon = true }
    }
    private val pendingCloneWrite = AtomicReference<PendingCloneWrite?>(null)
    private val cloneWriteScheduled = AtomicBoolean(false)

    private var wm: WindowManager? = null
    private var rootView: View? = null
    private var lp: WindowManager.LayoutParams? = null
    private var statusTv: TextView? = null
    private var coordTv: TextView? = null
    private var presetBtn: TextView? = null
    private var cruiseBtn: TextView? = null
    private var padView: JoystickPadView? = null

    private var mode: String = "clone"
    private var pkg: String = ""
    private var userId: Int = 0
    private var label: String = "定位摇杆"
    private var lat: Double = 0.0
    private var lng: Double = 0.0
    private var originLat: Double = 0.0
    private var originLng: Double = 0.0
    private var altitude: Double = 35.0
    private var accuracy: Float = 5f
    private var jitterMeters: Float = 0f
    private var isolateSideChannels: Boolean = true
    private var speedPreset: Int = 0
    private var currentBearing: Float = 0f
    private var currentSpeed: Float = 0f

    private var collapsed: Boolean = false
    private var cruising: Boolean = false
    private var dxNorm: Double = 0.0
    private var dyNorm: Double = 0.0
    private var lastActiveDx: Double = 0.0
    private var lastActiveDy: Double = -1.0

    private var panelX: Int = -1
    private var panelY: Int = -1
    private var bubbleX: Int = -1
    private var bubbleY: Int = -1

    private var loopRunning: Boolean = false
    private var lastTickMs: Long = 0L
    private var lastEmitMs: Long = 0L
    private var lastNotifyMs: Long = 0L
    @Volatile private var destroyed = false
    @Volatile private var skipCloneFlushOnStop = false

    private val motionTick = object : Runnable {
        override fun run() {
            if (destroyed) return
            val activeVec = activeVector()
            if (activeVec == null) {
                loopRunning = false
                if (currentSpeed > 0f) {
                    currentSpeed = 0f
                    pushCurrentPosition()
                    refreshStatusViews()
                    emitState(force = true)
                }
                return
            }
            val now = SystemClock.elapsedRealtime()
            val dtSec = ((now - lastTickMs).coerceIn(50L, 1000L)) / 1000.0
            lastTickMs = now

            val res = JoystickMotionPolicy.step(
                lat,
                lng,
                currentBearing,
                activeVec.first,
                activeVec.second,
                JoystickMotionPolicy.speedForPreset(speedPreset),
                dtSec,
            )
            lat = res.lat
            lng = res.lng
            currentBearing = res.bearing
            currentSpeed = res.speed

            pushCurrentPosition()
            refreshStatusViews()
            emitState(force = false)
            maybeUpdateNotification(now)

            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        destroyed = false
        activeInstance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    private fun startForegroundSafely(): Boolean {
        return try {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
            true
        } catch (_: Throwable) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), 0)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) {
            stopForegroundSafely()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val inMode = if (intent.getStringExtra("mode") == "global") "global" else "clone"
        val inPkg = intent.getStringExtra("pkg")?.trim().orEmpty()
        val inUserId = intent.getIntExtra("userId", 0).coerceAtLeast(0)
        val inLat = intent.getDoubleExtra("lat", Double.NaN)
        val inLng = intent.getDoubleExtra("lng", Double.NaN)
        if (!CloneLocationPolicy.isValidCoords(inLat, inLng) || (inMode == "clone" && inPkg.isEmpty())) {
            stopForegroundSafely()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        activeInstance = this
        skipCloneFlushOnStop = false
        mode = inMode
        pkg = inPkg
        userId = inUserId
        label = intent.getStringExtra("label")?.trim().orEmpty().ifBlank {
            if (mode == "global") "系统全局" else inPkg
        }
        lat = inLat
        lng = inLng
        originLat = inLat
        originLng = inLng
        altitude = intent.getDoubleExtra("altitude", 35.0).let { if (it.isFinite()) it else 35.0 }
        accuracy = intent.getFloatExtra("accuracy", 5f).let { if (it.isFinite()) it.coerceIn(1f, 200f) else 5f }
        jitterMeters = intent.getFloatExtra("jitterMeters", 0f).let { if (it.isFinite()) it.coerceIn(0f, 50f) else 0f }
        isolateSideChannels = intent.getBooleanExtra("isolateSideChannels", true)
        speedPreset = JoystickMotionPolicy.normalizePreset(intent.getIntExtra("speedPreset", 0))
        currentBearing = 0f
        currentSpeed = 0f
        cruising = false
        collapsed = false
        dxNorm = 0.0
        dyNorm = 0.0
        lastActiveDx = 0.0
        lastActiveDy = -1.0
        stopMotionLoop()

        if (!startForegroundSafely()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (!renderOverlay()) {
            running = false
            emitState(force = true)
            stopForegroundSafely()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        running = true
        pushCurrentPosition()
        emitState(force = true)
        return START_NOT_STICKY
    }

    private fun stopForegroundSafely() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        val wasRunning = running
        val hadSpeed = currentSpeed > 0.05f
        val stopMode = mode
        val stopPkg = pkg
        val stopUserId = userId
        val stopLat = lat
        val stopLng = lng
        val stopBearing = currentBearing
        val stopAlt = altitude
        val stopAcc = accuracy
        val stopJit = jitterMeters
        val stopIso = isolateSideChannels
        pendingCloneWrite.set(null)
        if (wasRunning && hadSpeed) {
            currentSpeed = 0f
            if (stopMode == "global" && MockLocationService.isActive()) {
                MockLocationService.update(
                    this,
                    stopLat,
                    stopLng,
                    stopBearing,
                    0f,
                    stopAlt,
                    stopAcc,
                    stopJit,
                )
            } else if (stopMode == "clone" && !skipCloneFlushOnStop && stopPkg.isNotEmpty() && !bgExecutor.isShutdown) {
                val stationaryRec = CloneLocationPolicy.Record(
                    true,
                    stopLat,
                    stopLng,
                    stopBearing,
                    0f,
                    stopAcc,
                    stopAlt,
                    System.currentTimeMillis(),
                    stopJit,
                    stopIso,
                )
                runCatching {
                    bgExecutor.execute {
                        try {
                            if (!skipCloneFlushOnStop && CloneLocationFile.get(filesDir, stopPkg, stopUserId).isActive) {
                                CloneLocationFile.set(filesDir, stopPkg, stopUserId, stationaryRec)
                            }
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        }
        destroyed = true
        if (activeInstance === this) {
            activeInstance = null
        }
        stopMotionLoop()
        removeOverlayView()
        running = false
        cruising = false
        currentSpeed = 0f
        collapsed = false
        emitState(force = true)
        bgExecutor.shutdown()
        super.onDestroy()
    }

    private fun activeVector(): Pair<Double, Double>? {
        val mag = hypot(dxNorm, dyNorm)
        if (mag >= JoystickMotionPolicy.DEADZONE) {
            return dxNorm to dyNorm
        }
        if (cruising) {
            val cm = hypot(lastActiveDx, lastActiveDy)
            if (cm >= JoystickMotionPolicy.DEADZONE) {
                return lastActiveDx to lastActiveDy
            }
            return 0.0 to -1.0
        }
        return null
    }

    private fun ensureMotionLoop() {
        if (loopRunning || destroyed) return
        loopRunning = true
        lastTickMs = SystemClock.elapsedRealtime()
        handler.removeCallbacks(motionTick)
        handler.postDelayed(motionTick, TICK_MS)
    }

    private fun stopMotionLoop() {
        loopRunning = false
        handler.removeCallbacks(motionTick)
    }

    private fun pushCurrentPosition() {
        if (mode == "global") {
            MockLocationService.update(
                this,
                lat,
                lng,
                currentBearing,
                currentSpeed,
                altitude,
                accuracy,
                jitterMeters,
            )
            return
        }
        if (pkg.isEmpty()) return
        val rec = CloneLocationPolicy.Record(
            true,
            lat,
            lng,
            currentBearing,
            currentSpeed,
            accuracy,
            altitude,
            System.currentTimeMillis(),
            jitterMeters,
            isolateSideChannels,
        )
        pendingCloneWrite.set(PendingCloneWrite(pkg, userId, rec))
        scheduleCloneWriteFlush()
    }

    private fun scheduleCloneWriteFlush() {
        if (destroyed || skipCloneFlushOnStop || bgExecutor.isShutdown) return
        if (!cloneWriteScheduled.compareAndSet(false, true)) return
        val submitted = runCatching {
            bgExecutor.execute {
                try {
                    while (!destroyed && !skipCloneFlushOnStop) {
                        val next = pendingCloneWrite.getAndSet(null) ?: break
                        if (CloneLocationFile.get(filesDir, next.pkg, next.userId).isActive) {
                            CloneLocationFile.set(filesDir, next.pkg, next.userId, next.rec)
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    cloneWriteScheduled.set(false)
                    if (pendingCloneWrite.get() != null && !destroyed && !skipCloneFlushOnStop && !bgExecutor.isShutdown) {
                        scheduleCloneWriteFlush()
                    }
                }
            }
            true
        }.getOrDefault(false)
        if (!submitted) {
            cloneWriteScheduled.set(false)
        }
    }

    private fun emitState(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastEmitMs < EMIT_THROTTLE_MS) {
            updateStaticSnapshot()
            return
        }
        lastEmitMs = now
        val snap = buildSnapshot()
        snapshot = snap
        onStateChanged?.invoke(snap)
    }

    private fun updateStaticSnapshot() {
        snapshot = buildSnapshot()
    }

    private fun buildSnapshot(): Map<String, Any?> = mapOf(
        "running" to running,
        "mode" to mode,
        "pkg" to pkg,
        "userId" to userId,
        "label" to label,
        "lat" to lat,
        "lng" to lng,
        "bearing" to currentBearing.toDouble(),
        "speed" to currentSpeed.toDouble(),
        "cruising" to cruising,
        "speedPreset" to speedPreset,
        "collapsed" to collapsed,
    )

    private fun maybeUpdateNotification(now: Long, force: Boolean = false) {
        if (!force && now - lastNotifyMs < 5000L) return
        lastNotifyMs = now
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID, buildNotification())
        } catch (_: Throwable) {
        }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "悬浮定位摇杆", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, LocationJoystickService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val modeTag = if (mode == "global") "全局" else "分身"
        val presetLabel = JoystickMotionPolicy.labelForPreset(speedPreset)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("悬浮定位摇杆运行中（$modeTag）")
            .setContentText(String.format(Locale.US, "%s · %s · %.5f, %.5f", label, presetLabel, lat, lng))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .build()
    }

    // ---------------- 悬浮窗口渲染 ----------------

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    private fun removeOverlayView() {
        val v = rootView ?: return
        rootView = null
        statusTv = null
        coordTv = null
        presetBtn = null
        cruiseBtn = null
        padView = null
        try {
            wm?.removeViewImmediate(v)
        } catch (_: Throwable) {
            try {
                wm?.removeView(v)
            } catch (_: Throwable) {
            }
        }
    }

    private fun renderOverlay(): Boolean {
        val manager = wm ?: return false
        removeOverlayView()

        val dm = resources.displayMetrics
        val view: View
        val w: Int
        val h: Int
        if (collapsed) {
            val size = dp(50f)
            w = size
            h = size
            if (bubbleX < 0 || bubbleY < 0) {
                bubbleX = (dm.widthPixels - size - dp(16f)).coerceAtLeast(0)
                bubbleY = (dm.heightPixels * 0.42f).toInt().coerceIn(dp(48f), (dm.heightPixels - size - dp(48f)).coerceAtLeast(dp(48f)))
            }
            view = buildCollapsedBubble(size)
        } else {
            w = dp(176f)
            h = ViewGroup.LayoutParams.WRAP_CONTENT
            if (panelX < 0 || panelY < 0) {
                panelX = (dm.widthPixels - w - dp(14f)).coerceAtLeast(0)
                panelY = (dm.heightPixels * 0.36f).toInt().coerceIn(dp(48f), (dm.heightPixels - dp(290f)).coerceAtLeast(dp(48f)))
            }
            view = buildExpandedPanel()
        }

        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            w,
            h,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (collapsed) bubbleX else panelX
            y = if (collapsed) bubbleY else panelY
        }

        lp = params
        rootView = view
        return try {
            manager.addView(view, params)
            true
        } catch (_: Throwable) {
            rootView = null
            statusTv = null
            coordTv = null
            presetBtn = null
            cruiseBtn = null
            padView = null
            false
        }
    }

    private fun toggleCollapsed(toCollapsed: Boolean) {
        if (collapsed == toCollapsed) return
        collapsed = toCollapsed
        if (!renderOverlay()) {
            running = false
            cruising = false
            currentSpeed = 0f
            emitState(force = true)
            stopForegroundSafely()
            stopSelf()
            return
        }
        emitState(force = true)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildCollapsedBubble(sizePx: Int): View {
        val bubble = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(sizePx, sizePx)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E6161B26"))
                setStroke(dp(1.5f), Color.parseColor(if (cruising) "#38BDF8" else "#60A5FA"))
            }
            elevation = dp(6f).toFloat()
        }
        val icon = TextView(this).apply {
            text = "摇杆"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        bubble.addView(icon)
        attachDrag(bubble, isBubble = true) {
            toggleCollapsed(false)
        }
        return bubble
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildExpandedPanel(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f), dp(8f), dp(10f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(18f).toFloat()
                setColor(Color.parseColor("#E6161B26"))
                setStroke(dp(1f), Color.parseColor("#33FFFFFF"))
            }
            elevation = dp(8f).toFloat()
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), 0, 0, dp(6f))
        }
        val titleTv = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val minBtn = makeHeaderIcon("—") { toggleCollapsed(true) }
        val closeBtn = makeHeaderIcon("×") { stopSelf() }
        header.addView(titleTv)
        header.addView(minBtn)
        header.addView(closeBtn)
        attachDrag(header, isBubble = false, onTap = null)
        root.addView(header)

        val padSize = dp(124f)
        val pad = JoystickPadView(this).apply {
            layoutParams = LinearLayout.LayoutParams(padSize, padSize).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        padView = pad
        root.addView(pad)

        val status = TextView(this).apply {
            setTextColor(Color.parseColor("#93C5FD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6f), 0, dp(1f))
        }
        statusTv = status
        root.addView(status)

        val coords = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 1
            setPadding(0, 0, 0, dp(8f))
        }
        coordTv = coords
        root.addView(coords)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val pBtn = makeActionChip(JoystickMotionPolicy.labelForPreset(speedPreset), active = false) {
            speedPreset = (speedPreset + 1) % JoystickMotionPolicy.presetCount()
            refreshControlPills()
            emitState(force = true)
            maybeUpdateNotification(SystemClock.elapsedRealtime(), force = true)
        }
        val cBtn = makeActionChip("巡航", active = cruising) {
            cruising = !cruising
            if (cruising) {
                val mag = hypot(dxNorm, dyNorm)
                if (mag >= JoystickMotionPolicy.DEADZONE) {
                    lastActiveDx = dxNorm
                    lastActiveDy = dyNorm
                }
                ensureMotionLoop()
            } else if (hypot(dxNorm, dyNorm) < JoystickMotionPolicy.DEADZONE) {
                stopMotionLoop()
                currentSpeed = 0f
                pushCurrentPosition()
            }
            padView?.invalidate()
            refreshControlPills()
            refreshStatusViews()
            emitState(force = true)
        }
        val rBtn = makeActionChip("原点", active = false) {
            cruising = false
            dxNorm = 0.0
            dyNorm = 0.0
            stopMotionLoop()
            lat = originLat
            lng = originLng
            currentSpeed = 0f
            currentBearing = 0f
            pushCurrentPosition()
            padView?.invalidate()
            refreshControlPills()
            refreshStatusViews()
            emitState(force = true)
        }
        presetBtn = pBtn
        cruiseBtn = cBtn

        btnRow.addView(pBtn, chipParams(marginEndDp = 4f))
        btnRow.addView(cBtn, chipParams(marginEndDp = 4f))
        btnRow.addView(rBtn, chipParams(marginEndDp = 0f))
        root.addView(btnRow)

        refreshStatusViews()
        refreshControlPills()
        return root
    }

    private fun chipParams(marginEndDp: Float): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(marginEndDp)
        }

    private fun makeHeaderIcon(symbol: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = symbol
        setTextColor(Color.parseColor("#CBD5E1"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
        setOnClickListener { onClick() }
    }

    private fun makeActionChip(labelText: String, active: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = labelText
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
            background = pillDrawable(active)
            setOnClickListener { onClick() }
        }

    private fun pillDrawable(active: Boolean): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(10f).toFloat()
        setColor(Color.parseColor(if (active) "#CC2563EB" else "#26FFFFFF"))
        setStroke(dp(1f), Color.parseColor(if (active) "#93C5FD" else "#1FFFFFFF"))
    }

    private fun refreshControlPills() {
        presetBtn?.text = JoystickMotionPolicy.labelForPreset(speedPreset)
        cruiseBtn?.background = pillDrawable(cruising)
    }

    private fun refreshStatusViews() {
        val statusText = if (currentSpeed > 0.05f) {
            val tag = if (cruising) "巡航" else "移动"
            String.format(Locale.US, "%s %.1fm/s · %.0f°", tag, currentSpeed, currentBearing)
        } else if (cruising) {
            "巡航待命"
        } else {
            val scopeTag = if (mode == "global") "全局" else "分身"
            "$scopeTag · 静止"
        }
        statusTv?.text = statusText
        coordTv?.text = String.format(Locale.US, "%.5f, %.5f", lat, lng)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(target: View, isBubble: Boolean, onTap: (() -> Unit)?) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var startRawX = 0f
        var startRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        target.setOnTouchListener { _, ev ->
            val params = lp ?: return@setOnTouchListener false
            val rv = rootView ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = ev.rawX
                    startRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - startRawX).toInt()
                    val dy = (ev.rawY - startRawY).toInt()
                    if (!moved && (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop)) {
                        moved = true
                    }
                    if (moved) {
                        val dm = resources.displayMetrics
                        val vw = rv.width.takeIf { it > 0 } ?: dp(if (isBubble) 50f else 176f)
                        val vh = rv.height.takeIf { it > 0 } ?: dp(if (isBubble) 50f else 240f)
                        val nx = (startX + dx).coerceIn(0, (dm.widthPixels - vw).coerceAtLeast(0))
                        val ny = (startY + dy).coerceIn(0, (dm.heightPixels - vh).coerceAtLeast(0))
                        params.x = nx
                        params.y = ny
                        if (isBubble) {
                            bubbleX = nx
                            bubbleY = ny
                        } else {
                            panelX = nx
                            panelY = ny
                        }
                        try {
                            wm?.updateViewLayout(rv, params)
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!moved && ev.actionMasked == MotionEvent.ACTION_UP) {
                        onTap?.invoke()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private inner class JoystickPadView(ctx: Context) : View(ctx) {
        private val ringFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1FFFFFFF")
            style = Paint.Style.FILL
        }
        private val ringStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#59FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = dp(1.5f).toFloat()
        }
        private val deadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#26FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = dp(1f).toFloat()
        }
        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#22FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = dp(1f).toFloat()
        }
        private val vectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF60A5FA")
            style = Paint.Style.STROKE
            strokeWidth = dp(2.5f).toFloat()
            strokeCap = Paint.Cap.ROUND
        }
        private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF3B82F6")
            style = Paint.Style.FILL
        }
        private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = dp(2f).toFloat()
        }
        private val dirPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#99E2E8F0")
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9.5f, resources.displayMetrics)
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width * 0.5f
            val cy = height * 0.5f
            val thumbR = dp(16f).toFloat()
            val outerR = (minOf(width, height) * 0.5f) - dp(4f)
            val travelR = (outerR - thumbR * 0.65f).coerceAtLeast(dp(20f).toFloat())

            ringStrokePaint.color = Color.parseColor(if (cruising) "#FF38BDF8" else "#59FFFFFF")
            canvas.drawCircle(cx, cy, outerR, ringFillPaint)
            canvas.drawCircle(cx, cy, outerR, ringStrokePaint)
            canvas.drawCircle(cx, cy, travelR * JoystickMotionPolicy.DEADZONE.toFloat(), deadPaint)
            canvas.drawLine(cx - outerR * 0.72f, cy, cx + outerR * 0.72f, cy, crossPaint)
            canvas.drawLine(cx, cy - outerR * 0.72f, cx, cy + outerR * 0.72f, crossPaint)

            val padLabelOffset = outerR - dp(9f)
            val fm = dirPaint.fontMetrics
            val midY = -(fm.ascent + fm.descent) * 0.5f
            canvas.drawText("N", cx, cy - padLabelOffset + midY, dirPaint)
            canvas.drawText("S", cx, cy + padLabelOffset + midY, dirPaint)
            canvas.drawText("W", cx - padLabelOffset, cy + midY, dirPaint)
            canvas.drawText("E", cx + padLabelOffset, cy + midY, dirPaint)

            val vec = activeVector()
            val dispX = vec?.first ?: dxNorm
            val dispY = vec?.second ?: dyNorm
            val tx = cx + (dispX * travelR).toFloat()
            val ty = cy + (dispY * travelR).toFloat()

            if (hypot(dispX, dispY) >= JoystickMotionPolicy.DEADZONE) {
                canvas.drawLine(cx, cy, tx, ty, vectorPaint)
            }
            canvas.drawCircle(tx, ty, thumbR, thumbFillPaint)
            canvas.drawCircle(tx, ty, thumbR, thumbStrokePaint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val cx = width * 0.5f
            val cy = height * 0.5f
            val thumbR = dp(16f).toFloat()
            val outerR = (minOf(width, height) * 0.5f) - dp(4f)
            val travelR = (outerR - thumbR * 0.65f).coerceAtLeast(dp(20f).toFloat())

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    var nx = ((event.x - cx) / travelR).toDouble()
                    var ny = ((event.y - cy) / travelR).toDouble()
                    val mag = hypot(nx, ny)
                    if (mag > 1.0) {
                        nx /= mag
                        ny /= mag
                    }
                    dxNorm = nx
                    dyNorm = ny
                    if (hypot(nx, ny) >= JoystickMotionPolicy.DEADZONE) {
                        lastActiveDx = nx
                        lastActiveDy = ny
                        ensureMotionLoop()
                    } else if (!cruising) {
                        stopMotionLoop()
                        if (currentSpeed > 0f) {
                            currentSpeed = 0f
                            pushCurrentPosition()
                            refreshStatusViews()
                            emitState(force = true)
                        }
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dxNorm = 0.0
                    dyNorm = 0.0
                    if (!cruising) {
                        stopMotionLoop()
                        currentSpeed = 0f
                        pushCurrentPosition()
                        refreshStatusViews()
                        emitState(force = true)
                    }
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    companion object {
        const val ACTION_START = "com.parallelspace.parallel_space.START_JOYSTICK"
        const val ACTION_STOP = "com.parallelspace.parallel_space.STOP_JOYSTICK"
        private const val CHANNEL_ID = "location_joystick"
        private const val NOTIFICATION_ID = 1002
        private const val TICK_MS = 200L
        private const val EMIT_THROTTLE_MS = 500L

        @Volatile var running: Boolean = false
        @Volatile private var activeInstance: LocationJoystickService? = null
        @Volatile private var snapshot: Map<String, Any?> = mapOf("running" to false)
        var onStateChanged: ((Map<String, Any?>) -> Unit)? = null

        fun currentState(): Map<String, Any?> = snapshot

        /** 关闭分身定位前同步停止悬浮摇杆并抑制异步写盘队列，防止后台队列把分身定位重新启用。 */
        fun stopForDisable(ctx: Context, pkg: String, userId: Int) {
            val inst = activeInstance
            if (running && inst != null && inst.mode == "clone" && inst.pkg == pkg && inst.userId == userId) {
                inst.skipCloneFlushOnStop = true
                inst.pendingCloneWrite.set(null)
                try {
                    ctx.stopService(Intent(ctx, LocationJoystickService::class.java))
                } catch (_: Throwable) {
                }
            }
        }

        /** 运行中热更新位置与可选高级参数（地图移动标点时同步摇杆坐标与原点，不回推定位避免乒乓回环）。 */
        fun updatePosition(
            mode: String,
            pkg: String = "",
            userId: Int = 0,
            lat: Double,
            lng: Double,
            altitude: Double? = null,
            accuracy: Float? = null,
            jitterMeters: Float? = null,
            isolateSideChannels: Boolean? = null,
        ) {
            if (!CloneLocationPolicy.isValidCoords(lat, lng)) return
            val inst = activeInstance ?: return
            if (!running || inst.destroyed) return
            inst.handler.post {
                if (inst.destroyed || !running) return@post
                if (inst.mode != mode) return@post
                if (mode == "clone" && (inst.pkg != pkg || inst.userId != userId)) return@post
                inst.lat = lat
                inst.lng = lng
                inst.originLat = lat
                inst.originLng = lng
                if (altitude != null && altitude.isFinite()) {
                    inst.altitude = altitude.coerceIn(-100.0, 6000.0)
                }
                if (accuracy != null && accuracy.isFinite()) {
                    inst.accuracy = accuracy.coerceIn(1f, 200f)
                }
                if (jitterMeters != null && jitterMeters.isFinite()) {
                    inst.jitterMeters = jitterMeters.coerceIn(0f, 50f)
                }
                if (isolateSideChannels != null) {
                    inst.isolateSideChannels = isolateSideChannels
                }
                inst.refreshStatusViews()
                inst.emitState(force = true)
                inst.maybeUpdateNotification(SystemClock.elapsedRealtime(), force = true)
            }
        }

        /** 运行中热更新高级定位参数，防止摇杆下一次推送覆盖界面刚调整的参数。 */
        fun updateParams(
            mode: String,
            pkg: String = "",
            userId: Int = 0,
            altitude: Double? = null,
            accuracy: Float? = null,
            jitterMeters: Float? = null,
            isolateSideChannels: Boolean? = null,
        ) {
            val inst = activeInstance ?: return
            if (!running || inst.destroyed) return
            inst.handler.post {
                if (inst.destroyed || !running) return@post
                if (inst.mode != mode) return@post
                if (mode == "clone" && (inst.pkg != pkg || inst.userId != userId)) return@post
                var changed = false
                if (altitude != null && altitude.isFinite()) {
                    inst.altitude = altitude.coerceIn(-100.0, 6000.0)
                    changed = true
                }
                if (accuracy != null && accuracy.isFinite()) {
                    inst.accuracy = accuracy.coerceIn(1f, 200f)
                    changed = true
                }
                if (jitterMeters != null && jitterMeters.isFinite()) {
                    inst.jitterMeters = jitterMeters.coerceIn(0f, 50f)
                    changed = true
                }
                if (isolateSideChannels != null) {
                    inst.isolateSideChannels = isolateSideChannels
                    changed = true
                }
                if (changed) {
                    inst.pushCurrentPosition()
                }
            }
        }
    }
}
