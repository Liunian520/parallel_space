package com.parallelspace.parallel_space

import android.app.Activity
import android.app.Application
import android.content.ContentProviderClient
import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.webkit.ValueCallback
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.BActivityThread
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy as NetProxy
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.ArrayList
import java.util.Collections
import java.util.IdentityHashMap
import java.util.LinkedHashSet
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 容器内直连视图桥（免无障碍一键填入账号、密码与 2FA 动态码）。
 *
 * 双通道设计（适配 Android 8–17 与 HyperOS / HarmonyOS）：
 * 1. 主通道：通过带 `proxy_content_provider_` 前缀的宿主 [CloneBridgeProvider] 直通 Android AMS，
 *    将分身 `:pN` 的匿名 Binder 接口与死活监听令牌注册回宿主主进程（不受 SELinux Socket 或 `/proc` 隐藏影响）；
 * 2. 回退通道：在 `:pN` 内绑定 `127.0.0.1` 随机端口 + 32 位随机 Token 的环回 TCP 服务端，
 *    并将端点快照写入共享 `clone_bridge_endpoints.json`，即使宿主被系统重建也能无缝回连；
 * 3. 四层 Activity / 视图树解析：`resumedActivity` → `liveActivities`（不在 pause 时清空）
 *    → `ActivityThread.mActivities` → `WindowManagerGlobal.mViews`，覆盖原厂与加壳应用、
 *    Material TextInputLayout、原生/X5 WebView（含 Shadow DOM 与同源 iframe）及 Compose/Flutter 虚拟节点。
 */
object CloneViewBridge {
    private const val TAG = "CloneViewBridge"
    private const val PROVIDER_SUFFIX = ".proxy_content_provider_bridge"
    private const val BINDER_DESCRIPTOR = "com.parallelspace.parallel_space.ICloneViewBridge"
    private const val TX_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 1
    private const val ENDPOINTS_FILE = "clone_bridge_endpoints.json"
    private const val TCP_CONNECT_TIMEOUT_MS = 800
    private const val SOCKET_TIMEOUT_MS = 1800
    private const val MAX_DEPTH = 64
    private const val MAX_NODES = 2500
    private const val MAX_VIRTUAL_NODES = 400
    private const val MAX_VIRTUAL_DEPTH = 32

    enum class HostResult { FILLED, NO_FIELD, UNAVAILABLE }

    @Volatile private var installed = false
    @Volatile private var processCreated = false
    @Volatile private var processLogWritten = false
    @Volatile private var registerOkLogged = false
    @Volatile private var lastRegisterErrAt = 0L
    @Volatile private var lastRetryScheduledAt = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerPool = Executors.newCachedThreadPool { r ->
        Thread(r, "ae-vbridge-worker").apply { isDaemon = true }
    }
    private val retryScheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ae-vbridge-retry").apply { isDaemon = true }
    }

    // ---------------- 分身侧状态 ----------------

    private val activityLock = Any()
    @Volatile private var resumedActivity: WeakReference<Activity>? = null
    private val liveActivities = ArrayList<WeakReference<Activity>>()
    private val registeredApps = Collections.newSetFromMap(IdentityHashMap<Application, Boolean>())

    private val serverLock = Any()
    @Volatile private var tcpServerStarted = false
    @Volatile private var tcpPort = 0
    @Volatile private var tcpToken = ""

    private val endpointFileLock = Any()
    private val registerLock = Any()
    private val hostWatchLock = Any()
    @Volatile private var watchedHostToken: IBinder? = null
    @Volatile private var hostDeathRecipient: IBinder.DeathRecipient? = null
    @Volatile private var lastRegisterAt = 0L
    @Volatile private var lastRegisterSig = ""

    @Volatile private var ourSyntheticTouchActive = false
    @Volatile private var userTouchActive = false
    @Volatile private var lastUserTouchAtMs = 0L
    @Volatile private var lastUserMoveAtMs = 0L
    private val wrappedWindows = Collections.synchronizedMap(WeakHashMap<Window, Boolean>())

    private class OptionalMethod(val method: Method?)
    private val evalJsCache = ConcurrentHashMap<Class<*>, OptionalMethod>()
    private val getHintCache = ConcurrentHashMap<Class<*>, OptionalMethod>()

    private val guestBinder: Binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(BINDER_DESCRIPTOR)
                return true
            }
            if (code != TX_REQUEST) {
                return super.onTransact(code, data, reply, flags)
            }
            if (getCallingUid() != Process.myUid()) return false
            return try {
                data.enforceInterface(BINDER_DESCRIPTOR)
                val raw = data.readString().orEmpty()
                val resp = try {
                    processRequest(JSONObject(raw))
                } catch (_: Throwable) {
                    JSONObject().put("ok", false).put("via", "none").put("reason", "bad_req")
                }
                reply?.writeNoException()
                reply?.writeString(resp.toString())
                true
            } catch (t: Throwable) {
                Log.w(TAG, "guestBinder transact failed", t)
                false
            }
        }
    }

    // ---------------- 宿主侧状态 ----------------

    data class ForegroundClone(val pkg: String, val userId: Int, val pid: Int)

    private class BinderEndpoint(
        val pid: Int,
        val pkg: String,
        val userId: Int,
        val activity: String,
        val resumed: Boolean,
        val ts: Long,
        val tcpPort: Int,
        val tcpToken: String,
        val binder: IBinder,
        val deathRecipient: IBinder.DeathRecipient,
    )

    private val binderEndpoints = ConcurrentHashMap<Int, BinderEndpoint>()
    private val hostToken: Binder = Binder()
    @Volatile private var hostAppCtx: Context? = null
    @Volatile private var lastGuestRegLogKey = ""

    fun hostDeathToken(): IBinder = hostToken

    // ---------------- 分身侧安装与生命周期 ----------------

    private fun isCompatModeActive(): Boolean =
        CloneCompatModePolicy.shouldSkipOptionalHooks(CloneUniversalBinderFix.currentCompatRecord())

    fun install() {
        try {
            if (!BlackBoxCore.get().isBlackProcess) return
        } catch (_: Throwable) {
            return
        }
        if (installed) return
        installed = true
        try {
            BlackBoxCore.get().addAppLifecycleCallback(object : AppLifecycleCallback() {
                override fun beforeApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                    if (isCompatModeActive()) return
                    attachAppCallbacks(a)
                }

                override fun afterApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                    if (isCompatModeActive()) return
                    attachAppCallbacks(a)
                    ensureTcpServerStarted()
                    writeEndpointRegistryAsync()
                    registerWithHostAsync(force = false)
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    if (isCompatModeActive()) return
                    attachAppCallbacks(activity.application)
                    trackActivity(activity, resumed = false)
                }

                override fun onActivityStarted(activity: Activity) {
                    if (isCompatModeActive()) return
                    trackActivity(activity, resumed = false)
                }

                override fun onActivityResumed(activity: Activity) {
                    if (isCompatModeActive()) return
                    trackActivity(activity, resumed = true)
                }

                override fun onActivityPaused(activity: Activity) {
                    onActivityPausedInternal(activity)
                }

                override fun onActivityDestroyed(activity: Activity) {
                    onActivityDestroyedInternal(activity)
                }
            })
            Log.i(TAG, "in-container view bridge installed")
        } catch (t: Throwable) {
            Log.w(TAG, "install failed", t)
        }
    }

    fun onProcessCreated() {
        val isBlack = try {
            BlackBoxCore.get().isBlackProcess
        } catch (_: Throwable) {
            false
        }
        if (!isBlack) return
        if (!installed) install()
        if (isCompatModeActive()) return
        processCreated = true
        ensureTcpServerStarted()
        writeEndpointRegistryAsync()
        registerWithHostAsync(force = true)
        if (!processLogWritten) {
            processLogWritten = true
            workerPool.execute {
                val ctx = try { BlackBoxCore.getContext() } catch (_: Throwable) { null }
                if (ctx != null) {
                    ToolboxCrashLog.append(
                        ctx,
                        "INFO",
                        "vbridge installed pid=${Process.myPid()} pkg=${currentGuestPkg()} u=${currentGuestUserId()} tcpPort=$tcpPort",
                    )
                }
            }
        }
    }

    private fun attachAppCallbacks(app: Application?) {
        if (app == null) return
        val added = synchronized(activityLock) {
            registeredApps.add(app)
        }
        if (!added) return
        try {
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    trackActivity(activity, resumed = false)
                }

                override fun onActivityStarted(activity: Activity) {
                    trackActivity(activity, resumed = false)
                }

                override fun onActivityResumed(activity: Activity) {
                    trackActivity(activity, resumed = true)
                }

                override fun onActivityPaused(activity: Activity) {
                    onActivityPausedInternal(activity)
                }

                override fun onActivityStopped(activity: Activity) {
                    val stillResumed = synchronized(activityLock) { resumedActivity?.get() === activity }
                    if (stillResumed) {
                        onActivityPausedInternal(activity)
                    }
                }

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

                override fun onActivityDestroyed(activity: Activity) {
                    onActivityDestroyedInternal(activity)
                }
            })
        } catch (_: Throwable) {
        }
    }

    private fun trackActivity(act: Activity, resumed: Boolean) {
        if (isCompatModeActive()) return
        synchronized(activityLock) {
            val it = liveActivities.iterator()
            while (it.hasNext()) {
                val item = it.next().get()
                if (item == null || item === act || item.isDestroyed) {
                    it.remove()
                }
            }
            liveActivities.add(WeakReference(act))
            if (resumed) {
                resumedActivity = WeakReference(act)
            }
        }
        if (resumed) {
            installTouchObserver(act)
        }
        ensureTcpServerStarted()
        writeEndpointRegistryAsync()
        registerWithHostAsync(force = resumed)
    }

    private fun installTouchObserver(act: Activity) {
        val apply = {
            try {
                if (!act.isFinishing && !act.isDestroyed) {
                    val win = act.window
                    if (win != null && !wrappedWindows.containsKey(win)) {
                        val orig = win.callback
                        if (orig != null) {
                            wrappedWindows[win] = true
                            val proxy = Proxy.newProxyInstance(
                                Window.Callback::class.java.classLoader,
                                arrayOf(Window.Callback::class.java),
                            ) { _, method, args ->
                                if (method.name == "dispatchTouchEvent" &&
                                    args != null &&
                                    args.size == 1
                                ) {
                                    val ev = args[0] as? MotionEvent
                                    if (ev != null && !ourSyntheticTouchActive) {
                                        val now = SystemClock.uptimeMillis()
                                        when (ev.actionMasked) {
                                            MotionEvent.ACTION_DOWN,
                                            MotionEvent.ACTION_POINTER_DOWN -> {
                                                userTouchActive = true
                                                lastUserTouchAtMs = now
                                            }
                                            MotionEvent.ACTION_MOVE -> {
                                                userTouchActive = true
                                                lastUserTouchAtMs = now
                                                lastUserMoveAtMs = now
                                            }
                                            MotionEvent.ACTION_UP,
                                            MotionEvent.ACTION_CANCEL -> {
                                                userTouchActive = false
                                                lastUserTouchAtMs = now
                                            }
                                        }
                                    }
                                }
                                try {
                                    if (args == null) {
                                        method.invoke(orig)
                                    } else {
                                        method.invoke(orig, *args)
                                    }
                                } catch (e: InvocationTargetException) {
                                    throw (e.targetException ?: e)
                                }
                            } as Window.Callback
                            win.callback = proxy
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply()
        } else {
            mainHandler.post(apply)
        }
    }

    private fun currentTouchElapsed(): Triple<Boolean, Long, Long> {
        val now = SystemClock.uptimeMillis()
        val touching = userTouchActive
        val touchAt = lastUserTouchAtMs
        val moveAt = lastUserMoveAtMs
        val msSinceTouch = if (touchAt > 0L) (now - touchAt).coerceAtLeast(0L) else -1L
        val msSinceMove = if (moveAt > 0L) (now - moveAt).coerceAtLeast(0L) else -1L
        return Triple(touching, msSinceTouch, msSinceMove)
    }

    private fun resolveScreenSize(act: Activity?, fallbackView: View? = null): Pair<Int, Int> {
        val dm = try {
            act?.resources?.displayMetrics ?: fallbackView?.resources?.displayMetrics
        } catch (_: Throwable) {
            null
        }
        val w = dm?.widthPixels?.takeIf { it > 0 } ?: 1080
        val h = dm?.heightPixels?.takeIf { it > 0 } ?: 2400
        return w to h
    }

    private fun onActivityPausedInternal(act: Activity) {
        synchronized(activityLock) {
            val cur = resumedActivity?.get()
            if (cur === act) {
                resumedActivity = null
            }
        }
        writeEndpointRegistryAsync()
        registerWithHostAsync(force = false)
    }

    private fun onActivityDestroyedInternal(act: Activity) {
        synchronized(activityLock) {
            val cur = resumedActivity?.get()
            if (cur === act) {
                resumedActivity = null
            }
            val it = liveActivities.iterator()
            while (it.hasNext()) {
                val item = it.next().get()
                if (item == null || item === act || item.isDestroyed) {
                    it.remove()
                }
            }
        }
        writeEndpointRegistryAsync()
        registerWithHostAsync(force = false)
    }

    private fun currentGuestPkg(): String {
        val bp = try { BActivityThread.getAppPackageName()?.trim().orEmpty() } catch (_: Throwable) { "" }
        if (bp.isNotEmpty()) return bp
        val cur = synchronized(activityLock) {
            resumedActivity?.get()?.packageName ?: liveActivities.lastOrNull()?.get()?.packageName
        }
        return cur?.trim().orEmpty()
    }

    private fun currentGuestUserId(): Int = try {
        BActivityThread.getUserId().coerceAtLeast(0)
    } catch (_: Throwable) {
        0
    }

    private fun currentSnapshotActivity(): Pair<String, Boolean> {
        val r = resumedActivity?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
        if (r != null) return r.javaClass.name to true
        val live = synchronized(activityLock) {
            liveActivities.asReversed().firstNotNullOfOrNull { ref ->
                ref.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
            }
        }
        return (live?.javaClass?.name ?: "") to false
    }

    private fun hostFilesDir(fallbackCtx: Context? = null): File? = try {
        BlackBoxCore.getContext()?.filesDir ?: fallbackCtx?.applicationContext?.filesDir
    } catch (_: Throwable) {
        fallbackCtx?.applicationContext?.filesDir
    }

    private fun writeEndpointRegistryAsync() {
        workerPool.execute {
            writeEndpointRegistryNow()
        }
    }

    private fun writeEndpointRegistryNow() {
        try {
            val dir = hostFilesDir() ?: return
            val pid = Process.myPid()
            val pkg = currentGuestPkg()
            val userId = currentGuestUserId()
            val (actName, isResumed) = currentSnapshotActivity()
            val now = System.currentTimeMillis()
            val incoming = CloneViewEndpointPolicy.Endpoint(
                pid,
                tcpPort,
                tcpToken,
                pkg,
                userId,
                actName,
                isResumed,
                now,
                false,
            )
            synchronized(endpointFileLock) {
                FileIoCompat.withFileLock<Unit>(File(dir, "clone_bridge_endpoints.lock")) {
                    val dest = File(dir, ENDPOINTS_FILE)
                    val existing = if (dest.isFile) {
                        runCatching {
                            CloneViewEndpointPolicy.decodeJson(String(FileIoCompat.readAllBytes(dest), StandardCharsets.UTF_8))
                        }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                    val merged = CloneViewEndpointPolicy.upsert(
                        existing,
                        incoming,
                        now,
                        CloneViewEndpointPolicy.DEFAULT_MAX_AGE_MS,
                        CloneViewEndpointPolicy.MAX_ENDPOINTS,
                    )
                    val json = CloneViewEndpointPolicy.encodeJson(merged)
                    FileIoCompat.writeAtomic(dest, json.toByteArray(StandardCharsets.UTF_8))
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun registerWithHostAsync(force: Boolean) {
        workerPool.execute {
            registerWithHostNow(force)
        }
    }

    private fun registerWithHostNow(force: Boolean) {
        synchronized(registerLock) {
            val hostCtx = try { BlackBoxCore.getContext() } catch (_: Throwable) { null } ?: return@synchronized
            val pkg = currentGuestPkg()
            val userId = currentGuestUserId()
            val (actName, isResumed) = currentSnapshotActivity()
            val sig = "$pkg|$userId|$actName|$isResumed|$tcpPort"
            val now = System.currentTimeMillis()
            val alive = synchronized(hostWatchLock) { watchedHostToken?.isBinderAlive == true }
            if (!force && alive && sig == lastRegisterSig && now - lastRegisterAt < 800L) {
                return@synchronized
            }
            if (force && alive && sig == lastRegisterSig && now - lastRegisterAt < 80L) {
                return@synchronized
            }

            val uri = Uri.parse("content://${hostCtx.packageName}$PROVIDER_SUFFIX")
            var client: ContentProviderClient? = null
            var succeeded = false
            try {
                for (attempt in 0 until 3) {
                    client = hostCtx.contentResolver.acquireUnstableContentProviderClient(uri)
                    if (client != null) break
                    if (attempt < 2) {
                        try { Thread.sleep(200L) } catch (_: Throwable) {}
                    }
                }
                if (client == null) {
                    logGuestRegisterError(hostCtx, "acquireUnstableContentProviderClient returned null uri=$uri")
                    return@synchronized
                }
                val extras = Bundle().apply {
                    putInt("pid", Process.myPid())
                    putString("pkg", pkg)
                    putInt("userId", userId)
                    putString("activity", actName)
                    putBoolean("resumed", isResumed)
                    putLong("ts", now)
                    putInt("tcpPort", tcpPort)
                    putString("tcpToken", tcpToken)
                    putBinder("bridge", guestBinder)
                }
                val reply = client.call("register", null, extras)
                val ok = reply?.getBoolean("ok", false) == true
                val token = reply?.getBinder("hostToken")
                if (ok) {
                    succeeded = true
                    lastRegisterAt = System.currentTimeMillis()
                    lastRegisterSig = sig
                    watchHostDeath(token)
                    if (!registerOkLogged) {
                        registerOkLogged = true
                        ToolboxCrashLog.append(
                            hostCtx,
                            "INFO",
                            "vbridge guest->host register ok pid=${Process.myPid()} pkg=$pkg u=$userId tcpPort=$tcpPort act=${shortName(actName)}",
                        )
                    }
                } else {
                    logGuestRegisterError(hostCtx, "provider register reply ok=$ok")
                }
            } catch (t: Throwable) {
                logGuestRegisterError(hostCtx, "register call failed: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                try { client?.close() } catch (_: Throwable) {}
                if (!succeeded) {
                    scheduleReregisterRetries()
                }
            }
        }
    }

    private fun logGuestRegisterError(ctx: Context, msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastRegisterErrAt < 15_000L) return
        lastRegisterErrAt = now
        ToolboxCrashLog.append(ctx, "WARN", "vbridge pid=${Process.myPid()} $msg")
    }

    private fun watchHostDeath(token: IBinder?) {
        if (token == null || !token.isBinderAlive) return
        synchronized(hostWatchLock) {
            if (watchedHostToken === token && token.isBinderAlive) return
            val oldToken = watchedHostToken
            val oldRec = hostDeathRecipient
            if (oldToken != null && oldRec != null) {
                try { oldToken.unlinkToDeath(oldRec, 0) } catch (_: Throwable) {}
            }
            val recipient = object : IBinder.DeathRecipient {
                override fun binderDied() {
                    synchronized(hostWatchLock) {
                        if (watchedHostToken === token) {
                            watchedHostToken = null
                            hostDeathRecipient = null
                        }
                    }
                    scheduleReregisterRetries()
                }
            }
            try {
                token.linkToDeath(recipient, 0)
                watchedHostToken = token
                hostDeathRecipient = recipient
            } catch (_: Throwable) {
                watchedHostToken = null
                hostDeathRecipient = null
                scheduleReregisterRetries()
            }
        }
    }

    private fun scheduleReregisterRetries() {
        val now = System.currentTimeMillis()
        if (now - lastRetryScheduledAt < 5_000L) return
        lastRetryScheduledAt = now
        for (delayMs in longArrayOf(1500L, 4000L)) {
            try {
                retryScheduler.schedule({
                    registerWithHostAsync(force = true)
                }, delayMs, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
            }
        }
    }

    // ---------------- 分身侧 Loopback TCP 兜底服务 ----------------

    private fun generateRandomHexToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val hex = "0123456789abcdef"
        val sb = StringBuilder(32)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(hex[v ushr 4]).append(hex[v and 0x0F])
        }
        return sb.toString()
    }

    private fun ensureTcpServerStarted() {
        if (tcpServerStarted) return
        synchronized(serverLock) {
            if (tcpServerStarted) return
            if (tcpToken.isEmpty()) tcpToken = generateRandomHexToken()
            tcpServerStarted = true
            Thread({
                var server: ServerSocket? = null
                try {
                    val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
                    server = ServerSocket(0, 16, loopback)
                    tcpPort = server.localPort
                    writeEndpointRegistryAsync()
                    if (processCreated) {
                        registerWithHostAsync(force = true)
                    }
                    while (true) {
                        val client = server.accept()
                        workerPool.execute { handleTcpClient(client) }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "tcp server loop exited", t)
                    tcpServerStarted = false
                } finally {
                    tcpPort = 0
                    try { server?.close() } catch (_: Throwable) {}
                }
            }, "ae-vbridge-tcp").apply { isDaemon = true }.start()
        }
    }

    private fun handleTcpClient(client: Socket) {
        try {
            val addr = client.inetAddress
            if (addr == null || !addr.isLoopbackAddress) return
            client.soTimeout = SOCKET_TIMEOUT_MS
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
            val line = reader.readLine() ?: return
            val envelope = JSONObject(line)
            val gotTok = envelope.optString("token")
            val expected = tcpToken
            if (expected.isEmpty() || !MessageDigest.isEqual(
                    expected.toByteArray(StandardCharsets.UTF_8),
                    gotTok.toByteArray(StandardCharsets.UTF_8),
                )
            ) {
                return
            }
            val req = envelope.optJSONObject("req") ?: return
            val resp = processRequest(req)
            val writer = BufferedWriter(OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8))
            writer.write(resp.toString())
            writer.write('\n'.code)
            writer.flush()
        } catch (_: Throwable) {
        } finally {
            try { client.close() } catch (_: Throwable) {}
        }
    }

    // ---------------- 分身侧请求与 4 层 Activity/视图解析 ----------------

    @Suppress("UNCHECKED_CAST")
    private fun findActivityFromActivityThread(): Activity? {
        return try {
            val atCls = Class.forName("android.app.ActivityThread")
            var at = try {
                atCls.getMethod("currentActivityThread").invoke(null)
            } catch (_: Throwable) {
                null
            }
            if (at == null) {
                at = runCatching {
                    atCls.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.get(null)
                }.getOrNull()
            }
            if (at == null) return null
            val f = atCls.getDeclaredField("mActivities").apply { isAccessible = true }
            val map = f.get(at) as? Map<*, *> ?: return null
            var bestUnpaused: Activity? = null
            var bestUnstopped: Activity? = null
            var bestAny: Activity? = null
            for (rec in map.values) {
                if (rec == null) continue
                val cls = rec.javaClass
                val act = try {
                    cls.getDeclaredField("activity").apply { isAccessible = true }.get(rec) as? Activity
                } catch (_: Throwable) {
                    null
                } ?: continue
                if (act.isFinishing || act.isDestroyed) continue
                val paused = try {
                    cls.getDeclaredField("paused").apply { isAccessible = true }.getBoolean(rec)
                } catch (_: Throwable) {
                    false
                }
                val stopped = try {
                    cls.getDeclaredField("stopped").apply { isAccessible = true }.getBoolean(rec)
                } catch (_: Throwable) {
                    false
                }
                bestAny = act
                if (!stopped) bestUnstopped = act
                if (!paused) bestUnpaused = act
            }
            bestUnpaused ?: bestUnstopped ?: bestAny
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveActiveActivity(): Activity? {
        // 1. 最近处于 Resumed 且未销毁的 Activity
        resumedActivity?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }?.let { return it }

        // 2. 仍存活的 liveActivities（含仅被浮窗或对话框短暂停顿的 Activity）
        val live = synchronized(activityLock) {
            val candidates = ArrayList<Activity>()
            val it = liveActivities.iterator()
            while (it.hasNext()) {
                val a = it.next().get()
                if (a == null || a.isDestroyed) {
                    it.remove()
                } else if (!a.isFinishing) {
                    candidates += a
                }
            }
            candidates
        }
        if (live.isNotEmpty()) {
            val picked = runOnMainSync {
                val focused = live.asReversed().firstOrNull { a ->
                    try { a.window?.decorView?.hasWindowFocus() == true } catch (_: Throwable) { false }
                }
                focused ?: live.asReversed().firstOrNull { a ->
                    try { a.window?.decorView?.isShown == true } catch (_: Throwable) { false }
                }
            }
            if (picked != null) return picked
            return live.last()
        }

        // 3. 兜底反射读取 ActivityThread.mActivities（即使加固壳替换了 Instrumentation）
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            findActivityFromActivityThread()
        } else {
            runOnMainSync { findActivityFromActivityThread() }
        }
    }

    private fun processRequest(req: JSONObject): JSONObject {
        val op = req.optString("op")
        val act = resolveActiveActivity()
        val pkg = currentGuestPkg()
        val userId = currentGuestUserId()

        if (op == "ping") {
            val hasRoot = act != null || (runOnMainSync { collectVisibleRoots(null).isNotEmpty() } == true)
            return JSONObject()
                .put("ok", true)
                .put("pkg", pkg)
                .put("userId", userId)
                .put("hasActivity", hasRoot)
                .put("activity", act?.javaClass?.name ?: "")
        }
        return when (op) {
            "fill" -> performCredentialFill(act, req.optString("user"), req.optString("pass"))
            "fill_otp" -> performOtpFill(act, req.optString("code"))
            "dump_ui" -> performDumpUi(act, pkg, userId)
            "click" -> performClick(
                act,
                req.optString("text"),
                req.optString("viewId"),
                req.optInt("index", -1),
                req.optBoolean("preferTap", false),
                req.optBoolean("yieldUserTouch", false),
            )
            "swipe" -> performSwipe(
                act,
                req.optDouble("startX", 0.5).toFloat(),
                req.optDouble("startY", 0.72).toFloat(),
                req.optDouble("endX", 0.5).toFloat(),
                req.optDouble("endY", 0.28).toFloat(),
                req.optLong("durationMs", 220L),
            )
            "type" -> performType(act, req.optString("text"), req.optString("target"))
            "back" -> {
                if (act == null) JSONObject().put("ok", false).put("via", "none").put("reason", "no_activity")
                else performBack(act)
            }
            else -> JSONObject().put("ok", false).put("via", "none").put("reason", "unknown_op")
        }
    }

    private fun performDumpUi(act: Activity?, pkg: String, userId: Int): JSONObject {
        val scan = runOnMainSync {
            val roots = collectVisibleRoots(act)
            if (act == null && roots.isEmpty()) return@runOnMainSync null
            val nodes = collectViewPairs(roots).map { it.first }
            nodes
        } ?: return JSONObject().put("ok", false).put("via", "none").put("reason", "no_activity")

        val arr = JSONArray()
        for (n in scan) {
            arr.put(
                JSONObject()
                    .put("index", n.index)
                    .put("className", n.className)
                    .put("text", n.text)
                    .put("desc", n.contentDesc)
                    .put("hint", n.hint)
                    .put("viewId", n.viewId)
                    .put("clickable", n.clickable)
                    .put("editable", n.editable)
                    .put("checkable", n.checkable)
                    .put("checked", n.checked)
                    .put("bounds", JSONArray(listOf(n.left, n.top, n.right, n.bottom))),
            )
        }
        val (touching, msSinceTouch, msSinceMove) = currentTouchElapsed()
        return JSONObject()
            .put("ok", true)
            .put("pkg", pkg)
            .put("userId", userId)
            .put("activity", act?.javaClass?.name ?: "window")
            .put("userTouching", touching)
            .put("msSinceUserTouch", msSinceTouch)
            .put("msSinceUserMove", msSinceMove)
            .put("nodes", arr)
    }

    private fun dispatchSyntheticTap(root: View, cx: Float, cy: Float): Boolean {
        if (!root.isAttachedToWindow || root.width < 4 || root.height < 4) return false
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        val localX = cx - loc[0]
        val localY = cy - loc[1]
        if (localX < 0f || localY < 0f || localX > root.width || localY > root.height) {
            return false
        }
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, localX, localY, 0)
        val up = MotionEvent.obtain(downTime, downTime + 24L, MotionEvent.ACTION_UP, localX, localY, 0)
        ourSyntheticTouchActive = true
        return try {
            val downHandled = root.dispatchTouchEvent(down)
            val upHandled = root.dispatchTouchEvent(up)
            downHandled || upHandled
        } catch (_: Throwable) {
            false
        } finally {
            ourSyntheticTouchActive = false
            down.recycle()
            up.recycle()
        }
    }

    private fun performClick(
        act: Activity?,
        queryText: String,
        queryId: String,
        nodeIndex: Int = -1,
        preferTap: Boolean = false,
        yieldUserTouch: Boolean = false,
    ): JSONObject {
        if (queryText.isBlank() && queryId.isBlank() && nodeIndex < 0) {
            return JSONObject().put("ok", false).put("reason", "empty_query")
        }
        if (yieldUserTouch) {
            val (touching, msTouch, msMove) = currentTouchElapsed()
            if (HostAutoMacroPolicy.shouldYieldToRecentUserTouch(touching, msTouch, msMove, 550L, 650L)) {
                return JSONObject().put("ok", false).put("reason", "user_touching")
            }
        }
        val state = runOnMainSync {
            val roots = collectVisibleRoots(act)
            if (act == null && roots.isEmpty()) return@runOnMainSync Pair(false, null as CloneViewActionPolicy.UiNode?)
            val viewPairs = collectViewPairs(roots)
            val nodes = viewPairs.map { it.first }
            val targetIdx = if (queryText.isNotBlank() || queryId.isNotBlank()) {
                CloneViewActionPolicy.findBestClickTarget(nodes, queryText, queryId)
            } else {
                nodeIndex
            }
            if (targetIdx < 0) return@runOnMainSync Pair(true, null)
            val pair = viewPairs.firstOrNull { it.first.index == targetIdx } ?: return@runOnMainSync Pair(true, null)
            val hitNode = pair.first
            val (screenW, screenH) = resolveScreenSize(act, roots.firstOrNull())
            val w = hitNode.right - hitNode.left
            val h = hitNode.bottom - hitNode.top
            val cx = (hitNode.left + hitNode.right) * 0.5f
            val cy = (hitNode.top + hitNode.bottom) * 0.5f
            val hasTapBounds = w > 4 && h > 4 && cx >= 0f && cy >= 0f && cx < screenW && cy < screenH

            var rootForTap: View? = null
            if (hasTapBounds) {
                var v: View? = pair.second
                var topAncestor: View = pair.second
                while (v != null) {
                    topAncestor = v
                    v = v.parent as? View
                }
                rootForTap = roots.firstOrNull { it === topAncestor } ?: roots.firstOrNull()
            }

            if (preferTap && rootForTap != null && hasTapBounds) {
                if (dispatchSyntheticTap(rootForTap, cx, cy)) {
                    return@runOnMainSync Pair(true, hitNode)
                }
            }

            var clickView: View? = pair.second
            var hops = 0
            while (clickView != null && !clickView.isClickable && hops < 4) {
                val p = clickView.parent
                clickView = p as? View
                hops++
            }
            val actual = clickView ?: pair.second
            val clicked = actual.performClick()
            if (clicked) {
                return@runOnMainSync Pair(true, hitNode)
            }
            if (!preferTap && rootForTap != null && hasTapBounds && dispatchSyntheticTap(rootForTap, cx, cy)) {
                return@runOnMainSync Pair(true, hitNode)
            }
            Pair(true, null)
        } ?: return JSONObject().put("ok", false).put("reason", "main_timeout")

        if (!state.first) {
            return JSONObject().put("ok", false).put("via", "none").put("reason", "no_activity")
        }
        val hit = state.second ?: return JSONObject().put("ok", false).put("reason", "not_found")
        return JSONObject()
            .put("ok", true)
            .put("matchedIndex", hit.index)
            .put("matchedText", hit.text.ifEmpty { hit.contentDesc })
    }

    private fun performType(act: Activity?, text: String, target: String): JSONObject {
        val res = runOnMainSync {
            val roots = collectVisibleRoots(act)
            if (act == null && roots.isEmpty()) return@runOnMainSync "no_activity"
            val edits = ArrayList<EditText>()
            val webViews = ArrayList<WeakReference<View>>()
            val providers = ArrayList<WeakReference<View>>()
            for (root in roots) {
                collectViews(root, edits, webViews, providers, 0, intArrayOf(0))
            }
            val visible = edits.filter { et ->
                et.isShown && et.visibility == View.VISIBLE && et.isEnabled &&
                    (et.isFocusable || et.isFocusableInTouchMode) &&
                    et.inputType != InputType.TYPE_NULL &&
                    (et.keyListener != null || isInputTypePassword(et))
            }
            if (visible.isEmpty()) return@runOnMainSync "no_edittext"
            val q = target.trim().lowercase()
            val chosen = if (q.isNotEmpty()) {
                visible.firstOrNull { et ->
                    buildFieldMeta(et).lowercase().contains(q) || et.text?.toString()?.lowercase()?.contains(q) == true
                }
            } else {
                visible.firstOrNull { it.isFocused } ?: visible.firstOrNull()
            } ?: visible.first()
            if (writeEditText(chosen, text)) "typed" else "write_failed"
        } ?: "main_timeout"
        val ok = res == "typed"
        return JSONObject().put("ok", ok).put("reason", res)
    }

    private fun performBack(act: Activity): JSONObject {
        val posted = runOnMainSync {
            @Suppress("DEPRECATION")
            act.onBackPressed()
            true
        } == true
        return JSONObject().put("ok", posted)
    }

    private fun performSwipe(
        act: Activity?,
        startXRatio: Float,
        startYRatio: Float,
        endXRatio: Float,
        endYRatio: Float,
        durationMs: Long,
    ): JSONObject {
        val (touching, msTouch, msMove) = currentTouchElapsed()
        if (HostAutoMacroPolicy.shouldYieldToRecentUserTouch(touching, msTouch, msMove, 550L, 650L)) {
            return JSONObject().put("ok", false).put("reason", "user_touching")
        }
        val dur = durationMs.coerceIn(80L, 1200L)
        val swipeStartUptime = SystemClock.uptimeMillis()
        val res = runOnMainSync {
            val (reTouch, reMsTouch, reMsMove) = currentTouchElapsed()
            if (HostAutoMacroPolicy.shouldYieldToRecentUserTouch(reTouch, reMsTouch, reMsMove, 550L, 650L)) {
                return@runOnMainSync JSONObject().put("ok", false).put("reason", "user_touching")
            }
            val root = collectVisibleRoots(act).firstOrNull() ?: try {
                act?.window?.decorView
            } catch (_: Throwable) {
                null
            }
            if (root == null || root.width < 16 || root.height < 16) {
                return@runOnMainSync null
            }
            val w = root.width.toFloat()
            val h = root.height.toFloat()
            val sx = w * startXRatio.coerceIn(0.05f, 0.95f)
            val sy = h * startYRatio.coerceIn(0.05f, 0.95f)
            val ex = w * endXRatio.coerceIn(0.05f, 0.95f)
            val ey = h * endYRatio.coerceIn(0.05f, 0.95f)
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, sx, sy, 0)
            ourSyntheticTouchActive = true
            try {
                root.dispatchTouchEvent(down)
            } finally {
                ourSyntheticTouchActive = false
                down.recycle()
            }
            val ref = WeakReference(root)
            val steps = 8
            for (step in 1..steps) {
                val frac = step.toFloat() / steps.toFloat()
                val delay = (dur * frac).toLong().coerceAtLeast(step * 12L)
                val px = sx + (ex - sx) * frac
                val py = sy + (ey - sy) * frac
                mainHandler.postDelayed({
                    if (userTouchActive || lastUserTouchAtMs > swipeStartUptime) {
                        return@postDelayed
                    }
                    val target = ref.get() ?: return@postDelayed
                    if (!target.isAttachedToWindow) return@postDelayed
                    ourSyntheticTouchActive = true
                    try {
                        val move = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, px, py, 0)
                        try {
                            target.dispatchTouchEvent(move)
                        } finally {
                            move.recycle()
                        }
                        if (step == steps) {
                            val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, ex, ey, 0)
                            try {
                                target.dispatchTouchEvent(up)
                            } finally {
                                up.recycle()
                            }
                        }
                    } finally {
                        ourSyntheticTouchActive = false
                    }
                }, delay)
            }
            JSONObject()
                .put("ok", true)
                .put("via", "root_touch")
                .put("steps", steps)
        }
        return res ?: JSONObject().put("ok", false).put("reason", "no_root")
    }

    private fun looksLikeUsefulCloneViewId(viewId: String): Boolean {
        if (viewId.isEmpty()) return false
        val lower = viewId.lowercase()
        return lower.contains("close") ||
            lower.contains("skip") ||
            lower.contains("dismiss") ||
            lower.contains("ad_") ||
            lower.contains("_ad") ||
            lower.contains("tt_") ||
            lower.contains("splash") ||
            lower.contains("agree") ||
            lower.contains("login") ||
            lower.contains("btn") ||
            lower.contains("live") ||
            lower.contains("icon") ||
            lower.contains("iv_")
    }

    private fun collectViewPairs(roots: List<View>): List<Pair<CloneViewActionPolicy.UiNode, View>> {
        val out = ArrayList<Pair<CloneViewActionPolicy.UiNode, View>>(96)
        if (roots.isEmpty()) return out
        val (screenW, screenH) = resolveScreenSize(null, roots.firstOrNull())
        val seenViews = Collections.newSetFromMap(IdentityHashMap<View, Boolean>())
        val queue = ArrayDeque<Pair<View, Int>>(64)
        for (r in roots) {
            queue.addLast(r to 0)
        }
        val maxNodesOut = 420
        val maxVisitedViews = 1600
        var visitedCount = 0
        val loc = IntArray(2)
        while (!queue.isEmpty()) {
            if (visitedCount >= maxVisitedViews || out.size >= maxNodesOut) break
            val (v, depth) = queue.removeFirst()
            if (depth > MAX_DEPTH) continue
            if (v.visibility != View.VISIBLE || !v.isShown || v.alpha <= 0.01f) continue
            if (!seenViews.add(v)) continue
            visitedCount++

            v.getLocationOnScreen(loc)
            val left = loc[0]
            val top = loc[1]
            val right = left + v.width
            val bottom = top + v.height
            if (depth > 0 && right > left && bottom > top &&
                (right <= 0 || left >= screenW || bottom <= 0 || top >= screenH)
            ) {
                continue
            }

            val tv = v as? TextView
            val text = CloneViewActionPolicy.truncate(tv?.text?.toString(), CloneViewActionPolicy.MAX_TEXT_LEN)
            val hint = CloneViewActionPolicy.truncate(tv?.hint?.toString(), CloneViewActionPolicy.MAX_TEXT_LEN)
            val desc = CloneViewActionPolicy.truncate(v.contentDescription?.toString(), CloneViewActionPolicy.MAX_TEXT_LEN)
            val viewId = try {
                if (v.id != View.NO_ID) v.resources.getResourceName(v.id) else ""
            } catch (_: Throwable) {
                ""
            }
            val clickable = v.isClickable
            val editable = v is EditText && v.isEnabled
            val checkable = v is android.widget.Checkable
            val checked = (v as? android.widget.Checkable)?.isChecked == true

            if ((text.isNotEmpty() ||
                    desc.isNotEmpty() ||
                    hint.isNotEmpty() ||
                    clickable ||
                    editable ||
                    checkable ||
                    looksLikeUsefulCloneViewId(viewId)) &&
                HostAutoMacroPolicy.isSubstantiallyOnScreen(left, top, right, bottom, screenW, screenH)
            ) {
                val idx = out.size
                out += CloneViewActionPolicy.UiNode(
                    idx,
                    v.javaClass.simpleName,
                    text,
                    desc,
                    hint,
                    viewId,
                    clickable,
                    editable,
                    checkable,
                    checked,
                    left,
                    top,
                    right,
                    bottom,
                ) to v
            }

            if (v is ViewGroup && visitedCount + queue.size < maxVisitedViews * 2 && out.size < maxNodesOut) {
                for (i in 0 until v.childCount) {
                    if (visitedCount + queue.size >= maxVisitedViews * 2) break
                    val child = v.getChildAt(i) ?: continue
                    queue.addLast(child to (depth + 1))
                }
            }
        }
        return out
    }

    private data class NativeScanResult(
        val noActivity: Boolean,
        val actName: String,
        val rootCount: Int,
        val editCount: Int,
        val filled: Boolean,
        val filledUser: Boolean,
        val filledPass: Boolean,
        val webViews: List<WeakReference<View>>,
        val providerViews: List<WeakReference<View>>,
    )

    private fun performCredentialFill(act: Activity?, user: String, pass: String): JSONObject {
        if (user.isEmpty() && pass.isEmpty()) {
            return JSONObject().put("ok", false).put("via", "none").put("reason", "empty_cred")
        }
        val actSimple = act?.javaClass?.simpleName ?: ""
        val scan = runOnMainSync {
            val roots = collectVisibleRoots(act)
            if (act == null && roots.isEmpty()) {
                return@runOnMainSync NativeScanResult(
                    true, "", 0, 0, false, false, false, emptyList(), emptyList(),
                )
            }
            val edits = ArrayList<EditText>()
            val webViews = ArrayList<WeakReference<View>>()
            val providerViews = ArrayList<WeakReference<View>>()
            for (root in roots) {
                collectViews(root, edits, webViews, providerViews, 0, intArrayOf(0))
            }
            val infos = edits.mapIndexed { idx, et -> toFieldInfo(idx, et) }
            val plan = CloneViewFillPolicy.planCredentialFill(infos, user.isNotEmpty(), pass.isNotEmpty())
            var uOk = false
            var pOk = false
            if (plan.userIndex in edits.indices && user.isNotEmpty()) {
                uOk = writeEditText(edits[plan.userIndex], user)
            }
            if (plan.passIndex in edits.indices && pass.isNotEmpty()) {
                pOk = writeEditText(edits[plan.passIndex], pass)
            }
            NativeScanResult(
                false, actSimple, roots.size, edits.size, uOk || pOk, uOk, pOk, webViews, providerViews,
            )
        } ?: return JSONObject().put("ok", false).put("via", "none").put("reason", "main_timeout")

        if (scan.noActivity) {
            return JSONObject()
                .put("ok", false)
                .put("via", "none")
                .put("reason", "no_activity")
        }
        if (scan.filled) {
            return JSONObject()
                .put("ok", true)
                .put("via", "native")
                .put("act", scan.actName)
                .put("roots", scan.rootCount)
                .put("edits", scan.editCount)
                .put("wvs", scan.webViews.size)
                .put("vnodes", 0)
                .put("filledUser", scan.filledUser)
                .put("filledPass", scan.filledPass)
        }
        for (ref in scan.webViews) {
            val wv = ref.get() ?: continue
            if (fillWebViewCredentials(wv, user, pass)) {
                return JSONObject()
                    .put("ok", true)
                    .put("via", "webview")
                    .put("act", scan.actName)
                    .put("roots", scan.rootCount)
                    .put("edits", scan.editCount)
                    .put("wvs", scan.webViews.size)
                    .put("vnodes", 0)
            }
        }
        var totalVnodes = 0
        for (ref in scan.providerViews) {
            val host = ref.get() ?: continue
            val (ok, vCount) = fillVirtualCredentials(host, user, pass)
            totalVnodes += vCount
            if (ok) {
                return JSONObject()
                    .put("ok", true)
                    .put("via", "a11y_provider")
                    .put("act", scan.actName)
                    .put("roots", scan.rootCount)
                    .put("edits", scan.editCount)
                    .put("wvs", scan.webViews.size)
                    .put("vnodes", totalVnodes)
            }
        }
        return JSONObject()
            .put("ok", false)
            .put("via", "none")
            .put("reason", "no_field")
            .put("act", scan.actName)
            .put("roots", scan.rootCount)
            .put("edits", scan.editCount)
            .put("wvs", scan.webViews.size)
            .put("vnodes", totalVnodes)
    }

    private fun performOtpFill(act: Activity?, code: String): JSONObject {
        if (code.isEmpty()) return JSONObject().put("ok", false).put("via", "none").put("reason", "empty_code")
        val actSimple = act?.javaClass?.simpleName ?: ""
        val scan = runOnMainSync {
            val roots = collectVisibleRoots(act)
            if (act == null && roots.isEmpty()) {
                return@runOnMainSync NativeScanResult(
                    true, "", 0, 0, false, false, false, emptyList(), emptyList(),
                )
            }
            val edits = ArrayList<EditText>()
            val webViews = ArrayList<WeakReference<View>>()
            val providerViews = ArrayList<WeakReference<View>>()
            for (root in roots) {
                collectViews(root, edits, webViews, providerViews, 0, intArrayOf(0))
            }
            val infos = edits.mapIndexed { idx, et -> toFieldInfo(idx, et) }
            val plan = CloneViewFillPolicy.planOtpFill(infos, code)
            var ok = false
            if (plan.any()) {
                if (plan.splitPerBox) {
                    var count = 0
                    val boxRefs = ArrayList<Pair<WeakReference<EditText>, String>>(plan.indices.size)
                    for (pos in plan.indices.indices) {
                        val idx = plan.indices[pos]
                        if (idx in edits.indices && pos < code.length) {
                            val digit = code[pos].toString()
                            val et = edits[idx]
                            boxRefs += WeakReference(et) to digit
                            if (writeEditText(et, digit)) count++
                        }
                    }
                    // 复查一轮：部分分格验证码控件的 TextWatcher 会在聚焦下一个格时清空前一格或吞字符
                    for ((ref, digit) in boxRefs) {
                        val et = ref.get() ?: continue
                        val cur = et.text?.toString().orEmpty()
                        if (cur != digit && writeEditText(et, digit)) count++
                    }
                    if (boxRefs.isNotEmpty()) {
                        val actRef = WeakReference(act)
                        mainHandler.postDelayed({
                            val hostAct = actRef.get()
                            if (hostAct != null && (hostAct.isFinishing || hostAct.isDestroyed)) return@postDelayed
                            val anyMatched = boxRefs.any { (ref, digit) ->
                                val et = ref.get()
                                et != null && et.isAttachedToWindow && et.text?.toString() == digit
                            }
                            if (!anyMatched) return@postDelayed
                            for ((ref, digit) in boxRefs) {
                                val et = ref.get() ?: continue
                                if (et.isAttachedToWindow && et.text?.toString().orEmpty() != digit) {
                                    writeEditText(et, digit)
                                }
                            }
                        }, 60L)
                    }
                    ok = count > 0
                } else {
                    val idx = plan.indices[0]
                    if (idx in edits.indices) {
                        ok = writeEditText(edits[idx], code)
                    }
                }
            }
            NativeScanResult(
                false, actSimple, roots.size, edits.size, ok, false, false, webViews, providerViews,
            )
        } ?: return JSONObject().put("ok", false).put("via", "none").put("reason", "main_timeout")

        if (scan.noActivity) {
            return JSONObject().put("ok", false).put("via", "none").put("reason", "no_activity")
        }
        if (scan.filled) {
            return JSONObject()
                .put("ok", true)
                .put("via", "native")
                .put("act", scan.actName)
                .put("roots", scan.rootCount)
                .put("edits", scan.editCount)
                .put("wvs", scan.webViews.size)
                .put("vnodes", 0)
        }
        for (ref in scan.webViews) {
            val wv = ref.get() ?: continue
            if (fillWebViewOtp(wv, code)) {
                return JSONObject()
                    .put("ok", true)
                    .put("via", "webview")
                    .put("act", scan.actName)
                    .put("roots", scan.rootCount)
                    .put("edits", scan.editCount)
                    .put("wvs", scan.webViews.size)
                    .put("vnodes", 0)
            }
        }
        var totalVnodes = 0
        for (ref in scan.providerViews) {
            val host = ref.get() ?: continue
            val (ok, vCount) = fillVirtualOtp(host, code)
            totalVnodes += vCount
            if (ok) {
                return JSONObject()
                    .put("ok", true)
                    .put("via", "a11y_provider")
                    .put("act", scan.actName)
                    .put("roots", scan.rootCount)
                    .put("edits", scan.editCount)
                    .put("wvs", scan.webViews.size)
                    .put("vnodes", totalVnodes)
            }
        }
        return JSONObject()
            .put("ok", false)
            .put("via", "none")
            .put("reason", "no_field")
            .put("act", scan.actName)
            .put("roots", scan.rootCount)
            .put("edits", scan.editCount)
            .put("wvs", scan.webViews.size)
            .put("vnodes", totalVnodes)
    }

    private fun <T> runOnMainSync(block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return try { block() } catch (_: Throwable) { null }
        }
        val box = arrayOfNulls<Any?>(1)
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                box[0] = block()
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        }
        return try {
            if (!latch.await(1500, TimeUnit.MILLISECONDS)) null
            else @Suppress("UNCHECKED_CAST") (box[0] as? T)
        } catch (_: Throwable) {
            null
        }
    }

    private fun collectVisibleRoots(act: Activity?): List<View> {
        val out = ArrayList<View>(2)
        var (screenW, screenH) = resolveScreenSize(act)
        try {
            val wmgCls = Class.forName("android.view.WindowManagerGlobal")
            val wmg = wmgCls.getMethod("getInstance").invoke(null)
            val f = wmgCls.getDeclaredField("mViews").apply { isAccessible = true }
            val raw = f.get(wmg)
            val list: List<*> = when (raw) {
                is List<*> -> raw
                is Array<*> -> raw.toList()
                else -> emptyList<Any?>()
            }
            val loc = IntArray(2)
            for (i in list.indices.reversed()) {
                val v = list[i] as? View ?: continue
                if (v.visibility != View.VISIBLE || !v.isAttachedToWindow || v.alpha <= 0.01f) continue
                if (out.isEmpty()) {
                    val resolved = resolveScreenSize(act, v)
                    screenW = resolved.first
                    screenH = resolved.second
                }
                out += v
                v.getLocationOnScreen(loc)
                if (HostAutoMacroPolicy.isWindowFullScreen(
                        loc[0],
                        loc[1],
                        loc[0] + v.width,
                        loc[1] + v.height,
                        screenW,
                        screenH,
                    )
                ) {
                    break
                }
                if (out.size >= 2) {
                    break
                }
            }
        } catch (_: Throwable) {
        }
        if (out.isEmpty()) {
            val decor = try { act?.window?.decorView } catch (_: Throwable) { null }
            if (decor != null && decor.visibility == View.VISIBLE && decor.alpha > 0.01f) {
                out += decor
            }
        }
        return out
    }

    private fun findEvaluateJsMethod(cls: Class<*>): Method? {
        val cached = evalJsCache[cls]
        if (cached != null) return cached.method
        val found = try {
            cls.methods.firstOrNull { m ->
                m.name == "evaluateJavascript" &&
                    m.parameterTypes.size == 2 &&
                    m.parameterTypes[0] == String::class.java &&
                    m.parameterTypes[1].isInterface
            }
        } catch (_: Throwable) {
            null
        }
        evalJsCache[cls] = OptionalMethod(found)
        return found
    }

    private fun isAnyWebView(v: View): Boolean =
        v is WebView || findEvaluateJsMethod(v.javaClass) != null

    private fun collectViews(
        v: View,
        edits: MutableList<EditText>,
        webViews: MutableList<WeakReference<View>>,
        providerViews: MutableList<WeakReference<View>>,
        depth: Int,
        counter: IntArray,
    ) {
        if (depth > MAX_DEPTH || counter[0] >= MAX_NODES) return
        if (v.visibility != View.VISIBLE) return
        counter[0]++
        when {
            v is EditText -> {
                if (edits.none { it === v }) edits += v
            }
            isAnyWebView(v) -> {
                if (v.isShown && webViews.none { it.get() === v }) {
                    webViews += WeakReference(v)
                }
            }
            else -> {
                val hasProvider = try { v.accessibilityNodeProvider != null } catch (_: Throwable) { false }
                if (hasProvider && v.isShown && providerViews.none { it.get() === v }) {
                    providerViews += WeakReference(v)
                }
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (counter[0] >= MAX_NODES) break
                collectViews(v.getChildAt(i), edits, webViews, providerViews, depth + 1, counter)
            }
        }
    }

    private fun toFieldInfo(index: Int, et: EditText): CloneViewFillPolicy.FieldInfo {
        val visible = et.isShown && et.visibility == View.VISIBLE
        val inputTypePwd = isInputTypePassword(et)
        val editable = et.isEnabled &&
            (et.isFocusable || et.isFocusableInTouchMode) &&
            et.inputType != InputType.TYPE_NULL &&
            (et.keyListener != null || inputTypePwd)
        val meta = buildFieldMeta(et)
        val numeric = isNumericInputType(et.inputType)
        val maxLen = extractMaxLength(et)
        val isOtp = CloneViewFillPolicy.looksLikeOtp(meta, numeric, maxLen)
        val isPwd = CloneViewFillPolicy.looksLikePassword(meta, inputTypePwd)
        val isUser = CloneViewFillPolicy.looksLikeUser(meta)
        return CloneViewFillPolicy.FieldInfo(
            index,
            isPwd,
            isOtp,
            isUser,
            et.isFocused,
            editable,
            visible,
            numeric,
            maxLen,
            meta,
        )
    }

    private fun readParentHint(v: View): String? {
        val cls = v.javaClass
        val opt = getHintCache[cls] ?: run {
            val m = try {
                cls.getMethod("getHint")
            } catch (_: Throwable) {
                null
            }
            OptionalMethod(m).also { getHintCache[cls] = it }
        }
        val method = opt.method ?: return null
        return try {
            method.invoke(v)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildFieldMeta(et: EditText): String {
        val parts = ArrayList<String>(6)
        try {
            if (et.id != View.NO_ID) {
                parts += et.resources.getResourceEntryName(et.id)
            }
        } catch (_: Throwable) {
        }
        val ownHint = et.hint?.toString()?.takeIf { it.isNotBlank() }
        if (ownHint != null) parts += ownHint
        et.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { parts += it }
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                et.autofillHints?.forEach { if (!it.isNullOrBlank()) parts += it }
            } catch (_: Throwable) {
            }
        }
        // Material TextInputLayout wraps TextInputEditText and holds the floating hint on parent/grandparent.
        var p = et.parent
        var hops = 0
        while (p is View && hops < 2) {
            readParentHint(p)?.let { h ->
                if (!parts.contains(h)) parts += h
            }
            p = p.parent
            hops++
        }
        // Fallback: check closest preceding short TextView label inside same container if hint is still empty.
        if (ownHint == null) {
            val container = et.parent as? ViewGroup
            if (container != null) {
                val myIdx = container.indexOfChild(et)
                for (i in myIdx - 1 downTo 0) {
                    val child = container.getChildAt(i)
                    if (child is EditText) break
                    if (child is TextView) {
                        val txt = child.text?.toString()?.trim().orEmpty()
                        if (txt.isNotEmpty() && txt.length <= 24) {
                            parts += txt
                            break
                        }
                    }
                }
            }
        }
        return parts.joinToString(" ")
    }

    private fun isInputTypePassword(et: EditText): Boolean {
        if (et.transformationMethod is PasswordTransformationMethod) return true
        val cls = et.inputType and InputType.TYPE_MASK_CLASS
        val variation = et.inputType and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        }
        if (cls == InputType.TYPE_CLASS_NUMBER) {
            return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        return false
    }

    private fun isNumericInputType(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        return cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
    }

    private fun extractMaxLength(et: EditText): Int {
        return try {
            val filters = et.filters ?: return -1
            for (f in filters) {
                if (f is InputFilter.LengthFilter) return f.max
            }
            -1
        } catch (_: Throwable) {
            -1
        }
    }

    private fun writeEditText(et: EditText, value: String): Boolean {
        return try {
            if (!et.isEnabled) return false
            val current = et.text?.toString().orEmpty()
            if (current == value) return true
            et.requestFocus()
            et.setText(value)
            try {
                et.setSelection(et.text?.length ?: 0)
            } catch (_: Throwable) {
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    // ---------------- In-process Compose / Flutter AccessibilityNodeProvider ----------------

    private data class VirtualEditable(
        val virtualId: Int,
        val info: CloneViewFillPolicy.FieldInfo,
        val currentText: String,
    )

    private val getChildIdMethod: Method? by lazy {
        try {
            AccessibilityNodeInfo::class.java.getDeclaredMethod("getChildId", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
        } catch (_: Throwable) {
            null
        }
    }

    private val getVirtualDescendantIdMethod: Method? by lazy {
        try {
            AccessibilityNodeInfo::class.java.getDeclaredMethod("getVirtualDescendantId", Long::class.javaPrimitiveType)
                .apply { isAccessible = true }
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun safeRecycle(node: AccessibilityNodeInfo?) {
        if (node != null) {
            try { node.recycle() } catch (_: Throwable) {}
        }
    }

    private fun collectVirtualEditables(provider: AccessibilityNodeProvider): List<VirtualEditable> {
        val out = ArrayList<VirtualEditable>()
        val childMethod = getChildIdMethod ?: return out
        val vidMethod = getVirtualDescendantIdMethod
        val visited = HashSet<Int>()
        val nodeCounter = intArrayOf(0)

        fun extractVirtualId(packed: Long): Int {
            return try {
                (vidMethod?.invoke(null, packed) as? Number)?.toInt()
            } catch (_: Throwable) {
                null
            } ?: (packed ushr 32).toInt()
        }

        fun walk(virtualId: Int, depth: Int) {
            if (depth > MAX_VIRTUAL_DEPTH || nodeCounter[0] >= MAX_VIRTUAL_NODES) return
            if (!visited.add(virtualId)) return
            val node = try {
                provider.createAccessibilityNodeInfo(virtualId)
            } catch (_: Throwable) {
                null
            } ?: return
            nodeCounter[0]++
            val childIds = ArrayList<Int>()
            try {
                val hasBounds = try {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    !r.isEmpty
                } catch (_: Throwable) {
                    false
                }
                if (depth > 0 &&
                    virtualId != AccessibilityNodeProvider.HOST_VIEW_ID &&
                    node.isEditable &&
                    node.isEnabled &&
                    (node.isVisibleToUser || hasBounds)
                ) {
                    val hintParts = ArrayList<String>(4)
                    if (Build.VERSION.SDK_INT >= 26) {
                        node.hintText?.toString()?.takeIf { it.isNotBlank() }?.let { hintParts += it }
                    }
                    node.text?.toString()?.takeIf { it.isNotBlank() }?.let { hintParts += it }
                    node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { hintParts += it }
                    node.viewIdResourceName?.takeIf { it.isNotBlank() }?.let { hintParts += it }
                    val meta = hintParts.joinToString(" ")
                    val maxLen = node.maxTextLength
                    val numeric = (node.inputType and InputType.TYPE_MASK_CLASS).let { cls ->
                        cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
                    }
                    val isOtp = CloneViewFillPolicy.looksLikeOtp(meta, numeric, maxLen)
                    val isPwd = node.isPassword || CloneViewFillPolicy.looksLikePassword(meta, false)
                    val isUser = CloneViewFillPolicy.looksLikeUser(meta)
                    val idx = out.size
                    val info = CloneViewFillPolicy.FieldInfo(
                        idx, isPwd, isOtp, isUser, node.isFocused, true, true, numeric, maxLen, meta,
                    )
                    out += VirtualEditable(virtualId, info, node.text?.toString().orEmpty())
                }
                val cc = node.childCount
                for (i in 0 until cc) {
                    if (nodeCounter[0] + childIds.size >= MAX_VIRTUAL_NODES) break
                    val packed = (childMethod.invoke(node, i) as? Number)?.toLong() ?: continue
                    val cid = extractVirtualId(packed)
                    if (cid != AccessibilityNodeProvider.HOST_VIEW_ID) {
                        childIds += cid
                    }
                }
            } catch (_: Throwable) {
            } finally {
                safeRecycle(node)
            }
            for (cid in childIds) {
                walk(cid, depth + 1)
            }
        }

        walk(AccessibilityNodeProvider.HOST_VIEW_ID, 0)
        return out
    }

    private fun writeVirtualEditable(provider: AccessibilityNodeProvider, target: VirtualEditable, value: String): Boolean {
        if (target.currentText == value) return true
        return try {
            try { provider.performAction(target.virtualId, AccessibilityNodeInfo.ACTION_FOCUS, null) } catch (_: Throwable) {}
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }
            provider.performAction(target.virtualId, AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Throwable) {
            false
        }
    }

    private fun fillVirtualCredentials(hostView: View, user: String, pass: String): Pair<Boolean, Int> {
        return runOnMainSync {
            val provider = hostView.accessibilityNodeProvider ?: return@runOnMainSync false to 0
            val fields = collectVirtualEditables(provider)
            if (fields.isEmpty()) return@runOnMainSync false to 0
            val plan = CloneViewFillPolicy.planCredentialFill(
                fields.map { it.info },
                user.isNotEmpty(),
                pass.isNotEmpty(),
            )
            var ok = false
            if (plan.userIndex in fields.indices && user.isNotEmpty()) {
                ok = writeVirtualEditable(provider, fields[plan.userIndex], user) || ok
            }
            if (plan.passIndex in fields.indices && pass.isNotEmpty()) {
                ok = writeVirtualEditable(provider, fields[plan.passIndex], pass) || ok
            }
            ok to fields.size
        } ?: (false to 0)
    }

    private fun fillVirtualOtp(hostView: View, code: String): Pair<Boolean, Int> {
        return runOnMainSync {
            val provider = hostView.accessibilityNodeProvider ?: return@runOnMainSync false to 0
            val fields = collectVirtualEditables(provider)
            if (fields.isEmpty()) return@runOnMainSync false to 0
            val plan = CloneViewFillPolicy.planOtpFill(fields.map { it.info }, code)
            var ok = false
            if (plan.any()) {
                if (plan.splitPerBox) {
                    var count = 0
                    for (pos in plan.indices.indices) {
                        val idx = plan.indices[pos]
                        if (idx in fields.indices && pos < code.length) {
                            if (writeVirtualEditable(provider, fields[idx], code[pos].toString())) count++
                        }
                    }
                    ok = count > 0
                } else {
                    val idx = plan.indices[0]
                    if (idx in fields.indices) {
                        ok = writeVirtualEditable(provider, fields[idx], code)
                    }
                }
            }
            ok to fields.size
        } ?: (false to 0)
    }

    // ---------------- WebView (原生 + X5/自定义) 注入 ----------------

    private fun fillWebViewCredentials(wv: View, user: String, pass: String): Boolean {
        val uJson = JSONObject.quote(user)
        val pJson = JSONObject.quote(pass)
        val js = """
            (function(){
              try {
                var u = $uJson, p = $pJson;
                function collectDocs(doc, out, depth){
                  if(!doc || depth > 8) return;
                  var nodes = doc.querySelectorAll ? doc.querySelectorAll('*') : [];
                  var inputs = doc.querySelectorAll ? doc.querySelectorAll('input') : [];
                  for (var k=0;k<inputs.length;k++) out.push(inputs[k]);
                  for (var i=0;i<nodes.length;i++){
                    var el = nodes[i];
                    if (el.shadowRoot) collectDocs(el.shadowRoot, out, depth + 1);
                    if (el.tagName === 'IFRAME'){
                      try { if (el.contentDocument) collectDocs(el.contentDocument, out, depth + 1); } catch(_){}
                    }
                  }
                }
                function setVal(el, v){
                  if(!el || !v) return false;
                  var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
                  var proto = (win.HTMLInputElement && win.HTMLInputElement.prototype) || HTMLInputElement.prototype;
                  var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                  var lastVal = el.value;
                  el.focus();
                  if (desc && desc.set) desc.set.call(el, v); else el.value = v;
                  if (el._valueTracker) { try { el._valueTracker.setValue(lastVal); } catch(_){} }
                  try { el.dispatchEvent(new Event('focus', {bubbles:true})); } catch(_){}
                  try { el.dispatchEvent(new InputEvent('input', {bubbles:true, data:v, inputType:'insertText'})); }
                  catch(_) { el.dispatchEvent(new Event('input', {bubbles:true})); }
                  el.dispatchEvent(new Event('change', {bubbles:true}));
                  try { el.dispatchEvent(new Event('compositionend', {bubbles:true})); } catch(_){}
                  try { el.dispatchEvent(new Event('blur', {bubbles:true})); } catch(_){}
                  return true;
                }
                function vis(el){
                  if (!el || el.disabled || el.readOnly) return false;
                  var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
                  var st = win.getComputedStyle ? win.getComputedStyle(el) : null;
                  if (st && (st.display === 'none' || st.visibility === 'hidden')) return false;
                  var r = el.getBoundingClientRect();
                  return r.width > 0 && r.height > 0;
                }
                function metaOf(el){
                  return ((el.name||'')+' '+(el.id||'')+' '+(el.placeholder||'')+' '+(el.getAttribute('aria-label')||'')+' '+(el.autocomplete||'')).toLowerCase();
                }
                var raw = [];
                collectDocs(document, raw, 0);
                var inputs = [];
                for (var i=0;i<raw.length;i++){
                  if (inputs.indexOf(raw[i]) < 0 && vis(raw[i])) inputs.push(raw[i]);
                }
                var passEl = null;
                for (var i=0;i<inputs.length;i++){
                  if ((inputs[i].type||'').toLowerCase() === 'password'){ passEl = inputs[i]; break; }
                }
                if (!passEl){
                  for (var i=0;i<inputs.length;i++){
                    var pm = metaOf(inputs[i]);
                    if (/(password|passwd|pwd|密码|口令)/.test(pm)){ passEl = inputs[i]; break; }
                  }
                }
                var userEl = null;
                if (u){
                  var allowed = {'text':1,'email':1,'tel':1,'search':1,'number':1,'':1};
                  var userRx = /(手机|账号|帐号|学号|工号|邮箱|用户|user|account|acct|phone|mobile|tel|email|mail|login|uid)/;
                  var selRx = /(学校|校区|school|college|university|机构|单位|租户|tenant|captcha|图形码)/;
                  var passIdx = passEl ? inputs.indexOf(passEl) : inputs.length;
                  for (var j=passIdx-1;j>=0;j--){
                    var el = inputs[j];
                    var t = (el.type||'text').toLowerCase();
                    if (!allowed[t] || el === passEl) continue;
                    var m = metaOf(el);
                    if (userRx.test(m)) { userEl = el; break; }
                  }
                  if (!userEl){
                    for (var j=0;j<inputs.length;j++){
                      var el = inputs[j];
                      var t = (el.type||'text').toLowerCase();
                      if (!allowed[t] || el === passEl) continue;
                      if (userRx.test(metaOf(el))) { userEl = el; break; }
                    }
                  }
                  if (!userEl){
                    for (var j=passIdx-1;j>=0;j--){
                      var el = inputs[j];
                      var t = (el.type||'text').toLowerCase();
                      if (!allowed[t] || el === passEl) continue;
                      if (!selRx.test(metaOf(el))) { userEl = el; break; }
                    }
                  }
                  if (!userEl){
                    for (var j=0;j<inputs.length;j++){
                      var el = inputs[j];
                      var t = (el.type||'text').toLowerCase();
                      if (!allowed[t] || el === passEl) continue;
                      if (!selRx.test(metaOf(el))) { userEl = el; break; }
                    }
                  }
                  if (!userEl){
                    for (var j=0;j<inputs.length;j++){
                      var el = inputs[j];
                      var t = (el.type||'text').toLowerCase();
                      if (allowed[t] && el !== passEl) { userEl = el; break; }
                    }
                  }
                }
                var ok = false;
                if (u && userEl) ok = setVal(userEl, u) || ok;
                if (p && passEl) ok = setVal(passEl, p) || ok;
                return ok ? '1' : '0';
              } catch(e){ return '0'; }
            })();
        """.trimIndent()
        return evalJsBool(wv, js)
    }

    private fun fillWebViewOtp(wv: View, code: String): Boolean {
        val cJson = JSONObject.quote(code)
        val js = """
            (function(){
              try {
                var c = $cJson;
                function collectDocs(doc, out, depth){
                  if(!doc || depth > 8) return;
                  var nodes = doc.querySelectorAll ? doc.querySelectorAll('*') : [];
                  var inputs = doc.querySelectorAll ? doc.querySelectorAll('input') : [];
                  for (var k=0;k<inputs.length;k++) out.push(inputs[k]);
                  for (var i=0;i<nodes.length;i++){
                    var el = nodes[i];
                    if (el.shadowRoot) collectDocs(el.shadowRoot, out, depth + 1);
                    if (el.tagName === 'IFRAME'){
                      try { if (el.contentDocument) collectDocs(el.contentDocument, out, depth + 1); } catch(_){}
                    }
                  }
                }
                function setVal(el, v){
                  if(!el || !v) return false;
                  var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
                  var proto = (win.HTMLInputElement && win.HTMLInputElement.prototype) || HTMLInputElement.prototype;
                  var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                  var lastVal = el.value;
                  el.focus();
                  if (desc && desc.set) desc.set.call(el, v); else el.value = v;
                  if (el._valueTracker) { try { el._valueTracker.setValue(lastVal); } catch(_){} }
                  try { el.dispatchEvent(new InputEvent('input', {bubbles:true, data:v, inputType:'insertText'})); }
                  catch(_) { el.dispatchEvent(new Event('input', {bubbles:true})); }
                  el.dispatchEvent(new Event('change', {bubbles:true}));
                  return true;
                }
                function vis(el){
                  if (!el || el.disabled || el.readOnly) return false;
                  var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
                  var st = win.getComputedStyle ? win.getComputedStyle(el) : null;
                  if (st && (st.display === 'none' || st.visibility === 'hidden')) return false;
                  var r = el.getBoundingClientRect();
                  return r.width > 0 && r.height > 0;
                }
                var raw = [];
                collectDocs(document, raw, 0);
                var inputs = raw.filter(vis);
                var singles = inputs.filter(function(el){ return el.maxLength === 1; });
                if (singles.length >= c.length){
                  for (var k=0;k<c.length;k++){ setVal(singles[k], c.charAt(k)); }
                  return '1';
                }
                var target = null;
                var act = document.activeElement;
                if (act && act.tagName === 'INPUT' && vis(act)) target = act;
                if (!target){
                  for (var i=0;i<inputs.length;i++){
                    var hint = ((inputs[i].name||'')+' '+(inputs[i].id||'')+' '+(inputs[i].placeholder||'')+' '+(inputs[i].autocomplete||'')).toLowerCase();
                    if (/otp|totp|2fa|code|verify|token|验证|动态码/.test(hint)){ target = inputs[i]; break; }
                  }
                }
                if (!target && inputs.length === 1) target = inputs[0];
                return (target && setVal(target, c)) ? '1' : '0';
              } catch(e){ return '0'; }
            })();
        """.trimIndent()
        return evalJsBool(wv, js)
    }

    private fun evalJsBool(wv: View, js: String): Boolean {
        val result = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                if (wv is WebView) {
                    wv.evaluateJavascript(js, ValueCallback { raw ->
                        result.set(raw != null && raw.contains("1"))
                        latch.countDown()
                    })
                } else {
                    val m = findEvaluateJsMethod(wv.javaClass)
                    if (m == null) {
                        latch.countDown()
                    } else {
                        val cbClass = m.parameterTypes[1]
                        lateinit var proxy: Any
                        proxy = Proxy.newProxyInstance(cbClass.classLoader, arrayOf(cbClass)) { _, method, args ->
                            when (method.name) {
                                "onReceiveValue" -> {
                                    val raw = args?.firstOrNull()?.toString()
                                    result.set(raw != null && raw.contains("1"))
                                    latch.countDown()
                                    null
                                }
                                "equals" -> proxy === args?.getOrNull(0)
                                "hashCode" -> System.identityHashCode(proxy)
                                "toString" -> "AeValueCallbackProxy"
                                else -> null
                            }
                        }
                        m.invoke(wv, js, proxy)
                    }
                }
            } catch (_: Throwable) {
                latch.countDown()
            }
        }
        return try {
            latch.await(900, TimeUnit.MILLISECONDS)
            result.get()
        } catch (_: Throwable) {
            false
        }
    }

    // ---------------- 宿主侧 Provider 接收与双通道调度 ----------------

    fun onGuestRegisteredFromHostProvider(ctx: Context?, extras: Bundle?) {
        if (ctx != null) {
            hostAppCtx = ctx.applicationContext
        }
        if (extras == null) return
        val pid = extras.getInt("pid", -1)
        val bridge = extras.getBinder("bridge")
        if (pid <= 0 || bridge == null) return

        val pkg = extras.getString("pkg").orEmpty().trim()
        val userId = extras.getInt("userId", 0).coerceAtLeast(0)
        val activity = extras.getString("activity").orEmpty()
        val resumed = extras.getBoolean("resumed", false)
        val ts = extras.getLong("ts", System.currentTimeMillis())
        val port = extras.getInt("tcpPort", 0).coerceAtLeast(0)
        val tok = extras.getString("tcpToken").orEmpty()

        synchronized(binderEndpoints) {
            val prev = binderEndpoints[pid]
            if (prev != null && prev.binder !== bridge) {
                try { prev.binder.unlinkToDeath(prev.deathRecipient, 0) } catch (_: Throwable) {}
            }
            val recipient = if (prev != null && prev.binder === bridge) {
                prev.deathRecipient
            } else {
                val dr = object : IBinder.DeathRecipient {
                    override fun binderDied() {
                        val cur = binderEndpoints[pid]
                        val removed = cur != null && cur.binder === bridge && binderEndpoints.remove(pid, cur)
                        if (removed) {
                            val fg = foregroundClone()
                            ToolboxController.onCloneForegroundChanged(hostAppCtx, fg)
                            CloneAutoMacroRunner.onCloneForegroundChanged(hostAppCtx, fg)
                        }
                    }
                }
                try {
                    bridge.linkToDeath(dr, 0)
                } catch (_: Throwable) {
                    return
                }
                dr
            }

            binderEndpoints[pid] = BinderEndpoint(
                pid, pkg, userId, activity, resumed, ts, port, tok, bridge, recipient,
            )
        }

        val resolvedCtx = ctx?.applicationContext ?: hostAppCtx
        val fg = foregroundClone()
        ToolboxController.onCloneForegroundChanged(resolvedCtx, fg)
        CloneAutoMacroRunner.onCloneForegroundChanged(resolvedCtx, fg)

        val logKey = "$pid|$pkg|$userId"
        if (ctx != null && lastGuestRegLogKey != logKey) {
            lastGuestRegLogKey = logKey
            ToolboxCrashLog.append(
                ctx,
                "INFO",
                "vbridge host registered pid=$pid pkg=$pkg u=$userId tcpPort=$port act=${shortName(activity)}",
            )
        }
    }

    fun foregroundClone(): ForegroundClone? {
        var best: BinderEndpoint? = null
        val dead = ArrayList<Pair<Int, BinderEndpoint>>()
        for ((pid, ep) in binderEndpoints) {
            if (!ep.binder.isBinderAlive) {
                dead += (pid to ep)
                continue
            }
            if (ep.resumed) {
                val cur = best
                if (cur == null || ep.ts > cur.ts || (ep.ts == cur.ts && ep.pid > cur.pid)) {
                    best = ep
                }
            }
        }
        for ((pid, ep) in dead) {
            binderEndpoints.remove(pid, ep)
        }
        return best?.let { ForegroundClone(it.pkg, it.userId, it.pid) }
    }

    fun hasResumedClone(): Boolean = foregroundClone() != null

    fun isPidTracked(pid: Int): Boolean {
        val ep = binderEndpoints[pid] ?: return false
        if (!ep.binder.isBinderAlive) {
            binderEndpoints.remove(pid, ep)
            return false
        }
        return true
    }

    private fun rankedTargets(ctx: Context): List<CloneViewEndpointPolicy.Endpoint> {
        val raw = ArrayList<CloneViewEndpointPolicy.Endpoint>()

        // 1. 宿主内存中实时 Binder 注册表
        val deadEntries = ArrayList<Pair<Int, BinderEndpoint>>()
        for ((pid, ep) in binderEndpoints) {
            if (!ep.binder.isBinderAlive) {
                deadEntries += (pid to ep)
                continue
            }
            raw += CloneViewEndpointPolicy.Endpoint(
                ep.pid, ep.tcpPort, ep.tcpToken, ep.pkg, ep.userId, ep.activity, ep.resumed, ep.ts, true,
            )
        }
        for ((pid, ep) in deadEntries) binderEndpoints.remove(pid, ep)

        // 2. 共享文件中的端点表（宿主重启或尚未收到 Provider 注册时的 Loopback TCP 兜底）
        val now = System.currentTimeMillis()
        try {
            val file = File(ctx.applicationContext.filesDir, ENDPOINTS_FILE)
            if (file.isFile) {
                val diskList = CloneViewEndpointPolicy.decodeJson(file.readText(StandardCharsets.UTF_8))
                for (ep in diskList) {
                    if (ep.pid > 0 && now - ep.ts <= CloneViewEndpointPolicy.DEFAULT_MAX_AGE_MS) {
                        // Force disk entries hasBinder=false; live binderEndpoints will merge hasBinder=true.
                        raw += CloneViewEndpointPolicy.Endpoint(
                            ep.pid, ep.port, ep.token, ep.pkg, ep.userId, ep.activity, ep.resumed, ep.ts, false,
                        )
                    }
                }
            }
        } catch (_: Throwable) {
        }

        val lastUid = ToolboxController.lastUid(ctx)
        val prefPkg = ToolboxController.lastPackage(ctx).ifBlank { CloneId.pkg(lastUid) }
        val prefUser = if (lastUid.isNotBlank()) CloneId.userId(lastUid) else -1
        return CloneViewEndpointPolicy.rank(raw, prefPkg, prefUser)
    }

    private data class SendOutcome(val transport: String, val response: JSONObject?)

    private fun sendToTarget(
        target: CloneViewEndpointPolicy.Endpoint,
        req: JSONObject,
        timeoutMs: Int,
    ): SendOutcome {
        val mem = binderEndpoints[target.pid]
        if (mem != null) {
            if (mem.binder.isBinderAlive) {
                val resp = sendViaBinder(target.pid, mem.binder, req)
                if (resp != null) return SendOutcome("binder", resp)
            } else {
                binderEndpoints.remove(target.pid, mem)
            }
        }
        if (target.port > 0 && target.token.isNotEmpty()) {
            val resp = sendViaTcp(target.port, target.token, req, timeoutMs)
            if (resp != null) return SendOutcome("tcp", resp)
        }
        return SendOutcome("none", null)
    }

    private fun sendViaBinder(pid: Int, binder: IBinder, req: JSONObject): JSONObject? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(BINDER_DESCRIPTOR)
            data.writeString(req.toString())
            val ok = binder.transact(TX_REQUEST, data, reply, 0)
            if (!ok) return null
            reply.readException()
            val raw = reply.readString() ?: return null
            JSONObject(raw)
        } catch (_: DeadObjectException) {
            val cur = binderEndpoints[pid]
            if (cur != null && cur.binder === binder) binderEndpoints.remove(pid, cur)
            null
        } catch (_: Throwable) {
            if (!binder.isBinderAlive) {
                val cur = binderEndpoints[pid]
                if (cur != null && cur.binder === binder) binderEndpoints.remove(pid, cur)
            }
            null
        } finally {
            try { data.recycle() } catch (_: Throwable) {}
            try { reply.recycle() } catch (_: Throwable) {}
        }
    }

    private fun sendViaTcp(port: Int, token: String, req: JSONObject, timeoutMs: Int): JSONObject? {
        val sock = Socket(NetProxy.NO_PROXY)
        return try {
            val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            sock.connect(InetSocketAddress(loopback, port), minOf(timeoutMs, TCP_CONNECT_TIMEOUT_MS))
            sock.soTimeout = timeoutMs
            val envelope = JSONObject().put("token", token).put("req", req)
            val writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8))
            writer.write(envelope.toString())
            writer.write('\n'.code)
            writer.flush()
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
            val line = reader.readLine() ?: return null
            JSONObject(line)
        } catch (_: Throwable) {
            null
        } finally {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    private fun shortName(cls: String): String {
        if (cls.isEmpty()) return ""
        val idx = cls.lastIndexOf('.')
        return if (idx >= 0 && idx + 1 < cls.length) cls.substring(idx + 1) else cls
    }

    // ---------------- 宿主侧公开 API ----------------

    fun fillFromHost(ctx: Context, username: String, password: String): HostResult {
        val req = JSONObject()
            .put("op", "fill")
            .put("user", username)
            .put("pass", password)
        return dispatchToActiveClone(ctx, req)
    }

    fun fillCloneFromHost(
        ctx: Context,
        pkg: String,
        userId: Int,
        username: String,
        password: String,
    ): HostResult {
        val req = JSONObject()
            .put("op", "fill")
            .put("user", username)
            .put("pass", password)
        val scoped = rankedTargets(ctx).filter { it.pkg == pkg && it.userId == userId }
        return dispatchToTargets(ctx, req, scoped)
    }

    fun fillOtpFromHost(ctx: Context, code: String): HostResult {
        val req = JSONObject()
            .put("op", "fill_otp")
            .put("code", code)
        return dispatchToActiveClone(ctx, req)
    }

    fun fillOtpCloneFromHost(
        ctx: Context,
        pkg: String,
        userId: Int,
        code: String,
    ): HostResult {
        val req = JSONObject()
            .put("op", "fill_otp")
            .put("code", code)
        val scoped = rankedTargets(ctx).filter { it.pkg == pkg && it.userId == userId }
        return dispatchToTargets(ctx, req, scoped)
    }

    fun isReadyForForeground(ctx: Context): Boolean {
        val targets = rankedTargets(ctx)
        val ping = JSONObject().put("op", "ping")
        for (target in targets) {
            val resp = sendToTarget(target, ping, timeoutMs = 250).response
            if (resp != null && resp.optBoolean("ok") && resp.optBoolean("hasActivity")) {
                return true
            }
        }
        return false
    }

    fun dumpUiFromHost(ctx: Context): Map<String, Any?> =
        queryActiveCloneMap(ctx, JSONObject().put("op", "dump_ui"))

    fun dumpCloneUiFromHost(ctx: Context, pkg: String, userId: Int): Map<String, Any?> =
        queryTargetsMap(
            ctx,
            JSONObject().put("op", "dump_ui"),
            rankedTargets(ctx).filter { it.pkg == pkg && it.userId == userId },
        )

    fun clickFromHost(ctx: Context, text: String = "", viewId: String = ""): Map<String, Any?> =
        queryActiveCloneMap(ctx, JSONObject().put("op", "click").put("text", text).put("viewId", viewId))

    fun clickCloneFromHost(
        ctx: Context,
        pkg: String,
        userId: Int,
        text: String = "",
        viewId: String = "",
        nodeIndex: Int = -1,
        preferTap: Boolean = false,
        yieldUserTouch: Boolean = false,
    ): Map<String, Any?> {
        val req = JSONObject()
            .put("op", "click")
            .put("text", text)
            .put("viewId", viewId)
            .put("preferTap", preferTap)
            .put("yieldUserTouch", yieldUserTouch)
        if (nodeIndex >= 0) req.put("index", nodeIndex)
        return queryTargetsMap(
            ctx,
            req,
            rankedTargets(ctx).filter { it.pkg == pkg && it.userId == userId },
        )
    }

    fun swipeCloneFromHost(
        ctx: Context,
        pkg: String,
        userId: Int,
        startXRatio: Float = 0.5f,
        startYRatio: Float = 0.72f,
        endXRatio: Float = 0.5f,
        endYRatio: Float = 0.28f,
        durationMs: Long = 220L,
    ): Map<String, Any?> {
        val req = JSONObject()
            .put("op", "swipe")
            .put("startX", startXRatio.toDouble())
            .put("startY", startYRatio.toDouble())
            .put("endX", endXRatio.toDouble())
            .put("endY", endYRatio.toDouble())
            .put("durationMs", durationMs)
        return queryTargetsMap(
            ctx,
            req,
            rankedTargets(ctx).filter { it.pkg == pkg && it.userId == userId },
        )
    }

    fun typeFromHost(ctx: Context, text: String, target: String = ""): Map<String, Any?> =
        queryActiveCloneMap(ctx, JSONObject().put("op", "type").put("text", text).put("target", target))

    fun backFromHost(ctx: Context): Map<String, Any?> =
        queryActiveCloneMap(ctx, JSONObject().put("op", "back"))

    private fun queryActiveCloneMap(ctx: Context, req: JSONObject): Map<String, Any?> =
        queryTargetsMap(ctx, req, rankedTargets(ctx))

    private fun queryTargetsMap(
        @Suppress("UNUSED_PARAMETER") ctx: Context,
        req: JSONObject,
        targets: List<CloneViewEndpointPolicy.Endpoint>,
    ): Map<String, Any?> {
        var lastResp: JSONObject? = null
        for (target in targets) {
            val resp = sendToTarget(target, req, timeoutMs = SOCKET_TIMEOUT_MS).response ?: continue
            if (resp.optBoolean("ok")) return jsonObjectToMap(resp)
            lastResp = resp
        }
        return if (lastResp != null) {
            jsonObjectToMap(lastResp)
        } else {
            mapOf("ok" to false, "reason" to "unavailable")
        }
    }

    private fun dispatchToActiveClone(ctx: Context, req: JSONObject): HostResult =
        dispatchToTargets(ctx, req, rankedTargets(ctx))

    private fun dispatchToTargets(
        ctx: Context,
        req: JSONObject,
        targets: List<CloneViewEndpointPolicy.Endpoint>,
    ): HostResult {
        val op = req.optString("op")
        var sawAliveWithActivity = false
        var lastReason = ""
        var lastStats = ""

        for (target in targets) {
            val outcome = sendToTarget(target, req, timeoutMs = SOCKET_TIMEOUT_MS)
            val resp = outcome.response ?: continue
            if (resp.optBoolean("ok")) {
                ToolboxCrashLog.append(
                    ctx,
                    "INFO",
                    "vbridge $op OK via=${resp.optString("via")} transport=${outcome.transport} pid=${target.pid} act=${shortName(resp.optString("act"))} edits=${resp.optInt("edits")} wvs=${resp.optInt("wvs")} vnodes=${resp.optInt("vnodes")}",
                )
                return HostResult.FILLED
            }
            val reason = resp.optString("reason")
            lastReason = reason
            lastStats = "pid=${target.pid} transport=${outcome.transport} act=${shortName(resp.optString("act"))} roots=${resp.optInt("roots")} edits=${resp.optInt("edits")} wvs=${resp.optInt("wvs")} vnodes=${resp.optInt("vnodes")}"
            if (reason != "no_activity") {
                sawAliveWithActivity = true
            }
        }

        val memCount = binderEndpoints.size
        ToolboxCrashLog.append(
            ctx,
            "WARN",
            "vbridge $op MISS targets=${targets.size} mem=$memCount aliveAct=$sawAliveWithActivity reason=$lastReason $lastStats".trim(),
        )
        return if (sawAliveWithActivity) HostResult.NO_FIELD else HostResult.UNAVAILABLE
    }

    private fun jsonObjectToMap(obj: JSONObject): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            out[k] = jsonValToAny(obj.opt(k))
        }
        return out
    }

    private fun jsonValToAny(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> jsonObjectToMap(v)
        is JSONArray -> List(v.length()) { idx -> jsonValToAny(v.opt(idx)) }
        else -> v
    }
}
