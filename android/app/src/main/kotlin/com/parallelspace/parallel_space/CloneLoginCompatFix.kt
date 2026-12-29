package com.parallelspace.parallel_space

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.SparseArray
import android.view.inputmethod.EditorInfo
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.BActivityThread
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub
import top.niunaijun.blackbox.fake.hook.HookManager
import top.niunaijun.blackbox.fake.hook.IInjectHook
import top.niunaijun.blackbox.fake.hook.MethodHook
import top.niunaijun.blackbox.proxy.ProxyManifest
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 分身登录后关键系统服务兼容性修复（Android 8–17 / HyperOS）：
 *
 * 1. **网络连通与回调修复（Connectivity / Wi-Fi）**：
 *    拆掉 Bcore `IConnectivityManagerProxy` 的缺陷代理（未重写 `callingPackageName`/`uid`、
 *    未覆盖 `listenForNetwork`、失败返回 `Integer(0)` 给 `NetworkRequest` 以及伪造假 `Network(1)`），
 *    在保留单分身独立断网策略（[ClonePrivacyFix]）的前提下，直通系统真实网络服务并统一改写身份。
 * 2. **外部与隔离服务绑定修复（WebView / Chrome / 系统服务）**：
 *    拦截 `IActivityManager` 的 `bindService` / `bindServiceInstance` / `bindIsolatedService`
 *    / `bindServiceInstanceWithSdkSandbox`：分身内部服务仍走 Bcore；外部/WebView 服务不再被
 *    Bcore 清空 `instanceName`（修复 SandboxedProcessService 启动卡死），也补齐 `callingPackage` 重写。
 * 3. **输入法与自动填充包名兼容（修复分格验证码快捷输入漏输）**：
 *    在 `"input_method"` 与 `"autofill"`（API 26+）统一将 `EditorInfo.packageName`、
 *    `callingPackage` 与 `ComponentName` 修正为宿主身份，避免输入法在多格验证码切焦点时因
 *    包名/UID 不匹配反复重建 `InputConnection` 而丢掉第 2、4 位数字。
 */
object CloneLoginCompatFix {
    private const val TAG = "CloneLoginCompat"
    private const val MAX_WARN_LOGS = 20
    private const val WARN_INTERVAL_MS = 1200L

    internal data class SanitizedArgs(
        val args: Array<Any?>?,
        val callingPkgIndex: Int,
    )

    private data class GuestIdentity(
        val guestPkg: String,
        val hostPkg: String,
        val guestUserId: Int,
        val hostUserId: Int,
        val bUid: Int,
        val hostUid: Int,
    )

    @Volatile private var lifecycleAdded = false
    @Volatile private var installLogged = false
    @Volatile private var lastWarnAtMs = 0L
    private val warnCount = AtomicInteger(0)
    private val warnKeyTimes = ConcurrentHashMap<String, Long>()

    fun install() {
        if (!isBlackProcessSafe()) return
        applyAll()
        if (lifecycleAdded) return
        lifecycleAdded = true
        try {
            BlackBoxCore.get().addAppLifecycleCallback(object : AppLifecycleCallback() {
                override fun beforeApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                    applyAll()
                }

                override fun afterApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                    applyAll()
                    patchManagerCaches(a)
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    applyAll()
                    patchManagerCaches(activity)
                }

                override fun onActivityResumed(activity: Activity) {
                    applyAll()
                    patchManagerCaches(activity)
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "lifecycle", t)
        }
    }

    /** 在 `VirtualEngine.create()` 完成 `doCreate()` / `HookManager.init()` 后立刻补装，确保早于首个组件加载。 */
    fun onProcessCreated() {
        if (!isBlackProcessSafe()) return
        applyAll()
    }

    private fun applyAll() {
        installActivityManagerBindHook()
        installConnectivityStub()
        installWifiStub()
        installInputMethodStub()
        if (Build.VERSION.SDK_INT >= 26) {
            installAutofillStub()
        }
        if (!installLogged && !safeGuestPkg().isEmpty()) {
            installLogged = true
            CloneLaunchDiag.logHost(
                "INFO",
                "login_compat active pkg=${safeGuestPkg()} sdk=${Build.VERSION.SDK_INT}",
            )
        }
    }

    private fun isBlackProcessSafe(): Boolean = try {
        BlackBoxCore.get().isBlackProcess
    } catch (_: Throwable) {
        false
    }

    private fun currentIdentity(): GuestIdentity? {
        if (!isBlackProcessSafe()) return null
        val guestPkg = safeGuestPkg()
        val hostPkg = safeHostPkg()
        if (!CloneLoginCompatPolicy.isGuestPackage(guestPkg, guestPkg, hostPkg)) return null
        val hostUid = Process.myUid()
        val hostUserId = hostUid / 100000
        val guestUserId = try {
            BActivityThread.getUserId().coerceAtLeast(0)
        } catch (_: Throwable) {
            hostUserId
        }
        val bUid = try {
            BlackBoxCore.getBUid()
        } catch (_: Throwable) {
            -1
        }
        return GuestIdentity(guestPkg, hostPkg, guestUserId, hostUserId, bUid, hostUid)
    }

    private fun safeGuestPkg(): String = try {
        BActivityThread.getAppPackageName()?.trim().orEmpty()
    } catch (_: Throwable) {
        ""
    }

    private fun safeHostPkg(): String = try {
        BlackBoxCore.getHostPkg()?.trim().orEmpty()
    } catch (_: Throwable) {
        ""
    }

    private fun rateLimitedWarn(key: String, msg: String) {
        val now = SystemClock.uptimeMillis()
        val prev = warnKeyTimes[key] ?: 0L
        if (now - prev < WARN_INTERVAL_MS * 3) return
        if (now - lastWarnAtMs < 400L) return
        if (warnCount.get() >= MAX_WARN_LOGS) return
        warnKeyTimes[key] = now
        lastWarnAtMs = now
        warnCount.incrementAndGet()
        CloneLaunchDiag.logHost("WARN", msg)
    }

    // ---------------- ServiceManager 拆壳与缓存修正 ----------------

    private fun serviceManagerGetService(name: String): IBinder? = try {
        val sm = Class.forName("android.os.ServiceManager")
        sm.getMethod("getService", String::class.java).invoke(null, name) as? IBinder
    } catch (_: Throwable) {
        null
    }

    internal fun unwrapProxyInterface(obj: Any?): Any? {
        var cur = obj ?: return null
        for (i in 0 until 6) {
            if (!Proxy.isProxyClass(cur.javaClass)) break
            val ih = try {
                Proxy.getInvocationHandler(cur)
            } catch (_: Throwable) {
                null
            } ?: break
            if (ih is ClassInvocationStub) {
                val inner = ih.getBase() ?: break
                if (inner === cur) break
                cur = inner
            } else {
                break
            }
        }
        return cur
    }

    internal fun unwrapBinderAndInterface(
        binder: IBinder,
        primaryStubClassName: String,
    ): Pair<IBinder, Any>? {
        var curBinder: IBinder = binder
        var unwrappedIface: Any? = null
        var depth = 0
        while (curBinder is BinderInvocationStub && depth < 6) {
            depth++
            if (unwrappedIface == null) {
                val baseObj = try {
                    curBinder.getBase()
                } catch (_: Throwable) {
                    null
                }
                if (baseObj != null) {
                    unwrappedIface = unwrapProxyInterface(baseObj)
                }
            }
            val nextBinder = try {
                val f = BinderInvocationStub::class.java.getDeclaredField("mBaseBinder")
                    .apply { isAccessible = true }
                f.get(curBinder) as? IBinder
            } catch (_: Throwable) {
                null
            }
            if (nextBinder == null || nextBinder === curBinder) break
            curBinder = nextBinder
        }

        if (unwrappedIface == null) {
            unwrappedIface = asInterfaceForBinder(curBinder, primaryStubClassName)
                ?.let { unwrapProxyInterface(it) }
        }
        if (unwrappedIface == null) return null
        return curBinder to unwrappedIface
    }

    private fun asInterfaceForBinder(binder: IBinder, primaryStubClassName: String): Any? {
        val candidates = ArrayList<String>(2)
        candidates += primaryStubClassName
        try {
            val desc = binder.interfaceDescriptor?.trim().orEmpty()
            if (desc.isNotEmpty()) {
                val fromDesc = "$desc\$Stub"
                if (fromDesc != primaryStubClassName) candidates += fromDesc
            }
        } catch (_: Throwable) {
        }
        for (clsName in candidates) {
            try {
                val stubCls = Class.forName(clsName)
                val asIface = stubCls.getMethod("asInterface", IBinder::class.java)
                val iface = asIface.invoke(null, binder)
                if (iface != null) return iface
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private abstract class CompatBinderStub(
        baseBinder: IBinder,
        private val serviceName: String,
        protected val realIface: Any,
    ) : BinderInvocationStub(baseBinder) {
        override fun getWho(): Any = realIface

        override fun inject(baseInvocation: Any, proxyInvocation: Any) {
            replaceSystemService(serviceName)
        }

        override fun isBadEnv(): Boolean = try {
            serviceManagerGetService(serviceName) !== this
        } catch (_: Throwable) {
            false
        }
    }

    private fun installServiceStub(
        serviceName: String,
        primaryStubClass: String,
        alreadyInstalled: (IBinder) -> Boolean,
        builder: (IBinder, Any) -> CompatBinderStub,
    ): Any? {
        val binder = serviceManagerGetService(serviceName) ?: return null
        if (alreadyInstalled(binder)) {
            return (binder as? ClassInvocationStub)?.proxyInvocation
        }
        val unwrapped = unwrapBinderAndInterface(binder, primaryStubClass) ?: return null
        val stub = builder(unwrapped.first, unwrapped.second)
        stub.injectHook()
        try {
            HookManager.get().addInjector(stub)
        } catch (_: Throwable) {
        }
        return stub.proxyInvocation
    }

    // ---------------- 参数身份改写与统一安全调用 ----------------

    internal fun sanitizeArgsForGuest(
        args: Array<Any?>?,
        rewriteUid: Boolean,
        rewriteUserId: Boolean,
        rewriteComponentToProxy: Boolean = false,
        rewriteEditorInfo: Boolean = false,
        minPkgIndex: Int = 0,
        userIdLastArgOnly: Boolean = false,
    ): SanitizedArgs {
        if (args == null || args.isEmpty()) return SanitizedArgs(args, -1)
        val id = currentIdentity() ?: return SanitizedArgs(args, -1)
        val clean = args.clone()
        var firstPkgIdx = -1

        for (i in clean.indices) {
            val a = clean[i] ?: continue
            when {
                i >= minPkgIndex && a is String && CloneLoginCompatPolicy.isGuestPackage(a, id.guestPkg, id.hostPkg) -> {
                    clean[i] = id.hostPkg
                    if (firstPkgIdx < 0) firstPkgIdx = i
                }
                rewriteEditorInfo && a is EditorInfo &&
                    CloneLoginCompatPolicy.isGuestPackage(a.packageName, id.guestPkg, id.hostPkg) -> {
                    a.packageName = id.hostPkg
                }
                Build.VERSION.SDK_INT >= 31 && isAttributionSourceMatchingGuest(a, id.guestPkg) -> {
                    clean[i] = rebuildAttributionSource(a as AttributionSource, id)
                }
                rewriteComponentToProxy && a is ComponentName &&
                    CloneLoginCompatPolicy.isGuestPackage(a.packageName, id.guestPkg, id.hostPkg) -> {
                    val proxyAct = try {
                        ProxyManifest.getProxyActivity(BlackBoxCore.getAppPid())
                    } catch (_: Throwable) {
                        ""
                    }
                    if (proxyAct.isNotEmpty()) {
                        clean[i] = ComponentName(id.hostPkg, proxyAct)
                    }
                }
            }
        }

        for (i in clean.indices) {
            val v = clean[i] as? Int ?: continue
            if (rewriteUid && id.bUid > 0 && id.bUid != id.hostUid && v == id.bUid) {
                clean[i] = id.hostUid
                continue
            }
            if (rewriteUserId && id.guestUserId != id.hostUserId && v == id.guestUserId) {
                val atUserIdSlot = if (userIdLastArgOnly) {
                    i == clean.lastIndex
                } else {
                    i == clean.lastIndex || (firstPkgIdx >= 0 && i in (firstPkgIdx + 1)..(firstPkgIdx + 2))
                }
                if (atUserIdSlot) {
                    clean[i] = id.hostUserId
                }
            }
        }
        return SanitizedArgs(clean, firstPkgIdx)
    }

    @SuppressLint("NewApi")
    private fun isAttributionSourceMatchingGuest(obj: Any?, guestPkg: String): Boolean {
        if (Build.VERSION.SDK_INT < 31 || obj !is AttributionSource) return false
        if (CloneLoginCompatPolicy.isGuestPackage(obj.packageName, guestPkg, "")) return true
        val next = obj.next
        return next != null && isAttributionSourceMatchingGuest(next, guestPkg)
    }

    @SuppressLint("NewApi")
    private fun rebuildAttributionSource(src: AttributionSource, id: GuestIdentity): AttributionSource {
        val isGuest = CloneLoginCompatPolicy.isGuestPackage(src.packageName, id.guestPkg, id.hostPkg)
        val pkg = if (isGuest) id.hostPkg else src.packageName
        val uid = if (isGuest) id.hostUid else src.uid
        val builder = AttributionSource.Builder(uid).setPackageName(pkg)
        src.attributionTag?.let { builder.setAttributionTag(it) }
        src.next?.let { builder.setNext(rebuildAttributionSource(it, id)) }
        return builder.build()
    }

    internal fun invokeWithHostIdentity(
        target: Any?,
        method: Method,
        args: Array<Any?>?,
        tag: String,
        rewriteUid: Boolean = false,
        rewriteUserId: Boolean = false,
        rewriteComponentToProxy: Boolean = false,
        rewriteEditorInfo: Boolean = false,
        fallbackOnSecurityException: Boolean = true,
    ): Any? {
        val sanitized = sanitizeArgsForGuest(
            args = args,
            rewriteUid = rewriteUid,
            rewriteUserId = rewriteUserId,
            rewriteComponentToProxy = rewriteComponentToProxy,
            rewriteEditorInfo = rewriteEditorInfo,
        )
        return invokeWithSanitizedArgs(
            target = target,
            method = method,
            sanitized = sanitized,
            tag = tag,
            fallbackOnSecurityException = fallbackOnSecurityException,
        )
    }

    internal fun invokeWithSanitizedArgs(
        target: Any?,
        method: Method,
        sanitized: SanitizedArgs,
        tag: String,
        fallbackOnSecurityException: Boolean = true,
    ): Any? {
        if (target == null) return CloneLoginCompatPolicy.safeFallbackReturn(method.returnType)
        val callArgs = sanitized.args ?: emptyArray()
        return try {
            method.invoke(target, *callArgs)
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e.cause ?: e
            val pkgIdx = sanitized.callingPkgIndex
            if (CloneLoginCompatPolicy.shouldRetryWithoutAttributionTag(cause) &&
                pkgIdx >= 0 &&
                pkgIdx + 1 < callArgs.size &&
                callArgs[pkgIdx + 1] is String
            ) {
                val retryArgs = callArgs.clone()
                retryArgs[pkgIdx + 1] = null
                try {
                    return method.invoke(target, *retryArgs)
                } catch (retryErr: InvocationTargetException) {
                    val retryCause = retryErr.targetException ?: retryErr.cause ?: retryErr
                    return handleInvokeFailure(method, tag, retryCause, fallbackOnSecurityException)
                }
            }
            handleInvokeFailure(method, tag, cause, fallbackOnSecurityException)
        }
    }

    private fun handleInvokeFailure(
        method: Method,
        tag: String,
        cause: Throwable,
        fallbackOnSecurityException: Boolean,
    ): Any? {
        if (fallbackOnSecurityException && cause is SecurityException) {
            rateLimitedWarn(
                "$tag:${method.name}",
                "$tag ${method.name} sec=${cause.message}",
            )
            return CloneLoginCompatPolicy.safeFallbackReturn(method.returnType)
        }
        throw cause
    }

    // ---------------- Hook 1: ConnectivityService ----------------

    private fun installConnectivityStub() {
        try {
            val proxyIface = installServiceStub(
                serviceName = Context.CONNECTIVITY_SERVICE,
                primaryStubClass = "android.net.IConnectivityManager\$Stub",
                alreadyInstalled = { it is CompatConnectivityStub },
                builder = { b, iface -> CompatConnectivityStub(b, iface) },
            ) ?: return
            patchConnectivityManagerCache(proxyIface, null)
        } catch (t: Throwable) {
            Log.w(TAG, "installConnectivityStub", t)
        }
    }

    private class CompatConnectivityStub(
        baseBinder: IBinder,
        realIface: Any,
    ) : CompatBinderStub(baseBinder, Context.CONNECTIVITY_SERVICE, realIface) {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            if (method.declaringClass == Any::class.java || method.name == "asBinder") {
                return super.invoke(proxy, method, args)
            }
            val (blocked, blockValue) = ClonePrivacyFix.blockedConnectivityDecision(method)
            if (blocked) return blockValue

            return invokeWithHostIdentity(
                target = realIface,
                method = method,
                args = args,
                tag = "compat_conn",
                rewriteUid = CloneLoginCompatPolicy.shouldRewriteUidMethod(method.name),
                rewriteUserId = false,
                fallbackOnSecurityException = true,
            )
        }
    }

    // ---------------- Hook 2: WifiService ----------------

    private fun installWifiStub() {
        try {
            installServiceStub(
                serviceName = Context.WIFI_SERVICE,
                primaryStubClass = "android.net.wifi.IWifiManager\$Stub",
                alreadyInstalled = { it is CompatWifiStub },
                builder = { b, iface -> CompatWifiStub(b, iface) },
            )
        } catch (t: Throwable) {
            Log.w(TAG, "installWifiStub", t)
        }
    }

    private class CompatWifiStub(
        baseBinder: IBinder,
        realIface: Any,
    ) : CompatBinderStub(baseBinder, Context.WIFI_SERVICE, realIface) {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            if (method.declaringClass == Any::class.java || method.name == "asBinder") {
                return super.invoke(proxy, method, args)
            }
            val (blocked, blockValue) = ClonePrivacyFix.blockedWifiDecision(method)
            if (blocked) return blockValue

            return invokeWithHostIdentity(
                target = realIface,
                method = method,
                args = args,
                tag = "compat_wifi",
                rewriteUid = CloneLoginCompatPolicy.shouldRewriteUidMethod(method.name),
                rewriteUserId = false,
                fallbackOnSecurityException = true,
            )
        }
    }

    // ---------------- Hook 3: InputMethodManager ----------------

    private fun installInputMethodStub() {
        try {
            val proxyIface = installServiceStub(
                serviceName = Context.INPUT_METHOD_SERVICE,
                primaryStubClass = "com.android.internal.view.IInputMethodManager\$Stub",
                alreadyInstalled = { it is CompatInputMethodStub },
                builder = { b, iface -> CompatInputMethodStub(b, iface) },
            ) ?: return
            patchInputMethodCaches(proxyIface, null)
        } catch (t: Throwable) {
            Log.w(TAG, "installInputMethodStub", t)
        }
    }

    private class CompatInputMethodStub(
        baseBinder: IBinder,
        realIface: Any,
    ) : CompatBinderStub(baseBinder, Context.INPUT_METHOD_SERVICE, realIface) {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            if (method.declaringClass == Any::class.java || method.name == "asBinder") {
                return super.invoke(proxy, method, args)
            }
            return invokeWithHostIdentity(
                target = realIface,
                method = method,
                args = args,
                tag = "compat_ime",
                rewriteUid = false,
                rewriteUserId = CloneLoginCompatPolicy.shouldRewriteUserIdMethod(method.name),
                rewriteEditorInfo = true,
                fallbackOnSecurityException = true,
            )
        }
    }

    // ---------------- Hook 4: AutofillManager (API 26+) ----------------

    private fun installAutofillStub() {
        try {
            installServiceStub(
                serviceName = "autofill",
                primaryStubClass = "android.view.autofill.IAutoFillManager\$Stub",
                alreadyInstalled = { it is CompatAutofillStub },
                builder = { b, iface -> CompatAutofillStub(b, iface) },
            )
        } catch (t: Throwable) {
            Log.w(TAG, "installAutofillStub", t)
        }
    }

    private class CompatAutofillStub(
        baseBinder: IBinder,
        realIface: Any,
    ) : CompatBinderStub(baseBinder, "autofill", realIface) {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            if (method.declaringClass == Any::class.java || method.name == "asBinder") {
                return super.invoke(proxy, method, args)
            }
            return invokeWithHostIdentity(
                target = realIface,
                method = method,
                args = args,
                tag = "compat_autofill",
                rewriteUid = false,
                rewriteUserId = CloneLoginCompatPolicy.shouldRewriteUserIdMethod(method.name),
                rewriteComponentToProxy = true,
                fallbackOnSecurityException = true,
            )
        }
    }

    // ---------------- Hook 5: AMS 外部/WebView 隔离服务绑定 ----------------

    @Suppress("UNCHECKED_CAST")
    private fun installActivityManagerBindHook() {
        try {
            val f = HookManager::class.java.getDeclaredField("mInjectors").apply { isAccessible = true }
            val injectors = f.get(HookManager.get()) as? Map<Class<*>, IInjectHook> ?: return
            for ((cls, hook) in injectors) {
                if (cls.simpleName != "IActivityManagerProxy") continue
                val stub = hook as? ClassInvocationStub ?: continue
                val mapF = ClassInvocationStub::class.java.getDeclaredField("mMethodHookMap")
                    .apply { isAccessible = true }
                val map = mapF.get(stub) as? MutableMap<String, MethodHook> ?: continue
                for (name in BIND_METHODS) {
                    val old = map[name]
                    if (old is ExternalBindServiceHook) continue
                    stub.addMethodHook(name, ExternalBindServiceHook(old))
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "installActivityManagerBindHook", t)
        }
    }

    private val BIND_METHODS = listOf(
        "bindService",
        "bindServiceInstance",
        "bindIsolatedService",
        "bindServiceInstanceWithSdkSandbox",
    )

    private class ExternalBindServiceHook(
        private val old: MethodHook?,
    ) : MethodHook() {
        override fun hook(who: Any?, method: Method, args: Array<Any?>?): Any? {
            val id = currentIdentity() ?: return delegateOld(who, method, args)
            val intent = args?.getOrNull(2) as? Intent ?: return delegateOld(who, method, args)
            val resolvedType = args.getOrNull(3) as? String
            val virtualUserId = intent.getIntExtra("_B_|_UserId", -1).let {
                if (it == -1) id.guestUserId else it
            }
            val resolvedInClone = try {
                BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, virtualUserId) != null
            } catch (_: Throwable) {
                false
            }
            val targetPkg = intent.component?.packageName ?: intent.`package` ?: ""
            if (!CloneLoginCompatPolicy.isExternalBindService(resolvedInClone, targetPkg, id.guestPkg)) {
                return delegateOld(who, method, args)
            }

            // 外部服务（含 Google/Android/Chrome/MIUI WebView 隔离渲染进程与系统服务）：
            // 绝不擦除 instanceName，也不用 ServiceConnectionDelegate 改写回调，仅将 callingPackage/userId 纠正为宿主。
            val sanitized = sanitizeArgsForGuest(
                args = args,
                rewriteUid = false,
                rewriteUserId = true,
                rewriteComponentToProxy = false,
                rewriteEditorInfo = false,
                minPkgIndex = 5,
                userIdLastArgOnly = true,
            )
            return try {
                method.invoke(who, *(sanitized.args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                val cause = e.targetException ?: e.cause ?: e
                val compName = intent.component?.flattenToShortString() ?: targetPkg
                rateLimitedWarn(
                    "bind:$compName",
                    "compat_bind ${method.name} target=$compName ex=${cause.javaClass.simpleName}:${cause.message}",
                )
                throw cause
            }
        }

        private fun delegateOld(who: Any?, method: Method, args: Array<Any?>?): Any? {
            if (old != null) return old.hook(who, method, args)
            return try {
                method.invoke(who, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException ?: e.cause ?: e
            }
        }
    }

    // ---------------- 系统 Manager 实例字段缓存修正 ----------------

    private fun patchManagerCaches(ctx: Context?) {
        val connBinder = serviceManagerGetService(Context.CONNECTIVITY_SERVICE)
        if (connBinder is CompatConnectivityStub) {
            connBinder.proxyInvocation?.let { patchConnectivityManagerCache(it, ctx) }
        }
        val imeBinder = serviceManagerGetService(Context.INPUT_METHOD_SERVICE)
        if (imeBinder is CompatInputMethodStub) {
            imeBinder.proxyInvocation?.let { patchInputMethodCaches(it, ctx) }
        }
    }

    private fun patchConnectivityManagerCache(proxyIface: Any, ctx: Context?) {
        try {
            val cmCls = Class.forName("android.net.ConnectivityManager")
            val sInstance = findField(cmCls, "sInstance")?.get(null)
            if (sInstance != null) {
                setFieldIfChanged(cmCls, sInstance, "mService", proxyIface)
            }
            if (ctx != null) {
                val cm = try {
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE)
                } catch (_: Throwable) {
                    null
                }
                if (cm != null) {
                    setFieldIfChanged(cmCls, cm, "mService", proxyIface)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun patchInputMethodCaches(proxyIface: Any, ctx: Context?) {
        try {
            val immCls = Class.forName("android.view.inputmethod.InputMethodManager")
            val sInst = findField(immCls, "sInstance")?.get(null)
            if (sInst != null) {
                setFieldIfChanged(immCls, sInst, "mService", proxyIface)
            }
            val mapObj = findField(immCls, "sInstanceMap")?.get(null)
            if (mapObj is SparseArray<*>) {
                for (i in 0 until mapObj.size()) {
                    val item = mapObj.valueAt(i) ?: continue
                    setFieldIfChanged(immCls, item, "mService", proxyIface)
                }
            }
            if (ctx != null) {
                val imm = try {
                    ctx.getSystemService(Context.INPUT_METHOD_SERVICE)
                } catch (_: Throwable) {
                    null
                }
                if (imm != null) {
                    setFieldIfChanged(immCls, imm, "mService", proxyIface)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun findField(cls: Class<*>, name: String): Field? {
        var cur: Class<*>? = cls
        while (cur != null && cur != Any::class.java) {
            try {
                return cur.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: Throwable) {
            }
            cur = cur.superclass
        }
        return null
    }

    private fun setFieldIfChanged(cls: Class<*>, target: Any, fieldName: String, newValue: Any) {
        val f = findField(cls, fieldName) ?: return
        val cur = try {
            f.get(target)
        } catch (_: Throwable) {
            return
        }
        if (cur !== newValue) {
            try {
                f.set(target, newValue)
            } catch (_: Throwable) {
            }
        }
    }
}
