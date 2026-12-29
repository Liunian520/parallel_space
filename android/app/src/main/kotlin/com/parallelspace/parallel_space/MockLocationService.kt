package com.parallelspace.parallel_space

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.edit

/**
 * 前台服务：周期性向 GPS / Network 测试 Provider 推送模拟坐标（系统级生效）。
 * 所有状态只在主线程读写（Handler 主 Looper + 生命周期回调），避免竞态。
 */
class MockLocationService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var lat = 0.0
    private var lng = 0.0
    private var bearing = 0f
    private var speed = 0f
    private var altitude = 35.0
    private var accuracy = 5f
    private var jitterMeters = 0f
    private var lastNotify = 0L
    private val notifyRunnable = Runnable {
        lastNotify = SystemClock.elapsedRealtime()
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            try {
                push(this@MockLocationService, lat, lng, bearing, speed, altitude, accuracy, jitterMeters)
            } catch (_: SecurityException) {
                // 用户在开发者选项中取消了“模拟位置应用”
                lastError = "模拟位置权限已失效"
                stopSelf()
                return
            } catch (_: Throwable) {
                // Provider 被其他应用移除或发生异常：尝试重新注册
                try {
                    ensureProviders(this@MockLocationService)
                } catch (_: Throwable) {
                    stopSelf()
                    return
                }
            }
            handler.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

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
        if (intent?.action == ACTION_STOP) {
            startingUntilElapsedMs = 0L
            pendingTarget = null
            startForegroundSafely()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = pendingTarget
        pendingTarget = null
        if (pending != null) {
            lat = pending.lat
            lng = pending.lng
            bearing = pending.bearing
            speed = pending.speed
            altitude = pending.altitude?.takeIf { it.isFinite() }
                ?: if (intent != null && intent.hasExtra("altitude")) {
                    intent.getDoubleExtra("altitude", 35.0)
                } else {
                    java.lang.Double.longBitsToDouble(prefs.getLong("alt", java.lang.Double.doubleToRawLongBits(35.0)))
                }
            accuracy = pending.accuracy?.takeIf { it.isFinite() }?.coerceIn(1f, 200f)
                ?: if (intent != null && intent.hasExtra("accuracy")) {
                    intent.getFloatExtra("accuracy", 5f)
                } else {
                    prefs.getFloat("acc", 5f)
                }
            jitterMeters = pending.jitterMeters?.takeIf { it.isFinite() }?.coerceIn(0f, 50f)
                ?: if (intent != null && intent.hasExtra("jitterMeters")) {
                    intent.getFloatExtra("jitterMeters", 0f)
                } else {
                    prefs.getFloat("jit", 0f)
                }
        } else if (intent != null && intent.hasExtra("lat")) {
            lat = intent.getDoubleExtra("lat", 0.0)
            lng = intent.getDoubleExtra("lng", 0.0)
            bearing = 0f
            speed = 0f
            altitude = if (intent.hasExtra("altitude")) {
                intent.getDoubleExtra("altitude", 35.0)
            } else {
                java.lang.Double.longBitsToDouble(prefs.getLong("alt", java.lang.Double.doubleToRawLongBits(35.0)))
            }
            accuracy = if (intent.hasExtra("accuracy")) {
                intent.getFloatExtra("accuracy", 5f)
            } else {
                prefs.getFloat("acc", 5f)
            }
            jitterMeters = if (intent.hasExtra("jitterMeters")) {
                intent.getFloatExtra("jitterMeters", 0f)
            } else {
                prefs.getFloat("jit", 0f)
            }
        } else if (prefs.contains("lat")) {
            // START_STICKY 被系统重启（intent 为 null）：恢复上次坐标，而不是推送 (0,0)
            lat = java.lang.Double.longBitsToDouble(prefs.getLong("lat", 0))
            lng = java.lang.Double.longBitsToDouble(prefs.getLong("lng", 0))
            altitude = java.lang.Double.longBitsToDouble(prefs.getLong("alt", java.lang.Double.doubleToRawLongBits(35.0)))
            accuracy = prefs.getFloat("acc", 5f)
            jitterMeters = prefs.getFloat("jit", 0f)
        } else {
            startingUntilElapsedMs = 0L
            startForegroundSafely()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        saveLast(this, lat, lng, altitude, accuracy, jitterMeters)
        if (!startForegroundSafely()) {
            // Android 12+ 后台启动前台服务受限（ForegroundServiceStartNotAllowedException）
            lastError = "前台定位服务启动受限，请检查通知与省电白名单"
            startingUntilElapsedMs = 0L
            running = false
            notifyChanged(this)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        try {
            if (activeProviders.isEmpty()) {
                ensureProviders(this)
            }
            try {
                push(this, lat, lng, bearing, speed, altitude, accuracy, jitterMeters)
            } catch (_: Throwable) {
                ensureProviders(this)
                push(this, lat, lng, bearing, speed, altitude, accuracy, jitterMeters)
            }
        } catch (e: Throwable) {
            lastError = e.message?.takeIf { it.isNotBlank() } ?: "测试定位通道注册失败"
            startingUntilElapsedMs = 0L
            running = false
            notifyChanged(this)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        instance = this
        lastError = null
        startingUntilElapsedMs = 0L
        val changed = !running
        running = true
        lastNotify = SystemClock.elapsedRealtime()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 500)
        if (changed) notifyChanged(this)
        return START_STICKY
    }

    /** 仅更新坐标与高级参数（路线回放 / 实时方向微调）。 */
    private fun move(
        newLat: Double,
        newLng: Double,
        b: Float,
        s: Float,
        newAlt: Double? = null,
        newAcc: Float? = null,
        newJit: Float? = null,
    ) {
        lat = newLat
        lng = newLng
        bearing = b
        speed = s
        if (newAlt != null && newAlt.isFinite()) altitude = newAlt
        if (newAcc != null && newAcc.isFinite()) accuracy = newAcc.coerceIn(1f, 200f)
        if (newJit != null && newJit.isFinite()) jitterMeters = newJit.coerceIn(0f, 50f)
        saveLast(this, lat, lng, altitude, accuracy, jitterMeters)
        try {
            push(this, lat, lng, bearing, speed, altitude, accuracy, jitterMeters)
        } catch (_: SecurityException) {
            lastError = "模拟位置权限已失效"
            stopSelf()
            return
        } catch (_: Throwable) {
            try {
                ensureProviders(this)
                push(this, lat, lng, bearing, speed, altitude, accuracy, jitterMeters)
            } catch (_: Throwable) {
            }
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotify >= 800L) {
            handler.removeCallbacks(notifyRunnable)
            notifyRunnable.run()
        } else {
            handler.removeCallbacks(notifyRunnable)
            handler.postDelayed(notifyRunnable, 800L)
        }
    }

    private fun maybeNotifyParams() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotify > 1500) {
            lastNotify = now
            try {
                (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, buildNotification())
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(notifyRunnable)
        if (instance === this) instance = null
        startingUntilElapsedMs = 0L
        pendingTarget = null
        running = false
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        for (p in PROVIDERS) {
            try {
                lm.setTestProviderEnabled(p, false)
                lm.removeTestProvider(p)
            } catch (_: Exception) {
            }
        }
        if (LocationRouteService.running && LocationRouteService.currentState()["mode"] == "global") {
            try {
                stopService(Intent(this, LocationRouteService::class.java))
            } catch (_: Throwable) {
            }
        }
        if (LocationJoystickService.running && LocationJoystickService.currentState()["mode"] == "global") {
            try {
                stopService(Intent(this, LocationJoystickService::class.java))
            } catch (_: Throwable) {
            }
        }
        notifyChanged(this)
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "虚拟定位", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MockLocationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val jitterText = if (jitterMeters > 0.1f) {
            String.format(java.util.Locale.US, " · 微漂移±%.1fm", jitterMeters)
        } else {
            ""
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("虚拟定位运行中（全局生效）")
            .setContentText(String.format(java.util.Locale.US, "%.5f, %.5f%s", lat, lng, jitterText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .build()
    }

    companion object {
        private data class PendingTarget(
            val lat: Double,
            val lng: Double,
            val bearing: Float,
            val speed: Float,
            val altitude: Double?,
            val accuracy: Float?,
            val jitterMeters: Float?,
            val seq: Long,
        )

        @Volatile var running = false
        @Volatile var lastError: String? = null
        @Volatile private var startingUntilElapsedMs = 0L
        @Volatile private var pendingTarget: PendingTarget? = null
        private val targetSeq = java.util.concurrent.atomic.AtomicLong(0L)
        private var instance: MockLocationService? = null
        /** 状态变化回调（MainActivity 转发给 Flutter）。 */
        var onStateChanged: (() -> Unit)? = null

        const val ACTION_STOP = "com.parallelspace.parallel_space.STOP_MOCK"
        private const val PREFS = "mock_location"
        private const val CHANNEL_ID = "mock_location"
        private const val NOTIFICATION_ID = 1001
        private val PROVIDERS: List<String> = if (Build.VERSION.SDK_INT >= 31) {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)
        } else {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        }
        @Volatile private var activeProviders: List<String> = PROVIDERS

        fun isActive(): Boolean = running || startingUntilElapsedMs > SystemClock.elapsedRealtime()

        fun prepareStart(
            ctx: Context,
            lat: Double,
            lng: Double,
            altitude: Double = 35.0,
            accuracy: Float = 5f,
            jitterMeters: Float = 0f,
        ) {
            lastError = null
            pendingTarget = PendingTarget(
                lat = lat,
                lng = lng,
                bearing = 0f,
                speed = 0f,
                altitude = altitude,
                accuracy = accuracy,
                jitterMeters = jitterMeters,
                seq = targetSeq.incrementAndGet(),
            )
            startingUntilElapsedMs = SystemClock.elapsedRealtime() + 5000L
            saveLast(ctx, lat, lng, altitude, accuracy, jitterMeters)
        }

        fun clearPendingStart() {
            startingUntilElapsedMs = 0L
            pendingTarget = null
        }

        /** 停止服务前同步清除活跃标志并卸载测试 Provider，防止 stopService 异步完成前 UI/磁贴误判仍在运行。 */
        fun markStopping(ctx: Context) {
            val wasActive = running || startingUntilElapsedMs > SystemClock.elapsedRealtime()
            startingUntilElapsedMs = 0L
            pendingTarget = null
            running = false
            instance?.let { inst ->
                inst.handler.removeCallbacks(inst.tick)
                inst.handler.removeCallbacks(inst.notifyRunnable)
            }
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            for (p in PROVIDERS) {
                try {
                    lm.setTestProviderEnabled(p, false)
                    lm.removeTestProvider(p)
                } catch (_: Exception) {
                }
            }
            if (wasActive) notifyChanged(ctx)
        }

        fun update(
            ctx: Context,
            lat: Double,
            lng: Double,
            bearing: Float,
            speed: Float,
            altitude: Double? = null,
            accuracy: Float? = null,
            jitterMeters: Float? = null,
        ) {
            if (!lat.isFinite() || !lng.isFinite()) return
            val inst = instance
            val needStored = inst == null &&
                (altitude == null || !altitude.isFinite() ||
                    accuracy == null || !accuracy.isFinite() ||
                    jitterMeters == null || !jitterMeters.isFinite())
            val stored = if (needStored) lastState(ctx) else null
            val effAlt = altitude?.takeIf { it.isFinite() }
                ?: inst?.altitude?.takeIf { it.isFinite() }
                ?: (stored?.get("altitude") as? Number)?.toDouble()?.takeIf { it.isFinite() }
                ?: 35.0
            val effAcc = accuracy?.takeIf { it.isFinite() }?.coerceIn(1f, 200f)
                ?: inst?.accuracy?.takeIf { it.isFinite() }?.coerceIn(1f, 200f)
                ?: (stored?.get("accuracy") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(1f, 200f)
                ?: 5f
            val effJit = jitterMeters?.takeIf { it.isFinite() }?.coerceIn(0f, 50f)
                ?: inst?.jitterMeters?.takeIf { it.isFinite() }?.coerceIn(0f, 50f)
                ?: (stored?.get("jitterMeters") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(0f, 50f)
                ?: 0f
            saveLast(ctx, lat, lng, effAlt, effAcc, effJit)
            if (inst != null) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    inst.move(lat, lng, bearing, speed, altitude, accuracy, jitterMeters)
                } else {
                    inst.handler.post {
                        if (instance === inst) {
                            inst.move(lat, lng, bearing, speed, altitude, accuracy, jitterMeters)
                        }
                    }
                }
            } else if (isActive()) {
                pendingTarget = PendingTarget(
                    lat = lat,
                    lng = lng,
                    bearing = bearing,
                    speed = speed,
                    altitude = effAlt,
                    accuracy = effAcc,
                    jitterMeters = effJit,
                    seq = targetSeq.incrementAndGet(),
                )
                try {
                    push(
                        ctx,
                        lat,
                        lng,
                        bearing,
                        speed,
                        effAlt,
                        effAcc,
                        effJit,
                    )
                } catch (_: Throwable) {
                }
            }
        }

        /** 仅调整海拔/精度/微漂移，保持当前经纬度与速度航向不变（用于路线或悬浮摇杆运行中实时热调参）。 */
        fun updateParams(
            ctx: Context,
            altitude: Double? = null,
            accuracy: Float? = null,
            jitterMeters: Float? = null,
        ) {
            val inst = instance
            if (inst == null) {
                val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                if (!p.contains("lat")) return
                p.edit {
                    if (altitude != null && altitude.isFinite()) {
                        putLong("alt", java.lang.Double.doubleToRawLongBits(altitude.coerceIn(-100.0, 6000.0)))
                    }
                    if (accuracy != null && accuracy.isFinite()) {
                        putFloat("acc", accuracy.coerceIn(1f, 200f))
                    }
                    if (jitterMeters != null && jitterMeters.isFinite()) {
                        putFloat("jit", jitterMeters.coerceIn(0f, 50f))
                    }
                }
                return
            }
            inst.handler.post {
                if (instance !== inst || !running) return@post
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
                if (changed) {
                    saveLast(ctx, inst.lat, inst.lng, inst.altitude, inst.accuracy, inst.jitterMeters)
                    try {
                        push(ctx, inst.lat, inst.lng, inst.bearing, inst.speed, inst.altitude, inst.accuracy, inst.jitterMeters)
                    } catch (_: Exception) {
                    }
                    inst.maybeNotifyParams()
                }
            }
        }

        fun saveLast(
            ctx: Context,
            lat: Double,
            lng: Double,
            altitude: Double = 35.0,
            accuracy: Float = 5f,
            jitterMeters: Float = 0f,
        ) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
                putLong("lat", java.lang.Double.doubleToRawLongBits(lat))
                putLong("lng", java.lang.Double.doubleToRawLongBits(lng))
                putLong("alt", java.lang.Double.doubleToRawLongBits(if (altitude.isFinite()) altitude else 35.0))
                putFloat("acc", if (accuracy.isFinite()) accuracy.coerceIn(1f, 200f) else 5f)
                putFloat("jit", if (jitterMeters.isFinite()) jitterMeters.coerceIn(0f, 50f) else 0f)
            }
        }

        fun lastLocation(ctx: Context): Pair<Double, Double>? {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!p.contains("lat")) return null
            return java.lang.Double.longBitsToDouble(p.getLong("lat", 0)) to java.lang.Double.longBitsToDouble(p.getLong("lng", 0))
        }

        fun lastState(ctx: Context): Map<String, Any?>? {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!p.contains("lat")) return null
            return mapOf(
                "lat" to java.lang.Double.longBitsToDouble(p.getLong("lat", 0)),
                "lng" to java.lang.Double.longBitsToDouble(p.getLong("lng", 0)),
                "altitude" to java.lang.Double.longBitsToDouble(p.getLong("alt", java.lang.Double.doubleToRawLongBits(35.0))),
                "accuracy" to p.getFloat("acc", 5f).toDouble(),
                "jitterMeters" to p.getFloat("jit", 0f).toDouble(),
            )
        }

        private fun notifyChanged(ctx: Context) {
            onStateChanged?.invoke()
            try {
                TileService.requestListeningState(ctx, ComponentName(ctx, MockTileService::class.java))
            } catch (_: Exception) {
            }
        }

        private val driftSeed: Long = SystemClock.elapsedRealtimeNanos() xor 0x5A17C3E9L

        fun expectedProviders(): List<String> = PROVIDERS

        fun activeProviderNames(): List<String> = activeProviders

        @SuppressLint("WrongConstant")
        @Suppress("DEPRECATION")
        private fun ensureSingleProvider(lm: LocationManager, p: String): Boolean {
            try {
                lm.removeTestProvider(p)
            } catch (_: IllegalArgumentException) {
                // 之前尚未注册，忽略
            }
            if (Build.VERSION.SDK_INT >= 31) {
                val props = android.location.provider.ProviderProperties.Builder()
                    .setHasAltitudeSupport(true)
                    .setHasSpeedSupport(true)
                    .setHasBearingSupport(true)
                    .setPowerUsage(android.location.provider.ProviderProperties.POWER_USAGE_LOW)
                    .setAccuracy(android.location.provider.ProviderProperties.ACCURACY_FINE)
                    .build()
                lm.addTestProvider(p, props)
            } else {
                lm.addTestProvider(
                    p, false, false, false, false, true, true, true,
                    Criteria.POWER_LOW, Criteria.ACCURACY_FINE,
                )
            }
            lm.setTestProviderEnabled(p, true)
            return true
        }

        @SuppressLint("WrongConstant")
        @Suppress("DEPRECATION")
        fun ensureProviders(ctx: Context) {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val ok = ArrayList<String>(PROVIDERS.size)
            var secErr: SecurityException? = null
            var lastErr: Throwable? = null
            for (p in PROVIDERS) {
                try {
                    if (ensureSingleProvider(lm, p)) {
                        ok += p
                    }
                } catch (e: SecurityException) {
                    secErr = e
                } catch (e: Throwable) {
                    lastErr = e
                }
            }
            if (ok.isNotEmpty()) {
                activeProviders = ok
                return
            }
            throw (secErr ?: lastErr ?: IllegalStateException("no test provider available"))
        }

        fun push(
            ctx: Context,
            lat: Double,
            lng: Double,
            bearing: Float = 0f,
            speed: Float = 0f,
            altitude: Double = 35.0,
            accuracy: Float = 5f,
            jitterMeters: Float = 0f,
        ) {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val targets = activeProviders.ifEmpty { PROVIDERS }
            val safeJit = if (jitterMeters.isFinite()) jitterMeters.coerceIn(0f, 50f) else 0f
            val nowMs = System.currentTimeMillis()
            val drifted = CloneLocationPolicy.computeSmoothDrift(lat, lng, safeJit, nowMs, driftSeed)
            val pushLat = drifted[0]
            val pushLng = drifted[1]
            var pushAcc = (if (accuracy.isFinite()) accuracy else 5f).coerceIn(1f, 200f)
            var pushAlt = if (altitude.isFinite()) altitude else 35.0
            if (safeJit > 0.05f) {
                val wave = kotlin.math.sin(((nowMs - 1_700_000_000_000L) / 1000.0) / 4.0).toFloat()
                pushAcc = (pushAcc * (1.0f + 0.08f * wave)).coerceIn(1f, 200f)
                pushAlt += CloneLocationPolicy.computeSmoothAltitudeOffset(safeJit, nowMs, driftSeed)
            }
            val satCount = CloneLocationPolicy.computeSatelliteCount(nowMs / 1000L)
            val cleanSpeed = if (speed.isFinite() && speed >= 0.1f) speed else 0f
            val cleanBearing = if (bearing.isFinite()) bearing else 0f
            val elapsedNanos = SystemClock.elapsedRealtimeNanos()

            fun buildLoc(p: String): Location = Location(p).apply {
                latitude = pushLat
                longitude = pushLng
                this.altitude = pushAlt
                this.accuracy = CloneLocationPolicy.accuracyForProvider(p, pushAcc)
                this.speed = cleanSpeed
                this.bearing = cleanBearing
                if (Build.VERSION.SDK_INT >= 26) {
                    bearingAccuracyDegrees = 5f
                    speedAccuracyMetersPerSecond = 0.5f
                    verticalAccuracyMeters = 3f
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    elapsedRealtimeUncertaintyNanos = 1_000_000.0
                }
                if (p == LocationManager.GPS_PROVIDER) {
                    extras = android.os.Bundle().apply { putInt("satellites", satCount) }
                }
                time = nowMs
                elapsedRealtimeNanos = elapsedNanos
            }

            var successes = 0
            var secErr: SecurityException? = null
            var lastErr: Throwable? = null
            val failedNonSec = ArrayList<String>()
            val recovered = ArrayList<String>()
            for (p in targets) {
                try {
                    lm.setTestProviderLocation(p, buildLoc(p))
                    successes++
                } catch (e: SecurityException) {
                    secErr = e
                } catch (t: Throwable) {
                    lastErr = t
                    failedNonSec += p
                }
            }
            // 若某个子 Provider（如 network / fused）被系统回收，立即按单路自愈重注并补推，防止真实定位从该通道漏出
            for (fp in failedNonSec) {
                try {
                    ensureSingleProvider(lm, fp)
                    lm.setTestProviderLocation(fp, buildLoc(fp))
                    successes++
                    recovered += fp
                } catch (_: Throwable) {
                }
            }
            if (recovered.isNotEmpty() && activeProviders.isNotEmpty()) {
                activeProviders = (activeProviders + recovered).distinct()
            }
            if (successes == 0) {
                secErr?.let { throw it }
                lastErr?.let { throw it }
            }
        }
    }
}
