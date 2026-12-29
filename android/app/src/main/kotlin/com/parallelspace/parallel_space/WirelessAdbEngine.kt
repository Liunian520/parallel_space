package com.parallelspace.parallel_space

import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbAuthenticationFailedException
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.android.AndroidUtils
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.ConnectException
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.ArrayDeque
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 内置无线调试 ADB 引擎（免装 Shizuku，Android 11+ 直接在本机通过 TLS/SPAKE2 配对并执行原生特权命令）。
 *
 * 身份凭证采用首次运行在本机生成的 RSA-2048 私钥与自签名 X.509 证书，仅存放在应用私有目录。
 */
object WirelessAdbEngine {
    private const val PREFS = "ae_wireless_adb"
    private const val KEY_PAIRED = "paired"
    private const val KEY_LAST_HOST = "last_host"
    private const val KEY_LAST_PORT = "last_connect_port"
    private const val KEY_FILE_NAME = "adb_key.pk8"
    private const val CERT_FILE_NAME = "adb_cert.der"
    private const val MAX_OUTPUT_BYTES = 512 * 1024

    data class CmdResult(val exitCode: Int, val stdout: String, val stderr: String)

    private class LocalAdbManager(
        private val privKey: PrivateKey,
        private val cert: Certificate,
    ) : AbsAdbConnectionManager() {
        init {
            api = Build.VERSION.SDK_INT
            setTimeout(6L, TimeUnit.SECONDS)
            isThrowOnUnauthorised = true
        }

        override fun getPrivateKey(): PrivateKey = privKey
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "AlterEgo"
    }

    private val keyLock = Any()
    private val opLock = Any()
    private val watchdogExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ae-adb-watchdog").apply { isDaemon = true }
    }

    @Volatile private var cachedIdentity: Pair<PrivateKey, Certificate>? = null
    @Volatile private var managerRef: LocalAdbManager? = null
    @Volatile private var lastError: String = ""
    @Volatile var onStateChanged: ((Map<String, Any?>) -> Unit)? = null

    fun isConnected(): Boolean = managerRef?.let {
        runCatching { it.isConnected }.getOrDefault(false)
    } ?: false

    fun isPaired(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_PAIRED, false)

    fun notifyStateChanged(ctx: Context) {
        val cb = onStateChanged ?: return
        runCatching { cb(status(ctx)) }
    }

    fun status(ctx: Context): Map<String, Any?> {
        val p = prefs(ctx)
        return mapOf(
            "sdkInt" to Build.VERSION.SDK_INT,
            "pairingSupported" to (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R),
            "paired" to p.getBoolean(KEY_PAIRED, false),
            "connected" to isConnected(),
            "pairingServiceRunning" to WirelessAdbPairingService.isRunning(),
            "discoveredPairingHost" to WirelessAdbPairingService.discoveredHost,
            "discoveredPairingPort" to WirelessAdbPairingService.discoveredPort,
            "lastHost" to (p.getString(KEY_LAST_HOST, "127.0.0.1") ?: "127.0.0.1"),
            "lastConnectPort" to p.getInt(KEY_LAST_PORT, -1),
            "lastError" to lastError,
            "hostIp" to safeHostIp(ctx),
            "notificationsEnabled" to areNotificationsEnabled(ctx),
        )
    }

    fun areNotificationsEnabled(ctx: Context): Boolean =
        runCatching { NotificationManagerCompat.from(ctx).areNotificationsEnabled() }.getOrDefault(true)

    fun pair(ctx: Context, hostRaw: String?, port: Int, codeRaw: String?): Map<String, Any?> {
        val code = WirelessAdbPolicy.normalizePairingCode(codeRaw)
        if (code == null) {
            return failWith(ctx, "请输入正确的 6 位数字配对码")
        }
        if (!WirelessAdbPolicy.isValidPort(port)) {
            return failWith(ctx, "配对端口无效（需为 1..65535）")
        }
        val preferredHost = WirelessAdbPolicy.normalizeHost(hostRaw)
            ?: WirelessAdbPolicy.normalizeHost(WirelessAdbPairingService.discoveredHost)
            ?: safeHostIp(ctx)
        val hostCandidates = WirelessAdbPolicy.buildConnectHostOrder(preferredHost)
        synchronized(opLock) {
            resetManagerLocked()
            var pairedOk = false
            var usedHost = hostCandidates.first()
            var lastErr: Throwable? = null
            for ((idx, host) in hostCandidates.withIndex()) {
                val mgr = ensureManager(ctx)
                mgr.hostAddress = host
                try {
                    if (mgr.pair(host, port, code)) {
                        pairedOk = true
                        usedHost = host
                        break
                    }
                } catch (t: Throwable) {
                    lastErr = t
                    resetManagerLocked()
                    val reason = WirelessAdbPolicy.classifyAdbFailureReason(extractErrorChain(t), true)
                    val canTryFallbackHost = idx + 1 < hostCandidates.size &&
                        (t is ConnectException || reason == "connection_refused")
                    if (canTryFallbackHost) {
                        continue
                    }
                    break
                }
            }
            if (!pairedOk) {
                val msg = lastErr?.let { formatAdbError(it, isPairing = true) }
                    ?: "配对未通过，请确认配对码和系统无线调试弹窗仍处于打开状态"
                return failWith(ctx, msg)
            }
            prefs(ctx).edit()
                .putBoolean(KEY_PAIRED, true)
                .putString(KEY_LAST_HOST, usedHost)
                .apply()
            lastError = ""
            // 配对成功后稍等 adbd 切到 TLS 连接端口并优先沿 127.0.0.1 自动发现连接
            runCatching {
                Thread.sleep(250L)
                if (!connectInternal(ctx, usedHost, -1, 5500L)) {
                    resetManagerLocked()
                }
            }.onFailure {
                if (!isConnected()) resetManagerLocked()
            }
            val st = status(ctx)
            onStateChanged?.let { cb -> runCatching { cb(st) } }
            return mapOf(
                "r" to "ok",
                "connected" to isConnected(),
                "status" to st,
            )
        }
    }

    fun connect(
        ctx: Context,
        hostRaw: String? = null,
        port: Int = -1,
        timeoutMs: Long = 6000L,
    ): Map<String, Any?> {
        synchronized(opLock) {
            if (isConnected()) {
                lastError = ""
                val st = status(ctx)
                return mapOf("r" to "ok", "connected" to true, "status" to st)
            }
            return try {
                val ok = connectInternal(ctx, hostRaw, port, timeoutMs)
                if (ok && isConnected()) {
                    lastError = ""
                    val st = status(ctx)
                    onStateChanged?.let { cb -> runCatching { cb(st) } }
                    mapOf("r" to "ok", "connected" to true, "status" to st)
                } else {
                    if (!isConnected()) resetManagerLocked()
                    failWith(ctx, "未能建立无线调试连接，请确认系统「无线调试」开关已开启")
                }
            } catch (e: AdbPairingRequiredException) {
                resetManagerLocked()
                lastError = "尚未完成配对或本机配对授权已失效，请重新输入配对码配对"
                val st = status(ctx)
                onStateChanged?.let { cb -> runCatching { cb(st) } }
                mapOf("r" to "pairing_required", "detail" to lastError, "status" to st)
            } catch (t: Throwable) {
                if (!isConnected()) resetManagerLocked()
                val detail = formatAdbError(t, isPairing = false)
                val reason = WirelessAdbPolicy.classifyAdbFailureReason(extractErrorChain(t), false)
                if (reason == "pairing_required") {
                    lastError = detail
                    val st = status(ctx)
                    onStateChanged?.let { cb -> runCatching { cb(st) } }
                    mapOf("r" to "pairing_required", "detail" to detail, "status" to st)
                } else {
                    failWith(ctx, detail)
                }
            }
        }
    }

    fun disconnect(ctx: Context): Map<String, Any?> {
        synchronized(opLock) {
            resetManagerLocked()
            lastError = ""
        }
        val st = status(ctx)
        onStateChanged?.let { cb -> runCatching { cb(st) } }
        return mapOf("r" to "ok", "status" to st)
    }

    fun runArgv(ctx: Context, argv: Array<String>, timeoutMs: Long = 15_000L): CmdResult {
        val shellCmd = try {
            WirelessAdbPolicy.buildShellCommandWithExitMarker(argv)
        } catch (e: IllegalArgumentException) {
            return CmdResult(-1, "", e.message ?: "invalid command")
        }

        val stream: AdbStream
        synchronized(opLock) {
            var justReconnected = false
            var mgr = try {
                ensureManager(ctx)
            } catch (t: Throwable) {
                return CmdResult(-1, "", formatAdbError(t, isPairing = false))
            }
            if (!isConnected()) {
                if (!isPaired(ctx)) {
                    return CmdResult(-1, "", "请先激活内置无线调试或授权 Shizuku")
                }
                val reconnected = try {
                    connectInternal(ctx, null, -1, 4500L)
                } catch (t: Throwable) {
                    if (!isConnected()) resetManagerLocked()
                    lastError = formatAdbError(t, isPairing = false)
                    false
                }
                if (!reconnected || !isConnected()) {
                    return CmdResult(-1, "", lastError.ifBlank { "内置无线调试连接已断开，请点击一键重连" })
                }
                justReconnected = true
                mgr = ensureManager(ctx)
            }
            stream = try {
                // 直接使用 shell:<cmd> 字符串重载，避免 LocalServices.SHELL 对含空格参数追加双引号破坏 POSIX 转义
                mgr.openStream("shell:$shellCmd")
            } catch (firstErr: Throwable) {
                resetManagerLocked()
                if (!justReconnected && isPaired(ctx)) {
                    val retried = try {
                        if (connectInternal(ctx, null, -1, 4500L) && isConnected()) {
                            ensureManager(ctx).openStream("shell:$shellCmd")
                        } else {
                            null
                        }
                    } catch (retryErr: Throwable) {
                        resetManagerLocked()
                        return CmdResult(-1, "", formatAdbError(retryErr, isPairing = false))
                    }
                    retried ?: return CmdResult(-1, "", formatAdbError(firstErr, isPairing = false))
                } else {
                    return CmdResult(-1, "", formatAdbError(firstErr, isPairing = false))
                }
            }
        }

        val timedOut = AtomicBoolean(false)
        val watchdog = watchdogExecutor.schedule({
            timedOut.set(true)
            runCatching { stream.close() }
        }, timeoutMs.coerceAtLeast(1000L), TimeUnit.MILLISECONDS)

        return try {
            val input = stream.openInputStream()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    val keep = minOf(n, MAX_OUTPUT_BYTES - total)
                    if (keep > 0) {
                        out.write(buf, 0, keep)
                        total += keep
                    }
                }
            } catch (ioe: IOException) {
                // libadb-android 的 AdbStream.read() 在远端收到 A_CLSE 时可能抛出 IOException("Stream closed.") 而非返回 -1；
                // 非超时且属流正常关闭时，保留已读取缓冲区内容及连接本身，防止误报「连接已被关闭」。
                if (timedOut.get() || !WirelessAdbPolicy.isNormalStreamClosedError(ioe.message)) {
                    throw ioe
                }
            }
            if (timedOut.get()) {
                synchronized(opLock) { resetManagerLocked() }
                return CmdResult(-1, "", "内置无线调试命令执行超时")
            }
            val raw = out.toString(Charsets.UTF_8.name())
            val parsed = WirelessAdbPolicy.parseShellOutput(raw)
            if (parsed.exitCode < 0 && !isConnected()) {
                synchronized(opLock) { resetManagerLocked() }
                return CmdResult(-1, parsed.stdout, "无线调试连接在命令执行期间断开，请点击一键重连")
            }
            CmdResult(parsed.exitCode, parsed.stdout, "")
        } catch (t: Throwable) {
            if (timedOut.get()) {
                synchronized(opLock) { resetManagerLocked() }
                CmdResult(-1, "", "内置无线调试命令执行超时")
            } else {
                if (t is IOException && !isConnected()) {
                    synchronized(opLock) { resetManagerLocked() }
                }
                CmdResult(-1, "", formatAdbError(t, isPairing = false))
            }
        } finally {
            watchdog.cancel(false)
            runCatching { stream.close() }
        }
    }

    fun openWirelessDebuggingSettings(ctx: Context): Boolean {
        val attempts = listOf(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                putExtra(
                    ":settings:show_fragment_args",
                    Bundle().apply { putString(":settings:fragment_args_key", "toggle_adb_wireless") },
                )
            },
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(Settings.ACTION_DEVICE_INFO_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in attempts) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(intent)
                return true
            } catch (_: Throwable) {
            }
        }
        return false
    }

    /**
     * 轻量本机 mDNS 监听器（直接基于 NsdManager，避开 libadb AdbMdns 中 `isPortAvailable` 绑错网卡 IP 导致丢端口的问题）。
     * 会校验解析出的主机地址确实属于本机（回环或任一本机网卡），并串行化 resolveService，避免并发触发 FAILURE_ALREADY_ACTIVE。
     */
    interface LocalMdnsHandle {
        fun stop()
    }

    data class MdnsCandidate(val serviceName: String, val host: String, val port: Int)

    fun startLocalMdnsDiscovery(
        ctx: Context,
        serviceType: String,
        onFound: (MdnsCandidate) -> Unit,
        onLost: (String) -> Unit = {},
        onFailure: (String) -> Unit = {},
    ): LocalMdnsHandle {
        val appCtx = ctx.applicationContext
        val nsd = appCtx.getSystemService(Context.NSD_SERVICE) as? NsdManager
        if (nsd == null) {
            onFailure("系统未提供 NsdManager mDNS 服务")
            return object : LocalMdnsHandle {
                override fun stop() {}
            }
        }
        val lock = Any()
        var stopped = false
        var discoveryRegistered = false
        var resolving = false
        val pendingResolve = ArrayDeque<NsdServiceInfo>()

        val resolveNext = object {
            fun kick() {
                val next: NsdServiceInfo?
                synchronized(lock) {
                    if (stopped || resolving || pendingResolve.isEmpty()) return
                    resolving = true
                    next = pendingResolve.removeFirst()
                }
                if (next == null) return
                runCatching {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(next, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                            synchronized(lock) { resolving = false }
                            kick()
                        }

                        override fun onServiceResolved(serviceInfo: NsdServiceInfo?) {
                            synchronized(lock) { resolving = false }
                            val info = serviceInfo
                            val stoppedNow = synchronized(lock) { stopped }
                            if (!stoppedNow && info != null) {
                                val addr = info.host
                                val p = info.port
                                if (WirelessAdbPolicy.isValidPort(p) && isLocalAddress(addr)) {
                                    val ipv4 = WirelessAdbPolicy.normalizeHost(addr?.hostAddress) ?: "127.0.0.1"
                                    onFound(MdnsCandidate(info.serviceName.orEmpty(), ipv4, p))
                                }
                            }
                            kick()
                        }
                    })
                }.onFailure {
                    synchronized(lock) { resolving = false }
                    kick()
                }
            }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(st: String?, errorCode: Int) {
                synchronized(lock) { discoveryRegistered = false }
                onFailure("启动 mDNS 搜索失败（错误码 $errorCode）")
            }

            override fun onStopDiscoveryFailed(st: String?, errorCode: Int) {
                synchronized(lock) { discoveryRegistered = false }
            }

            override fun onDiscoveryStarted(st: String?) {
                synchronized(lock) {
                    discoveryRegistered = true
                    if (stopped) {
                        runCatching { nsd.stopServiceDiscovery(this) }
                    }
                }
            }

            override fun onDiscoveryStopped(st: String?) {
                synchronized(lock) { discoveryRegistered = false }
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                val info = serviceInfo ?: return
                synchronized(lock) {
                    if (stopped) return
                    pendingResolve.addLast(info)
                }
                resolveNext.kick()
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {
                val name = serviceInfo?.serviceName ?: return
                val stoppedNow = synchronized(lock) { stopped }
                if (!stoppedNow) {
                    onLost(name)
                }
            }
        }

        val multicastLock = runCatching {
            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.createMulticastLock("AlterEgo:Mdns:$serviceType")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        runCatching {
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        }.onFailure { err ->
            runCatching {
                if (multicastLock?.isHeld == true) multicastLock.release()
            }
            onFailure(err.message ?: "无法开启 mDNS 服务发现")
        }

        return object : LocalMdnsHandle {
            override fun stop() {
                val shouldStopDiscovery: Boolean
                synchronized(lock) {
                    if (stopped) return
                    stopped = true
                    pendingResolve.clear()
                    shouldStopDiscovery = discoveryRegistered
                    discoveryRegistered = false
                }
                if (shouldStopDiscovery) {
                    runCatching { nsd.stopServiceDiscovery(discoveryListener) }
                }
                runCatching {
                    if (multicastLock?.isHeld == true) multicastLock.release()
                }
            }
        }
    }

    private fun tryConnectEndpoint(ctx: Context, preferredHost: String?, port: Int): String? {
        var usedHost: String? = null
        var lastNonRefused: Throwable? = null
        val hosts = WirelessAdbPolicy.buildConnectHostOrder(preferredHost)
        for ((idx, host) in hosts.withIndex()) {
            resetManagerLocked()
            val mgr = ensureManager(ctx)
            mgr.hostAddress = host
            try {
                if (mgr.connect(host, port) && isConnected()) {
                    usedHost = host
                    break
                }
                resetManagerLocked()
            } catch (e: AdbPairingRequiredException) {
                resetManagerLocked()
                throw e
            } catch (t: Throwable) {
                resetManagerLocked()
                val reason = WirelessAdbPolicy.classifyAdbFailureReason(extractErrorChain(t), false)
                if (reason == "pairing_required" || t is AdbAuthenticationFailedException) {
                    throw t
                }
                val hasNext = idx + 1 < hosts.size
                if (hasNext && (t is ConnectException || reason == "connection_refused")) {
                    continue
                }
                lastNonRefused = t
                if (!hasNext) throw t
            }
        }
        if (usedHost == null && lastNonRefused != null) {
            throw lastNonRefused
        }
        return usedHost
    }

    private fun connectInternal(
        ctx: Context,
        hostRaw: String?,
        port: Int,
        timeoutMs: Long,
    ): Boolean {
        val preferredExplicit = WirelessAdbPolicy.normalizeHost(hostRaw)
        if (WirelessAdbPolicy.isValidPort(port)) {
            val connectedHost = tryConnectEndpoint(ctx, preferredExplicit ?: safeHostIp(ctx), port)
            if (connectedHost != null) {
                prefs(ctx).edit()
                    .putBoolean(KEY_PAIRED, true)
                    .putString(KEY_LAST_HOST, connectedHost)
                    .putInt(KEY_LAST_PORT, port)
                    .apply()
                return true
            }
            return false
        }

        // 1. 直接监听 _adb-tls-connect._tcp，并对每个发现到的本机端口优先尝试 127.0.0.1（同时跳过 mDNS 缓存的失效旧端口）
        val queue = LinkedBlockingQueue<MdnsCandidate>()
        val triedPorts = HashSet<Int>()
        var lastTlsErr: Throwable? = null
        val handle = startLocalMdnsDiscovery(
            ctx = ctx,
            serviceType = "_adb-tls-connect._tcp",
            onFound = { cand -> queue.offer(cand) },
        )
        try {
            val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(1500L)
            while (System.currentTimeMillis() < deadline) {
                val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
                val cand = queue.poll(minOf(remaining, 600L), TimeUnit.MILLISECONDS) ?: continue
                if (!triedPorts.add(cand.port)) continue
                try {
                    val connectedHost = tryConnectEndpoint(ctx, preferredExplicit ?: cand.host, cand.port)
                    if (connectedHost != null) {
                        prefs(ctx).edit()
                            .putBoolean(KEY_PAIRED, true)
                            .putString(KEY_LAST_HOST, connectedHost)
                            .putInt(KEY_LAST_PORT, cand.port)
                            .apply()
                        return true
                    }
                } catch (e: AdbPairingRequiredException) {
                    throw e
                } catch (e: AdbAuthenticationFailedException) {
                    throw e
                } catch (t: Throwable) {
                    lastTlsErr = t
                }
            }
        } finally {
            handle.stop()
        }

        // 2. 若 mDNS 未发现新端口或命中了旧记录，尝试上次成功记录的连接端口
        val savedPort = prefs(ctx).getInt(KEY_LAST_PORT, -1)
        val savedHost = WirelessAdbPolicy.normalizeHost(prefs(ctx).getString(KEY_LAST_HOST, null))
            ?: preferredExplicit
            ?: safeHostIp(ctx)
        if (WirelessAdbPolicy.isValidPort(savedPort) && triedPorts.add(savedPort)) {
            try {
                val connectedHost = tryConnectEndpoint(ctx, savedHost, savedPort)
                if (connectedHost != null) {
                    prefs(ctx).edit()
                        .putBoolean(KEY_PAIRED, true)
                        .putString(KEY_LAST_HOST, connectedHost)
                        .apply()
                    return true
                }
            } catch (e: AdbPairingRequiredException) {
                throw e
            } catch (e: AdbAuthenticationFailedException) {
                throw e
            } catch (t: Throwable) {
                if (lastTlsErr == null) lastTlsErr = t
            }
        }

        // 3. 若设备开启了传统网络 ADB（如 5555/_adb._tcp）且前面未触发 TLS 握手错误，再尝试 legacy connectTcp
        if (lastTlsErr == null) {
            resetManagerLocked()
            val tcpMgr = ensureManager(ctx)
            val tcpOk = try {
                tcpMgr.connectTcp(ctx, 2000L)
            } catch (e: AdbPairingRequiredException) {
                resetManagerLocked()
                throw e
            } catch (t: Throwable) {
                resetManagerLocked()
                lastTlsErr = t
                false
            }
            if (tcpOk && isConnected()) {
                prefs(ctx).edit().putBoolean(KEY_PAIRED, true).apply()
                return true
            }
        }

        if (lastTlsErr != null) throw lastTlsErr
        return false
    }

    private fun failWith(ctx: Context, detail: String): Map<String, Any?> {
        lastError = detail
        val st = status(ctx)
        onStateChanged?.let { cb -> runCatching { cb(st) } }
        return mapOf("r" to "error", "detail" to detail, "status" to st)
    }

    private fun ensureManager(ctx: Context): LocalAdbManager {
        managerRef?.let { return it }
        val (priv, cert) = loadOrCreateIdentity(ctx)
        val created = LocalAdbManager(priv, cert)
        managerRef = created
        return created
    }

    private fun resetManagerLocked() {
        managerRef?.let { mgr ->
            runCatching { mgr.disconnect() }
            runCatching { mgr.close() }
        }
        managerRef = null
    }

    private fun loadOrCreateIdentity(ctx: Context): Pair<PrivateKey, Certificate> {
        cachedIdentity?.let { return it }
        synchronized(keyLock) {
            cachedIdentity?.let { return it }
            val dir = ctx.filesDir
            val keyFile = File(dir, KEY_FILE_NAME)
            val certFile = File(dir, CERT_FILE_NAME)
            if (keyFile.isFile && certFile.isFile) {
                val loaded = runCatching {
                    val keyBytes = keyFile.readBytes()
                    val certBytes = certFile.readBytes()
                    val priv = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
                    val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certBytes))
                    priv to cert
                }.getOrNull()
                if (loaded != null) {
                    cachedIdentity = loaded
                    return loaded
                }
            }

            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val kp = kpg.generateKeyPair()
            val subject = X500Name("CN=AlterEgo")
            val now = System.currentTimeMillis()
            val serial = BigInteger(64, SecureRandom()).abs().max(BigInteger.ONE)
            val builder = JcaX509v3CertificateBuilder(
                subject,
                serial,
                Date(now - 86_400_000L),
                Date(now + 3650L * 86_400_000L),
                subject,
                kp.public,
            )
            val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
            val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))

            writeAtomically(keyFile, kp.private.encoded)
            writeAtomically(certFile, cert.encoded)
            val generated = kp.private to cert
            cachedIdentity = generated
            return generated
        }
    }

    private fun writeAtomically(target: File, data: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(target)) {
            target.writeBytes(data)
            runCatching { tmp.delete() }
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun safeHostIp(ctx: Context): String {
        val raw = runCatching { AndroidUtils.getHostIpAddress(ctx) }.getOrNull()
        return WirelessAdbPolicy.normalizeHost(raw) ?: "127.0.0.1"
    }

    private fun isLocalAddress(addr: InetAddress?): Boolean {
        if (addr == null) return false
        if (addr.isLoopbackAddress) return true
        val target = addr.hostAddress?.substringBefore('%') ?: return false
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching false
            while (ifaces.hasMoreElements()) {
                val addrs = ifaces.nextElement().inetAddresses
                while (addrs.hasMoreElements()) {
                    val local = addrs.nextElement().hostAddress?.substringBefore('%')
                    if (local == target) return@runCatching true
                }
            }
            false
        }.getOrDefault(false)
    }

    private fun extractErrorChain(t: Throwable): String {
        val sb = StringBuilder()
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 6) {
            if (sb.isNotEmpty()) sb.append(" | ")
            sb.append(cur.javaClass.simpleName)
            val m = cur.message
            if (!m.isNullOrBlank()) {
                sb.append(": ").append(m)
            }
            cur = cur.cause
            depth++
        }
        return sb.toString()
    }

    private fun formatAdbError(t: Throwable, isPairing: Boolean): String {
        val chain = extractErrorChain(t)
        val msg = t.message.orEmpty()
        val reason = WirelessAdbPolicy.classifyAdbFailureReason(chain, isPairing)
        return when {
            t is AdbPairingRequiredException || reason == "pairing_required" ->
                "尚未完成配对或本机配对授权已失效，请重新输入配对码配对"
            t is AdbAuthenticationFailedException || reason == "auth_failed" ->
                "ADB 密钥校验失败，请重新配对或取消并重开无线调试"
            reason == "bad_pairing_code" ->
                "配对码校验未通过，请确认输入的 6 位数字与系统弹窗一致"
            t is SocketTimeoutException || t is InterruptedException || reason == "timeout" ->
                if (isPairing) {
                    "连接配对端口超时：请确认系统「使用配对码配对设备」弹窗仍然打开"
                } else {
                    "未搜索到无线调试服务：请确认系统「无线调试」已开启（需连接 Wi-Fi，或使用连接端口直连）"
                }
            reason == "connection_closed" ->
                if (isPairing) {
                    "配对连接被系统关闭：请停留在「使用配对码配对设备」弹窗并下拉通知填入配对码（切换页面会使弹窗关闭并断开）"
                } else {
                    "无线调试连接被系统关闭：若曾重新开关无线调试或清除过授权，请点「重新配对」；若开启了 VPN，请尝试分流放行本机或用「输入连接端口直连」"
                }
            reason == "connection_failed" ->
                if (isPairing) {
                    "配对握手失败：请确认系统配对弹窗未关闭，并重新获取配对码后重试"
                } else {
                    "无线调试握手失败（连接被对端关闭）：请确认已完成配对且系统「无线调试」已开启，必要时重新配对或用连接端口直连"
                }
            t is ConnectException || reason == "connection_refused" ->
                "连接被拒绝：端口已变更或无线调试未开启，请刷新无线调试开关或手动输入最新连接端口"
            else -> msg.ifBlank { t.javaClass.simpleName }.take(180)
        }
    }
}
