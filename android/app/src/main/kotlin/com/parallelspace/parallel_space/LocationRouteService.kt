package com.parallelspace.parallel_space;

import android.app.Notification;
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * P2 原生前台保活路线模拟引擎。
 *
 * 相比 Dart 侧 Timer 回放，App 退后台或息屏后仍由系统前台服务以 2Hz 持续推进：
 * - 复用 [RoutePhysicsEngine] 与 Dart 相同的弯道前瞻减速、自然波动与海拔插值
 * - 分身独立模式后台串行落盘 [CloneLocationFile]；全局模式直推 [MockLocationService]
 * - 通知栏支持直接「暂停 / 继续 / 停止」
 */
class LocationRouteService : Service() {

    private data class PendingCloneWrite(
        val pkg: String,
        val userId: Int,
        val rec: CloneLocationPolicy.Record,
    )

    private val handler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ae-loc-route").apply { isDaemon = true }
    }
    private val pendingCloneWrite = AtomicReference<PendingCloneWrite?>(null)
    private val cloneWriteScheduled = AtomicBoolean(false)

    private var mode: String = "clone"
    private var cloneUid: String = ""
    private var pkg: String = ""
    private var userId: Int = 0
    private var routeId: String = ""
    private var routeName: String = "路线模拟"
    private var lats: DoubleArray = DoubleArray(0)
    private var lngs: DoubleArray = DoubleArray(0)
    private var alts: DoubleArray? = null
    private var loop: Boolean = false
    private var baseSpeedMps: Double = 1.4
    private var speedMultiplier: Double = 1.0
    private var realisticPhysics: Boolean = true
    private var totalMeters: Double = 0.0

    private var altitude: Double = 35.0
    private var accuracy: Float = 5f
    private var jitterMeters: Float = 0f
    private var isolateSideChannels: Boolean = true

    private var paused: Boolean = false
    private var traveledMeters: Double = 0.0
    private var elapsedSec: Double = 0.0
    private var curLat: Double = 0.0
    private var curLng: Double = 0.0
    private var curBearing: Float = 0f
    private var curProgress: Double = 0.0
    private var curFinished: Boolean = false
    private var curAlt: Double = 35.0
    private var curHasAlt: Boolean = false
    private var curTurnDeg: Double = 0.0
    private var curSpeedMps: Double = 0.0

    private var lastTickMs: Long = 0L
    private var lastNotifyMs: Long = 0L
    @Volatile private var destroyed = false
    @Volatile private var flushedStop = false
    @Volatile private var skipCloneFlushOnStop = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (destroyed || !running || paused) return
            if (lats.size < 2 || lats.size != lngs.size) {
                stopSelf()
                return
            }
            val now = SystemClock.elapsedRealtime()
            val dtSec = ((now - lastTickMs).coerceIn(50L, 5000L)) / 1000.0
            lastTickMs = now

            val stepSpeed = if (curFinished) {
                0.0
            } else {
                RoutePhysicsEngine.effectiveSpeedMps(
                    baseSpeedMps * speedMultiplier,
                    curTurnDeg,
                    elapsedSec,
                    realisticPhysics,
                )
            }
            traveledMeters += dtSec * stepSpeed
            elapsedSec += dtSec
            if (loop && totalMeters > 0.0) {
                traveledMeters %= totalMeters
            }

            val smp = RoutePhysicsEngine.sample(
                lats,
                lngs,
                alts,
                loop,
                baseSpeedMps * speedMultiplier,
                realisticPhysics,
                traveledMeters,
                elapsedSec,
            )
            applySample(smp)
            if (smp.finished && !loop) {
                paused = true
                curSpeedMps = 0.0
                curTurnDeg = 0.0
                pushCurrentPosition()
                emitState()
                maybeUpdateNotification(now, force = true)
                notifyTile()
                return
            }

            pushCurrentPosition()
            emitState()
            maybeUpdateNotification(now, force = false)
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        destroyed = false
        activeInstance = this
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

    private fun stopForegroundSafely() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
    }

    private fun notifyTile() {
        if (mode != "global") return
        try {
            TileService.requestListeningState(this, ComponentName(this, MockTileService::class.java))
        } catch (_: Throwable) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, null -> {
                if (activeInstance === this && running && !flushedStop) {
                    flushedStop = true
                    handler.removeCallbacks(tickRunnable)
                    running = false
                    paused = false
                    curSpeedMps = 0.0
                    curTurnDeg = 0.0
                    flushFinalStationaryPosition()
                    emitState()
                    notifyTile()
                }
                stopForegroundSafely()
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                if (running && !paused) pauseInternal()
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                if (running && paused) resumeInternal()
                return START_NOT_STICKY
            }
        }

        val inMode = if (intent.getStringExtra("mode") == "global") "global" else "clone"
        val inPkg = intent.getStringExtra("pkg")?.trim().orEmpty()
        val inUserId = intent.getIntExtra("userId", 0).coerceAtLeast(0)
        val inLats = intent.getDoubleArrayExtra("lats") ?: DoubleArray(0)
        val inLngs = intent.getDoubleArrayExtra("lngs") ?: DoubleArray(0)
        val inAlts = intent.getDoubleArrayExtra("alts")
        if (inLats.size < 2 || inLats.size != inLngs.size || (inMode == "clone" && inPkg.isEmpty())) {
            stopForegroundSafely()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        handler.removeCallbacks(tickRunnable)
        activeInstance = this
        flushedStop = false
        skipCloneFlushOnStop = false
        mode = inMode
        cloneUid = intent.getStringExtra("cloneUid")?.trim().orEmpty()
        pkg = inPkg
        userId = inUserId
        routeId = intent.getStringExtra("routeId")?.trim().orEmpty()
        routeName = intent.getStringExtra("routeName")?.trim().orEmpty().ifBlank { "路线模拟" }
        lats = inLats
        lngs = inLngs
        alts = if (inAlts != null && inAlts.size == inLats.size) inAlts else null
        loop = intent.getBooleanExtra("loop", false)
        baseSpeedMps = intent.getDoubleExtra("baseSpeedMps", 1.4).let { if (it.isFinite() && it > 0) it else 1.4 }
        speedMultiplier = intent.getDoubleExtra("speedMultiplier", 1.0).let {
            if (it.isFinite()) it.coerceIn(0.25, 4.0) else 1.0
        }
        realisticPhysics = intent.getBooleanExtra("realisticPhysics", true)
        totalMeters = RoutePhysicsEngine.totalLength(lats, lngs, loop)

        altitude = intent.getDoubleExtra("altitude", 35.0).let { if (it.isFinite()) it else 35.0 }
        accuracy = intent.getFloatExtra("accuracy", 5f).let { if (it.isFinite()) it.coerceIn(1f, 200f) else 5f }
        jitterMeters = intent.getFloatExtra("jitterMeters", 0f).let { if (it.isFinite()) it.coerceIn(0f, 50f) else 0f }
        isolateSideChannels = intent.getBooleanExtra("isolateSideChannels", true)

        traveledMeters = 0.0
        elapsedSec = 0.0
        paused = false
        val first = RoutePhysicsEngine.sample(
            lats,
            lngs,
            alts,
            loop,
            baseSpeedMps * speedMultiplier,
            realisticPhysics,
            0.0,
            0.0,
        )
        applySample(first)

        if (!startForegroundSafely()) {
            running = false
            paused = false
            curSpeedMps = 0.0
            emitState()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        running = true
        lastTickMs = SystemClock.elapsedRealtime()
        pushCurrentPosition()
        emitState()
        maybeUpdateNotification(lastTickMs, force = true)
        notifyTile()
        handler.postDelayed(tickRunnable, TICK_MS)
        return START_NOT_STICKY
    }

    private fun applySample(smp: RoutePhysicsEngine.Sample) {
        curLat = smp.lat
        curLng = smp.lng
        curBearing = smp.bearing
        curProgress = smp.progress
        curFinished = smp.finished
        curHasAlt = smp.hasAltitude
        curAlt = smp.altitude
        curTurnDeg = smp.turnAngleDeg
        curSpeedMps = if (smp.finished) 0.0 else smp.effectiveSpeedMps
    }

    private fun pauseInternal() {
        handler.removeCallbacks(tickRunnable)
        paused = true
        curSpeedMps = 0.0
        curTurnDeg = 0.0
        pushCurrentPosition()
        emitState()
        maybeUpdateNotification(SystemClock.elapsedRealtime(), force = true)
        notifyTile()
    }

    private fun resumeInternal() {
        if (curFinished && !loop) {
            traveledMeters = 0.0
            elapsedSec = 0.0
            val reset = RoutePhysicsEngine.sample(
                lats,
                lngs,
                alts,
                loop,
                baseSpeedMps * speedMultiplier,
                realisticPhysics,
                0.0,
                0.0,
            )
            applySample(reset)
        } else {
            val cur = RoutePhysicsEngine.sample(
                lats,
                lngs,
                alts,
                loop,
                baseSpeedMps * speedMultiplier,
                realisticPhysics,
                traveledMeters,
                elapsedSec,
            )
            applySample(cur)
        }
        paused = false
        lastTickMs = SystemClock.elapsedRealtime()
        pushCurrentPosition()
        emitState()
        maybeUpdateNotification(lastTickMs, force = true)
        notifyTile()
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, TICK_MS)
    }

    private fun pushCurrentPosition() {
        val pushAlt = if (curHasAlt && curAlt.isFinite()) curAlt else altitude
        val speedF = if (paused || curFinished) 0f else curSpeedMps.toFloat()
        if (mode == "global") {
            MockLocationService.update(
                this,
                curLat,
                curLng,
                curBearing,
                speedF,
                pushAlt,
                accuracy,
                jitterMeters,
            )
            return
        }
        if (pkg.isEmpty()) return
        val rec = CloneLocationPolicy.Record(
            true,
            curLat,
            curLng,
            curBearing,
            speedF,
            accuracy,
            pushAlt,
            System.currentTimeMillis(),
            jitterMeters,
            isolateSideChannels,
        )
        pendingCloneWrite.set(PendingCloneWrite(pkg, userId, rec))
        scheduleCloneWriteFlush()
    }

    private fun scheduleCloneWriteFlush() {
        if (destroyed || bgExecutor.isShutdown) return
        if (!cloneWriteScheduled.compareAndSet(false, true)) return
        val submitted = runCatching {
            bgExecutor.execute {
                try {
                    while (!destroyed) {
                        val next = pendingCloneWrite.getAndSet(null) ?: break
                        CloneLocationFile.set(filesDir, next.pkg, next.userId, next.rec)
                    }
                } catch (_: Throwable) {
                } finally {
                    cloneWriteScheduled.set(false)
                    if (pendingCloneWrite.get() != null && !destroyed && !bgExecutor.isShutdown) {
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

    private fun flushFinalStationaryPosition() {
        if (lats.size < 2) return
        val pushAlt = if (curHasAlt && curAlt.isFinite()) curAlt else altitude
        if (mode == "global") {
            if (MockLocationService.isActive()) {
                MockLocationService.update(
                    this,
                    curLat,
                    curLng,
                    curBearing,
                    0f,
                    pushAlt,
                    accuracy,
                    jitterMeters,
                )
            }
            return
        }
        if (skipCloneFlushOnStop || pkg.isEmpty()) return
        pendingCloneWrite.set(null)
        val stopPkg = pkg
        val stopUid = userId
        val stationaryRec = CloneLocationPolicy.Record(
            true,
            curLat,
            curLng,
            curBearing,
            0f,
            accuracy,
            pushAlt,
            System.currentTimeMillis(),
            jitterMeters,
            isolateSideChannels,
        )
        runCatching {
            if (!bgExecutor.isShutdown) {
                bgExecutor.execute {
                    try {
                        if (!skipCloneFlushOnStop && CloneLocationFile.get(filesDir, stopPkg, stopUid).isActive) {
                            CloneLocationFile.set(filesDir, stopPkg, stopUid, stationaryRec)
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    private fun emitState() {
        val snap = buildSnapshot()
        snapshot = snap
        onStateChanged?.invoke(snap)
    }

    private fun buildSnapshot(): Map<String, Any?> = mapOf(
        "running" to running,
        "paused" to paused,
        "finished" to curFinished,
        "mode" to mode,
        "cloneUid" to cloneUid,
        "pkg" to pkg,
        "userId" to userId,
        "routeId" to routeId,
        "routeName" to routeName,
        "lat" to curLat,
        "lng" to curLng,
        "bearing" to curBearing.toDouble(),
        "progress" to curProgress,
        "speedMps" to curSpeedMps,
        "altitude" to (if (curHasAlt && curAlt.isFinite()) curAlt else null),
        "hasAltitude" to curHasAlt,
        "turnAngleDeg" to curTurnDeg,
        "cornerSlowdown" to (!paused && !curFinished && realisticPhysics && curTurnDeg > 25.0),
        "loop" to loop,
        "realisticPhysics" to realisticPhysics,
        "totalMeters" to totalMeters,
        "baseSpeedMps" to baseSpeedMps,
        "speedMultiplier" to speedMultiplier,
    )

    private fun maybeUpdateNotification(now: Long, force: Boolean) {
        if (!force && now - lastNotifyMs < 2000L) return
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
                NotificationChannel(CHANNEL_ID, "路线模拟回放", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggleAction = if (paused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = if (paused) (if (curFinished) "重走" else "继续") else "暂停"
        val togglePi = PendingIntent.getService(
            this,
            2,
            Intent(this, LocationRouteService::class.java).setAction(toggleAction),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopPi = PendingIntent.getService(
            this,
            3,
            Intent(this, LocationRouteService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val scopeTag = if (mode == "global") "全局" else "分身"
        val pct = (curProgress * 100.0).toInt().coerceIn(0, 100)
        val kmh = curSpeedMps * 3.6
        val cornerTag = if (!paused && !curFinished && realisticPhysics && curTurnDeg > 25.0) " · 过弯减速" else ""
        val statusLine = when {
            curFinished -> "已到达终点 · 100%"
            paused -> String.format(Locale.US, "已暂停 · %d%% · %.5f, %.5f", pct, curLat, curLng)
            else -> String.format(Locale.US, "%d%% · %.1f km/h%s", pct, kmh, cornerTag)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle("路线模拟中（$scopeTag）· $routeName")
            .setContentText(statusLine)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, toggleLabel, togglePi)
            .addAction(0, "停止", stopPi)
            .build()
    }

    override fun onDestroy() {
        val isCurrent = activeInstance === this
        val wasRunning = running
        destroyed = true
        handler.removeCallbacks(tickRunnable)
        if (isCurrent) {
            activeInstance = null
            if (wasRunning && !flushedStop) {
                flushedStop = true
                curSpeedMps = 0.0
                curTurnDeg = 0.0
                flushFinalStationaryPosition()
            }
            running = false
            paused = false
            curSpeedMps = 0.0
            curTurnDeg = 0.0
            emitState()
            if (wasRunning) notifyTile()
        }
        bgExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.parallelspace.parallel_space.START_ROUTE"
        const val ACTION_PAUSE = "com.parallelspace.parallel_space.PAUSE_ROUTE"
        const val ACTION_RESUME = "com.parallelspace.parallel_space.RESUME_ROUTE"
        const val ACTION_STOP = "com.parallelspace.parallel_space.STOP_ROUTE"
        private const val CHANNEL_ID = "location_route"
        private const val NOTIFICATION_ID = 1003
        private const val TICK_MS = 500L

        @Volatile var running: Boolean = false
        @Volatile private var activeInstance: LocationRouteService? = null
        @Volatile private var snapshot: Map<String, Any?> = mapOf("running" to false)
        var onStateChanged: ((Map<String, Any?>) -> Unit)? = null

        fun currentState(): Map<String, Any?> = snapshot

        /** 关闭分身定位前同步停止路线服务并抑制停顿坐标回写，防止异步竞态重新启用分身定位。 */
        fun stopForDisable(ctx: Context, pkg: String, userId: Int) {
            val inst = activeInstance
            if (running && inst != null && inst.mode == "clone" && inst.pkg == pkg && inst.userId == userId) {
                inst.skipCloneFlushOnStop = true
                try {
                    ctx.stopService(Intent(ctx, LocationRouteService::class.java))
                } catch (_: Throwable) {
                }
            }
        }

        /** 运行中同步高阶定位参数（海拔/精度/微漂移/侧信道隔离）。 */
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

        /** 运行中热调整路线回放倍速、基础速度模式、循环开关、拟真曲线或手动跳转进度。 */
        fun updatePlayback(
            baseSpeedMps: Double? = null,
            speedMultiplier: Double? = null,
            loop: Boolean? = null,
            realisticPhysics: Boolean? = null,
            seekProgress: Double? = null,
        ) {
            val inst = activeInstance ?: return
            if (!running || inst.destroyed) return
            inst.handler.post {
                if (inst.destroyed || !running || inst.lats.size < 2) return@post
                var changed = false
                if (baseSpeedMps != null && baseSpeedMps.isFinite() && baseSpeedMps > 0.0) {
                    inst.baseSpeedMps = baseSpeedMps
                    changed = true
                }
                if (speedMultiplier != null && speedMultiplier.isFinite()) {
                    inst.speedMultiplier = speedMultiplier.coerceIn(0.25, 4.0)
                    changed = true
                }
                if (loop != null && inst.loop != loop) {
                    inst.loop = loop
                    inst.totalMeters = RoutePhysicsEngine.totalLength(inst.lats, inst.lngs, loop)
                    if (inst.loop && inst.curFinished) {
                        inst.curFinished = false
                    }
                    changed = true
                }
                if (realisticPhysics != null && inst.realisticPhysics != realisticPhysics) {
                    inst.realisticPhysics = realisticPhysics
                    changed = true
                }
                if (seekProgress != null && seekProgress.isFinite()) {
                    val p = seekProgress.coerceIn(0.0, 1.0)
                    inst.traveledMeters = RoutePhysicsEngine.distanceForProgress(inst.totalMeters, p)
                    if (p < 0.999) {
                        inst.curFinished = false
                    }
                    changed = true
                }
                if (!changed) return@post
                val smp = RoutePhysicsEngine.sample(
                    inst.lats,
                    inst.lngs,
                    inst.alts,
                    inst.loop,
                    inst.baseSpeedMps * inst.speedMultiplier,
                    inst.realisticPhysics,
                    inst.traveledMeters,
                    inst.elapsedSec,
                )
                inst.applySample(smp)
                if (smp.finished && !inst.loop) {
                    inst.paused = true
                    inst.curSpeedMps = 0.0
                    inst.curTurnDeg = 0.0
                    inst.handler.removeCallbacks(inst.tickRunnable)
                }
                inst.lastTickMs = SystemClock.elapsedRealtime()
                inst.pushCurrentPosition()
                inst.emitState()
                inst.maybeUpdateNotification(inst.lastTickMs, force = true)
            }
        }
    }
}
