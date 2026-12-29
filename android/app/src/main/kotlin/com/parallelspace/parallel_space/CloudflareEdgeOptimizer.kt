package com.parallelspace.parallel_space

import android.os.Build
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Cloudflare CDN / B2 直链加速与边缘节点优选器。
 *
 * 原则：
 * 1. 绝不弱化 TLS 证书校验：通过自定义 IP 直连时，显式保留原始域名 `SNIHostName`、`Host` 头与系统默认 `HostnameVerifier`；
 * 2. 将 `302` 网关重定向解析与 Cloudflare Anycast/DoH 并发测速解耦，避免触发接口限流（10 次/分钟）；
 * 3. 若所有优选 IP 均失败，自动回退到系统默认 DNS 直连。
 */
object CloudflareEdgeOptimizer {
    private const val USER_AGENT = "AlterEgo-Updater/1.3.55"
    private const val CACHE_TTL_MS = 10 * 60 * 1000L

    data class ResolvedTarget(
        val finalUrl: String,
        val host: String,
        val cfRay: String = "",
        val server: String = "",
    )

    data class EdgeCandidate(
        val ip: String,
        val colo: String,
        val rttMs: Long,
        val bytesPerSec: Long,
        val score: Double,
    )

    data class ProbeSummary(
        val host: String,
        val isCloudflare: Boolean,
        val rangeSupported: Boolean,
        val contentLength: Long,
        val edges: List<EdgeCandidate>,
        val error: String? = null,
    )

    private data class CachedSummary(
        val key: String,
        val expiresAtElapsedMs: Long,
        val summary: ProbeSummary,
    )

    private val probeCache = ConcurrentHashMap<String, CachedSummary>()

    fun clearCache() {
        probeCache.clear()
    }

    /**
     * 仅解析一次 301/302/307/308 跳转到 CDN 真实签名直链。
     */
    fun resolveRedirectOnce(
        gatewayUrl: String,
        maxHops: Int = 5,
        connectTimeoutMs: Int = 8_000,
        readTimeoutMs: Int = 8_000,
    ): ResolvedTarget {
        var current = gatewayUrl.trim()
        var lastCfRay = ""
        var lastServer = ""
        for (hop in 0..maxHops) {
            val host = try {
                URL(current).host.orEmpty()
            } catch (_: Exception) {
                ""
            }
            var conn: HttpURLConnection? = null
            try {
                val method = if (hop == 0) "HEAD" else "HEAD"
                conn = openOptimizedConnection(
                    targetUrl = current,
                    originalHost = host,
                    pinnedIp = null,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                )
                conn.requestMethod = method
                var code = conn.responseCode
                if (code == 405 || code == 501) {
                    closeAndDisconnect(conn)
                    conn = openOptimizedConnection(
                        targetUrl = current,
                        originalHost = host,
                        pinnedIp = null,
                        connectTimeoutMs = connectTimeoutMs,
                        readTimeoutMs = readTimeoutMs,
                    )
                    conn.requestMethod = "GET"
                    conn.setRequestProperty("Range", "bytes=0-0")
                    code = conn.responseCode
                }
                lastCfRay = conn.getHeaderField("CF-Ray").orEmpty().ifBlank { lastCfRay }
                lastServer = conn.getHeaderField("Server").orEmpty().ifBlank { lastServer }
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val loc = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (loc.isNotEmpty()) {
                        val nextUrl = URL(URL(current), loc)
                        if (!nextUrl.protocol.equals("https", ignoreCase = true)) {
                            throw IOException("拒绝非 HTTPS 重定向: ${nextUrl.protocol}")
                        }
                        current = nextUrl.toString()
                        continue
                    }
                }
                val finalHost = try {
                    URL(current).host.orEmpty()
                } catch (_: Exception) {
                    host
                }
                return ResolvedTarget(
                    finalUrl = current,
                    host = finalHost,
                    cfRay = lastCfRay,
                    server = lastServer,
                )
            } finally {
                closeAndDisconnect(conn)
            }
        }
        val fallbackHost = try {
            URL(current).host.orEmpty()
        } catch (_: Exception) {
            ""
        }
        return ResolvedTarget(finalUrl = current, host = fallbackHost, cfRay = lastCfRay, server = lastServer)
    }

    private fun closeAndDisconnect(conn: HttpURLConnection?) {
        if (conn == null) return
        try {
            conn.errorStream?.close()
        } catch (_: Throwable) {
        }
        try {
            conn.inputStream?.close()
        } catch (_: Throwable) {
        }
        try {
            conn.disconnect()
        } catch (_: Throwable) {
        }
    }

    /**
     * 打开支持指定节点 IP（且严格保留原始 TLS SNI 与证书域名校验）的 HTTP 连接。
     */
    fun openOptimizedConnection(
        targetUrl: String,
        originalHost: String,
        pinnedIp: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        val cleanIp = pinnedIp?.trim().orEmpty()
        val effectiveHost = originalHost.trim()
        val usePinned = cleanIp.isNotEmpty() &&
            effectiveHost.isNotEmpty() &&
            UpdateDownloadPolicy.isValidIpLiteral(cleanIp)
        val urlStr = if (usePinned) {
            UpdateDownloadPolicy.formatUrlWithPinnedIp(targetUrl, cleanIp)
        } else {
            targetUrl
        }
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept-Encoding", "identity")
        conn.setRequestProperty("Connection", "keep-alive")
        if (effectiveHost.isNotEmpty()) {
            conn.setRequestProperty("Host", effectiveHost)
        }
        if (usePinned && conn is HttpsURLConnection) {
            conn.sslSocketFactory = SniOverrideSslSocketFactory(effectiveHost, connectTimeoutMs)
            conn.hostnameVerifier = HostnameVerifier { _, session ->
                HttpsURLConnection.getDefaultHostnameVerifier().verify(effectiveHost, session)
            }
        }
        return conn
    }

    /**
     * 对已解析直链测速并优选 Cloudflare 边缘节点（仅探测 Range 0-65535）。
     */
    fun probeBestEdges(
        resolvedUrl: String,
        host: String,
        cfAutoOptimize: Boolean,
        customHost: String?,
        forceRefresh: Boolean = false,
    ): ProbeSummary {
        val cleanHost = host.trim().ifEmpty {
            try {
                URL(resolvedUrl).host.orEmpty()
            } catch (_: Exception) {
                ""
            }
        }
        val sanitizedCustom = UpdateDownloadPolicy.sanitizeCustomHost(customHost)
        val urlPath = try {
            URL(resolvedUrl).path.orEmpty()
        } catch (_: Exception) {
            ""
        }
        val cacheKey = "$cleanHost|$urlPath|$cfAutoOptimize|$sanitizedCustom"
        val now = SystemClock.elapsedRealtime()
        if (!forceRefresh) {
            val cached = probeCache[cacheKey]
            if (cached != null && cached.expiresAtElapsedMs > now) {
                return cached.summary
            }
        }

        val candidates = LinkedHashSet<String>()
        val dnsIps = LinkedHashSet<String>()

        if (sanitizedCustom.isNotEmpty()) {
            if (UpdateDownloadPolicy.isValidIpLiteral(sanitizedCustom)) {
                candidates.add(sanitizedCustom)
            } else {
                for (ip in resolveSystemDns(sanitizedCustom)) candidates.add(ip)
                for (ip in queryDohIps(sanitizedCustom)) candidates.add(ip)
            }
        }

        if (cleanHost.isNotEmpty()) {
            for (ip in resolveSystemDns(cleanHost)) dnsIps.add(ip)
            for (ip in queryDohIps(cleanHost)) dnsIps.add(ip)
            candidates.addAll(dnsIps)
        }

        var isCloudflare = cleanHost.endsWith(".lnyun.site", ignoreCase = true) ||
            dnsIps.any { UpdateDownloadPolicy.isCloudflareIp(it) } ||
            candidates.any { UpdateDownloadPolicy.isCloudflareIp(it) }

        var directFallbackProbe: SingleProbe? = null
        if (!cfAutoOptimize && sanitizedCustom.isEmpty()) {
            directFallbackProbe = probeSingle(resolvedUrl, cleanHost, null, connectTimeoutMs = 4_000, readTimeoutMs = 5_000)
            if (directFallbackProbe.isCloudflare) isCloudflare = true
            val summary = ProbeSummary(
                host = cleanHost,
                isCloudflare = isCloudflare,
                rangeSupported = directFallbackProbe.rangeSupported,
                contentLength = directFallbackProbe.contentLength,
                edges = emptyList(),
                error = directFallbackProbe.error,
            )
            if (directFallbackProbe.ok) {
                probeCache[cacheKey] = CachedSummary(cacheKey, now + CACHE_TTL_MS, summary)
            }
            return summary
        }

        if (!isCloudflare && cfAutoOptimize) {
            directFallbackProbe = probeSingle(resolvedUrl, cleanHost, null, connectTimeoutMs = 3_000, readTimeoutMs = 4_000)
            if (directFallbackProbe.isCloudflare) {
                isCloudflare = true
            }
        }

        if (cfAutoOptimize && isCloudflare) {
            for (ip in UpdateDownloadPolicy.defaultCloudflareAnycastCandidates()) {
                if (candidates.size >= 10) break
                candidates.add(ip)
            }
        }

        val probeList = candidates.take(10)
        val probeResults = if (probeList.isNotEmpty()) {
            raceEdgeProbes(resolvedUrl, cleanHost, probeList)
        } else {
            emptyList()
        }

        val policyResults = probeResults.map {
            UpdateDownloadPolicy.EdgeProbeResult(it.ip, it.colo, it.rttMs, it.bytesPerSec, it.ok, it.score)
        }
        val ranked = UpdateDownloadPolicy.rankEdgeProbes(policyResults).map {
            EdgeCandidate(
                ip = it.ip,
                colo = it.colo,
                rttMs = it.rttMs,
                bytesPerSec = it.bytesPerSec,
                score = it.score,
            )
        }

        var rangeSupported = probeResults.any { it.rangeSupported }
        var totalLength = probeResults.firstOrNull { it.contentLength > 0L }?.contentLength ?: -1L
        if (!isCloudflare && probeResults.any { it.isCloudflare }) {
            isCloudflare = true
        }

        if (ranked.isEmpty()) {
            val direct = directFallbackProbe
                ?: probeSingle(resolvedUrl, cleanHost, null, connectTimeoutMs = 5_000, readTimeoutMs = 6_000)
            if (direct.rangeSupported) rangeSupported = true
            if (direct.contentLength > 0L && totalLength <= 0L) totalLength = direct.contentLength
            if (direct.isCloudflare) isCloudflare = true
        }

        val summary = ProbeSummary(
            host = cleanHost,
            isCloudflare = isCloudflare,
            rangeSupported = rangeSupported,
            contentLength = totalLength,
            edges = ranked,
        )
        if (ranked.isNotEmpty() || totalLength > 0L) {
            probeCache[cacheKey] = CachedSummary(cacheKey, now + CACHE_TTL_MS, summary)
        }
        return summary
    }

    /**
     * 设置/测速面板调用的轻量接口。
     */
    fun probeForUi(url: String, customHost: String?): ProbeSummary {
        val target = resolveRedirectOnce(url)
        return probeBestEdges(
            resolvedUrl = target.finalUrl,
            host = target.host,
            cfAutoOptimize = true,
            customHost = customHost,
            forceRefresh = true,
        )
    }

    private fun raceEdgeProbes(resolvedUrl: String, host: String, ips: List<String>): List<SingleProbe> {
        val pool = Executors.newFixedThreadPool(minOf(6, ips.size.coerceAtLeast(1)))
        return try {
            val tasks = ips.map { ip ->
                Callable {
                    probeSingle(resolvedUrl, host, ip, connectTimeoutMs = 1_800, readTimeoutMs = 2_500)
                }
            }
            val futures = pool.invokeAll(tasks, 5_500, TimeUnit.MILLISECONDS)
            futures.mapNotNull { f ->
                try {
                    if (!f.isCancelled) f.get() else null
                } catch (_: Exception) {
                    null
                }
            }
        } catch (_: Exception) {
            emptyList()
        } finally {
            pool.shutdownNow()
        }
    }

    private data class SingleProbe(
        val ip: String,
        val colo: String,
        val rttMs: Long,
        val bytesPerSec: Long,
        val score: Double,
        val ok: Boolean,
        val rangeSupported: Boolean,
        val contentLength: Long,
        val isCloudflare: Boolean,
        val error: String? = null,
    )

    private fun probeSingle(
        resolvedUrl: String,
        host: String,
        pinnedIp: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): SingleProbe {
        var conn: HttpURLConnection? = null
        val startNs = System.nanoTime()
        return try {
            conn = openOptimizedConnection(resolvedUrl, host, pinnedIp, connectTimeoutMs, readTimeoutMs)
            conn.requestMethod = "GET"
            conn.setRequestProperty("Range", "bytes=0-65535")
            val code = conn.responseCode
            val rttMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val cfRay = conn.getHeaderField("CF-Ray").orEmpty()
            val server = conn.getHeaderField("Server").orEmpty()
            val ctype = conn.getHeaderField("Content-Type").orEmpty().lowercase()
            val acceptRanges = conn.getHeaderField("Accept-Ranges").orEmpty().lowercase()
            val contentRange = conn.getHeaderField("Content-Range").orEmpty()
            val contentLengthHeader = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
            val isCf = cfRay.isNotEmpty() || server.contains("cloudflare", ignoreCase = true)
            val totalLen = parseTotalSize(contentRange, if (code == 200) contentLengthHeader else -1L)
            val rangeOk = code == 206 || acceptRanges.contains("bytes")
            if ((code != 206 && code != 200) || ctype.contains("text/html")) {
                return SingleProbe(
                    ip = pinnedIp.orEmpty(),
                    colo = UpdateDownloadPolicy.parseCfColo(cfRay),
                    rttMs = rttMs,
                    bytesPerSec = 0L,
                    score = -1.0,
                    ok = false,
                    rangeSupported = rangeOk,
                    contentLength = totalLen,
                    isCloudflare = isCf,
                    error = "HTTP $code",
                )
            }
            val readStartNs = System.nanoTime()
            val readBytes = conn.inputStream.use { ins -> drainUpTo(ins, 65_536) }
            val readMs = ((System.nanoTime() - readStartNs) / 1_000_000L).coerceAtLeast(1L)
            val bps = (readBytes * 1000L) / readMs
            val ok = readBytes > 0
            val score = UpdateDownloadPolicy.scoreEdgeCandidate(rttMs, bps, ok)
            SingleProbe(
                ip = pinnedIp.orEmpty(),
                colo = UpdateDownloadPolicy.parseCfColo(cfRay),
                rttMs = rttMs,
                bytesPerSec = bps,
                score = score,
                ok = ok,
                rangeSupported = rangeOk,
                contentLength = totalLen,
                isCloudflare = isCf,
            )
        } catch (e: Exception) {
            SingleProbe(
                ip = pinnedIp.orEmpty(),
                colo = "",
                rttMs = 9_999L,
                bytesPerSec = 0L,
                score = -1.0,
                ok = false,
                rangeSupported = false,
                contentLength = -1L,
                isCloudflare = false,
                error = e.javaClass.simpleName,
            )
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun drainUpTo(input: InputStream, maxBytes: Int): Long {
        val buf = ByteArray(8192)
        var total = 0L
        while (total < maxBytes) {
            val n = input.read(buf, 0, minOf(buf.size, maxBytes - total.toInt()))
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun parseTotalSize(contentRange: String, fallbackFullLength: Long): Long {
        val slash = contentRange.lastIndexOf('/')
        if (slash >= 0 && slash + 1 < contentRange.length) {
            val parsed = contentRange.substring(slash + 1).trim().toLongOrNull()
            if (parsed != null && parsed > 0L) return parsed
        }
        return if (fallbackFullLength > 0L) fallbackFullLength else -1L
    }

    private fun resolveSystemDns(host: String): List<String> {
        return try {
            InetAddress.getAllByName(host)
                .mapNotNull { it.hostAddress?.trim() }
                .filter { UpdateDownloadPolicy.isValidIpLiteral(it) }
                .distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun queryDohIps(host: String): List<String> {
        if (host.isBlank()) return emptyList()
        val encoded = try {
            URLEncoder.encode(host.trim(), "UTF-8")
        } catch (_: Exception) {
            return emptyList()
        }
        val urls = listOf(
            "https://dns.alidns.com/resolve?name=$encoded&type=A",
            "https://dns.alidns.com/resolve?name=$encoded&type=AAAA",
            "https://doh.pub/dns-query?name=$encoded&type=A",
        )
        val out = LinkedHashSet<String>()
        val pool = Executors.newFixedThreadPool(3)
        try {
            val futures = pool.invokeAll(
                urls.map { u ->
                    Callable { fetchSingleDoh(u) }
                },
                2_600,
                TimeUnit.MILLISECONDS,
            )
            for (f in futures) {
                try {
                    if (!f.isCancelled) {
                        out.addAll(f.get())
                    }
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        } finally {
            pool.shutdownNow()
        }
        return out.toList()
    }

    private fun fetchSingleDoh(urlStr: String): List<String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.connectTimeout = 2_000
            conn.readTimeout = 2_000
            conn.setRequestProperty("Accept", "application/dns-json, application/json")
            if (conn.responseCode !in 200..299) return emptyList()
            val body = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            conn.inputStream.use { ins ->
                while (total < 65_536) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    body.write(buf, 0, n)
                    total += n
                }
            }
            UpdateDownloadPolicy.parseDohAnswers(body.toString("UTF-8"))
        } catch (_: Exception) {
            emptyList()
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * 连接已知 Cloudflare 节点 IP 时，确保 TLS ClientHello 的 SNI 仍然发送原始域名并校验证书链。
     */
    private class SniOverrideSslSocketFactory(
        private val sniHost: String,
        private val connectTimeoutMs: Int,
    ) : SSLSocketFactory() {
        private val delegate = getDefault() as SSLSocketFactory
        private val effectiveSniHost: String =
            if (sniHost.isNotEmpty() && !UpdateDownloadPolicy.isValidIpLiteral(sniHost)) sniHost else ""

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(): Socket = applySni(delegate.createSocket())

        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
            applySni(delegate.createSocket(s, effectiveSniHost.ifEmpty { host }, port, autoClose))

        override fun createSocket(host: String?, port: Int): Socket {
            val raw = Socket()
            return try {
                raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
                applySni(delegate.createSocket(raw, effectiveSniHost.ifEmpty { host }, port, true))
            } catch (t: Throwable) {
                try {
                    raw.close()
                } catch (_: Throwable) {
                }
                throw t
            }
        }

        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket {
            val raw = Socket()
            return try {
                if (localHost != null || localPort > 0) {
                    raw.bind(InetSocketAddress(localHost, localPort))
                }
                raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
                applySni(delegate.createSocket(raw, effectiveSniHost.ifEmpty { host }, port, true))
            } catch (t: Throwable) {
                try {
                    raw.close()
                } catch (_: Throwable) {
                }
                throw t
            }
        }

        override fun createSocket(host: InetAddress?, port: Int): Socket {
            val raw = Socket()
            return try {
                raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
                applySni(delegate.createSocket(raw, effectiveSniHost.ifEmpty { host?.hostName }, port, true))
            } catch (t: Throwable) {
                try {
                    raw.close()
                } catch (_: Throwable) {
                }
                throw t
            }
        }

        override fun createSocket(
            address: InetAddress?,
            port: Int,
            localAddress: InetAddress?,
            localPort: Int,
        ): Socket {
            val raw = Socket()
            return try {
                if (localAddress != null || localPort > 0) {
                    raw.bind(InetSocketAddress(localAddress, localPort))
                }
                raw.connect(InetSocketAddress(address, port), connectTimeoutMs)
                applySni(delegate.createSocket(raw, effectiveSniHost.ifEmpty { address?.hostName }, port, true))
            } catch (t: Throwable) {
                try {
                    raw.close()
                } catch (_: Throwable) {
                }
                throw t
            }
        }

        private fun applySni(sock: Socket): Socket {
            if (sock is SSLSocket && Build.VERSION.SDK_INT >= 24 && effectiveSniHost.isNotEmpty()) {
                val params = sock.sslParameters
                params.serverNames = listOf(SNIHostName(effectiveSniHost))
                sock.sslParameters = params
            }
            return sock
        }
    }
}
