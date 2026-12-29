package com.parallelspace.parallel_space

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger

/**
 * 分身「局域网极速快传」Wi-Fi P2P 引擎（零外网中转）。
 *
 * 发送端在本地随机高位端口拉起轻量 HTTP 服务（带 6 位 PIN 校验与 10 分钟自动销毁），
 * 接收端读取元数据与文件流并就地校验 SHA-256，校验通过后复用 [CloneDataBackup] 恢复。
 */
object CloneLanTransfer {
    private const val TAG = "CloneLanTransfer"
    private const val MAX_PIN_ATTEMPTS = 8
    private const val MAX_META_BYTES = 256 * 1024
    private const val MAX_RECV_FILE_BYTES = 2L * 1024L * 1024L * 1024L
    private val lock = Any()
    private val rng = SecureRandom()

    private class Session(
        val server: ServerSocket,
        val file: File,
        val deleteFileOnStop: Boolean,
        val pin: String,
        val host: String,
        val port: Int,
        val sha256: String,
        val metaJson: String,
        val expiresAtMs: Long,
        val executor: ExecutorService,
        val timer: Timer,
        val downloadCount: AtomicInteger = AtomicInteger(0),
        val failedPinCount: AtomicInteger = AtomicInteger(0),
    )

    @Volatile private var active: Session? = null

    fun startSend(
        ctx: Context,
        pkg: String,
        userId: Int,
        snapId: String?,
        includeApk: Boolean,
        appName: String,
        customLabel: String?,
        appVersion: String,
    ): Map<String, Any?> {
        stopSend()
        val cleanPkg = pkg.trim()
        val uid = userId.coerceAtLeast(0)
        if (cleanPkg.isEmpty()) return mapOf("r" to "error", "detail" to "包名不能为空")
        if (!VirtualEngine.available) {
            return mapOf("r" to "engine_unavailable", "detail" to (VirtualEngine.error ?: "引擎未就绪"))
        }

        val sourceFile: File
        val deleteOnStop: Boolean
        val cleanSnapId = snapId?.trim().orEmpty()
        if (cleanSnapId.isNotEmpty()) {
            val rec = CloneSnapshotIndex.find(ctx.filesDir, cleanPkg, uid, cleanSnapId)
                ?: return mapOf("r" to "missing", "detail" to "找不到要发送的快照")
            val dir = CloneSnapshotIndex.cloneDir(ctx.filesDir, cleanPkg, uid)
            val snapFile = File(dir, rec.fileName)
            if (!snapFile.isFile) return mapOf("r" to "missing", "detail" to "快照文件已丢失")
            sourceFile = snapFile
            deleteOnStop = false
        } else {
            val cacheDir = CloneDataBackup.backupCacheDir(ctx)
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val out = File(cacheDir, "lan_send_${System.currentTimeMillis()}.aebak")
            val packed = CloneDataBackup.pack(
                ctx,
                listOf(CloneDataBackup.Item(cleanPkg, uid, customLabel, appName.ifEmpty { cleanPkg })),
                out,
                appVersion,
                includeApk = includeApk,
            )
            if (packed["r"] != "ok" || !out.isFile) {
                out.delete()
                return packed
            }
            sourceFile = out
            deleteOnStop = true
        }

        val sha = sha256Of(sourceFile)
        val fileSize = sourceFile.length()
        val expiresAt = System.currentTimeMillis() + CloneLanTransferPolicy.DEFAULT_TTL_MS
        val label = customLabel?.trim().takeIf { !it.isNullOrEmpty() } ?: appName.ifEmpty { cleanPkg }
        val metaJson = CloneLanTransferPolicy.buildMetaJson(
            sourceFile.name,
            fileSize,
            sha,
            cleanPkg,
            label,
            appVersion,
            expiresAt,
        )

        val lanAddr = detectLanInet4Address()
        if (lanAddr == null) {
            if (deleteOnStop) sourceFile.delete()
            return mapOf("r" to "no_lan", "detail" to "未检测到可用局域网 IPv4 地址（请连接 Wi-Fi 或开启热点）")
        }
        val host = lanAddr.hostAddress.orEmpty()
        val server = try {
            ServerSocket(0, 16, lanAddr)
        } catch (t: Throwable) {
            if (deleteOnStop) sourceFile.delete()
            return mapOf("r" to "error", "detail" to "开启局域网端口失败: ${t.message}")
        }
        val port = server.localPort
        val pin = CloneLanTransferPolicy.generatePin(rng)
        val exec = Executors.newFixedThreadPool(4) { r -> Thread(r, "ae-lan-http").apply { isDaemon = true } }
        val timer = Timer("ae-lan-ttl", true)
        val session = Session(
            server = server,
            file = sourceFile,
            deleteFileOnStop = deleteOnStop,
            pin = pin,
            host = host,
            port = port,
            sha256 = sha,
            metaJson = metaJson,
            expiresAtMs = expiresAt,
            executor = exec,
            timer = timer,
        )
        synchronized(lock) { active = session }

        timer.schedule(
            object : TimerTask() {
                override fun run() {
                    stopIfSame(session)
                }
            },
            CloneLanTransferPolicy.DEFAULT_TTL_MS,
        )
        Thread({ acceptLoop(session) }, "ae-lan-accept").apply { isDaemon = true }.start()

        return sessionMap(session)
    }

    fun stopSend(): Map<String, Any?> {
        val old: Session?
        synchronized(lock) {
            old = active
            active = null
        }
        old?.let { cleanupSession(it) }
        return mapOf("r" to "ok", "active" to false)
    }

    fun status(): Map<String, Any?> {
        val cur = active
        if (cur == null || cur.server.isClosed || System.currentTimeMillis() > cur.expiresAtMs) {
            if (cur != null) stopSend()
            return mapOf("r" to "ok", "active" to false)
        }
        return sessionMap(cur)
    }

    fun receive(ctx: Context, rawInput: String): Map<String, Any?> {
        val ep = CloneLanTransferPolicy.parseTransferInput(rawInput)
            ?: return mapOf("r" to "invalid_input", "detail" to "传输链接或口令格式无效")
        if (!CloneLanTransferPolicy.isPreferredLanIpv4(ep.host) &&
            !ep.host.endsWith(".local", ignoreCase = true)
        ) {
            return mapOf("r" to "invalid_host", "detail" to "出于安全限制，仅允许连接到局域网内网地址或 .local 主机")
        }

        val metaUrl = URL("http://${ep.host}:${ep.port}/meta?pin=${ep.pin}")
        val metaConn = (metaUrl.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 15000
            instanceFollowRedirects = false
            requestMethod = "GET"
            setRequestProperty("Connection", "close")
        }
        val metaJsonText = try {
            val code = metaConn.responseCode
            if (code == 403 || code == 429) return mapOf("r" to "wrong_pin", "detail" to "配对码错误或发送端已锁定/停止")
            if (code == 410) return mapOf("r" to "expired", "detail" to "传输会话已过期")
            if (code != 200) return mapOf("r" to "http_error", "detail" to "发送端返回状态 HTTP $code")
            if (metaConn.contentLengthLong > MAX_META_BYTES) {
                return mapOf("r" to "invalid_meta", "detail" to "元数据体积异常")
            }
            val buf = ByteArray(16 * 1024)
            val out = ByteArrayOutputStream()
            metaConn.inputStream.use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    if (out.size() + n > MAX_META_BYTES) {
                        throw IOException("元数据超过大小上限")
                    }
                    out.write(buf, 0, n)
                }
            }
            String(out.toByteArray(), StandardCharsets.UTF_8)
        } catch (t: Throwable) {
            return mapOf("r" to "connect_error", "detail" to "无法连接到 ${ep.host}:${ep.port}：${t.message}")
        } finally {
            metaConn.disconnect()
        }

        val meta = CloneLanTransferPolicy.parseMetaJson(metaJsonText)
            ?: return mapOf("r" to "invalid_meta", "detail" to "发送端返回了无效的校验信息")

        val cacheDir = CloneDataBackup.backupCacheDir(ctx)
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val destFile = File(cacheDir, "lan_recv_${System.currentTimeMillis()}.aebak")

        val fileUrl = URL("http://${ep.host}:${ep.port}/file?pin=${ep.pin}")
        val fileConn = (fileUrl.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 60000
            instanceFollowRedirects = false
            requestMethod = "GET"
            setRequestProperty("Connection", "close")
        }
        var totalBytes = 0L
        val actualSha: String
        try {
            val code = fileConn.responseCode
            if (code == 403 || code == 429) return mapOf("r" to "wrong_pin", "detail" to "配对码已失效")
            if (code == 410) return mapOf("r" to "expired", "detail" to "传输会话已过期")
            if (code != 200) return mapOf("r" to "http_error", "detail" to "下载分身文件失败（HTTP $code）")

            val md = MessageDigest.getInstance("SHA-256")
            BufferedInputStream(fileConn.inputStream, 64 * 1024).use { input ->
                FileOutputStream(destFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        totalBytes += n
                        if (totalBytes > meta.fileSize || totalBytes > MAX_RECV_FILE_BYTES) {
                            throw IOException("接收数据大小超出预期")
                        }
                        md.update(buf, 0, n)
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            }
            actualSha = md.digest().joinToString("") { "%02x".format(Locale.US, it) }
        } catch (t: Throwable) {
            destFile.delete()
            return mapOf("r" to "download_error", "detail" to "接收过程中断：${t.message}")
        } finally {
            fileConn.disconnect()
        }

        if (totalBytes != meta.fileSize || !actualSha.equals(meta.sha256, ignoreCase = true)) {
            destFile.delete()
            return mapOf("r" to "checksum_mismatch", "detail" to "文件校验不一致，已自动丢弃")
        }

        val preview = CloneDataBackup.preview(destFile)
        if (preview["r"] != "ok") {
            destFile.delete()
            return preview
        }
        return mapOf(
            "r" to "ok",
            "path" to destFile.absolutePath,
            "fileSize" to totalBytes,
            "sha256" to actualSha,
            "preview" to preview,
        )
    }

    private fun acceptLoop(session: Session) {
        while (!session.server.isClosed) {
            val client = try {
                session.server.accept()
            } catch (_: Throwable) {
                break
            }
            try {
                session.executor.execute { handleClient(session, client) }
            } catch (_: RejectedExecutionException) {
                try { client.close() } catch (_: Throwable) {}
                break
            } catch (_: Throwable) {
                try { client.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun handleClient(session: Session, client: Socket) {
        try {
            client.soTimeout = 30000
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII))
            val reqLine = reader.readLine() ?: return
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isEmpty()) break
            }
            val parts = reqLine.split(' ')
            val method = parts.getOrNull(0).orEmpty()
            val target = parts.getOrNull(1).orEmpty()
            val out = client.getOutputStream()

            if (System.currentTimeMillis() > session.expiresAtMs) {
                stopIfSame(session)
                writeTextResponse(out, 410, "Gone", "application/json", "{\"error\":\"expired\"}")
                return
            }

            if (method != "GET") {
                writeTextResponse(out, 405, "Method Not Allowed", "application/json", "{\"ok\":false}")
                return
            }

            val qIdx = target.indexOf('?')
            val path = if (qIdx >= 0) target.substring(0, qIdx) else target
            val query = if (qIdx >= 0) target.substring(qIdx + 1) else ""
            val pinParam = query.split('&')
                .map { it.split('=', limit = 2) }
                .firstOrNull { it[0] == "pin" }
                ?.getOrNull(1)
                .orEmpty()

            if (!CloneLanTransferPolicy.constantTimeEquals(pinParam, session.pin)) {
                val fails = session.failedPinCount.incrementAndGet()
                if (fails >= MAX_PIN_ATTEMPTS) {
                    writeTextResponse(out, 429, "Too Many Requests", "application/json", "{\"error\":\"locked\"}")
                    stopIfSame(session)
                } else {
                    writeTextResponse(out, 403, "Forbidden", "application/json", "{\"error\":\"wrong_pin\"}")
                }
                return
            }

            when (path) {
                "/meta" -> writeTextResponse(out, 200, "OK", "application/json; charset=utf-8", session.metaJson)
                "/file" -> {
                    val f = session.file
                    if (!f.isFile) {
                        writeTextResponse(out, 404, "Not Found", "application/json", "{\"error\":\"missing\"}")
                        return
                    }
                    val headers = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: application/octet-stream\r\n")
                        append("Content-Length: ").append(f.length()).append("\r\n")
                        append("X-File-Sha256: ").append(session.sha256).append("\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    out.write(headers.toByteArray(StandardCharsets.US_ASCII))
                    BufferedInputStream(FileInputStream(f), 64 * 1024).use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                    }
                    out.flush()
                    session.downloadCount.incrementAndGet()
                }
                else -> writeTextResponse(out, 404, "Not Found", "application/json", "{\"error\":\"not_found\"}")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "handleClient", t)
        } finally {
            try { client.close() } catch (_: Throwable) {}
        }
    }

    private fun writeTextResponse(out: OutputStream, code: Int, reason: String, mime: String, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(mime).append("\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(StandardCharsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun stopIfSame(session: Session) {
        var matched = false
        synchronized(lock) {
            if (active === session) {
                active = null
                matched = true
            }
        }
        if (matched) cleanupSession(session)
    }

    private fun cleanupSession(session: Session) {
        try { session.timer.cancel() } catch (_: Throwable) {}
        try { session.server.close() } catch (_: Throwable) {}
        try { session.executor.shutdownNow() } catch (_: Throwable) {}
        if (session.deleteFileOnStop) {
            try { session.file.delete() } catch (_: Throwable) {}
        }
    }

    private fun sessionMap(s: Session): Map<String, Any?> = mapOf(
        "r" to "ok",
        "active" to true,
        "url" to CloneLanTransferPolicy.buildTransferUri(s.host, s.port, s.pin),
        "host" to s.host,
        "port" to s.port,
        "pin" to s.pin,
        "fileName" to s.file.name,
        "fileSize" to s.file.length(),
        "sha256" to s.sha256,
        "expiresAtMs" to s.expiresAtMs,
        "downloadCount" to s.downloadCount.get(),
    )

    private fun detectLanInet4Address(): Inet4Address? {
        var fallback: Inet4Address? = null
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val ip = addr.hostAddress ?: continue
                    if (CloneLanTransferPolicy.isPreferredLanIpv4(ip)) return addr
                    if (addr.isSiteLocalAddress && fallback == null) fallback = addr
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "detectLanInet4Address", t)
        }
        return fallback
    }

    private fun sha256Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(Locale.US, it) }
    }
}
