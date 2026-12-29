package com.parallelspace.parallel_space

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * 仅监听本机回环 (`127.0.0.1`) 的沙盒 MCP 服务（默认关闭）。
 * 必须携带 Bearer 令牌调用 `POST /mcp`（支持 JSON-RPC 2.0 `initialize`、`tools/list`、`tools/call`）。
 */
object CloneSandboxServer {
    private const val TAG = "CloneSandboxServer"
    private const val PREF_NAME = "ae_sandbox_mcp"
    private const val KEY_TOKEN = "bearer_token"
    private const val KEY_PORT = "port"
    private const val MAX_BODY_BYTES = 256 * 1024
    private const val MAX_HEADER_LINES = 64
    private const val MAX_HEADER_LINE_LEN = 8192
    private const val MAX_AUDIT_LOGS = 30

    private val lock = Any()
    private val rng = SecureRandom()
    private val auditLogs = ArrayDeque<Map<String, Any?>>(MAX_AUDIT_LOGS)

    private class RunningState(
        val server: ServerSocket,
        val port: Int,
        val token: String,
        val executor: ExecutorService,
    )

    @Volatile private var running: RunningState? = null

    fun getOrCreateToken(ctx: Context): String = synchronized(lock) {
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_TOKEN, null)?.trim().orEmpty()
        if (existing.length == 32) return@synchronized existing
        val fresh = CloneSandboxMcpPolicy.generateToken(rng)
        prefs.edit().putString(KEY_TOKEN, fresh).apply()
        fresh
    }

    fun rotateToken(ctx: Context): Map<String, Any?> {
        val fresh = CloneSandboxMcpPolicy.generateToken(rng)
        val curPort = synchronized(lock) {
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putString(KEY_TOKEN, fresh).apply()
            running?.port
        }
        if (curPort != null) {
            return restart(ctx, curPort)
        }
        return status(ctx)
    }

    private fun restart(ctx: Context, port: Int): Map<String, Any?> {
        synchronized(lock) {
            stopLocked()
        }
        return start(ctx, port)
    }

    fun start(ctx: Context, port: Int = CloneSandboxMcpPolicy.DEFAULT_PORT): Map<String, Any?> {
        if (!CloneSandboxMcpPolicy.isValidLoopbackPort(port)) {
            return mapOf("r" to "invalid_port", "detail" to "端口必须在 1024–65535 之间")
        }
        val appCtx = ctx.applicationContext ?: ctx
        val state = synchronized(lock) {
            running?.let { cur ->
                if (!cur.server.isClosed && cur.port == port) {
                    return statusMap(appCtx, cur)
                }
            }
            stopLocked()
            appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putInt(KEY_PORT, port).apply()
            val token = getOrCreateToken(appCtx)
            val server = try {
                ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
            } catch (t: Throwable) {
                return mapOf("r" to "bind_error", "detail" to "无法监听 127.0.0.1:$port（${t.message}）")
            }
            val exec = Executors.newFixedThreadPool(8) { r -> Thread(r, "ae-mcp-http").apply { isDaemon = true } }
            val next = RunningState(server, port, token, exec)
            running = next
            Thread({ acceptLoop(appCtx, next) }, "ae-mcp-accept").apply { isDaemon = true }.start()
            next
        }
        appendAudit("server_start", "127.0.0.1:$port", true)
        return statusMap(appCtx, state)
    }

    private fun stopLocked() {
        val old = running
        running = null
        old?.let {
            try { it.server.close() } catch (_: Throwable) {}
            try { it.executor.shutdownNow() } catch (_: Throwable) {}
            appendAudit("server_stop", "127.0.0.1:${it.port}", true)
        }
    }

    fun stop(): Map<String, Any?> {
        synchronized(lock) {
            stopLocked()
        }
        return mapOf("r" to "ok", "running" to false)
    }

    fun status(ctx: Context): Map<String, Any?> {
        val cur = running
        if (cur != null && !cur.server.isClosed) {
            return statusMap(ctx, cur)
        }
        val savedPort = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PORT, CloneSandboxMcpPolicy.DEFAULT_PORT)
        return mapOf(
            "r" to "ok",
            "running" to false,
            "port" to savedPort,
            "token" to getOrCreateToken(ctx),
            "url" to "http://127.0.0.1:$savedPort/mcp",
            "toolCount" to CloneSandboxMcpPolicy.listTools().size,
            "logs" to snapshotLogs(),
        )
    }

    private fun statusMap(ctx: Context, s: RunningState): Map<String, Any?> = mapOf(
        "r" to "ok",
        "running" to true,
        "port" to s.port,
        "token" to s.token,
        "url" to "http://127.0.0.1:${s.port}/mcp",
        "toolCount" to CloneSandboxMcpPolicy.listTools().size,
        "logs" to snapshotLogs(),
    )

    private fun acceptLoop(ctx: Context, state: RunningState) {
        while (!state.server.isClosed) {
            val client = try {
                state.server.accept()
            } catch (_: Throwable) {
                break
            }
            try {
                state.executor.execute { handleClient(ctx, state, client) }
            } catch (_: RejectedExecutionException) {
                try { client.close() } catch (_: Throwable) {}
                break
            } catch (_: Throwable) {
                try { client.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun handleClient(ctx: Context, state: RunningState, client: Socket) {
        try {
            client.soTimeout = 15000
            val input = BufferedInputStream(client.getInputStream(), 16 * 1024)
            val out = client.getOutputStream()
            val reqLine = try {
                readAsciiLine(input)
            } catch (_: HeaderTooLargeException) {
                writeJsonResponse(out, 431, "Request Header Fields Too Large", "{\"ok\":false,\"error\":\"header_too_large\"}")
                return
            } ?: return
            val headers = LinkedHashMap<String, String>()
            var headerLines = 0
            while (true) {
                val line = try {
                    readAsciiLine(input)
                } catch (_: HeaderTooLargeException) {
                    writeJsonResponse(out, 431, "Request Header Fields Too Large", "{\"ok\":false,\"error\":\"header_too_large\"}")
                    return
                } ?: break
                if (line.isEmpty()) break
                if (++headerLines > MAX_HEADER_LINES) {
                    writeJsonResponse(out, 431, "Request Header Fields Too Large", "{\"ok\":false,\"error\":\"too_many_headers\"}")
                    return
                }
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.US)] =
                        line.substring(colon + 1).trim()
                }
            }

            val parts = reqLine.split(' ')
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty().substringBefore('?')

            if (!CloneSandboxMcpPolicy.verifyBearerHeader(headers["authorization"], state.token)) {
                appendAudit("auth_denied", "$method $path", false)
                writeJsonResponse(out, 401, "Unauthorized", "{\"ok\":false,\"error\":\"unauthorized\"}")
                return
            }

            if (method == "GET" && path == "/health") {
                val health = "{\"ok\":true,\"server\":${CloneSandboxMcpPolicy.quote(CloneSandboxMcpPolicy.SERVER_NAME)},\"version\":${CloneSandboxMcpPolicy.quote(CloneSandboxMcpPolicy.SERVER_VERSION)}}"
                writeJsonResponse(out, 200, "OK", health)
                return
            }

            if (method != "POST" || path != "/mcp") {
                writeJsonResponse(out, 404, "Not Found", "{\"ok\":false,\"error\":\"not_found\"}")
                return
            }

            val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLen <= 0 || contentLen > MAX_BODY_BYTES) {
                writeJsonResponse(out, 400, "Bad Request", "{\"ok\":false,\"error\":\"invalid_content_length\"}")
                return
            }
            val bodyBytes = ByteArray(contentLen)
            var offset = 0
            while (offset < contentLen) {
                val n = input.read(bodyBytes, offset, contentLen - offset)
                if (n <= 0) break
                offset += n
            }
            val rawBody = String(bodyBytes, 0, offset, StandardCharsets.UTF_8)
            val respJson = CloneSandboxMcpPolicy.handleJsonRpc(rawBody) { toolName, toolArgs ->
                executeTool(ctx, toolName, toolArgs)
            }
            if (respJson.isEmpty()) {
                writeJsonResponse(out, 202, "Accepted", "{}")
            } else {
                writeJsonResponse(out, 200, "OK", respJson)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "handleClient", t)
        } finally {
            try { client.close() } catch (_: Throwable) {}
        }
    }

    private fun executeTool(ctx: Context, name: String, args: Map<String, Any?>): String {
        fun str(k: String, def: String = ""): String = args[k]?.toString()?.trim() ?: def
        fun intVal(k: String, def: Int = 0): Int = (args[k] as? Number)?.toInt() ?: def
        fun boolVal(k: String, def: Boolean = false): Boolean = when (val v = args[k]) {
            is Boolean -> v
            else -> def
        }

        val outText = try {
            when (name) {
                "list_clones" -> {
                    val items = VirtualEngine.listCloned()
                    val arr = JSONArray()
                    for (m in items) arr.put(JSONObject(m))
                    JSONObject().put("r", "ok").put("clones", arr).toString()
                }
                "launch_clone" -> {
                    val pkg = str("pkg")
                    val uid = intVal("userId", 0)
                    val mode = str("mode", "default")
                    val res = if (mode == "freeform") {
                        CloneFreeformLauncher.launchFreeform(ctx, pkg, uid, CloneWindowLaunchPolicy.MODE_FREEFORM)
                    } else {
                        VirtualEngine.launch(pkg, uid)
                    }
                    JSONObject(res).toString()
                }
                "stop_clone" -> JSONObject(VirtualEngine.stop(str("pkg"), intVal("userId", 0))).toString()
                "snapshot_create" -> JSONObject(
                    CloneSnapshotStore.create(
                        ctx,
                        str("pkg"),
                        intVal("userId", 0),
                        str("pkg"),
                        null,
                        str("name").takeIf { it.isNotEmpty() },
                        CloneSandboxMcpPolicy.SERVER_VERSION,
                    ),
                ).toString()
                "snapshot_list" -> JSONObject(
                    CloneSnapshotStore.list(ctx, str("pkg"), intVal("userId", 0)),
                ).toString()
                "snapshot_restore" -> JSONObject(
                    CloneSnapshotStore.restore(ctx, str("pkg"), intVal("userId", 0), str("snapId")),
                ).toString()
                "set_location" -> {
                    val pkg = str("pkg")
                    val uid = intVal("userId", 0)
                    val enabled = boolVal("enabled", false)
                    val lat = (args["lat"] as? Number)?.toDouble() ?: 0.0
                    val lng = (args["lng"] as? Number)?.toDouble() ?: 0.0
                    CloneLocationFile.set(
                        ctx.filesDir,
                        pkg,
                        uid,
                        CloneLocationPolicy.Record(enabled, lat, lng, 0f, 0f, 8f, 35.0, System.currentTimeMillis()),
                    )
                    JSONObject().put("r", "ok").put("enabled", enabled).put("lat", lat).put("lng", lng).toString()
                }
                "set_privacy" -> {
                    val pkg = str("pkg")
                    val uid = intVal("userId", 0)
                    val cur = ClonePrivacyFile.get(ctx.filesDir, pkg, uid)
                    val shield = if (args.containsKey("clipboardShield")) boolVal("clipboardShield") else cur.clipboardShield
                    val net = if (args.containsKey("networkBlocked")) boolVal("networkBlocked") else cur.networkBlocked
                    val albumIso = if (args.containsKey("albumIsolation")) boolVal("albumIsolation") else cur.albumIsolation
                    var rec = ClonePrivacyFile.set(ctx.filesDir, pkg, uid, shield, net, albumIso, System.currentTimeMillis())
                    if (args.containsKey("proxyMode")) {
                        rec = ClonePrivacyFile.setProxy(
                            ctx.filesDir,
                            pkg,
                            uid,
                            str("proxyMode", ClonePrivacyPolicy.PROXY_NONE),
                            str("proxyHost"),
                            intVal("proxyPort", 0),
                            str("proxyUser"),
                            str("proxyPass"),
                            if (args.containsKey("proxyBypassLan")) boolVal("proxyBypassLan", true) else true,
                            System.currentTimeMillis(),
                        )
                    }
                    JSONObject()
                        .put("r", "ok")
                        .put("clipboardShield", rec.clipboardShield)
                        .put("networkBlocked", rec.networkBlocked)
                        .put("albumIsolation", rec.albumIsolation)
                        .put("proxyMode", rec.proxyMode)
                        .toString()
                }
                "ui_dump" -> JSONObject(CloneViewBridge.dumpUiFromHost(ctx)).toString()
                "ui_click" -> JSONObject(CloneViewBridge.clickFromHost(ctx, str("text"), str("viewId"))).toString()
                "ui_type" -> JSONObject(CloneViewBridge.typeFromHost(ctx, str("text"), str("target"))).toString()
                "ui_back" -> JSONObject(CloneViewBridge.backFromHost(ctx)).toString()
                "get_clone_env" -> {
                    val pkg = str("pkg")
                    val uid = intVal("userId", 0)
                    val env = CloneEnvFile.get(ctx.filesDir, pkg, uid)
                    val nr = CloneNotificationRuleFile.getRule(ctx.filesDir, pkg, uid)
                    JSONObject()
                        .put("r", "ok")
                        .put("secureScreen", env.secureScreen)
                        .put("localeTag", env.localeTag)
                        .put("timeZoneId", env.timeZoneId)
                        .put("muteNotifications", nr.mute)
                        .put("redactNotifications", nr.redact)
                        .put("recordHistory", nr.recordHistory)
                        .put("mutedCount", nr.mutedCount)
                        .toString()
                }
                "set_clone_env" -> {
                    val pkg = str("pkg")
                    val uid = intVal("userId", 0)
                    val now = System.currentTimeMillis()
                    val curEnv = CloneEnvFile.get(ctx.filesDir, pkg, uid)
                    val nextEnv = CloneEnvFile.set(
                        ctx.filesDir,
                        pkg,
                        uid,
                        if (args.containsKey("secureScreen")) boolVal("secureScreen") else curEnv.secureScreen,
                        if (args.containsKey("localeTag")) str("localeTag") else curEnv.localeTag,
                        if (args.containsKey("timeZoneId")) str("timeZoneId") else curEnv.timeZoneId,
                        now,
                    )
                    val curNr = CloneNotificationRuleFile.getRule(ctx.filesDir, pkg, uid)
                    val nextNr = CloneNotificationRuleFile.setRule(
                        ctx.filesDir,
                        pkg,
                        uid,
                        if (args.containsKey("muteNotifications")) boolVal("muteNotifications") else curNr.mute,
                        if (args.containsKey("redactNotifications")) boolVal("redactNotifications") else curNr.redact,
                        if (args.containsKey("recordHistory")) boolVal("recordHistory") else curNr.recordHistory,
                        now,
                    )
                    JSONObject()
                        .put("r", "ok")
                        .put("secureScreen", nextEnv.secureScreen)
                        .put("localeTag", nextEnv.localeTag)
                        .put("timeZoneId", nextEnv.timeZoneId)
                        .put("muteNotifications", nextNr.mute)
                        .put("redactNotifications", nextNr.redact)
                        .put("recordHistory", nextNr.recordHistory)
                        .toString()
                }
                "list_clone_notifications" -> {
                    val pkg = str("pkg")
                    val uid = intVal("userId", -1)
                    val limit = intVal("limit", 30)
                    val items = CloneNotificationRuleFile.listHistory(ctx.filesDir, pkg, uid, limit)
                    val arr = JSONArray()
                    for (it in items) {
                        arr.put(
                            JSONObject()
                                .put("tsMs", it.tsMs)
                                .put("pkg", it.pkg)
                                .put("userId", it.userId)
                                .put("cloneName", it.cloneName)
                                .put("title", it.title)
                                .put("text", it.text)
                                .put("muted", it.muted)
                                .put("redacted", it.redacted),
                        )
                    }
                    JSONObject().put("r", "ok").put("items", arr).toString()
                }
                else -> throw IllegalArgumentException("Unknown tool: $name")
            }
        } catch (t: Throwable) {
            appendAudit("tool:$name", t.message ?: t.javaClass.simpleName, false)
            throw t
        }
        appendAudit("tool:$name", str("pkg").ifEmpty { "ok" }, true)
        return outText
    }

    private class HeaderTooLargeException : IllegalArgumentException("header_too_large")

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val sb = StringBuilder(64)
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                val len = sb.length
                if (len > 0 && sb[len - 1] == '\r') sb.setLength(len - 1)
                return sb.toString()
            }
            if (sb.length >= MAX_HEADER_LINE_LEN) {
                throw HeaderTooLargeException()
            }
            sb.append(b.toChar())
        }
    }

    private fun writeJsonResponse(out: OutputStream, code: Int, reason: String, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(StandardCharsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun appendAudit(method: String, detail: String, ok: Boolean) {
        synchronized(auditLogs) {
            if (auditLogs.size >= MAX_AUDIT_LOGS) auditLogs.removeFirst()
            auditLogs.addLast(
                mapOf(
                    "ts" to System.currentTimeMillis(),
                    "method" to method,
                    "detail" to detail.take(80),
                    "ok" to ok,
                ),
            )
        }
    }

    private fun snapshotLogs(): List<Map<String, Any?>> = synchronized(auditLogs) {
        auditLogs.toList().reversed()
    }
}
