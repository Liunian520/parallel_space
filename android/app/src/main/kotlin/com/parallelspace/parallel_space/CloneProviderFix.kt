package com.parallelspace.parallel_space

import android.app.Application
import android.content.pm.ProviderInfo
import android.os.Build
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.BActivityThread
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub
import top.niunaijun.blackbox.fake.hook.HookManager
import top.niunaijun.blackbox.fake.hook.IInjectHook
import top.niunaijun.blackbox.fake.hook.MethodHook
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Wraps Bcore's IActivityManagerProxy getContentProvider hooks in `:pN` so legitimate
 * same-process guest ContentProviders do not fail with null when
 * appConfig.bpid == BActivityThread.getAppPid().
 */
object CloneProviderFix {
    private const val TAG = "CloneProviderFix"

    @Volatile private var lifecycleAdded = false
    private val fallbackLogs = AtomicInteger(0)
    private val nullLogs = AtomicInteger(0)
    private val attemptCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val inProgressAuths = object : ThreadLocal<HashSet<String>>() {
        override fun initialValue(): HashSet<String> = HashSet()
    }

    fun install() {
        val isBlack = try {
            BlackBoxCore.get().isBlackProcess
        } catch (_: Throwable) {
            false
        }
        if (!isBlack) return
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
                })
            } catch (t: Throwable) {
                Log.w(TAG, "lifecycle hook failed", t)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun injectors(): Map<Class<*>, IInjectHook>? {
        val f = HookManager::class.java.getDeclaredField("mInjectors").apply { isAccessible = true }
        return (f.get(HookManager.get()) as? Map<Class<*>, IInjectHook>)?.toMap()
    }

    private fun apply() {
        try {
            val map = injectors() ?: return
            for ((cls, hook) in map) {
                if (cls.simpleName != "IActivityManagerProxy") continue
                val stub = hook as? ClassInvocationStub ?: continue
                wrap(stub, "getContentProvider")
                wrap(stub, "getContentProviderExternal")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "apply failed", t)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun wrap(stub: ClassInvocationStub, methodName: String) {
        val mapF = ClassInvocationStub::class.java.getDeclaredField("mMethodHookMap").apply { isAccessible = true }
        val map = mapF.get(stub) as? MutableMap<String, MethodHook> ?: return
        val old = map[methodName]
        if (old is SameProcProviderHook) return
        stub.addMethodHook(methodName, SameProcProviderHook(old, methodName))
    }

    private fun extractAuthority(methodName: String, args: Array<Any?>?): String? {
        if (args == null || args.isEmpty()) return null
        val idx = when (methodName) {
            "getContentProviderExternal" -> 0
            else -> if (Build.VERSION.SDK_INT >= 29) 2 else 1
        }
        return args.getOrNull(idx) as? String
    }

    private fun invokeBase(who: Any?, method: Method, args: Array<Any?>?): Any? {
        return try {
            method.invoke(who, *(args ?: emptyArray()))
        } catch (e: InvocationTargetException) {
            throw e.cause ?: e
        }
    }

    private fun createLocalHolder(info: ProviderInfo): Any? {
        return try {
            val cls = Class.forName("android.app.ContentProviderHolder")
            val holder = try {
                val ctor = cls.getConstructor(ProviderInfo::class.java)
                ctor.isAccessible = true
                ctor.newInstance(info)
            } catch (_: Throwable) {
                val ctor = cls.getDeclaredConstructor().apply { isAccessible = true }
                ctor.newInstance().also { inst ->
                    cls.getField("info").apply { isAccessible = true }.set(inst, info)
                }
            }
            try {
                cls.getField("noReleaseNeeded").apply { isAccessible = true }.setBoolean(holder, true)
            } catch (_: Throwable) {
            }
            holder
        } catch (t: Throwable) {
            Log.w(TAG, "createLocalHolder failed for ${info.authority}", t)
            null
        }
    }

    private class SameProcProviderHook(
        private val old: MethodHook?,
        private val targetMethodName: String,
    ) : MethodHook() {

        override fun hook(who: Any?, method: Method, args: Array<Any?>?): Any? {
            // Capture original authority BEFORE Bcore's GetContentProvider mutates args[authIndex] in-place.
            val rawAuth = extractAuthority(targetMethodName, args)
            val baseResult = if (old != null) {
                old.hook(who, method, args)
            } else {
                try {
                    invokeBase(who, method, args)
                } catch (sec: SecurityException) {
                    val fb = tryFallback(method, rawAuth, sec)
                    if (fb != null) return fb
                    throw sec
                }
            }
            if (baseResult != null) return baseResult

            return tryFallback(method, rawAuth, null)
        }

        private fun tryFallback(method: Method, auth: String?, cause: Throwable?): Any? {
            if (auth.isNullOrBlank()) return null
            if (method.returnType.name != "android.app.ContentProviderHolder") return null

            val active = inProgressAuths.get() ?: return null
            if (!active.add(auth)) return null
            try {
                val guestPkg = try { BActivityThread.getAppPackageName()?.trim().orEmpty() } catch (_: Throwable) { "" }
                val hostPkg = try { BlackBoxCore.getHostPkg() } catch (_: Throwable) { "" }
                val userId = try { BActivityThread.getUserId().coerceAtLeast(0) } catch (_: Throwable) { 0 }
                val myBpid = try { BActivityThread.getAppPid() } catch (_: Throwable) { -1 }

                val info = try {
                    BlackBoxCore.getBPackageManager().resolveContentProvider(auth, 128, userId)
                } catch (_: Throwable) {
                    null
                } ?: return null

                if (!CloneProviderPolicy.shouldAttemptSameProcessFallback(
                        auth,
                        hostPkg,
                        info.packageName,
                        guestPkg,
                        info.name,
                    )
                ) {
                    return null
                }

                val cfg = try {
                    BlackBoxCore.getBActivityManager().initProcess(info.packageName, info.processName, userId)
                } catch (_: Throwable) {
                    null
                }

                if (cfg != null && myBpid != -1 && cfg.bpid == myBpid) {
                    val attempts = attemptCounts.getOrPut(auth) { AtomicInteger(0) }.incrementAndGet()
                    if (attempts <= 2) {
                        val holder = createLocalHolder(info)
                        if (holder != null) {
                            if (fallbackLogs.getAndIncrement() < 12) {
                                CloneLaunchDiag.logHost(
                                    "INFO",
                                    "guest_provider_fallback pkg=$guestPkg auth=$auth cls=${info.name} attempt=$attempts",
                                )
                            }
                            return holder
                        }
                    }
                }

                if (nullLogs.getAndIncrement() < 10) {
                    val errNote = if (cause != null) " err=${cause.javaClass.simpleName}" else ""
                    CloneLaunchDiag.logHost(
                        "WARN",
                        "guest_provider_null pkg=$guestPkg auth=$auth resolvedPkg=${info.packageName} " +
                            "proc=${info.processName} bpid=${cfg?.bpid} myBpid=$myBpid$errNote",
                    )
                }
                return null
            } finally {
                active.remove(auth)
            }
        }
    }
}
