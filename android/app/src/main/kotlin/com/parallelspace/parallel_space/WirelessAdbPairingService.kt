package com.parallelspace.parallel_space

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * 无线调试通知栏配对前台服务：
 * 监听系统 `adb-tls-pairing` mDNS 服务并弹出带 RemoteInput 的通知，
 * 用户无需离开系统「无线调试」弹窗，直接在通知栏输入 6 位配对码即可完成配对并自动连接。
 */
class WirelessAdbPairingService : Service() {
    companion object {
        private const val CHANNEL_ID = "ae_wireless_adb_pairing"
        private const val NOTIFICATION_ID = 4383
        private const val DONE_NOTIFICATION_ID = 4384
        private const val TIMEOUT_MS = 5 * 60_000L

        const val ACTION_START = "com.parallelspace.parallel_space.action.WADB_START"
        const val ACTION_PAIR_INPUT = "com.parallelspace.parallel_space.action.WADB_PAIR_INPUT"
        const val ACTION_STOP = "com.parallelspace.parallel_space.action.WADB_STOP"
        const val KEY_PAIRING_CODE = "ae_pairing_code"

        @Volatile var running: Boolean = false
            private set
        @Volatile var discoveredHost: String = "127.0.0.1"
            private set
        @Volatile var discoveredPort: Int = -1
            private set

        fun isRunning(): Boolean = running

        fun start(ctx: Context) {
            val intent = Intent(ctx, WirelessAdbPairingService::class.java).apply {
                action = ACTION_START
            }
            try {
                ContextCompat.startForegroundService(ctx, intent)
            } catch (_: Throwable) {
                runCatching { ctx.startService(intent) }
            }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, WirelessAdbPairingService::class.java)) }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoStopRunnable = Runnable { stopSelfCleanly() }
    private var mdnsHandle: WirelessAdbEngine.LocalMdnsHandle? = null
    private var discoveredServiceName: String? = null
    @Volatile private var pairingInFlight = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_PAIR_INPUT -> {
                val inputCode = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_PAIRING_CODE)
                    ?.toString()
                    ?.trim()
                startForegroundSafely(buildPairingBusyNotification())
                handleNotificationPairingInput(inputCode)
                return START_NOT_STICKY
            }
            else -> {
                running = true
                startForegroundSafely(buildStatusNotification(errorText = null))
                beginMdnsSearch()
                scheduleAutoStop()
                WirelessAdbEngine.notifyStateChanged(this)
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(autoStopRunnable)
        runCatching { mdnsHandle?.stop() }
        mdnsHandle = null
        discoveredServiceName = null
        running = false
        discoveredHost = "127.0.0.1"
        discoveredPort = -1
        WirelessAdbEngine.notifyStateChanged(this)
        super.onDestroy()
    }

    private fun beginMdnsSearch() {
        if (mdnsHandle != null) return
        mdnsHandle = WirelessAdbEngine.startLocalMdnsDiscovery(
            ctx = this,
            serviceType = "_adb-tls-pairing._tcp",
            onFound = { cand ->
                mainHandler.post {
                    if (!running) return@post
                    if (WirelessAdbPolicy.isValidPort(cand.port)) {
                        discoveredServiceName = cand.serviceName
                        discoveredHost = WirelessAdbPolicy.normalizeHost(cand.host) ?: "127.0.0.1"
                        discoveredPort = cand.port
                        scheduleAutoStop()
                    }
                    if (!pairingInFlight) {
                        updateForegroundNotification(buildStatusNotification(errorText = null))
                    }
                    WirelessAdbEngine.notifyStateChanged(this)
                }
            },
            onLost = { lostName ->
                mainHandler.post {
                    if (!running) return@post
                    if (discoveredServiceName == null || discoveredServiceName == lostName) {
                        discoveredServiceName = null
                        discoveredHost = "127.0.0.1"
                        discoveredPort = -1
                        if (!pairingInFlight) {
                            updateForegroundNotification(buildStatusNotification(errorText = null))
                        }
                        WirelessAdbEngine.notifyStateChanged(this)
                    }
                }
            },
            onFailure = { msg ->
                mainHandler.post {
                    if (!running) return@post
                    updateForegroundNotification(buildStatusNotification(errorText = msg))
                }
            },
        )
    }

    private fun handleNotificationPairingInput(rawCode: String?) {
        val port = discoveredPort
        val host = discoveredHost
        if (!WirelessAdbPolicy.isValidPort(port)) {
            updateForegroundNotification(
                buildStatusNotification(errorText = "未发现配对端口，请先打开「使用配对码配对设备」弹窗"),
            )
            return
        }
        if (pairingInFlight) return
        pairingInFlight = true
        updateForegroundNotification(buildPairingBusyNotification())
        Thread({
            val res = WirelessAdbEngine.pair(applicationContext, host, port, rawCode)
            mainHandler.post {
                pairingInFlight = false
                if (res["r"] == "ok") {
                    postSuccessNotification(res["connected"] == true)
                    stopSelfCleanly()
                } else {
                    val detail = res["detail"]?.toString()?.ifBlank { null } ?: "配对失败，请重试"
                    updateForegroundNotification(buildStatusNotification(errorText = detail))
                }
            }
        }, "ae-wadb-pair").start()
    }

    private fun scheduleAutoStop() {
        mainHandler.removeCallbacks(autoStopRunnable)
        mainHandler.postDelayed(autoStopRunnable, TIMEOUT_MS)
    }

    private fun stopSelfCleanly() {
        mainHandler.removeCallbacks(autoStopRunnable)
        running = false
        discoveredHost = "127.0.0.1"
        discoveredPort = -1
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundSafely(notification: Notification) {
        val fgsType = if (Build.VERSION.SDK_INT >= 34) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (_: Throwable) {
            runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0) }
        }
    }

    private fun updateForegroundNotification(notification: Notification) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun postSuccessNotification(connected: Boolean) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val text = if (connected) {
                "配对并连接成功！现在可以直接使用原生分身、无障碍常驻与定位授权。"
            } else {
                "配对成功！回到 Alter Ego 点击「一键重连」即可使用。"
            }
            val n = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_toolbox)
                .setContentTitle("内置无线调试已就绪")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openAppPendingIntent())
                .build()
            nm.notify(DONE_NOTIFICATION_ID, n)
        }
    }

    private fun buildStatusNotification(errorText: String?): Notification {
        val port = discoveredPort
        val title: String
        val body: String
        if (!errorText.isNullOrBlank()) {
            title = if (WirelessAdbPolicy.isValidPort(port)) {
                "配对未完成（端口 $port）"
            } else {
                "无线调试配对提示"
            }
            body = errorText
        } else if (WirelessAdbPolicy.isValidPort(port)) {
            title = "已找到无线调试配对服务（端口 $port）"
            body = "点击下方「输入配对码」，填入系统弹窗显示的 6 位数字即可"
        } else {
            title = "正在搜索本机无线调试配对服务…"
            body = "请在系统「开发者选项 → 无线调试」中点击「使用配对码配对设备」"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_toolbox)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(errorText == null)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openAppPendingIntent())

        if (WirelessAdbPolicy.isValidPort(port)) {
            val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
                .setLabel("输入 6 位配对码")
                .build()
            val pairFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pairPi = PendingIntent.getService(
                this,
                1,
                Intent(this, WirelessAdbPairingService::class.java).apply { action = ACTION_PAIR_INPUT },
                pairFlags,
            )
            builder.addAction(
                NotificationCompat.Action.Builder(android.R.drawable.ic_menu_send, "输入配对码", pairPi)
                    .addRemoteInput(remoteInput)
                    .build(),
            )
        }

        val stopFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val stopPi = PendingIntent.getService(
            this,
            2,
            Intent(this, WirelessAdbPairingService::class.java).apply { action = ACTION_STOP },
            stopFlags,
        )
        builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止搜索", stopPi)
        return builder.build()
    }

    private fun buildPairingBusyNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_toolbox)
            .setContentTitle("正在配对并连接无线调试…")
            .setContentText("请稍候，几秒内完成激活")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

    private fun openAppPendingIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "无线调试配对助手",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "在通知栏直接输入 6 位无线调试配对码，免装 Shizuku"
        }
        nm.createNotificationChannel(ch)
    }
}
