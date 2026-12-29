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
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

/**
 * 原生前台更新下载服务：
 * 1. 脱离弹窗与页面生命周期运行，关闭升级弹窗、切出应用或息屏均可持续下载；
 * 2. 基于 [CloudflareEdgeOptimizer] 与 [UpdateDownloadPolicy] 支持多连接 Range 分片并发下载、
 *    12 秒慢速/卡顿节点自动切换、15 分钟网关签名过期自动续签，以及 `.part` + `.meta` 断点续传；
 * 3. 下载完成后强制校验文件长度与 64 位 SHA-256 摘要，并缓存已校验 APK 避免重复下载。
 */
class UpdateDownloadService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private val activeConnections = CopyOnWriteArrayList<HttpURLConnection>()
    private val lastNotifyMs = AtomicLong(0L)
    private val latestStartId = AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId.set(startId)
        val action = intent?.action.orEmpty()
        if (action == ACTION_CANCEL) {
            val reqGen = intent?.getLongExtra(EXTRA_CANCEL_GEN, -1L) ?: -1L
            val deletePart = intent?.getBooleanExtra(EXTRA_DELETE_PART, false) == true
            if (reqGen > 0L) {
                abortActiveConnections()
                if (generation.get() == reqGen) {
                    cancelProgressNotification()
                    releaseWakeLockIfCurrent(reqGen)
                    stopForegroundSafely()
                    stopSelf(startId)
                }
            } else {
                cancelCurrentTask(deletePart = deletePart)
                stopForegroundSafely()
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }

        val url = intent?.getStringExtra(EXTRA_URL)?.trim().orEmpty()
        val versionCode = intent?.getIntExtra(EXTRA_VERSION_CODE, 0) ?: 0
        val versionName = intent?.getStringExtra(EXTRA_VERSION_NAME)?.trim().orEmpty()
        val expectedSize = intent?.getLongExtra(EXTRA_SIZE, -1L) ?: -1L
        val expectedSha = intent?.getStringExtra(EXTRA_SHA256)?.trim()?.lowercase(Locale.US).orEmpty()
        val silent = intent?.getBooleanExtra(EXTRA_SILENT, false) == true
        val cfAuto = intent?.getBooleanExtra(EXTRA_CF_AUTO, true) ?: true
        val cfCustomHost = intent?.getStringExtra(EXTRA_CF_CUSTOM_HOST)?.trim().orEmpty()
        val cfThreads = (intent?.getIntExtra(EXTRA_CF_THREADS, 4) ?: 4).coerceIn(1, 6)

        ensureNotificationChannel()
        if (url.isEmpty() || versionCode <= 0 || expectedSha.length != 64) {
            startForegroundSafely(
                versionName = versionName.ifEmpty { "更新" },
                progress = 0,
                speedBps = 0L,
                stageText = "更新下载参数无效",
                silent = silent,
                colo = "",
                threads = 1,
            )
            stopForegroundSafely()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val current = synchronized(stateLock) { stateSnapshot.get() }
        val reenteringSameActive = workerRunning.get() &&
            isActiveState(current.state) &&
            current.versionCode == versionCode
        val fgProgress = if (reenteringSameActive) (current.progress * 100.0).toInt().coerceIn(0, 100) else 0
        val fgSpeed = if (reenteringSameActive) current.speedBps else 0L
        val fgStage = if (reenteringSameActive && current.stageText.isNotBlank()) current.stageText else "正在初始化后台下载…"
        val fgColo = if (reenteringSameActive) current.edgeColo else ""
        val fgThreads = if (reenteringSameActive && current.activeThreads > 0) current.activeThreads else cfThreads

        startForegroundSafely(
            versionName = versionName.ifEmpty { "$versionCode" },
            progress = fgProgress,
            speedBps = fgSpeed,
            stageText = fgStage,
            silent = silent,
            colo = fgColo,
            threads = fgThreads,
        )

        if (reenteringSameActive) {
            // 同一版本已在下载，不重置；仅更新静默模式标记并刷新状态
            if (current.silent != silent) {
                val updated = synchronized(stateLock) {
                    val cur = stateSnapshot.get()
                    if (isActiveState(cur.state) && cur.versionCode == versionCode) {
                        cur.copy(silent = silent).also { stateSnapshot.set(it) }
                    } else {
                        cur
                    }
                }
                emitState(updated)
            } else {
                emitState(current)
            }
            return START_NOT_STICKY
        }

        // 新版本或新任务：取消旧代际并排入串行协调队列执行
        val myGen = generation.incrementAndGet()
        activeCancelFlag.get()?.set(true)
        abortActiveConnections()
        val cancelFlag = AtomicBoolean(false)
        activeCancelFlag.set(cancelFlag)

        acquireWakeLock()
        val req = DownloadRequest(
            gen = myGen,
            url = url,
            versionCode = versionCode,
            versionName = versionName.ifEmpty { "$versionCode" },
            expectedSize = expectedSize,
            expectedSha256 = expectedSha,
            silent = silent,
            cfAutoOptimize = cfAuto,
            cfCustomHost = cfCustomHost,
            requestedThreads = cfThreads,
        )
        downloadCoordinator.execute {
            if (isCancelled(myGen, cancelFlag)) {
                releaseWakeLockIfCurrent(myGen)
                mainHandler.post {
                    if (generation.get() == myGen) {
                        stopForegroundSafely()
                        stopSelf(latestStartId.get())
                    }
                }
                return@execute
            }
            workerRunning.set(true)
            try {
                runDownload(req, cancelFlag)
            } finally {
                workerRunning.set(false)
                releaseWakeLockIfCurrent(myGen)
                mainHandler.post {
                    if (generation.get() == myGen) {
                        stopForegroundSafely()
                        stopSelf(latestStartId.get())
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val gen = generation.incrementAndGet()
        activeCancelFlag.get()?.set(true)
        abortActiveConnections()
        val cancelled = synchronized(stateLock) {
            val prev = stateSnapshot.get()
            val next = if (isActiveState(prev.state)) {
                prev.copy(
                    state = STATE_CANCELLED,
                    speedBps = 0L,
                    activeThreads = 0,
                    stageText = "已暂停（系统前台超时），断点进度已保留",
                    error = null,
                )
            } else {
                prev
            }
            stateSnapshot.set(next)
            next
        }
        emitState(cancelled)
        cancelProgressNotification()
        releaseWakeLockIfCurrent(gen)
        stopForegroundSafely()
        stopSelf(startId)
    }

    override fun onDestroy() {
        generation.incrementAndGet()
        activeCancelFlag.get()?.set(true)
        abortActiveConnections()
        workerRunning.set(false)
        var cancelledToEmit: State? = null
        synchronized(stateLock) {
            val prev = stateSnapshot.get()
            if (isActiveState(prev.state)) {
                val cancelled = prev.copy(
                    state = STATE_CANCELLED,
                    speedBps = 0L,
                    activeThreads = 0,
                    stageText = "下载服务已停止，断点进度已保留",
                    error = null,
                )
                stateSnapshot.set(cancelled)
                cancelledToEmit = cancelled
            }
        }
        cancelledToEmit?.let { emitState(it) }
        cancelProgressNotification()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun startForegroundSafely(
        versionName: String,
        progress: Int,
        speedBps: Long,
        stageText: String,
        silent: Boolean,
        colo: String,
        threads: Int,
    ) {
        try {
            val fgsType = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            ServiceCompat.startForeground(
                this,
                NOTIF_ID_PROGRESS,
                buildProgressNotification(
                    versionName = versionName,
                    progress = progress,
                    speedBps = speedBps,
                    stageText = stageText,
                    silent = silent,
                    colo = colo,
                    threads = threads,
                ),
                fgsType,
            )
        } catch (_: Exception) {
            // Android 12+ 后台拉起前台服务受限时降级为普通服务工作线程，绝不崩溃
        }
    }

    private fun acquireWakeLock() {
        synchronized(stateLock) {
            try {
                if (wakeLock == null) {
                    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AlterEgo:UpdateDownload").apply {
                        setReferenceCounted(false)
                    }
                }
                if (wakeLock?.isHeld == false) {
                    wakeLock?.acquire(15 * 60 * 1000L)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun releaseWakeLock() {
        synchronized(stateLock) {
            try {
                if (wakeLock?.isHeld == true) wakeLock?.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun releaseWakeLockIfCurrent(gen: Long) {
        synchronized(stateLock) {
            if (generation.get() == gen) {
                try {
                    if (wakeLock?.isHeld == true) wakeLock?.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun stopForegroundSafely() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    private fun abortActiveConnections() {
        for (c in activeConnections) {
            try {
                c.disconnect()
            } catch (_: Exception) {
            }
        }
        activeConnections.clear()
    }

    private fun cancelCurrentTask(deletePart: Boolean) {
        val gen = generation.incrementAndGet()
        activeCancelFlag.get()?.set(true)
        abortActiveConnections()
        val cancelled = synchronized(stateLock) {
            val prev = stateSnapshot.get()
            val next = prev.copy(
                state = STATE_CANCELLED,
                speedBps = 0L,
                activeThreads = 0,
                stageText = if (deletePart) "已取消下载并清理缓存" else "已暂停，断点进度已保留",
                error = null,
            )
            stateSnapshot.set(next)
            next
        }
        if (deletePart && cancelled.versionCode > 0) {
            val appCtx = applicationContext
            val delVer = cancelled.versionCode
            downloadCoordinator.execute {
                val dir = updatesDir(appCtx)
                File(dir, "update_${delVer}.apk.part").delete()
                File(dir, "update_${delVer}.apk.meta").delete()
            }
        }
        emitState(cancelled)
        cancelProgressNotification()
        releaseWakeLockIfCurrent(gen)
    }

    private fun runDownload(req: DownloadRequest, cancelFlag: AtomicBoolean) {
        val dir = updatesDir(this)
        if (!dir.exists()) dir.mkdirs()

        // 1. 先检查本地是否已有已校验的缓存 APK，实现零流量秒开安装
        val cached = checkCachedApk(this, req.versionCode, req.expectedSize, req.expectedSha256)
        if (cached != null) {
            cleanupOldUpdates(dir, req.versionCode)
            val ready = State(
                state = STATE_READY,
                versionCode = req.versionCode,
                versionName = req.versionName,
                downloadedBytes = req.expectedSize.coerceAtLeast(cached.length()),
                totalBytes = req.expectedSize.coerceAtLeast(cached.length()),
                progress = 1.0,
                speedBps = 0L,
                activeThreads = 0,
                edgeIp = "",
                edgeColo = "",
                edgeRttMs = 0L,
                resumedBytes = cached.length(),
                filePath = cached.absolutePath,
                error = null,
                stageText = "新版本已缓存并通过 SHA-256 校验，可直接安装",
                silent = req.silent,
            )
            if (updateStateIfCurrent(req.gen, ready) && !req.silent) {
                postDoneNotification(req.versionName, cached.absolutePath)
            }
            return
        }

        updateStateIfCurrent(
            req.gen,
            State(
                state = STATE_PROBING,
                versionCode = req.versionCode,
                versionName = req.versionName,
                downloadedBytes = 0L,
                totalBytes = req.expectedSize.coerceAtLeast(0L),
                progress = 0.0,
                speedBps = 0L,
                activeThreads = 0,
                edgeIp = "",
                edgeColo = "",
                edgeRttMs = 0L,
                resumedBytes = 0L,
                filePath = null,
                error = null,
                stageText = if (req.cfAutoOptimize || req.cfCustomHost.isNotEmpty()) {
                    "正在优选 Cloudflare 边缘加速节点…"
                } else {
                    "正在建立更新下载连接…"
                },
                silent = req.silent,
            ),
        )

        try {
            val urlLock = Any()
            var target = CloudflareEdgeOptimizer.resolveRedirectOnce(req.url)
            var lastRefreshedFromUrl = ""
            if (isCancelled(req.gen, cancelFlag)) return

            val probe = CloudflareEdgeOptimizer.probeBestEdges(
                resolvedUrl = target.finalUrl,
                host = target.host,
                cfAutoOptimize = req.cfAutoOptimize,
                customHost = req.cfCustomHost,
            )
            if (isCancelled(req.gen, cancelFlag)) return

            val totalSize = if (req.expectedSize > 0L) req.expectedSize else probe.contentLength
            val edgePool = mutableListOf<CloudflareEdgeOptimizer.EdgeCandidate>()
            edgePool.addAll(probe.edges)
            val topEdge = edgePool.firstOrNull()
            // 始终以系统直连 (ip="") 作为最终回退节点
            val failoverIps = buildList {
                for (e in edgePool) add(e.ip)
                if (!contains("")) add("")
            }

            val partFile = File(dir, "update_${req.versionCode}.apk.part")
            val metaFile = File(dir, "update_${req.versionCode}.apk.meta")
            val finalFile = File(dir, "update_${req.versionCode}.apk")

            val concurrency = UpdateDownloadPolicy.chooseConcurrency(
                totalSize,
                req.requestedThreads,
                probe.rangeSupported,
            )

            val ensureFreshTarget: (Boolean, String?) -> CloudflareEdgeOptimizer.ResolvedTarget = { force, failedUrl ->
                synchronized(urlLock) {
                    val nowSec = System.currentTimeMillis() / 1000L
                    val expiring = UpdateDownloadPolicy.isSignedUrlExpiring(target.finalUrl, nowSec, 45L)
                    val needForce = force &&
                        (failedUrl == null || (failedUrl == target.finalUrl && failedUrl != lastRefreshedFromUrl))
                    if (expiring || needForce) {
                        val prevUrl = target.finalUrl
                        target = CloudflareEdgeOptimizer.resolveRedirectOnce(req.url)
                        lastRefreshedFromUrl = prevUrl
                    }
                    target
                }
            }

            var usedSingleFallback = false
            if (probe.rangeSupported && totalSize > 0L && concurrency >= 1) {
                usedSingleFallback = !downloadSegmented(
                    req = req,
                    cancelFlag = cancelFlag,
                    partFile = partFile,
                    metaFile = metaFile,
                    totalSize = totalSize,
                    concurrency = concurrency,
                    failoverIps = failoverIps,
                    topEdge = topEdge,
                    getTarget = ensureFreshTarget,
                )
            } else {
                usedSingleFallback = true
            }

            if (isCancelled(req.gen, cancelFlag)) return

            if (usedSingleFallback) {
                downloadSingleStream(
                    req = req,
                    cancelFlag = cancelFlag,
                    partFile = partFile,
                    expectedTotalSize = totalSize,
                    failoverIps = failoverIps,
                    topEdge = topEdge,
                    getTarget = ensureFreshTarget,
                )
            }

            if (isCancelled(req.gen, cancelFlag)) return

            // 校验阶段
            val actualLen = partFile.length()
            val verifyingState = stateSnapshot.get().copy(
                state = STATE_VERIFYING,
                downloadedBytes = actualLen,
                totalBytes = if (totalSize > 0L) totalSize else actualLen,
                progress = 1.0,
                speedBps = 0L,
                activeThreads = 0,
                stageText = "正在校验安装包完整性（SHA-256）…",
            )
            if (updateStateIfCurrent(req.gen, verifyingState)) {
                updateNotificationThrottled(verifyingState, force = true)
            }

            if (req.expectedSize > 0L && actualLen != req.expectedSize) {
                partFile.delete()
                metaFile.delete()
                throw IllegalStateException("安装包大小不符：期望 ${req.expectedSize}，实际 $actualLen")
            }

            val actualSha = computeSha256(partFile)
            if (!actualSha.equals(req.expectedSha256, ignoreCase = true)) {
                partFile.delete()
                metaFile.delete()
                throw IllegalStateException("安装包 SHA-256 校验不一致，已清理损坏文件")
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            metaFile.delete()
            cleanupOldUpdates(dir, req.versionCode)

            val doneState = stateSnapshot.get().copy(
                state = STATE_READY,
                downloadedBytes = finalFile.length(),
                totalBytes = finalFile.length(),
                progress = 1.0,
                speedBps = 0L,
                activeThreads = 0,
                filePath = finalFile.absolutePath,
                error = null,
                stageText = "下载完成并通过 SHA-256 安全校验",
            )
            if (updateStateIfCurrent(req.gen, doneState)) {
                cancelProgressNotification()
                postDoneNotification(req.versionName, finalFile.absolutePath)
            }
        } catch (e: Exception) {
            if (isCancelled(req.gen, cancelFlag)) return
            val cur = stateSnapshot.get()
            val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            val failedState = cur.copy(
                state = STATE_FAILED,
                speedBps = 0L,
                activeThreads = 0,
                error = msg,
                stageText = "下载中断（已保留断点）：$msg",
            )
            if (updateStateIfCurrent(req.gen, failedState)) {
                cancelProgressNotification()
                postFailedNotification(req.versionName, cur.downloadedBytes > 0L)
            }
        }
    }

    /**
     * 多分片 Range 并发下载，返回 `false` 仅表示服务端不支持 Range(返回了 200) 需切回单流。
     */
    private fun downloadSegmented(
        req: DownloadRequest,
        cancelFlag: AtomicBoolean,
        partFile: File,
        metaFile: File,
        totalSize: Long,
        concurrency: Int,
        failoverIps: List<String>,
        topEdge: CloudflareEdgeOptimizer.EdgeCandidate?,
        getTarget: (Boolean, String?) -> CloudflareEdgeOptimizer.ResolvedTarget,
    ): Boolean {
        val chunkSize = UpdateDownloadPolicy.DEFAULT_CHUNK_SIZE_BYTES
        val chunks = UpdateDownloadPolicy.planChunks(totalSize, chunkSize)
        if (chunks.isEmpty()) return false

        val chunkBytes = AtomicLongArray(chunks.size)
        val completed = BooleanArray(chunks.size)
        var resumedCount = 0
        var resumedBytes = 0L

        val metaLock = Any()
        if (partFile.exists() && metaFile.exists()) {
            val loaded = loadResumeMeta(metaFile)
            if (loaded != null && UpdateDownloadPolicy.shouldReuseResumeMeta(
                    loaded.sha256,
                    loaded.totalSize,
                    loaded.chunkSize,
                    req.expectedSha256,
                    totalSize,
                    chunkSize,
                    partFile.length(),
                )
            ) {
                for (idx in loaded.completedIndices) {
                    if (idx in chunks.indices && !completed[idx]) {
                        completed[idx] = true
                        val len = chunks[idx].length()
                        chunkBytes.set(idx, len)
                        resumedBytes += len
                        resumedCount++
                    }
                }
            }
        }

        if (resumedCount == 0 || !partFile.exists() || partFile.length() != totalSize) {
            resumedBytes = 0L
            for (i in completed.indices) {
                completed[i] = false
                chunkBytes.set(i, 0L)
            }
            RandomAccessFile(partFile, "rw").use { it.setLength(totalSize) }
            saveResumeMeta(metaFile, req.expectedSha256, totalSize, chunkSize, completed)
        }

        val queue = ConcurrentLinkedQueue<UpdateDownloadPolicy.ChunkRange>()
        for (c in chunks) {
            if (!completed[c.index]) queue.add(c)
        }

        val edgeIdx = AtomicInteger(0)
        val currentEdgeColo = AtomicReference(topEdge?.colo.orEmpty())
        val currentEdgeIp = AtomicReference(topEdge?.ip.orEmpty())
        val currentEdgeRtt = AtomicLong(topEdge?.rttMs ?: 0L)
        val networkBytes = AtomicLong(0L)
        val activeWorkers = AtomicInteger(0)
        val fatalError = AtomicReference<Throwable?>(null)
        val fallbackToSingle = AtomicBoolean(false)

        val stageInit = buildString {
            if (resumedBytes > 0L) append("已从断点续传 ")
            else append("正在多通道加速下载 ")
            if (topEdge != null && topEdge.colo.isNotEmpty()) {
                append("· CF-${topEdge.colo} (${topEdge.rttMs}ms)")
            } else {
                append("· $concurrency 线程")
            }
        }
        val initState = stateSnapshot.get().copy(
            state = STATE_DOWNLOADING,
            downloadedBytes = resumedBytes,
            totalBytes = totalSize,
            progress = (resumedBytes.toDouble() / totalSize.toDouble()).coerceIn(0.0, 1.0),
            activeThreads = concurrency,
            edgeIp = currentEdgeIp.get(),
            edgeColo = currentEdgeColo.get(),
            edgeRttMs = currentEdgeRtt.get(),
            resumedBytes = resumedBytes,
            stageText = stageInit,
        )
        if (updateStateIfCurrent(req.gen, initState)) {
            updateNotificationThrottled(initState, force = true)
        }

        if (queue.isEmpty()) return true

        val pool = Executors.newFixedThreadPool(concurrency)
        val monitorStop = AtomicBoolean(false)
        val monitorThread = Thread {
            var lastNet = 0L
            var lastTs = SystemClock.elapsedRealtime()
            while (!monitorStop.get() && !isCancelled(req.gen, cancelFlag) && fatalError.get() == null) {
                try {
                    Thread.sleep(300)
                } catch (_: InterruptedException) {
                    break
                }
                val now = SystemClock.elapsedRealtime()
                val dtMs = (now - lastTs).coerceAtLeast(1L)
                val netNow = networkBytes.get()
                val dBytes = (netNow - lastNet).coerceAtLeast(0L)
                val speed = (dBytes * 1000L) / dtMs
                lastNet = netNow
                lastTs = now

                var sum = 0L
                for (i in 0 until chunkBytes.length()) sum += chunkBytes.get(i)
                val clampedSum = sum.coerceIn(0L, totalSize)
                val progress = (clampedSum.toDouble() / totalSize.toDouble()).coerceIn(0.0, 1.0)
                val workers = activeWorkers.get().coerceAtLeast(1)
                val colo = currentEdgeColo.get()
                val rtt = currentEdgeRtt.get()
                val stage = buildString {
                    append("${workers} 线程加速")
                    if (colo.isNotEmpty()) append(" · CF-$colo")
                    if (rtt > 0L) append(" (${rtt}ms)")
                    if (resumedBytes > 0L) append(" · 含续传")
                }
                val next = stateSnapshot.get().copy(
                    state = STATE_DOWNLOADING,
                    downloadedBytes = clampedSum,
                    totalBytes = totalSize,
                    progress = progress,
                    speedBps = speed,
                    activeThreads = workers,
                    edgeIp = currentEdgeIp.get(),
                    edgeColo = colo,
                    edgeRttMs = rtt,
                    resumedBytes = resumedBytes,
                    stageText = stage,
                )
                if (updateStateIfCurrent(req.gen, next)) {
                    updateNotificationThrottled(next, force = false)
                }
            }
        }
        monitorThread.start()

        try {
            val tasks = (0 until concurrency).map { workerId ->
                Runnable {
                    activeWorkers.incrementAndGet()
                    try {
                        val buf = ByteArray(64 * 1024)
                        while (!isCancelled(req.gen, cancelFlag) &&
                            fatalError.get() == null &&
                            !fallbackToSingle.get()
                        ) {
                            val chunk = queue.poll() ?: break
                            var done = false
                            var lastErr: Exception? = null
                            var lastUrl: String? = null
                            val baseIdx = edgeIdx.get()
                            for (attempt in 0 until 4) {
                                if (isCancelled(req.gen, cancelFlag) ||
                                    fatalError.get() != null ||
                                    fallbackToSingle.get()
                                ) {
                                    break
                                }
                                chunkBytes.set(chunk.index, 0L)
                                val ipIndex = if (attempt == 3 && failoverIps.contains("")) {
                                    failoverIps.indexOf("")
                                } else {
                                    (baseIdx + workerId + attempt) % failoverIps.size.coerceAtLeast(1)
                                }
                                val chosenIp = failoverIps.getOrNull(ipIndex).orEmpty()
                                var conn: HttpURLConnection? = null
                                try {
                                    val t = getTarget(attempt > 0 && lastErr is HttpStatusException, lastUrl)
                                    lastUrl = t.finalUrl
                                    val startNs = System.nanoTime()
                                    conn = CloudflareEdgeOptimizer.openOptimizedConnection(
                                        targetUrl = t.finalUrl,
                                        originalHost = t.host,
                                        pinnedIp = chosenIp.ifEmpty { null },
                                        connectTimeoutMs = 10_000,
                                        readTimeoutMs = 12_000,
                                    )
                                    activeConnections.add(conn)
                                    conn.requestMethod = "GET"
                                    conn.setRequestProperty("Range", "bytes=${chunk.start}-${chunk.end}")
                                    val code = conn.responseCode
                                    val rttMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                                    val ctype = conn.getHeaderField("Content-Type").orEmpty().lowercase(Locale.US)
                                    if (ctype.contains("text/html")) {
                                        throw IOException("直链返回了网页而非安装包")
                                    }
                                    if (code == 200) {
                                        if (fallbackToSingle.compareAndSet(false, true)) {
                                            abortActiveConnections()
                                        }
                                        return@Runnable
                                    }
                                    if (code == 401 || code == 403 || code == 410) {
                                        throw HttpStatusException(code)
                                    }
                                    if (code != 206) {
                                        throw IOException("HTTP $code")
                                    }
                                    val cr = conn.getHeaderField("Content-Range").orEmpty()
                                    if (!UpdateDownloadPolicy.isValidContentRangeForChunk(cr, chunk.start, chunk.end, totalSize)) {
                                        throw IOException("Content-Range 不匹配：$cr")
                                    }
                                    val cfColo = UpdateDownloadPolicy.parseCfColo(conn.getHeaderField("CF-Ray"))
                                    if (cfColo.isNotEmpty()) currentEdgeColo.set(cfColo)
                                    currentEdgeIp.set(chosenIp)
                                    currentEdgeRtt.set(rttMs)

                                    var written = 0L
                                    var windowBytes = 0L
                                    var windowStartMs = SystemClock.elapsedRealtime()
                                    RandomAccessFile(partFile, "rw").use { raf ->
                                        raf.seek(chunk.start)
                                        conn.inputStream.use { ins ->
                                            val want = chunk.length()
                                            while (written < want) {
                                                if (isCancelled(req.gen, cancelFlag) ||
                                                    fatalError.get() != null ||
                                                    fallbackToSingle.get()
                                                ) {
                                                    return@Runnable
                                                }
                                                val toRead = minOf(buf.size.toLong(), want - written).toInt()
                                                val n = ins.read(buf, 0, toRead)
                                                if (n <= 0) break
                                                raf.write(buf, 0, n)
                                                written += n
                                                windowBytes += n
                                                chunkBytes.set(chunk.index, written)
                                                networkBytes.addAndGet(n.toLong())

                                                // 10 秒慢速节点自动驱逐并切换 Cloudflare 节点
                                                val nowMs = SystemClock.elapsedRealtime()
                                                val winMs = nowMs - windowStartMs
                                                if (winMs >= 10_000L) {
                                                    val avgBps = (windowBytes * 1000L) / winMs
                                                    if (avgBps < 8_192L && failoverIps.size > 1) {
                                                        throw IOException("当前节点速度过低，切换优选节点")
                                                    }
                                                    windowBytes = 0L
                                                    windowStartMs = nowMs
                                                }
                                            }
                                        }
                                    }
                                    if (written != chunk.length()) {
                                        throw IOException("分片 ${chunk.index} 读取不完整：$written/${chunk.length()}")
                                    }
                                    synchronized(metaLock) {
                                        if (isCancelled(req.gen, cancelFlag)) return@Runnable
                                        completed[chunk.index] = true
                                        saveResumeMeta(metaFile, req.expectedSha256, totalSize, chunkSize, completed)
                                    }
                                    done = true
                                    break
                                } catch (e: Exception) {
                                    lastErr = e
                                    edgeIdx.incrementAndGet()
                                    if (attempt < 3 &&
                                        !isCancelled(req.gen, cancelFlag) &&
                                        fatalError.get() == null &&
                                        !fallbackToSingle.get()
                                    ) {
                                        try {
                                            Thread.sleep(500L * (attempt + 1))
                                        } catch (_: InterruptedException) {
                                            break
                                        }
                                    }
                                } finally {
                                    if (conn != null) {
                                        activeConnections.remove(conn)
                                        try {
                                            conn.disconnect()
                                        } catch (_: Exception) {
                                        }
                                    }
                                }
                            }
                            if (!done && !fallbackToSingle.get() && !isCancelled(req.gen, cancelFlag)) {
                                if (fatalError.compareAndSet(null, lastErr ?: IOException("分片下载失败"))) {
                                    abortActiveConnections()
                                }
                                break
                            }
                        }
                    } finally {
                        activeWorkers.decrementAndGet()
                    }
                }
            }
            val futures = tasks.map { pool.submit(it) }
            for (f in futures) {
                f.get()
            }
        } finally {
            monitorStop.set(true)
            monitorThread.interrupt()
            pool.shutdownNow()
            try {
                pool.awaitTermination(2, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
        }

        if (fallbackToSingle.get()) return false
        fatalError.get()?.let { throw it }
        return true
    }

    /**
     * 服务端返回 200 全量流时的单线程兜底（支持 3 次重连与 Range 续传尝试）。
     */
    private fun downloadSingleStream(
        req: DownloadRequest,
        cancelFlag: AtomicBoolean,
        partFile: File,
        expectedTotalSize: Long,
        failoverIps: List<String>,
        topEdge: CloudflareEdgeOptimizer.EdgeCandidate?,
        getTarget: (Boolean, String?) -> CloudflareEdgeOptimizer.ResolvedTarget,
    ) {
        var knownTotal = expectedTotalSize.coerceAtLeast(0L)
        var offset = 0L
        if (partFile.exists()) {
            partFile.delete()
        }
        val buf = ByteArray(64 * 1024)
        var lastUiMs = SystemClock.elapsedRealtime()
        var windowBytes = 0L
        var lastErr: Exception? = null
        var lastUrl: String? = null
        val contentRangeRegex = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)

        for (attempt in 0 until 4) {
            if (isCancelled(req.gen, cancelFlag)) return
            val ip = if (attempt == 3 && failoverIps.contains("")) {
                ""
            } else {
                failoverIps.getOrNull(attempt % failoverIps.size.coerceAtLeast(1)).orEmpty()
            }
            var conn: HttpURLConnection? = null
            try {
                val t = getTarget(attempt > 0 && lastErr is HttpStatusException, lastUrl)
                lastUrl = t.finalUrl
                val startNs = System.nanoTime()
                conn = CloudflareEdgeOptimizer.openOptimizedConnection(
                    targetUrl = t.finalUrl,
                    originalHost = t.host,
                    pinnedIp = ip.ifEmpty { null },
                    connectTimeoutMs = 10_000,
                    readTimeoutMs = 15_000,
                )
                activeConnections.add(conn)
                conn.requestMethod = "GET"
                if (offset > 0L) {
                    conn.setRequestProperty("Range", "bytes=$offset-")
                }
                val code = conn.responseCode
                val rttMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val ctype = conn.getHeaderField("Content-Type").orEmpty().lowercase(Locale.US)
                if (ctype.contains("text/html")) {
                    throw IOException("直链返回了网页而非 APK")
                }
                if (code == 401 || code == 403 || code == 410) {
                    throw HttpStatusException(code)
                }
                if (code != 200 && code != 206) {
                    throw IOException("下载失败 HTTP $code")
                }
                var append = false
                var effectiveTotal = knownTotal
                if (code == 206) {
                    val cr = conn.getHeaderField("Content-Range")?.trim().orEmpty()
                    val m = contentRangeRegex.matchEntire(cr)
                        ?: throw IOException("Content-Range 无效：$cr")
                    val crStart = m.groupValues[1].toLongOrNull() ?: throw IOException("Content-Range 无效：$cr")
                    val crEnd = m.groupValues[2].toLongOrNull() ?: throw IOException("Content-Range 无效：$cr")
                    if (crStart != offset || crEnd < crStart) {
                        throw IOException("Content-Range 偏移不匹配：$cr (期望 $offset)")
                    }
                    val totalTok = m.groupValues[3]
                    if (totalTok != "*") {
                        val crTotal = totalTok.toLongOrNull() ?: throw IOException("Content-Range 无效：$cr")
                        if (crTotal <= crEnd) throw IOException("Content-Range 总大小异常：$cr")
                        if (knownTotal > 0L && crTotal != knownTotal) {
                            throw IOException("总大小不匹配：$crTotal/$knownTotal")
                        }
                        if (effectiveTotal <= 0L) effectiveTotal = crTotal
                    } else if (effectiveTotal <= 0L) {
                        val cl = conn.contentLengthLong
                        if (cl > 0L) effectiveTotal = offset + cl
                    }
                    append = offset > 0L
                } else {
                    offset = 0L
                    append = false
                    if (effectiveTotal <= 0L) {
                        effectiveTotal = conn.contentLengthLong.takeIf { it > 0L } ?: 0L
                    }
                }
                if (effectiveTotal > 0L && knownTotal <= 0L) {
                    knownTotal = effectiveTotal
                }
                val colo = UpdateDownloadPolicy.parseCfColo(conn.getHeaderField("CF-Ray")).ifEmpty { topEdge?.colo.orEmpty() }

                FileOutputStream(partFile, append).use { fos ->
                    conn.inputStream.use { ins ->
                        while (true) {
                            if (isCancelled(req.gen, cancelFlag)) return
                            val n = ins.read(buf)
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                            offset += n
                            windowBytes += n

                            val nowMs = SystemClock.elapsedRealtime()
                            val dt = nowMs - lastUiMs
                            if (dt >= 280L) {
                                val speed = (windowBytes * 1000L) / dt.coerceAtLeast(1L)
                                windowBytes = 0L
                                lastUiMs = nowMs
                                val progress = if (effectiveTotal > 0L) {
                                    (offset.toDouble() / effectiveTotal.toDouble()).coerceIn(0.0, 1.0)
                                } else {
                                    0.0
                                }
                                val next = stateSnapshot.get().copy(
                                    state = STATE_DOWNLOADING,
                                    downloadedBytes = offset,
                                    totalBytes = effectiveTotal,
                                    progress = progress,
                                    speedBps = speed,
                                    activeThreads = 1,
                                    edgeIp = ip,
                                    edgeColo = colo,
                                    edgeRttMs = rttMs,
                                    resumedBytes = 0L,
                                    stageText = if (colo.isNotEmpty()) "单通道加速 · CF-$colo" else "正在下载安装包…",
                                )
                                if (updateStateIfCurrent(req.gen, next)) {
                                    updateNotificationThrottled(next, force = false)
                                }
                            }
                        }
                    }
                    fos.fd.sync()
                }
                if (effectiveTotal > 0L && offset < effectiveTotal) {
                    throw IOException("连接提前断开: $offset/$effectiveTotal")
                }
                return
            } catch (e: Exception) {
                lastErr = e
                if (attempt < 3 && !isCancelled(req.gen, cancelFlag)) {
                    try {
                        Thread.sleep(600L * (attempt + 1))
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            } finally {
                if (conn != null) {
                    activeConnections.remove(conn)
                    try {
                        conn.disconnect()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        throw lastErr ?: IOException("下载失败")
    }

    private fun isCancelled(gen: Long, cancelFlag: AtomicBoolean): Boolean =
        cancelFlag.get() || generation.get() != gen

    private fun updateStateIfCurrent(gen: Long, next: State): Boolean {
        val applied = synchronized(stateLock) {
            if (generation.get() == gen) {
                stateSnapshot.set(next)
                true
            } else {
                false
            }
        }
        if (applied) {
            emitState(next)
        }
        return applied
    }

    private fun updateState(next: State) {
        synchronized(stateLock) {
            stateSnapshot.set(next)
        }
        emitState(next)
    }

    private fun emitState(state: State) {
        val cb = progressListener ?: return
        val map = state.toMap()
        mainHandler.post {
            try {
                cb(map)
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL_ID, "应用更新下载", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun updateNotificationThrottled(st: State, force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force) {
            val prev = lastNotifyMs.get()
            if (now - prev < 700L) return
            if (!lastNotifyMs.compareAndSet(prev, now)) return
        } else {
            lastNotifyMs.set(now)
        }
        try {
            val pct = (st.progress * 100.0).toInt().coerceIn(0, 100)
            val n = buildProgressNotification(
                versionName = st.versionName,
                progress = pct,
                speedBps = st.speedBps,
                stageText = st.stageText,
                silent = st.silent,
                colo = st.edgeColo,
                threads = st.activeThreads,
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID_PROGRESS, n)
        } catch (_: Exception) {
        }
    }

    private fun buildProgressNotification(
        versionName: String,
        progress: Int,
        speedBps: Long,
        stageText: String,
        silent: Boolean,
        colo: String,
        threads: Int,
    ): Notification {
        val openIntent = MainActivity.updateLaunchIntent(this)
        val openPi = PendingIntent.getActivity(
            this,
            2041,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancelIntent = Intent(this, UpdateDownloadService::class.java).apply {
            action = ACTION_CANCEL
            putExtra(EXTRA_DELETE_PART, false)
        }
        val cancelPi = PendingIntent.getService(
            this,
            2042,
            cancelIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = if (silent) {
            "正在后台准备 Alter Ego $versionName"
        } else {
            "正在下载 Alter Ego $versionName（$progress%）"
        }
        val speedLabel = formatSpeed(speedBps)
        val body = buildString {
            if (speedLabel.isNotEmpty()) append(speedLabel) else append(stageText)
            if (threads > 1) append(" · ${threads}线程")
            if (colo.isNotEmpty()) append(" · CF-$colo")
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(body)
            .setProgress(100, progress, progress == 0 && speedBps == 0L)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "取消", cancelPi)
            .build()
    }

    private fun cancelProgressNotification() {
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID_PROGRESS)
        } catch (_: Exception) {
        }
    }

    private fun postDoneNotification(versionName: String, apkPath: String) {
        try {
            val openIntent = MainActivity.updateLaunchIntent(this, installPath = apkPath)
            val pi = PendingIntent.getActivity(
                this,
                2043,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Alter Ego $versionName 已下载完成")
                .setContentText("已通过 SHA-256 安全校验，点击立即安装")
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .build()
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID_DONE, n)
        } catch (_: Exception) {
        }
    }

    private fun postFailedNotification(versionName: String, hasResumePart: Boolean) {
        try {
            val pi = PendingIntent.getActivity(
                this,
                2044,
                MainActivity.updateLaunchIntent(this),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("Alter Ego $versionName 更新下载中断")
                .setContentText(if (hasResumePart) "已保存断点进度，点击返回应用继续下载" else "点击返回应用重试")
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID_DONE, n)
        } catch (_: Exception) {
        }
    }

    private fun formatSpeed(bps: Long): String {
        if (bps <= 0L) return ""
        return when {
            bps >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB/s", bps / (1024.0 * 1024.0))
            bps >= 1024L -> String.format(Locale.US, "%.0f KB/s", bps / 1024.0)
            else -> "$bps B/s"
        }
    }

    private data class ResumeMeta(
        val sha256: String,
        val totalSize: Long,
        val chunkSize: Int,
        val completedIndices: List<Int>,
    )

    private fun loadResumeMeta(metaFile: File): ResumeMeta? {
        return try {
            val obj = JSONObject(metaFile.readText(Charsets.UTF_8))
            val arr = obj.optJSONArray("completedChunks") ?: JSONArray()
            val indices = ArrayList<Int>(arr.length())
            for (i in 0 until arr.length()) {
                indices.add(arr.optInt(i, -1))
            }
            ResumeMeta(
                sha256 = obj.optString("sha256", ""),
                totalSize = obj.optLong("totalSize", -1L),
                chunkSize = obj.optInt("chunkSize", 0),
                completedIndices = indices,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun saveResumeMeta(
        metaFile: File,
        sha256: String,
        totalSize: Long,
        chunkSize: Int,
        completed: BooleanArray,
    ) {
        try {
            val arr = JSONArray()
            for (i in completed.indices) {
                if (completed[i]) arr.put(i)
            }
            val obj = JSONObject().apply {
                put("sha256", sha256)
                put("totalSize", totalSize)
                put("chunkSize", chunkSize)
                put("completedChunks", arr)
            }
            val tmp = File(metaFile.parentFile, "${metaFile.name}.tmp")
            tmp.writeText(obj.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(metaFile)) {
                tmp.copyTo(metaFile, overwrite = true)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private data class DownloadRequest(
        val gen: Long,
        val url: String,
        val versionCode: Int,
        val versionName: String,
        val expectedSize: Long,
        val expectedSha256: String,
        val silent: Boolean,
        val cfAutoOptimize: Boolean,
        val cfCustomHost: String,
        val requestedThreads: Int,
    )

    private class HttpStatusException(val code: Int) : IOException("HTTP $code")

    data class State(
        val state: String = STATE_IDLE,
        val versionCode: Int = 0,
        val versionName: String = "",
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val progress: Double = 0.0,
        val speedBps: Long = 0L,
        val activeThreads: Int = 0,
        val edgeIp: String = "",
        val edgeColo: String = "",
        val edgeRttMs: Long = 0L,
        val resumedBytes: Long = 0L,
        val filePath: String? = null,
        val error: String? = null,
        val stageText: String = "",
        val silent: Boolean = false,
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "state" to state,
            "versionCode" to versionCode,
            "versionName" to versionName,
            "downloadedBytes" to downloadedBytes,
            "totalBytes" to totalBytes,
            "progress" to progress,
            "speedBps" to speedBps,
            "activeThreads" to activeThreads,
            "edgeIp" to edgeIp,
            "edgeColo" to edgeColo,
            "edgeRttMs" to edgeRttMs,
            "resumedBytes" to resumedBytes,
            "filePath" to filePath,
            "error" to error,
            "stageText" to stageText,
            "silent" to silent,
        )
    }

    companion object {
        const val CHANNEL_ID = "alter_ego_update"
        private const val NOTIF_ID_PROGRESS = 2041
        private const val NOTIF_ID_DONE = 2042

        const val STATE_IDLE = "idle"
        const val STATE_PROBING = "probing"
        const val STATE_DOWNLOADING = "downloading"
        const val STATE_VERIFYING = "verifying"
        const val STATE_READY = "ready"
        const val STATE_FAILED = "failed"
        const val STATE_CANCELLED = "cancelled"

        private const val ACTION_START = "com.parallelspace.parallel_space.UPDATE_START"
        private const val ACTION_CANCEL = "com.parallelspace.parallel_space.UPDATE_CANCEL"
        private const val EXTRA_URL = "url"
        private const val EXTRA_VERSION_CODE = "versionCode"
        private const val EXTRA_VERSION_NAME = "versionName"
        private const val EXTRA_SIZE = "size"
        private const val EXTRA_SHA256 = "sha256"
        private const val EXTRA_SILENT = "silent"
        private const val EXTRA_CF_AUTO = "cfAuto"
        private const val EXTRA_CF_CUSTOM_HOST = "cfCustomHost"
        private const val EXTRA_CF_THREADS = "cfThreads"
        private const val EXTRA_DELETE_PART = "deletePart"
        private const val EXTRA_CANCEL_GEN = "cancelGen"

        private val generation = AtomicLong(0L)
        private val activeCancelFlag = AtomicReference<AtomicBoolean?>(null)
        private val workerRunning = AtomicBoolean(false)
        private val stateLock = Any()
        private val downloadCoordinator = Executors.newSingleThreadExecutor()
        private val stateSnapshot = AtomicReference(State())

        @Volatile
        var progressListener: ((Map<String, Any?>) -> Unit)? = null

        private fun isActiveState(state: String): Boolean =
            state == STATE_PROBING || state == STATE_DOWNLOADING || state == STATE_VERIFYING

        fun updatesDir(context: Context): File = File(context.cacheDir, "updates")

        fun start(
            context: Context,
            url: String,
            versionCode: Int,
            versionName: String,
            size: Long,
            sha256: String,
            silent: Boolean,
            cfAuto: Boolean,
            cfCustomHost: String,
            cfThreads: Int,
        ): Map<String, Any?> {
            val cleanUrl = url.trim()
            val cleanSha = sha256.trim().lowercase(Locale.US)
            if (cleanUrl.isEmpty() || versionCode <= 0 || cleanSha.length != 64) {
                val failed = synchronized(stateLock) {
                    val prev = stateSnapshot.get()
                    prev.copy(
                        state = STATE_FAILED,
                        speedBps = 0L,
                        activeThreads = 0,
                        error = "无效的更新下载参数",
                        stageText = "更新下载参数无效",
                    ).also { stateSnapshot.set(it) }
                }
                val map = failed.toMap()
                Handler(Looper.getMainLooper()).post { progressListener?.invoke(map) }
                return map
            }

            val intent = Intent(context, UpdateDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URL, cleanUrl)
                putExtra(EXTRA_VERSION_CODE, versionCode)
                putExtra(EXTRA_VERSION_NAME, versionName)
                putExtra(EXTRA_SIZE, size)
                putExtra(EXTRA_SHA256, cleanSha)
                putExtra(EXTRA_SILENT, silent)
                putExtra(EXTRA_CF_AUTO, cfAuto)
                putExtra(EXTRA_CF_CUSTOM_HOST, cfCustomHost)
                putExtra(EXTRA_CF_THREADS, cfThreads)
            }
            var launchErr: Exception? = null
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    context.startForegroundService(intent)
                } catch (e: Exception) {
                    try {
                        context.startService(intent)
                    } catch (e2: Exception) {
                        launchErr = e2
                    }
                }
            } else {
                try {
                    context.startService(intent)
                } catch (e: Exception) {
                    launchErr = e
                }
            }
            if (launchErr != null) {
                val msg = launchErr.message?.takeIf { it.isNotBlank() } ?: launchErr.javaClass.simpleName
                val failed = synchronized(stateLock) {
                    stateSnapshot.get().copy(
                        state = STATE_FAILED,
                        versionCode = versionCode,
                        versionName = versionName.ifBlank { "$versionCode" },
                        speedBps = 0L,
                        activeThreads = 0,
                        error = msg,
                        stageText = "无法启动后台下载服务：$msg",
                    ).also { stateSnapshot.set(it) }
                }
                val map = failed.toMap()
                Handler(Looper.getMainLooper()).post { progressListener?.invoke(map) }
                return map
            }
            return synchronized(stateLock) { stateSnapshot.get() }.toMap()
        }

        fun cancel(context: Context, deletePart: Boolean) {
            val cancelGen = generation.incrementAndGet()
            activeCancelFlag.get()?.set(true)
            val next = synchronized(stateLock) {
                val prev = stateSnapshot.get()
                prev.copy(
                    state = STATE_CANCELLED,
                    speedBps = 0L,
                    activeThreads = 0,
                    stageText = if (deletePart) "已取消下载并清理缓存" else "已暂停，断点进度已保留",
                    error = null,
                ).also { stateSnapshot.set(it) }
            }
            if (deletePart && next.versionCode > 0) {
                val appCtx = context.applicationContext
                val delVer = next.versionCode
                downloadCoordinator.execute {
                    val dir = updatesDir(appCtx)
                    File(dir, "update_${delVer}.apk.part").delete()
                    File(dir, "update_${delVer}.apk.meta").delete()
                }
            }
            val map = next.toMap()
            Handler(Looper.getMainLooper()).post { progressListener?.invoke(map) }
            try {
                context.startService(
                    Intent(context, UpdateDownloadService::class.java).apply {
                        action = ACTION_CANCEL
                        putExtra(EXTRA_DELETE_PART, deletePart)
                        putExtra(EXTRA_CANCEL_GEN, cancelGen)
                    },
                )
            } catch (_: Exception) {
            }
        }

        fun latestSnapshot(
            context: Context,
            checkVersionCode: Int = 0,
            checkSize: Long = -1L,
            checkSha256: String = "",
        ): Map<String, Any?> {
            val cur = synchronized(stateLock) { stateSnapshot.get() }
            if (isActiveState(cur.state)) {
                return cur.toMap()
            }
            if (checkVersionCode > 0 && checkSize > 0L && checkSha256.trim().length == 64) {
                val wantSha = checkSha256.trim().lowercase(Locale.US)
                val cached = checkCachedApk(context, checkVersionCode, checkSize, wantSha)
                if (cached != null) {
                    val ready = State(
                        state = STATE_READY,
                        versionCode = checkVersionCode,
                        versionName = if (cur.versionCode == checkVersionCode) cur.versionName else "",
                        downloadedBytes = cached.length(),
                        totalBytes = cached.length(),
                        progress = 1.0,
                        resumedBytes = cached.length(),
                        filePath = cached.absolutePath,
                        stageText = "新版本已下载并完成安全校验",
                        silent = cur.silent,
                    )
                    synchronized(stateLock) {
                        if (!isActiveState(stateSnapshot.get().state)) {
                            stateSnapshot.set(ready)
                        }
                    }
                    return ready.toMap()
                }
                val resumed = inspectPartialResumeBytes(context, checkVersionCode, checkSize, wantSha)
                if (resumed > 0L) {
                    val paused = State(
                        state = STATE_IDLE,
                        versionCode = checkVersionCode,
                        versionName = if (cur.versionCode == checkVersionCode) cur.versionName else "",
                        downloadedBytes = resumed,
                        totalBytes = checkSize,
                        progress = (resumed.toDouble() / checkSize.toDouble()).coerceIn(0.0, 1.0),
                        resumedBytes = resumed,
                        stageText = "已缓存断点进度，可继续极速续传",
                    )
                    return paused.toMap()
                }
                if (cur.versionCode > 0 && cur.versionCode != checkVersionCode) {
                    return State().toMap()
                }
            }
            return cur.toMap()
        }

        private fun inspectPartialResumeBytes(
            context: Context,
            versionCode: Int,
            expectedSize: Long,
            expectedSha256: String,
        ): Long {
            val dir = updatesDir(context)
            val partFile = File(dir, "update_$versionCode.apk.part")
            val metaFile = File(dir, "update_$versionCode.apk.meta")
            if (!partFile.isFile || !metaFile.isFile) return 0L
            return try {
                val obj = JSONObject(metaFile.readText(Charsets.UTF_8))
                val metaSha = obj.optString("sha256", "")
                val metaSize = obj.optLong("totalSize", -1L)
                val metaChunk = obj.optInt("chunkSize", 0)
                if (!UpdateDownloadPolicy.shouldReuseResumeMeta(
                        metaSha,
                        metaSize,
                        metaChunk,
                        expectedSha256,
                        expectedSize,
                        UpdateDownloadPolicy.DEFAULT_CHUNK_SIZE_BYTES,
                        partFile.length(),
                    )
                ) {
                    return 0L
                }
                val chunks = UpdateDownloadPolicy.planChunks(expectedSize, metaChunk)
                val arr = obj.optJSONArray("completedChunks") ?: return 0L
                var sum = 0L
                val seen = HashSet<Int>()
                for (i in 0 until arr.length()) {
                    val idx = arr.optInt(i, -1)
                    if (idx in chunks.indices && seen.add(idx)) {
                        sum += chunks[idx].length()
                    }
                }
                sum.coerceIn(0L, expectedSize)
            } catch (_: Exception) {
                0L
            }
        }

        fun checkCachedApk(context: Context, versionCode: Int, expectedSize: Long, expectedSha256: String): File? {
            if (versionCode <= 0 || expectedSha256.length != 64) return null
            val f = File(updatesDir(context), "update_$versionCode.apk")
            if (!f.isFile) return null
            if (expectedSize > 0L && f.length() != expectedSize) return null
            return try {
                val sha = computeSha256(f)
                if (sha.equals(expectedSha256, ignoreCase = true)) f else null
            } catch (_: Exception) {
                null
            }
        }

        fun cleanupOldUpdates(dir: File, keepVersionCode: Int) {
            val files = dir.listFiles() ?: return
            val keepPrefix = "update_${keepVersionCode}.apk"
            for (f in files) {
                val name = f.name
                if (name.startsWith("update_") && !name.startsWith(keepPrefix)) {
                    try {
                        f.delete()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        fun computeSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            file.inputStream().use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            val bytes = digest.digest()
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
            }
            return sb.toString()
        }
    }
}
