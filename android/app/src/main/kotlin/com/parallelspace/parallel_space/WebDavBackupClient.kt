package com.parallelspace.parallel_space

import android.content.Context
import android.os.Build
import android.util.Base64
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * WebDAV 端到端加密云备份客户端（本地加密后上传，支持坚果云 / Alist / Nextcloud / NAS）。
 */
object WebDavBackupClient {
    private const val FILE_NAME = "webdav_config.json"
    private const val MAX_DOWNLOAD_BYTES = 16 * 1024 * 1024
    private const val MAX_REDIRECT_HOPS = 3
    private val lock = Any()
    private val rng = SecureRandom()

    private fun configFile(ctx: Context): File = File(ctx.applicationContext.filesDir, FILE_NAME)

    fun getConfig(ctx: Context): Map<String, Any?> {
        val f = configFile(ctx)
        if (!f.isFile) {
            return mapOf(
                "serverUrl" to "",
                "username" to "",
                "password" to "",
                "remotePath" to WebDavBackupPolicy.DEFAULT_REMOTE_PATH,
                "lastSyncMs" to 0L,
                "decryptFailed" to false,
            )
        }
        return try {
            val obj = JSONObject(String(FileIoCompat.readAllBytes(f), Charsets.UTF_8))
            val rawPassEnc = obj.optString("passwordEnc")
            var decryptFailed = false
            val pass = if (rawPassEnc.isNotEmpty()) {
                val decStr = runCatching {
                    val blob = Base64.decode(rawPassEnc, Base64.NO_WRAP)
                    VaultCrypto.decryptV2(blob)?.toString(Charsets.UTF_8)
                }.getOrNull()
                if (decStr == null) {
                    decryptFailed = true
                    ""
                } else {
                    decStr
                }
            } else {
                obj.optString("password")
            }
            mapOf(
                "serverUrl" to obj.optString("serverUrl"),
                "username" to obj.optString("username"),
                "password" to pass,
                "remotePath" to obj.optString("remotePath").ifBlank { WebDavBackupPolicy.DEFAULT_REMOTE_PATH },
                "lastSyncMs" to obj.optLong("lastSyncMs", 0L),
                "decryptFailed" to decryptFailed,
            )
        } catch (_: Throwable) {
            mapOf(
                "serverUrl" to "",
                "username" to "",
                "password" to "",
                "remotePath" to WebDavBackupPolicy.DEFAULT_REMOTE_PATH,
                "lastSyncMs" to 0L,
                "decryptFailed" to false,
            )
        }
    }

    fun saveConfig(
        ctx: Context,
        serverUrl: String,
        username: String,
        password: String,
        remotePath: String,
    ): Map<String, Any?> {
        return try {
            val cleanUrl = WebDavBackupPolicy.normalizeServerUrl(serverUrl)
            val cleanPath = WebDavBackupPolicy.normalizeRemotePath(remotePath)
            val cleanUser = username.trim()
            val cur = getConfig(ctx)
            if (password.isEmpty() && cur["decryptFailed"] == true) {
                return mapOf(
                    "r" to "error",
                    "detail" to "已保存的 WebDAV 密码解密失败，请重新输入密码后再保存（已保护原密文不被覆盖）",
                )
            }
            val lastSync = (cur["lastSyncMs"] as? Number)?.toLong() ?: 0L
            persistConfig(ctx, cleanUrl, cleanUser, password, cleanPath, lastSync)
            mapOf(
                "r" to "ok",
                "serverUrl" to cleanUrl,
                "username" to cleanUser,
                "password" to password,
                "remotePath" to cleanPath,
                "lastSyncMs" to lastSync,
            )
        } catch (e: IllegalArgumentException) {
            mapOf("r" to "invalid", "detail" to (e.message ?: "WebDAV 配置无效"))
        } catch (t: Throwable) {
            mapOf("r" to "error", "detail" to (t.message ?: t.javaClass.simpleName))
        }
    }

    private fun persistConfig(
        ctx: Context,
        serverUrl: String,
        username: String,
        password: String,
        remotePath: String,
        lastSyncMs: Long,
    ) {
        val obj = JSONObject()
            .put("serverUrl", serverUrl)
            .put("username", username)
            .put("remotePath", remotePath)
            .put("lastSyncMs", lastSyncMs)
        if (password.isNotEmpty()) {
            val enc = VaultCrypto.encryptV2(password.toByteArray(Charsets.UTF_8))
                ?: throw IllegalStateException("设备加密模块不可用，已阻止明文保存密码")
            obj.put("passwordEnc", Base64.encodeToString(enc, Base64.NO_WRAP))
        }
        synchronized(lock) {
            FileIoCompat.writeAtomic(configFile(ctx), obj.toString().toByteArray(Charsets.UTF_8))
        }
    }

    fun testConnection(
        serverUrl: String,
        username: String,
        password: String,
    ): Map<String, Any?> {
        return try {
            val cleanUrl = WebDavBackupPolicy.normalizeServerUrl(serverUrl)
            val auth = WebDavBackupPolicy.buildBasicAuthHeader(username.trim(), password)
            val code = probeEndpoint(cleanUrl, auth)
            if (code in 200..299 || code == 207) {
                mapOf("r" to "ok", "status" to code, "detail" to "连接成功（HTTP $code）")
            } else if (code == 401 || code == 403) {
                mapOf("r" to "auth_failed", "status" to code, "detail" to "账号或应用密码验证失败（HTTP $code）")
            } else {
                mapOf("r" to "http_error", "status" to code, "detail" to "服务器返回 HTTP $code")
            }
        } catch (e: IllegalArgumentException) {
            mapOf("r" to "invalid", "detail" to (e.message ?: "地址无效"))
        } catch (t: Throwable) {
            mapOf("r" to "network_error", "detail" to (t.message ?: t.javaClass.simpleName))
        }
    }

    private fun effectivePort(u: URL): Int =
        if (u.port > 0) u.port else if (u.defaultPort > 0) u.defaultPort else -1

    private fun resolveSameOriginRedirect(curUrl: URL, location: String?): URL? {
        val loc = location?.trim().orEmpty()
        if (loc.isEmpty()) return null
        val next = URL(curUrl, loc)
        val sameOrigin = curUrl.protocol.equals(next.protocol, ignoreCase = true) &&
            curUrl.host.equals(next.host, ignoreCase = true) &&
            effectivePort(curUrl) == effectivePort(next)
        if (!sameOrigin) {
            throw SecurityException("拒绝跨站重定向以保护认证凭据: ${next.protocol}://${next.host}")
        }
        return next
    }

    private fun readAsciiLine(ins: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (out.size() < 16_384) {
            val b = ins.read()
            if (b < 0) {
                return if (out.size() == 0) null else out.toString("ISO-8859-1")
            }
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString("ISO-8859-1")
    }

    private fun sendRawWebDavMethod(
        url: URL,
        method: String,
        auth: String,
        extraHeaders: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 15_000,
    ): Pair<Int, String?> {
        val https = url.protocol.equals("https", ignoreCase = true)
        if (!https && !url.protocol.equals("http", ignoreCase = true)) {
            throw IllegalArgumentException("不支持的协议: ${url.protocol}")
        }
        val host = url.host
        val port = if (url.port > 0) url.port else if (https) 443 else 80
        val rawPath = buildString {
            append(url.path?.takeIf { it.isNotEmpty() } ?: "/")
            if (!url.query.isNullOrEmpty()) append('?').append(url.query)
        }
        val hostHeader = buildString {
            if (host.contains(':')) append('[').append(host).append(']') else append(host)
            if (url.port > 0) append(':').append(url.port)
        }
        val tcp = Socket()
        var sock: Socket = tcp
        return try {
            tcp.soTimeout = readTimeoutMs
            tcp.connect(InetSocketAddress(host, port), connectTimeoutMs)
            if (https) {
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = sslFactory.createSocket(tcp, host, port, true) as SSLSocket
                sock = ssl
                ssl.soTimeout = readTimeoutMs
                if (Build.VERSION.SDK_INT >= 24 && host.isNotEmpty() && !UpdateDownloadPolicy.isValidIpLiteral(host)) {
                    val params = ssl.sslParameters
                    params.serverNames = listOf(SNIHostName(host))
                    ssl.sslParameters = params
                }
                ssl.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
                    throw SSLPeerUnverifiedException("WebDAV TLS 主机名校验失败: $host")
                }
            }
            val req = buildString {
                append(method).append(' ').append(rawPath).append(" HTTP/1.1\r\n")
                append("Host: ").append(hostHeader).append("\r\n")
                append("Authorization: ").append(auth).append("\r\n")
                append("Content-Length: 0\r\n")
                append("Connection: close\r\n")
                for ((k, v) in extraHeaders) {
                    val cleanK = k.replace("\r", "").replace("\n", "")
                    val cleanV = v.replace("\r", "").replace("\n", "")
                    append(cleanK).append(": ").append(cleanV).append("\r\n")
                }
                append("\r\n")
            }
            val out = sock.getOutputStream()
            out.write(req.toByteArray(Charsets.ISO_8859_1))
            out.flush()

            val ins = BufferedInputStream(sock.getInputStream())
            val statusLine = readAsciiLine(ins) ?: throw IOException("WebDAV 服务器未返回状态行")
            val parts = statusLine.split(' ', limit = 3)
            val code = parts.getOrNull(1)?.toIntOrNull()
                ?: throw IOException("WebDAV 状态行无效: $statusLine")
            var location: String? = null
            while (true) {
                val line = readAsciiLine(ins) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0 && line.substring(0, colon).trim().equals("Location", ignoreCase = true)) {
                    location = line.substring(colon + 1).trim()
                }
            }
            code to location
        } finally {
            try {
                sock.close()
            } catch (_: Throwable) {
            }
            if (sock !== tcp) {
                try {
                    tcp.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun probeEndpoint(urlStr: String, auth: String): Int {
        var lastCode = 405
        for (method in listOf("PROPFIND", "OPTIONS", "HEAD")) {
            var curUrl = URL(urlStr)
            for (hop in 0..MAX_REDIRECT_HOPS) {
                var conn: HttpURLConnection? = null
                try {
                    val (code, loc) = if (method == "PROPFIND") {
                        sendRawWebDavMethod(
                            url = curUrl,
                            method = "PROPFIND",
                            auth = auth,
                            extraHeaders = mapOf("Depth" to "0"),
                        )
                    } else {
                        conn = (curUrl.openConnection() as HttpURLConnection).apply {
                            connectTimeout = 10_000
                            readTimeout = 15_000
                            instanceFollowRedirects = false
                            requestMethod = method
                            setRequestProperty("Authorization", auth)
                        }
                        conn.responseCode to conn.getHeaderField("Location")
                    }
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        val nextUrl = resolveSameOriginRedirect(curUrl, loc)
                        if (nextUrl != null && hop < MAX_REDIRECT_HOPS) {
                            curUrl = nextUrl
                            continue
                        }
                    }
                    lastCode = code
                    if (code == 405 || code == 501) break
                    return code
                } catch (e: Throwable) {
                    if (e is SecurityException) throw e
                    if (method == "HEAD") throw e
                    break
                } finally {
                    try {
                        conn?.disconnect()
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        return lastCode
    }

    fun uploadEncryptedBackup(
        ctx: Context,
        backupJson: String,
        passphrase: String,
    ): Map<String, Any?> {
        return try {
            val cfg = getConfig(ctx)
            if (cfg["decryptFailed"] == true) {
                return mapOf(
                    "r" to "error",
                    "detail" to "本地 WebDAV 密码解密失败，请重新保存密码后再上传",
                )
            }
            val serverUrl = WebDavBackupPolicy.normalizeServerUrl(cfg["serverUrl"]?.toString() ?: "")
            val remotePath = WebDavBackupPolicy.normalizeRemotePath(cfg["remotePath"]?.toString() ?: "")
            val user = cfg["username"]?.toString() ?: ""
            val pass = cfg["password"]?.toString() ?: ""
            val auth = WebDavBackupPolicy.buildBasicAuthHeader(user, pass)

            val plainBytes = backupJson.toByteArray(Charsets.UTF_8)
            val encrypted = WebDavBackupPolicy.encryptEnvelope(plainBytes, passphrase, rng)

            ensureParentCollections(serverUrl, remotePath, auth)
            var curUrl = URL(WebDavBackupPolicy.buildTargetUrl(serverUrl, remotePath))
            var code = 0
            for (hop in 0..MAX_REDIRECT_HOPS) {
                val conn = (curUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 12_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    doOutput = true
                    requestMethod = "PUT"
                    setRequestProperty("Authorization", auth)
                    setRequestProperty("Content-Type", "application/octet-stream")
                    setFixedLengthStreamingMode(encrypted.size)
                }
                val (c, loc) = try {
                    conn.outputStream.use { it.write(encrypted) }
                    conn.responseCode to conn.getHeaderField("Location")
                } finally {
                    conn.disconnect()
                }
                code = c
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val nextUrl = resolveSameOriginRedirect(curUrl, loc)
                    if (nextUrl != null && hop < MAX_REDIRECT_HOPS) {
                        curUrl = nextUrl
                        continue
                    }
                }
                break
            }
            if (code in 200..299 || code == 201 || code == 204) {
                val now = System.currentTimeMillis()
                persistConfig(ctx, serverUrl, user, pass, remotePath, now)
                mapOf("r" to "ok", "bytes" to encrypted.size, "lastSyncMs" to now, "status" to code)
            } else {
                mapOf("r" to "upload_failed", "status" to code, "detail" to "上传失败（HTTP $code）")
            }
        } catch (e: IllegalArgumentException) {
            mapOf("r" to "invalid", "detail" to (e.message ?: "参数无效"))
        } catch (t: Throwable) {
            mapOf("r" to "error", "detail" to (t.message ?: t.javaClass.simpleName))
        }
    }

    fun downloadEncryptedBackup(
        ctx: Context,
        passphrase: String,
    ): Map<String, Any?> {
        return try {
            val cfg = getConfig(ctx)
            if (cfg["decryptFailed"] == true) {
                return mapOf(
                    "r" to "error",
                    "detail" to "本地 WebDAV 密码解密失败，请重新保存密码后再恢复",
                )
            }
            val serverUrl = WebDavBackupPolicy.normalizeServerUrl(cfg["serverUrl"]?.toString() ?: "")
            val remotePath = WebDavBackupPolicy.normalizeRemotePath(cfg["remotePath"]?.toString() ?: "")
            val user = cfg["username"]?.toString() ?: ""
            val pass = cfg["password"]?.toString() ?: ""
            val auth = WebDavBackupPolicy.buildBasicAuthHeader(user, pass)
            var curUrl = URL(WebDavBackupPolicy.buildTargetUrl(serverUrl, remotePath))

            var code = 0
            var bytes: ByteArray? = ByteArray(0)
            for (hop in 0..MAX_REDIRECT_HOPS) {
                val conn = (curUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 12_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    setRequestProperty("Authorization", auth)
                }
                val (c, data, loc) = try {
                    val rc = conn.responseCode
                    val payload = if (rc in 200..299) {
                        if (conn.contentLengthLong > MAX_DOWNLOAD_BYTES) {
                            null
                        } else {
                            conn.inputStream.use { readBoundedBytes(it, MAX_DOWNLOAD_BYTES) }
                        }
                    } else {
                        ByteArray(0)
                    }
                    Triple(rc, payload, conn.getHeaderField("Location"))
                } finally {
                    conn.disconnect()
                }
                code = c
                bytes = data
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val nextUrl = resolveSameOriginRedirect(curUrl, loc)
                    if (nextUrl != null && hop < MAX_REDIRECT_HOPS) {
                        curUrl = nextUrl
                        continue
                    }
                }
                break
            }
            if (code !in 200..299) {
                return mapOf("r" to "download_failed", "status" to code, "detail" to "下载失败（HTTP $code）")
            }
            if (bytes == null) {
                return mapOf("r" to "download_failed", "status" to code, "detail" to "云端备份文件过大（超过 16 MB）")
            }
            val plainBytes = WebDavBackupPolicy.decryptEnvelope(bytes, passphrase)
            val text = String(plainBytes, Charsets.UTF_8)
            mapOf("r" to "ok", "content" to text, "bytes" to bytes.size)
        } catch (e: IllegalArgumentException) {
            mapOf("r" to "invalid", "detail" to (e.message ?: "口令或地址无效"))
        } catch (_: javax.crypto.AEADBadTagException) {
            mapOf("r" to "wrong_passphrase", "detail" to "解密失败，请核对加密口令是否正确")
        } catch (t: Throwable) {
            mapOf("r" to "error", "detail" to (t.message ?: t.javaClass.simpleName))
        }
    }

    private fun ensureParentCollections(serverUrl: String, remotePath: String, auth: String) {
        val lastSlash = remotePath.lastIndexOf('/')
        if (lastSlash <= 0) return
        val parent = remotePath.substring(0, lastSlash)
        val segments = parent.split('/').filter { it.isNotEmpty() }
        var cur = serverUrl
        for (seg in segments) {
            val encoded = URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
            cur = "$cur/$encoded"
            try {
                sendRawWebDavMethod(
                    url = URL(cur),
                    method = "MKCOL",
                    auth = auth,
                    connectTimeoutMs = 8_000,
                    readTimeoutMs = 10_000,
                )
            } catch (_: Throwable) {
            }
        }
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
