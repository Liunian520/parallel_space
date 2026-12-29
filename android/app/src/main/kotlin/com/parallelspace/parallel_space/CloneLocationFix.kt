package com.parallelspace.parallel_space

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Binder
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.os.IInterface
import android.os.RemoteException
import android.os.SystemClock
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
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 真·分身独立虚拟定位（免系统开发者选项，不影响真机与其他分身）。
 *
 * 在分身进程内挂钩 BlackBox 已注册的 ILocationManagerProxy，按 (pkg, userId)
 * 读取 filesDir/clone_locations.json，完整拦截 Android 8–17 的 LocationManager 调用。
 * 未开启独立定位的分身原样透传，不改变既有行为。
 */
object CloneLocationFix {
    private const val TAG = "CloneLocFix"

    private val TARGET_METHODS = listOf(
        "getLastLocation",
        "getLastKnownLocation",
        "getCurrentLocation",
        "requestLocationUpdates",
        "registerLocationListener",
        "removeUpdates",
        "unregisterLocationListener",
        "registerLocationPendingIntent",
        "unregisterLocationPendingIntent",
        "isProviderEnabledForUser",
        "isProviderEnabled",
        "isLocationEnabledForUser",
        "hasProvider",
        "getAllProviders",
        "getProviders",
        "getBestProvider",
        "flush",
        "registerGnssStatusCallback",
        "addGpsStatusListener",
        "registerGnssMeasurementsCallback",
        "startGnssBatch",
        "addGnssNavigationMessageListener",
        "registerGnssNmeaCallback",
        "unregisterGnssNmeaCallback",
        "addNmeaListener",
    )

    private val WIFI_METHODS = listOf(
        "getScanResults",
        "getSingleScanResults",
        "startScan",
        "getConnectionInfo",
    )

    private val TELEPHONY_METHODS = listOf(
        "getAllCellInfo",
        "getAllCellInfoUsingRateLimiting",
        "getNeighboringCellInfo",
        "getCellLocation",
        "getCellLocationForSubscriber",
        "requestCellInfoUpdate",
        "requestCellInfoUpdateWithWorkSource",
    )

    private data class Guest(val pkg: String, val userId: Int)

    private class ActiveListener(
        val binder: IBinder,
        val listener: IInterface,
        val provider: String,
        val pkg: String,
        val userId: Int,
        val deathRecipient: IBinder.DeathRecipient,
        @Volatile var forwardedToSystem: Boolean = false,
        val systemService: Any? = null,
    )

    private class ActivePendingIntent(
        val pendingIntent: PendingIntent,
        val provider: String,
        val pkg: String,
        val userId: Int,
        @Volatile var forwardedToSystem: Boolean = false,
        val systemService: Any? = null,
    )

    @Volatile private var lifecycleAdded = false
    private val driftSeed: Long = SystemClock.elapsedRealtimeNanos() xor 0x3C91E4B7L
    private val activeListeners = ConcurrentHashMap<IBinder, ActiveListener>()
    private val activePendingIntents = ConcurrentHashMap<PendingIntent, ActivePendingIntent>()
    private val hookedWifiStubs = Collections.newSetFromMap(WeakHashMap<ClassInvocationStub, Boolean>())
    private val hookedTelephonyStubs = Collections.newSetFromMap(WeakHashMap<ClassInvocationStub, Boolean>())
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ae-clone-loc").apply { isDaemon = true }
    }
    @Volatile private var pushTask: ScheduledFuture<*>? = null
    private val pushLock = Any()
    private val hookInstallLock = Any()
    private val blockedSideChannelCount = java.util.concurrent.atomic.AtomicInteger(0)

    private class PendingStats {
        val wifi = java.util.concurrent.atomic.AtomicLong(0L)
        val cell = java.util.concurrent.atomic.AtomicLong(0L)
        val loc = java.util.concurrent.atomic.AtomicLong(0L)
    }

    private val pendingStats = ConcurrentHashMap<Guest, PendingStats>()
    private val statsFlushScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    fun blockedSideChannelHits(): Int = blockedSideChannelCount.get()

    private fun recordStat(g: Guest, wifi: Long = 0L, cell: Long = 0L, loc: Long = 0L) {
        if (wifi <= 0L && cell <= 0L && loc <= 0L) return
        val bucket = pendingStats[g] ?: PendingStats().also { fresh ->
            pendingStats.putIfAbsent(g, fresh)
        }.let { pendingStats[g]!! }
        if (wifi > 0L) bucket.wifi.addAndGet(wifi)
        if (cell > 0L) bucket.cell.addAndGet(cell)
        if (loc > 0L) bucket.loc.addAndGet(loc)
        scheduleStatsFlush()
    }

    private fun scheduleStatsFlush() {
        if (!statsFlushScheduled.compareAndSet(false, true)) return
        try {
            scheduler.schedule({
                flushStats()
            }, 2000L, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            statsFlushScheduled.set(false)
        }
    }

    private fun flushStats() {
        var hasMore = false
        try {
            val dir = hostFilesDir() ?: return
            val now = System.currentTimeMillis()
            for ((g, bucket) in pendingStats.entries.toList()) {
                val w = bucket.wifi.getAndSet(0L)
                val c = bucket.cell.getAndSet(0L)
                val l = bucket.loc.getAndSet(0L)
                if (w > 0L || c > 0L || l > 0L) {
                    try {
                        CloneLocationStatsFile.addDelta(dir, g.pkg, g.userId, w, c, l, now)
                    } catch (_: Throwable) {
                        bucket.wifi.addAndGet(w)
                        bucket.cell.addAndGet(c)
                        bucket.loc.addAndGet(l)
                    }
                }
            }
            hasMore = pendingStats.values.any { it.wifi.get() > 0L || it.cell.get() > 0L || it.loc.get() > 0L }
        } finally {
            statsFlushScheduled.set(false)
            if (hasMore) scheduleStatsFlush()
        }
    }

    fun install() {
        try {
            if (!BlackBoxCore.get().isBlackProcess) return
        } catch (_: Throwable) {
            return
        }
        apply()
        if (!lifecycleAdded) {
            lifecycleAdded = true
            try {
                BlackBoxCore.get().addAppLifecycleCallback(object : AppLifecycleCallback() {
                    override fun beforeApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                        apply()
                    }

                    override fun afterApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                        apply()
                    }

                    override fun onActivityResumed(activity: Activity) {
                        apply()
                    }
                })
            } catch (t: Throwable) {
                Log.w(TAG, "lifecycle", t)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun apply() {
        if (CloneCompatModePolicy.shouldSkipOptionalHooks(CloneUniversalBinderFix.currentCompatRecord())) {
            return
        }
        val currentGuest = guest()
        val locEnabled = currentGuest != null && activeRecord(currentGuest) != null
        var sawTelephonyProxy = false
        try {
            val f = HookManager::class.java.getDeclaredField("mInjectors").apply { isAccessible = true }
            val injectors = f.get(HookManager.get()) as? Map<Class<*>, IInjectHook> ?: return
            for ((cls, hook) in injectors) {
                val stub = hook as? ClassInvocationStub ?: continue
                val mapF = ClassInvocationStub::class.java.getDeclaredField("mMethodHookMap").apply { isAccessible = true }
                val map = mapF.get(stub) as? MutableMap<String, MethodHook> ?: continue
                when (cls.simpleName) {
                    "ILocationManagerProxy" -> {
                        if (stub is BinderInvocationStub && stub.proxyInvocation == null) {
                            try {
                                stub.injectHook()
                            } catch (_: Throwable) {
                            }
                        }
                        for (name in TARGET_METHODS) {
                            val old = map[name]
                            if (old is LocHook) continue
                            stub.addMethodHook(name, LocHook(old))
                        }
                        ensureLocationServiceProxy(stub)
                    }
                    "IWifiManagerProxy", "IWifiScannerProxy" -> {
                        if (!locEnabled) continue
                        val added = synchronized(hookInstallLock) { hookedWifiStubs.add(stub) }
                        if (added) {
                            for (name in WIFI_METHODS) {
                                val old = map[name]
                                if (old is WifiLocHook) continue
                                stub.addMethodHook(name, WifiLocHook(old))
                            }
                        }
                    }
                    "ITelephonyManagerProxy", "ITelephonyProxy" -> {
                        if (!locEnabled) continue
                        sawTelephonyProxy = true
                        val added = synchronized(hookInstallLock) { hookedTelephonyStubs.add(stub) }
                        if (added) {
                            for (name in TELEPHONY_METHODS) {
                                val old = map[name]
                                if (old is TelephonyLocHook) continue
                                stub.addMethodHook(name, TelephonyLocHook(old))
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "apply failed", t)
        }
        if (locEnabled && !sawTelephonyProxy) {
            applyTelephonyServiceFallback()
        }
    }

    private fun ensureLocationServiceProxy(stub: ClassInvocationStub) {
        if (stub !is BinderInvocationStub) return
        try {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getMethod("getService", String::class.java)
            val current = getService.invoke(null, Context.LOCATION_SERVICE)
            if (current !== stub) {
                stub.replaceSystemService(Context.LOCATION_SERVICE)
            }
        } catch (_: Throwable) {
        }
    }

    private fun applyTelephonyServiceFallback() {
        try {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getMethod("getService", String::class.java)
            val binder = getService.invoke(null, Context.TELEPHONY_SERVICE) as? IBinder ?: return
            if (binder is TelephonyBinderStub) return
            val stubCls = Class.forName("com.android.internal.telephony.ITelephony\$Stub")
            val asIface = stubCls.getMethod("asInterface", IBinder::class.java)
            val baseIface = asIface.invoke(null, binder) ?: return
            val hook = TelephonyBinderStub(binder, baseIface)
            hook.injectHook()
            try {
                HookManager.get().addInjector(hook)
            } catch (_: Throwable) {
            }
        } catch (t: Throwable) {
            Log.w(TAG, "applyTelephonyServiceFallback", t)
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

    private fun activeRecord(g: Guest): CloneLocationPolicy.Record? {
        val dir = hostFilesDir() ?: return null
        val rec = CloneLocationFile.get(dir, g.pkg, g.userId)
        return if (rec.isActive) rec else null
    }

    private class LocHook(private val old: MethodHook?) : MethodHook() {
        override fun hook(who: Any?, method: Method, args: Array<Any?>?): Any? {
            if (CloneCompatModePolicy.shouldSkipOptionalHooks(CloneUniversalBinderFix.currentCompatRecord())) {
                return delegateOrig(who, method, args)
            }
            val g = guest() ?: return delegateOrig(who, method, args)
            val kind = CloneLocationPolicy.classify(method.name)
            if (kind == CloneLocationPolicy.CallKind.UNREGISTER_LISTENER ||
                kind == CloneLocationPolicy.CallKind.UNREGISTER_PENDING_INTENT) {
                val listener = findLocationListener(args)
                if (listener != null) {
                    unregisterActiveListener(listener.asBinder())
                }
                val pi = findPendingIntent(args)
                if (pi != null) {
                    unregisterActivePendingIntent(pi)
                }
                return try {
                    delegateOrig(who, method, args)
                } catch (_: Throwable) {
                    unitReturn(method.returnType)
                }
            }
            val rec = activeRecord(g)
            if (rec == null) {
                val res = delegateOrig(who, method, args)
                if (kind == CloneLocationPolicy.CallKind.REGISTER_LISTENER ||
                    kind == CloneLocationPolicy.CallKind.REGISTER_PENDING_INTENT) {
                    val provider = extractProvider(args)
                    val listener = findLocationListener(args)
                    if (listener != null) {
                        registerActiveListener(
                            listener = listener,
                            provider = provider,
                            pkg = g.pkg,
                            userId = g.userId,
                            initial = null,
                            forwardedToSystem = true,
                            systemService = who,
                        )
                    } else {
                        findPendingIntent(args)?.let { pi ->
                            registerActivePendingIntent(
                                pi = pi,
                                provider = provider,
                                pkg = g.pkg,
                                userId = g.userId,
                                initial = null,
                                forwardedToSystem = true,
                                systemService = who,
                            )
                        }
                    }
                }
                return res
            }
            return when (kind) {
                CloneLocationPolicy.CallKind.GET_LAST -> {
                    recordStat(g, loc = 1L)
                    val provider = extractProvider(args)
                    buildSystemLocation(provider, rec)
                }
                CloneLocationPolicy.CallKind.GET_CURRENT -> {
                    val provider = extractProvider(args)
                    val cb = findLocationCallback(args)
                    if (cb != null) {
                        recordStat(g, loc = 1L)
                        val loc = buildSystemLocation(provider, rec)
                        val isBoolRet = method.returnType == java.lang.Boolean.TYPE ||
                            method.returnType == Boolean::class.javaObjectType
                        val futureRef = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.ScheduledFuture<*>?>(null)
                        val sig = if (isBoolRet) null else createCancellationSignal(cb.javaClass.classLoader, futureRef)
                        futureRef.set(
                            scheduler.schedule({
                                invokeCurrentCallback(cb, loc)
                            }, 25, TimeUnit.MILLISECONDS),
                        )
                        if (isBoolRet) true else sig
                    } else {
                        delegateOrig(who, method, args)
                    }
                }
                CloneLocationPolicy.CallKind.REGISTER_LISTENER,
                CloneLocationPolicy.CallKind.REGISTER_PENDING_INTENT -> {
                    val provider = extractProvider(args)
                    val listener = findLocationListener(args)
                    if (listener != null) {
                        registerActiveListener(
                            listener = listener,
                            provider = provider,
                            pkg = g.pkg,
                            userId = g.userId,
                            initial = rec,
                            forwardedToSystem = false,
                            systemService = null,
                        )
                        unitReturn(method.returnType)
                    } else {
                        val pi = findPendingIntent(args)
                        if (pi != null) {
                            registerActivePendingIntent(
                                pi = pi,
                                provider = provider,
                                pkg = g.pkg,
                                userId = g.userId,
                                initial = rec,
                                forwardedToSystem = false,
                                systemService = null,
                            )
                            unitReturn(method.returnType)
                        } else {
                            delegateOrig(who, method, args)
                        }
                    }
                }
                CloneLocationPolicy.CallKind.UNREGISTER_LISTENER,
                CloneLocationPolicy.CallKind.UNREGISTER_PENDING_INTENT -> unitReturn(method.returnType)
                CloneLocationPolicy.CallKind.PROVIDER_ENABLED,
                CloneLocationPolicy.CallKind.HAS_PROVIDER -> {
                    val provider = extractManagedProviderArg(args)
                    if (provider != null) true else delegateOrig(who, method, args)
                }
                CloneLocationPolicy.CallKind.LOCATION_ENABLED -> true
                CloneLocationPolicy.CallKind.GET_PROVIDERS -> {
                    val raw = try {
                        delegateOrig(who, method, args)
                    } catch (_: Throwable) {
                        null
                    }
                    val merged = LinkedHashSet<String>()
                    if (raw is List<*>) {
                        for (item in raw) {
                            if (item is String && item.isNotBlank()) merged += item
                        }
                    }
                    merged += LocationManager.GPS_PROVIDER
                    merged += LocationManager.NETWORK_PROVIDER
                    if (Build.VERSION.SDK_INT >= 31) {
                        merged += LocationManager.FUSED_PROVIDER
                    }
                    merged += LocationManager.PASSIVE_PROVIDER
                    ArrayList(merged)
                }
                CloneLocationPolicy.CallKind.GET_BEST_PROVIDER -> LocationManager.GPS_PROVIDER
                CloneLocationPolicy.CallKind.FLUSH -> {
                    val listener = findLocationListener(args)
                    val reqCode = args?.firstOrNull { it is Int } as? Int ?: 0
                    if (listener != null) {
                        scheduler.schedule({
                            invokeFlushComplete(listener, reqCode)
                        }, 20, TimeUnit.MILLISECONDS)
                    }
                    unitReturn(method.returnType)
                }
                CloneLocationPolicy.CallKind.GNSS_NOOP -> unitReturn(method.returnType)
                CloneLocationPolicy.CallKind.PASSTHROUGH -> delegateOrig(who, method, args)
            }
        }

        private fun delegateOrig(who: Any?, method: Method, args: Array<Any?>?): Any? {
            return delegateChain(old, who, method, args)
        }
    }

    private fun delegateChain(old: MethodHook?, who: Any?, method: Method, args: Array<Any?>?): Any? {
        if (old != null) return old.hook(who, method, args)
        return try {
            method.invoke(who, *(args ?: emptyArray()))
        } catch (e: InvocationTargetException) {
            throw e.cause ?: e
        }
    }

    private class WifiLocHook(private val old: MethodHook?) : MethodHook() {
        override fun hook(who: Any?, method: Method, args: Array<Any?>?): Any? {
            if (CloneCompatModePolicy.shouldSkipOptionalHooks(CloneUniversalBinderFix.currentCompatRecord())) {
                return delegateChain(old, who, method, args)
            }
            val g = guest() ?: return delegateChain(old, who, method, args)
            val rec = activeRecord(g)
            if (rec == null || !rec.isolateSideChannels) {
                return delegateChain(old, who, method, args)
            }
            return when (CloneLocationPolicy.classifyWifiSideChannel(method.name)) {
                CloneLocationPolicy.WifiSideChannelKind.EMPTY_LIST -> {
                    blockedSideChannelCount.incrementAndGet()
                    recordStat(g, wifi = 1L)
                    emptyListFor(method.returnType)
                }
                CloneLocationPolicy.WifiSideChannelKind.FALSE -> {
                    blockedSideChannelCount.incrementAndGet()
                    recordStat(g, wifi = 1L)
                    false
                }
                CloneLocationPolicy.WifiSideChannelKind.MASK_WIFI_INFO -> {
                    blockedSideChannelCount.incrementAndGet()
                    recordStat(g, wifi = 1L)
                    maskWifiInfo(delegateChain(old, who, method, args))
                }
                CloneLocationPolicy.WifiSideChannelKind.PASSTHROUGH -> delegateChain(old, who, method, args)
            }
        }
    }

    private class TelephonyBinderStub(
        baseBinder: IBinder,
        private val baseIface: Any,
    ) : BinderInvocationStub(baseBinder) {
        override fun getWho(): Any = baseIface

        override fun inject(baseInvocation: Any, proxyInvocation: Any) {
            for (name in TELEPHONY_METHODS) {
                addMethodHook(name, TelephonyLocHook(null))
            }
            replaceSystemService(Context.TELEPHONY_SERVICE)
        }

        override fun isBadEnv(): Boolean = try {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getMethod("getService", String::class.java)
            getService.invoke(null, Context.TELEPHONY_SERVICE) !== this
        } catch (_: Throwable) {
            false
        }
    }

    private class TelephonyLocHook(private val old: MethodHook?) : MethodHook() {
        override fun hook(who: Any?, method: Method, args: Array<Any?>?): Any? {
            if (CloneCompatModePolicy.shouldSkipOptionalHooks(CloneUniversalBinderFix.currentCompatRecord())) {
                return delegateChain(old, who, method, args)
            }
            val g = guest() ?: return delegateChain(old, who, method, args)
            val rec = activeRecord(g)
            if (rec == null || !rec.isolateSideChannels) {
                return delegateChain(old, who, method, args)
            }
            return when (CloneLocationPolicy.classifyTelephonySideChannel(method.name)) {
                CloneLocationPolicy.TelephonySideChannelKind.EMPTY_LIST -> {
                    blockedSideChannelCount.incrementAndGet()
                    recordStat(g, cell = 1L)
                    emptyListFor(method.returnType)
                }
                CloneLocationPolicy.TelephonySideChannelKind.NULL_RESULT -> {
                    blockedSideChannelCount.incrementAndGet()
                    recordStat(g, cell = 1L)
                    null
                }
                CloneLocationPolicy.TelephonySideChannelKind.CELL_CALLBACK_EMPTY -> {
                    val cb = findCellInfoCallback(args)
                    if (cb != null) {
                        blockedSideChannelCount.incrementAndGet()
                        recordStat(g, cell = 1L)
                        scheduler.schedule({
                            invokeCellCallbackEmpty(cb)
                        }, 20, TimeUnit.MILLISECONDS)
                        unitReturn(method.returnType)
                    } else {
                        delegateChain(old, who, method, args)
                    }
                }
                CloneLocationPolicy.TelephonySideChannelKind.PASSTHROUGH -> delegateChain(old, who, method, args)
            }
        }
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

    private fun maskWifiInfo(raw: Any?): Any? {
        if (raw == null) return null
        setFieldSilently(raw, "mBSSID", "02:00:00:00:00:00")
        setFieldSilently(raw, "mWifiSsid", null)
        setFieldSilently(raw, "mSSID", "<unknown ssid>")
        return raw
    }

    private fun setFieldSilently(target: Any, name: String, value: Any?) {
        var c: Class<*>? = target.javaClass
        while (c != null) {
            try {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                f.set(target, value)
                return
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            } catch (_: Throwable) {
                return
            }
        }
    }

    private fun findCellInfoCallback(args: Array<Any?>?): IInterface? {
        if (args == null) return null
        for (a in args) {
            if (a is IInterface && (a.javaClass.name.contains("CellInfoCallback") ||
                    a.javaClass.methods.any { it.name == "onCellInfo" && it.parameterTypes.size == 1 })) {
                return a
            }
        }
        return null
    }

    private fun invokeCellCallbackEmpty(cb: IInterface) {
        try {
            val m = cb.javaClass.methods.firstOrNull {
                it.name == "onCellInfo" && it.parameterTypes.size == 1
            } ?: return
            m.isAccessible = true
            m.invoke(cb, emptyListFor(m.parameterTypes[0]))
        } catch (_: Throwable) {
        }
    }

    private fun unitReturn(returnType: Class<*>): Any? = when (returnType) {
        java.lang.Boolean.TYPE, Boolean::class.javaObjectType -> true
        java.lang.Integer.TYPE, Int::class.javaObjectType -> 0
        else -> null
    }

    private fun extractManagedProviderArg(args: Array<Any?>?): String? {
        if (args == null) return null
        for (a in args) {
            if (a is String && CloneLocationPolicy.isManagedProvider(a)) return a
        }
        return null
    }

    private fun extractProvider(args: Array<Any?>?): String {
        extractManagedProviderArg(args)?.let { return it }
        if (args != null) {
            for (a in args) {
                if (a == null) continue
                if (a.javaClass.name.contains("LocationRequest")) {
                    try {
                        val p = a.javaClass.methods.firstOrNull {
                            it.name == "getProvider" && it.parameterTypes.isEmpty()
                        }?.invoke(a) as? String
                        if (!p.isNullOrBlank()) return p
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        return LocationManager.GPS_PROVIDER
    }

    private fun findLocationCallback(args: Array<Any?>?): IInterface? {
        if (args == null) return null
        for (a in args) {
            if (a is IInterface && (a.javaClass.name.contains("LocationCallback") ||
                    a.javaClass.methods.any { it.name == "onLocation" && it.parameterTypes.size == 1 })) {
                return a
            }
        }
        return null
    }

    private fun findLocationListener(args: Array<Any?>?): IInterface? {
        if (args == null) return null
        for (a in args) {
            if (a is IInterface && (a.javaClass.interfaces.any { it.name == "android.location.ILocationListener" } ||
                    a.javaClass.methods.any { it.name == "onLocationChanged" })) {
                return a
            }
        }
        return null
    }

    private fun findPendingIntent(args: Array<Any?>?): PendingIntent? {
        if (args == null) return null
        for (a in args) {
            if (a is PendingIntent) return a
        }
        return null
    }

    private fun createCancellationSignal(
        cl: ClassLoader?,
        futureRef: java.util.concurrent.atomic.AtomicReference<java.util.concurrent.ScheduledFuture<*>?>,
    ): Any? = try {
        val cls = Class.forName("android.os.ICancellationSignal", false, cl ?: CloneLocationFix::class.java.classLoader)
        val token = Binder()
        lateinit var proxyObj: Any
        proxyObj = Proxy.newProxyInstance(cls.classLoader, arrayOf(cls)) { _, m, args ->
            when (m.name) {
                "asBinder" -> token
                "cancel" -> {
                    futureRef.get()?.cancel(false)
                    null
                }
                "equals" -> proxyObj === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxyObj)
                "toString" -> "AeCancellationSignal"
                else -> null
            }
        }
        proxyObj
    } catch (_: Throwable) {
        null
    }

    private fun buildSystemLocation(provider: String, rec: CloneLocationPolicy.Record): Location {
        val nowMs = System.currentTimeMillis()
        val drifted = CloneLocationPolicy.computeSmoothDrift(
            rec.lat,
            rec.lng,
            rec.jitterMeters,
            nowMs,
            driftSeed,
        )
        val resolvedProvider = provider.ifBlank { LocationManager.GPS_PROVIDER }
        var pushAcc = rec.accuracy.coerceIn(1f, 200f)
        var pushAlt = rec.altitude
        if (rec.jitterMeters > 0.05f) {
            val wave = kotlin.math.sin(((nowMs - 1_700_000_000_000L) / 1000.0) / 4.0).toFloat()
            pushAcc = (pushAcc * (1.0f + 0.08f * wave)).coerceIn(1f, 200f)
            pushAlt += CloneLocationPolicy.computeSmoothAltitudeOffset(rec.jitterMeters, nowMs, driftSeed)
        }
        val loc = Location(resolvedProvider)
        loc.latitude = drifted[0]
        loc.longitude = drifted[1]
        loc.altitude = pushAlt
        loc.accuracy = CloneLocationPolicy.accuracyForProvider(resolvedProvider, pushAcc)
        loc.bearing = if (rec.bearing.isFinite()) rec.bearing else 0f
        loc.speed = if (rec.speed.isFinite() && rec.speed >= 0.1f) rec.speed else 0f
        loc.time = nowMs
        loc.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        if (Build.VERSION.SDK_INT >= 26) {
            loc.bearingAccuracyDegrees = 3f
            loc.speedAccuracyMetersPerSecond = 0.5f
            loc.verticalAccuracyMeters = 5f
        }
        if (Build.VERSION.SDK_INT >= 29) {
            loc.elapsedRealtimeUncertaintyNanos = 1_000_000.0
        }
        if (resolvedProvider == LocationManager.GPS_PROVIDER) {
            loc.extras = android.os.Bundle().apply {
                putInt("satellites", CloneLocationPolicy.computeSatelliteCount(nowMs / 1000L))
            }
        }
        return loc
    }

    private fun invokeCurrentCallback(cb: IInterface, loc: Location) {
        try {
            val m = cb.javaClass.methods.firstOrNull {
                it.name == "onLocation" && it.parameterTypes.size == 1
            } ?: return
            m.isAccessible = true
            m.invoke(cb, loc)
        } catch (_: Throwable) {
        }
    }

    private fun invokeFlushComplete(listener: IInterface, requestCode: Int) {
        try {
            val m = listener.javaClass.methods.firstOrNull {
                it.name == "onFlushComplete" &&
                    it.parameterTypes.size == 1 &&
                    (it.parameterTypes[0] == java.lang.Integer.TYPE || it.parameterTypes[0] == Int::class.javaObjectType)
            } ?: return
            m.isAccessible = true
            m.invoke(listener, requestCode)
        } catch (_: Throwable) {
        }
    }

    private fun registerActiveListener(
        listener: IInterface,
        provider: String,
        pkg: String,
        userId: Int,
        initial: CloneLocationPolicy.Record?,
        forwardedToSystem: Boolean,
        systemService: Any?,
    ) {
        val binder = listener.asBinder()
        val prev = activeListeners[binder]
        if (prev != null && prev.forwardedToSystem && !forwardedToSystem) {
            detachFromSystemService(prev)
        }
        val death = IBinder.DeathRecipient { unregisterActiveListener(binder) }
        if (prev == null) {
            try {
                binder.linkToDeath(death, 0)
            } catch (_: Throwable) {
            }
        }
        val entry = ActiveListener(
            binder = binder,
            listener = listener,
            provider = provider,
            pkg = pkg,
            userId = userId,
            deathRecipient = prev?.deathRecipient ?: death,
            forwardedToSystem = forwardedToSystem,
            systemService = systemService ?: prev?.systemService,
        )
        activeListeners[binder] = entry
        ensurePushTimer()
        if (initial != null) {
            scheduler.schedule({
                if (activeListeners.containsKey(binder)) {
                    deliverLocation(entry, initial)
                }
            }, 30L, TimeUnit.MILLISECONDS)
        }
    }

    private fun registerActivePendingIntent(
        pi: PendingIntent,
        provider: String,
        pkg: String,
        userId: Int,
        initial: CloneLocationPolicy.Record?,
        forwardedToSystem: Boolean,
        systemService: Any?,
    ) {
        val prev = activePendingIntents[pi]
        if (prev != null && prev.forwardedToSystem && !forwardedToSystem) {
            detachPendingIntentFromSystemService(prev)
        }
        val entry = ActivePendingIntent(
            pendingIntent = pi,
            provider = provider,
            pkg = pkg,
            userId = userId,
            forwardedToSystem = forwardedToSystem,
            systemService = systemService ?: prev?.systemService,
        )
        activePendingIntents[pi] = entry
        ensurePushTimer()
        if (initial != null) {
            scheduler.schedule({
                if (activePendingIntents.containsKey(pi)) {
                    deliverPendingIntentLocation(entry, initial)
                }
            }, 30L, TimeUnit.MILLISECONDS)
        }
    }

    private fun detachFromSystemService(entry: ActiveListener) {
        val svc = entry.systemService ?: return
        val listener = entry.listener
        try {
            val unreg = svc.javaClass.methods.firstOrNull {
                it.name == "unregisterLocationListener" &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0].isInstance(listener)
            }
            if (unreg != null) {
                unreg.isAccessible = true
                unreg.invoke(svc, listener)
                return
            }
            val rem2 = svc.javaClass.methods.firstOrNull {
                it.name == "removeUpdates" &&
                    it.parameterTypes.size == 2 &&
                    it.parameterTypes[0].isInstance(listener)
            }
            if (rem2 != null) {
                rem2.isAccessible = true
                rem2.invoke(svc, listener, null)
                return
            }
            val rem3 = svc.javaClass.methods.firstOrNull {
                it.name == "removeUpdates" &&
                    it.parameterTypes.size == 3 &&
                    it.parameterTypes[0].isInstance(listener)
            }
            if (rem3 != null) {
                rem3.isAccessible = true
                val hostPkg = try { BlackBoxCore.getHostPkg() } catch (_: Throwable) { entry.pkg }
                rem3.invoke(svc, listener, null, hostPkg)
            }
        } catch (_: Throwable) {
        }
    }

    private fun detachPendingIntentFromSystemService(entry: ActivePendingIntent) {
        val svc = entry.systemService ?: return
        val pi = entry.pendingIntent
        try {
            val unreg = svc.javaClass.methods.firstOrNull {
                it.name == "unregisterLocationPendingIntent" &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0].isAssignableFrom(PendingIntent::class.java)
            }
            if (unreg != null) {
                unreg.isAccessible = true
                unreg.invoke(svc, pi)
                return
            }
            val rem3 = svc.javaClass.methods.firstOrNull {
                it.name == "removeUpdates" &&
                    it.parameterTypes.size == 3 &&
                    it.parameterTypes[1].isAssignableFrom(PendingIntent::class.java)
            }
            if (rem3 != null) {
                rem3.isAccessible = true
                val hostPkg = try { BlackBoxCore.getHostPkg() } catch (_: Throwable) { entry.pkg }
                rem3.invoke(svc, null, pi, hostPkg)
                return
            }
            val rem2 = svc.javaClass.methods.firstOrNull {
                it.name == "removeUpdates" &&
                    it.parameterTypes.size == 2 &&
                    it.parameterTypes[1].isAssignableFrom(PendingIntent::class.java)
            }
            if (rem2 != null) {
                rem2.isAccessible = true
                rem2.invoke(svc, null, pi)
            }
        } catch (_: Throwable) {
        }
    }

    private fun unregisterActiveListener(binder: IBinder) {
        val removed = activeListeners.remove(binder) ?: return
        try {
            binder.unlinkToDeath(removed.deathRecipient, 0)
        } catch (_: Throwable) {
        }
        stopPushTimerIfIdle()
    }

    private fun unregisterActivePendingIntent(pi: PendingIntent) {
        activePendingIntents.remove(pi) ?: return
        stopPushTimerIfIdle()
    }

    private fun stopPushTimerIfIdle() {
        if (activeListeners.isEmpty() && activePendingIntents.isEmpty()) {
            synchronized(pushLock) {
                if (activeListeners.isEmpty() && activePendingIntents.isEmpty()) {
                    pushTask?.cancel(false)
                    pushTask = null
                }
            }
        }
    }

    private fun ensurePushTimer() {
        synchronized(pushLock) {
            if (pushTask != null && !pushTask!!.isCancelled && !pushTask!!.isDone) return
            pushTask = scheduler.scheduleWithFixedDelay({
                pushAll()
            }, 500L, 500L, TimeUnit.MILLISECONDS)
        }
    }

    private fun pushAll() {
        val dir = hostFilesDir() ?: return
        if (activeListeners.isEmpty() && activePendingIntents.isEmpty()) return
        for ((binder, entry) in activeListeners.entries.toList()) {
            if (!binder.isBinderAlive) {
                unregisterActiveListener(binder)
                continue
            }
            val rec = CloneLocationFile.get(dir, entry.pkg, entry.userId)
            if (!rec.isActive) continue
            if (entry.forwardedToSystem) {
                entry.forwardedToSystem = false
                detachFromSystemService(entry)
            }
            deliverLocation(entry, rec)
        }
        for ((pi, entry) in activePendingIntents.entries.toList()) {
            val rec = CloneLocationFile.get(dir, entry.pkg, entry.userId)
            if (!rec.isActive) continue
            if (entry.forwardedToSystem) {
                entry.forwardedToSystem = false
                detachPendingIntentFromSystemService(entry)
            }
            deliverPendingIntentLocation(entry, rec)
        }
    }

    private fun deliverPendingIntentLocation(entry: ActivePendingIntent, rec: CloneLocationPolicy.Record) {
        val ctx = try { BlackBoxCore.getContext() } catch (_: Throwable) { null } ?: return
        recordStat(Guest(entry.pkg, entry.userId), loc = 1L)
        val loc = buildSystemLocation(entry.provider, rec)
        val fillIn = Intent().putExtra(LocationManager.KEY_LOCATION_CHANGED, loc)
        try {
            entry.pendingIntent.send(ctx, 0, fillIn)
        } catch (_: PendingIntent.CanceledException) {
            unregisterActivePendingIntent(entry.pendingIntent)
        } catch (_: Throwable) {
        }
    }

    private fun deliverLocation(entry: ActiveListener, rec: CloneLocationPolicy.Record) {
        recordStat(Guest(entry.pkg, entry.userId), loc = 1L)
        val loc = buildSystemLocation(entry.provider, rec)
        val listener = entry.listener
        try {
            val methods = listener.javaClass.methods.filter { it.name == "onLocationChanged" }
            val twoArgList = methods.firstOrNull {
                it.parameterTypes.size == 2 && List::class.java.isAssignableFrom(it.parameterTypes[0])
            }
            if (twoArgList != null) {
                twoArgList.isAccessible = true
                twoArgList.invoke(listener, Collections.singletonList(loc), null)
                return
            }
            val oneArgList = methods.firstOrNull {
                it.parameterTypes.size == 1 && List::class.java.isAssignableFrom(it.parameterTypes[0])
            }
            if (oneArgList != null) {
                oneArgList.isAccessible = true
                oneArgList.invoke(listener, Collections.singletonList(loc))
                return
            }
            val oneArgLoc = methods.firstOrNull {
                it.parameterTypes.size == 1 && Location::class.java.isAssignableFrom(it.parameterTypes[0])
            }
            if (oneArgLoc != null) {
                oneArgLoc.isAccessible = true
                oneArgLoc.invoke(listener, loc)
            }
        } catch (e: InvocationTargetException) {
            val c = e.cause
            if (c is DeadObjectException || c is RemoteException) {
                unregisterActiveListener(entry.binder)
            }
        } catch (e: DeadObjectException) {
            unregisterActiveListener(entry.binder)
        } catch (e: RemoteException) {
            unregisterActiveListener(entry.binder)
        } catch (_: Throwable) {
        }
    }
}
