package com.parallelspace.parallel_space

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.Network
import android.net.NetworkInfo
import android.os.IBinder
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.BActivityThread
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub
import top.niunaijun.blackbox.fake.hook.HookManager
import top.niunaijun.blackbox.fake.hook.IInjectHook
import top.niunaijun.blackbox.fake.hook.MethodHook
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.util.Collections
import java.util.concurrent.Executors

/**
 * 分身「隐私围栏」（剪贴板护盾 + 单分身独立断网隔离）。
 *
 * 在分身进程内挂钩：
 * 1. Clipboard Service（替换 ServiceManager sCache）：默认拒绝分身静默读取剪贴板，
 *    仅在用户临时放行窗口或从密码本/工具箱复制后的 15 秒内放行，拦截不闪退并记录拦截次数；
 * 2. IConnectivityManagerProxy + IWifiManagerProxy + ProxySelector：开启独立断网时
 *    仅对该 (pkg, userId) 返回无网络与黑洞代理，宿主与其它分身完全不受影响。
 */
object ClonePrivacyFix {
    private const val TAG = "ClonePrivacyFix"

    private val CONNECTIVITY_METHODS = listOf(
        "getActiveNetworkInfo",
        "getActiveNetworkInfoForUid",
        "getNetworkInfo",
        "getNetworkInfoForUid",
        "getNetworkInfoForNetwork",
        "getNetworkForType",
        "getActiveNetwork",
        "getActiveLinkProperties",
        "getLinkProperties",
        "getLinkPropertiesForType",
        "getRedactedLinkPropertiesForPackage",
        "getNetworkCapabilities",
        "getRedactedNetworkCapabilitiesForPackage",
        "getActiveNetworkQuotaInfo",
        "getDefaultProxy",
        "getAllNetworkInfo",
        "getAllNetworks",
        "isActiveNetworkMetered",
        "isNetworkSupported",
        "isDefaultNetworkActive",
        "isNetworkValidated",
        "reportInetCondition",
        "reportNetworkConnectivity",
    )

    private val WIFI_METHODS = listOf(
        "getConnectionInfo",
        "getDhcpInfo",
        "getScanResults",
        "getConfiguredNetworks",
        "getPrivilegedConfiguredNetworks",
        "getWifiEnabledState",
        "isWifiEnabled",
        "startScan",
        "is5GHzBandSupported",
    )

    private data class Guest(val pkg: String, val userId: Int)

    @Volatile private var lifecycleAdded = false
    @Volatile private var proxySelectorInstalled = false
    @Volatile private var authenticatorInstalled = false
    @Volatile private var appliedProxyProps = false
    @Volatile private var lastClipStatAt = 0L
    private val statExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ae-privacy-stat").apply { isDaemon = true }
    }

    fun install() {
        try {
            if (!BlackBoxCore.get().isBlackProcess) return
        } catch (_: Throwable) {
            return
        }
        applyAll()
        if (!lifecycleAdded) {
            lifecycleAdded = true
            try {
                BlackBoxCore.get().addAppLifecycleCallback(object : AppLifecycleCallback() {
                    override fun beforeApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                        applyAll()
                    }

                    override fun afterApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                        applyAll()
                    }

                    override fun onActivityResumed(activity: Activity) {
                        applyAll()
                    }
                })
            } catch (t: Throwable) {
                Log.w(TAG, "lifecycle", t)
            }
        }
    }

    private fun applyAll() {
        val compat = CloneUniversalBinderFix.currentCompatRecord()
        if (CloneCompatModePolicy.shouldSkipOptionalHooks(compat)) {
            applyClipboardHook()
            return
        }
        ensureAlbumSandboxDir()
        applyNetworkHooks()
        val rec = currentRecord()?.second
        if (rec != null && (rec.networkBlocked || ClonePrivacyPolicy.isProxyActive(rec))) {
            applyProxySelector()
            applyProxyAuthenticator()
            syncProxySystemProperties()
        } else if (appliedProxyProps) {
            syncProxySystemProperties()
        }
        applyClipboardHook()
    }

    private fun ensureAlbumSandboxDir() {
        try {
            val g = guest() ?: return
            val dir = hostFilesDir() ?: return
            val rec = ClonePrivacyFile.get(dir, g.pkg, g.userId)
            if (rec.albumIsolation) {
                File(dir, "clone_albums/${g.pkg}_${g.userId}").mkdirs()
            }
        } catch (_: Throwable) {
        }
    }

    private fun guest(): Guest? = try {
        if (!BlackBoxCore.get().isBlackProcess) null
        else {
            val pkg = BActivityThread.getAppPackageName()?.trim().orEmpty()
            val host = BlackBoxCore.getHostPkg()
            if (pkg.isEmpty() || pkg == host) null
            else Guest(pkg, BActivityThread.getUserId().coerceAtLeast(0))
        }
    } catch (_: Throwable) {
        null
    }

    private fun hostFilesDir(): File? = try {
        BlackBoxCore.getContext()?.filesDir
    } catch (_: Throwable) {
        null
    }

    private fun currentRecord(): Pair<Guest, ClonePrivacyPolicy.Record>? {
        val g = guest() ?: return null
        val dir = hostFilesDir() ?: return null
        return g to ClonePrivacyFile.get(dir, g.pkg, g.userId)
    }

    private fun recordBlockedClip(g: Guest) {
        val now = System.currentTimeMillis()
        if (now - lastClipStatAt < 2000L) return
        lastClipStatAt = now
        val dir = hostFilesDir() ?: return
        statExecutor.execute {
            runCatching {
                ClonePrivacyFile.incrementBlockedClip(dir, g.pkg, g.userId, System.currentTimeMillis())
            }
        }
    }

    // ---------------- 单分身独立断网决策共享 ----------------

    internal fun blockedConnectivityDecision(method: Method): Pair<Boolean, Any?> {
        if (CloneCompatModePolicy.shouldSkipOptionalHooks(CloneUniversalBinderFix.currentCompatRecord())) {
            return false to null
        }
        val rec = currentRecord()?.second ?: return false to null
        if (!rec.networkBlocked) return false to null
        val kind = ClonePrivacyPolicy.classifyConnectivity(method.name)
        if (kind == ClonePrivacyPolicy.NetCallKind.PASSTHROUGH) return false to null
        return true to blockedValueFor(kind, method.returnType)
    }

    internal fun blockedWifiDecision(method: Method): Pair<Boolean, Any?> {
        if (CloneCompatModePolicy.shouldSkipOptionalHooks(CloneUniversalBinderFix.currentCompatRecord())) {
            return false to null
        }
        val rec = currentRecord()?.second ?: return false to null
        if (!rec.networkBlocked) return false to null
        val kind = ClonePrivacyPolicy.classifyWifi(method.name)
        if (kind == ClonePrivacyPolicy.NetCallKind.PASSTHROUGH) return false to null
        return true to blockedValueFor(kind, method.returnType)
    }

    private fun blockedValueFor(kind: ClonePrivacyPolicy.NetCallKind, returnType: Class<*>): Any? = when (kind) {
        ClonePrivacyPolicy.NetCallKind.CONN_NULL,
        ClonePrivacyPolicy.NetCallKind.WIFI_NULL, -> null
        ClonePrivacyPolicy.NetCallKind.CONN_EMPTY_ARRAY -> emptyArrayFor(returnType)
        ClonePrivacyPolicy.NetCallKind.CONN_FALSE,
        ClonePrivacyPolicy.NetCallKind.WIFI_BOOL_FALSE, -> false
        ClonePrivacyPolicy.NetCallKind.WIFI_STATE_DISABLED -> 1 // WifiManager.WIFI_STATE_DISABLED
        ClonePrivacyPolicy.NetCallKind.WIFI_EMPTY_LIST -> emptyListFor(returnType)
        ClonePrivacyPolicy.NetCallKind.CONN_NOOP -> unitReturn(returnType)
        ClonePrivacyPolicy.NetCallKind.PASSTHROUGH -> null
    }

    private fun emptyListFor(returnType: Class<*>): Any? {
        if (returnType.name == "android.content.pm.ParceledListSlice") {
            return try {
                val cls = Class.forName("android.content.pm.ParceledListSlice")
                cls.getConstructor(List::class.java).newInstance(Collections.emptyList<Any?>())
            } catch (_: Throwable) {
                null
            }
        }
        return Collections.emptyList<Any?>()
    }

    private fun emptyArrayFor(returnType: Class<*>): Any? {
        val comp = returnType.componentType ?: return arrayOfNulls<NetworkInfo>(0)
        if (comp == Network::class.java) return arrayOfNulls<Network>(0)
        if (comp == NetworkInfo::class.java) return arrayOfNulls<NetworkInfo>(0)
        return java.lang.reflect.Array.newInstance(comp, 0)
    }

    private fun unitReturn(returnType: Class<*>): Any? = when (returnType) {
        java.lang.Boolean.TYPE, java.lang.Boolean::class.java -> false
        java.lang.Integer.TYPE, java.lang.Integer::class.java -> 0
        else -> null
    }

    // ---------------- 剪贴板护盾 ----------------

    private fun applyClipboardHook() {
        try {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getMethod("getService", String::class.java)
            val binder = getService.invoke(null, Context.CLIPBOARD_SERVICE) as? IBinder ?: return
            if (binder is ClipboardStub) return

            val unwrapped = CloneLoginCompatFix.unwrapBinderAndInterface(
                binder,
                "android.content.IClipboard\$Stub",
            ) ?: return

            val hook = ClipboardStub(unwrapped.first, unwrapped.second)
            hook.injectHook()
            try {
                HookManager.get().addInjector(hook)
            } catch (_: Throwable) {
            }
        } catch (t: Throwable) {
            Log.w(TAG, "applyClipboardHook", t)
        }
    }

    private class ClipboardStub(
        baseBinder: IBinder,
        private val baseIface: Any,
    ) : BinderInvocationStub(baseBinder) {
        override fun getWho(): Any = baseIface

        override fun inject(baseInvocation: Any, proxyInvocation: Any) {
            replaceSystemService(Context.CLIPBOARD_SERVICE)
        }

        override fun isBadEnv(): Boolean = try {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getMethod("getService", String::class.java)
            getService.invoke(null, Context.CLIPBOARD_SERVICE) !== this
        } catch (_: Throwable) {
            false
        }

        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            if (method.declaringClass == Any::class.java || method.name == "asBinder") {
                return super.invoke(proxy, method, args)
            }
            if (!CloneCompatModePolicy.shouldSkipOptionalHooks(CloneUniversalBinderFix.currentCompatRecord())) {
                val pair = currentRecord()
                if (pair != null) {
                    val g = pair.first
                    val rec = pair.second
                    val kind = ClonePrivacyPolicy.classifyClipboard(method.name)
                    if (kind != ClonePrivacyPolicy.ClipCallKind.PASSTHROUGH &&
                        !ClonePrivacyPolicy.isClipboardReadAllowed(rec, System.currentTimeMillis())
                    ) {
                        recordBlockedClip(g)
                        return when (kind) {
                            ClonePrivacyPolicy.ClipCallKind.HAS_CLIP -> false
                            ClonePrivacyPolicy.ClipCallKind.READ_CLIP -> null
                            ClonePrivacyPolicy.ClipCallKind.PASSTHROUGH -> null
                        }
                    }
                }
            }
            return CloneLoginCompatFix.invokeWithHostIdentity(
                target = baseIface,
                method = method,
                args = args,
                tag = "compat_clip",
                rewriteUserId = CloneLoginCompatPolicy.shouldRewriteUserIdMethod(method.name),
                fallbackOnSecurityException = true,
            )
        }
    }

    // ---------------- 单分身独立断网隔离 ----------------

    @Suppress("UNCHECKED_CAST")
    private fun applyNetworkHooks() {
        try {
            val f = HookManager::class.java.getDeclaredField("mInjectors").apply { isAccessible = true }
            val injectors = f.get(HookManager.get()) as? Map<Class<*>, IInjectHook> ?: return
            for ((cls, hook) in injectors) {
                val stub = hook as? ClassInvocationStub ?: continue
                val mapF = ClassInvocationStub::class.java.getDeclaredField("mMethodHookMap").apply { isAccessible = true }
                val map = mapF.get(stub) as? MutableMap<String, MethodHook> ?: continue
                when (cls.simpleName) {
                    "IConnectivityManagerProxy" -> {
                        for (name in CONNECTIVITY_METHODS) {
                            val old = map[name]
                            if (old is NetHook) continue
                            stub.addMethodHook(name, NetHook(isWifi = false, old = old))
                        }
                    }
                    "IWifiManagerProxy" -> {
                        for (name in WIFI_METHODS) {
                            val old = map[name]
                            if (old is NetHook) continue
                            stub.addMethodHook(name, NetHook(isWifi = true, old = old))
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "applyNetworkHooks", t)
        }
    }

    private fun applyProxySelector() {
        if (proxySelectorInstalled) return
        proxySelectorInstalled = true
        try {
            val orig = ProxySelector.getDefault()
            val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val blackhole = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress(loopback, 1)))
            ProxySelector.setDefault(object : ProxySelector() {
                override fun select(uri: URI?): List<Proxy> {
                    val rec = currentRecord()?.second
                    if (rec != null && rec.networkBlocked) {
                        return blackhole
                    }
                    if (ClonePrivacyPolicy.isProxyActive(rec)) {
                        val r = rec!!
                        if (ClonePrivacyPolicy.shouldBypassProxy(uri?.host, r.proxyBypassLan)) {
                            return listOf(Proxy.NO_PROXY)
                        }
                        val pType = if (r.proxyMode == ClonePrivacyPolicy.PROXY_SOCKS5) {
                            Proxy.Type.SOCKS
                        } else {
                            Proxy.Type.HTTP
                        }
                        return listOf(Proxy(pType, InetSocketAddress.createUnresolved(r.proxyHost, r.proxyPort)))
                    }
                    return try {
                        orig?.select(uri) ?: listOf(Proxy.NO_PROXY)
                    } catch (_: Throwable) {
                        listOf(Proxy.NO_PROXY)
                    }
                }

                override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: java.io.IOException?) {
                    val rec = currentRecord()?.second
                    if (rec != null && (rec.networkBlocked || ClonePrivacyPolicy.isProxyActive(rec))) return
                    try {
                        orig?.connectFailed(uri, sa, ioe)
                    } catch (_: Throwable) {
                    }
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "applyProxySelector", t)
        }
    }

    private fun applyProxyAuthenticator() {
        if (authenticatorInstalled) return
        authenticatorInstalled = true
        try {
            Authenticator.setDefault(object : Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication? {
                    if (requestorType != RequestorType.PROXY) return null
                    val rec = currentRecord()?.second ?: return null
                    if (!ClonePrivacyPolicy.isProxyActive(rec) || rec.proxyUser.isEmpty()) return null
                    return PasswordAuthentication(rec.proxyUser, rec.proxyPass.toCharArray())
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "applyProxyAuthenticator", t)
        }
    }

    private fun syncProxySystemProperties() {
        try {
            val rec = currentRecord()?.second ?: return
            if (ClonePrivacyPolicy.isProxyActive(rec)) {
                appliedProxyProps = true
                if (rec.proxyMode == ClonePrivacyPolicy.PROXY_SOCKS5) {
                    System.clearProperty("http.proxyHost")
                    System.clearProperty("http.proxyPort")
                    System.clearProperty("https.proxyHost")
                    System.clearProperty("https.proxyPort")
                    System.setProperty("socksProxyHost", rec.proxyHost)
                    System.setProperty("socksProxyPort", rec.proxyPort.toString())
                } else {
                    System.clearProperty("socksProxyHost")
                    System.clearProperty("socksProxyPort")
                    System.setProperty("http.proxyHost", rec.proxyHost)
                    System.setProperty("http.proxyPort", rec.proxyPort.toString())
                    System.setProperty("https.proxyHost", rec.proxyHost)
                    System.setProperty("https.proxyPort", rec.proxyPort.toString())
                }
                if (rec.proxyBypassLan) {
                    System.setProperty("http.nonProxyHosts", "localhost|127.*|10.*|192.168.*|*.local")
                } else {
                    System.clearProperty("http.nonProxyHosts")
                }
            } else if (appliedProxyProps) {
                appliedProxyProps = false
                for (k in listOf(
                    "http.proxyHost",
                    "http.proxyPort",
                    "https.proxyHost",
                    "https.proxyPort",
                    "socksProxyHost",
                    "socksProxyPort",
                    "http.nonProxyHosts",
                )) {
                    System.clearProperty(k)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "syncProxySystemProperties", t)
        }
    }

    fun testProxy(mode: String, host: String, port: Int): Map<String, Any?> {
        val normMode = ClonePrivacyPolicy.normalizeProxyMode(mode)
        if (normMode == ClonePrivacyPolicy.PROXY_NONE) {
            return mapOf("r" to "invalid", "reachable" to false, "detail" to "请先选择代理协议")
        }
        val cleanHost = host.trim()
        if (!ClonePrivacyPolicy.isValidProxyHost(cleanHost) || !ClonePrivacyPolicy.isValidProxyPort(port)) {
            return mapOf("r" to "invalid", "reachable" to false, "detail" to "代理地址或端口格式无效")
        }
        val sock = Socket()
        return try {
            val t0 = System.nanoTime()
            sock.connect(InetSocketAddress(cleanHost, port), 4000)
            val latencyMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            mapOf("r" to "ok", "reachable" to true, "latencyMs" to latencyMs, "mode" to normMode)
        } catch (t: Throwable) {
            mapOf(
                "r" to "unreachable",
                "reachable" to false,
                "detail" to (t.message ?: t.javaClass.simpleName),
            )
        } finally {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    private class NetHook(
        private val isWifi: Boolean,
        private val old: MethodHook?,
    ) : MethodHook() {
        override fun hook(who: Any?, method: Method, args: Array<Any?>?): Any? {
            val (blocked, fallback) = if (isWifi) {
                blockedWifiDecision(method)
            } else {
                blockedConnectivityDecision(method)
            }
            if (blocked) return fallback
            return delegateOrig(who, method, args)
        }

        private fun delegateOrig(who: Any?, method: Method, args: Array<Any?>?): Any? {
            val sanitized = CloneLoginCompatFix.sanitizeArgsForGuest(
                args = args,
                rewriteUid = CloneLoginCompatPolicy.shouldRewriteUidMethod(method.name),
                rewriteUserId = false,
            )
            if (old != null) return old.hook(who, method, sanitized.args)
            return CloneLoginCompatFix.invokeWithSanitizedArgs(
                target = who,
                method = method,
                sanitized = sanitized,
                tag = if (isWifi) "compat_wifi_fallback" else "compat_conn_fallback",
                fallbackOnSecurityException = false,
            )
        }
    }
}
