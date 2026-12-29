package com.parallelspace.parallel_space

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import top.niunaijun.blackbox.fake.frameworks.BActivityManager
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub
import top.niunaijun.blackbox.utils.compat.TaskDescriptionCompat
import java.lang.reflect.Field
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * 补齐 Android 13-17 下 Bcore 跳过的 ActivityClient 代理：
 * 1) 同时写回 ActivityClient.INTERFACE_SINGLETON 的 mKnownInstance 与 mInstance；
 * 2) 同步 BActivityManager 状态（activityResumed / activityDestroyed / finishActivity）与 TaskDescriptionCompat；
 * 3) 防护弹窗/半透明页调用 setRequestedOrientation 或 convertToTranslucent 触发未捕获异常导致白屏崩溃。
 */
object CloneActivityClientFix {
    private const val TAG = "CloneActClientFix"

    @Volatile private var lifecycleAdded = false
    @Volatile private var errLogs = 0

    fun install() {
        try {
            if (!BlackBoxCore.get().isBlackProcess) return
        } catch (_: Throwable) {
            return
        }
        ensureHook()
        if (!lifecycleAdded) {
            lifecycleAdded = true
            try {
                BlackBoxCore.get().addAppLifecycleCallback(object : AppLifecycleCallback() {
                    override fun beforeApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                        ensureHook()
                    }

                    override fun afterApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                        ensureHook()
                    }

                    override fun onActivityCreated(act: Activity, b: Bundle?) {
                        ensureHook()
                    }

                    override fun onActivityResumed(act: Activity) {
                        ensureHook()
                    }
                })
            } catch (t: Throwable) {
                Log.w(TAG, "lifecycle hook failed", t)
            }
        }
    }

    fun ensureHook() {
        try {
            val acCls = try {
                Class.forName("android.app.ActivityClient")
            } catch (_: ClassNotFoundException) {
                return
            }
            val ifaceCls = try {
                Class.forName("android.app.IActivityClientController")
            } catch (_: ClassNotFoundException) {
                return
            }
            val acInst = acCls.getMethod("getInstance").invoke(null) ?: return
            val singletonField = acCls.getDeclaredField("INTERFACE_SINGLETON").apply { isAccessible = true }
            val singleton = singletonField.get(acInst) ?: return

            val knownField = findField(singleton.javaClass, "mKnownInstance")
            val instField = findField(singleton.javaClass, "mInstance")
            var current = knownField?.get(singleton) ?: instField?.get(singleton)
            if (current == null) {
                current = try {
                    singleton.javaClass.getMethod("get").invoke(singleton)
                } catch (_: Throwable) {
                    findMethod(singleton.javaClass, "get")?.invoke(singleton)
                }
            }
            if (current == null) return

            if (Proxy.isProxyClass(current.javaClass) &&
                Proxy.getInvocationHandler(current) is ActivityClientHandler
            ) {
                writeSingletonFields(singleton, current, knownField, instField)
                return
            }

            val unwrappedBase = unwrapBcoreBase(current) ?: current
            val handler = ActivityClientHandler(unwrappedBase)
            val proxy = Proxy.newProxyInstance(
                ifaceCls.classLoader,
                arrayOf(ifaceCls),
                handler,
            )
            writeSingletonFields(singleton, proxy, knownField, instField)
        } catch (t: Throwable) {
            logWarn("ensureHook failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun unwrapBcoreBase(obj: Any): Any? {
        if (!Proxy.isProxyClass(obj.javaClass)) return obj
        return try {
            val ih = Proxy.getInvocationHandler(obj)
            if (ih is ClassInvocationStub) {
                ih.getBase() ?: obj
            } else {
                obj
            }
        } catch (_: Throwable) {
            obj
        }
    }

    private fun writeSingletonFields(
        singleton: Any,
        proxy: Any,
        knownField: Field?,
        instField: Field?,
    ) {
        try {
            if (knownField != null && knownField.get(singleton) !== proxy) {
                knownField.set(singleton, proxy)
            }
        } catch (_: Throwable) {}
        try {
            if (instField != null && instField.get(singleton) !== proxy) {
                instField.set(singleton, proxy)
            }
        } catch (_: Throwable) {}
    }

    private fun findField(cls: Class<*>, name: String): Field? {
        var cur: Class<*>? = cls
        while (cur != null && cur != Any::class.java) {
            try {
                return cur.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                cur = cur.superclass
            }
        }
        return null
    }

    private fun findMethod(cls: Class<*>, name: String): Method? {
        var cur: Class<*>? = cls
        while (cur != null && cur != Any::class.java) {
            try {
                return cur.getDeclaredMethod(name).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
                cur = cur.superclass
            }
        }
        return null
    }

    private fun logWarn(msg: String) {
        synchronized(this) {
            if (errLogs >= 12) return
            errLogs++
        }
        Log.w(TAG, msg)
    }

    private class ActivityClientHandler(private val base: Any) : InvocationHandler {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            val kind = CloneActivityClientPolicy.classifyMethod(method.name)
            val safeArgs = args?.copyOf()
            syncVirtualState(kind, safeArgs)
            return try {
                method.invoke(base, *(safeArgs ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                val c = e.cause ?: e
                if (CloneActivityClientPolicy.shouldSwallowError(kind, c.javaClass.name, c.message)) {
                    logWarn("swallow ${method.name} ${c.javaClass.simpleName}: ${c.message}")
                    return CloneActivityClientPolicy.defaultFallbackReturn(method.returnType.name)
                }
                throw c
            } catch (t: Throwable) {
                if (CloneActivityClientPolicy.shouldSwallowError(kind, t.javaClass.name, t.message)) {
                    logWarn("swallow ${method.name} ${t.javaClass.simpleName}: ${t.message}")
                    return CloneActivityClientPolicy.defaultFallbackReturn(method.returnType.name)
                }
                throw t
            }
        }

        private fun syncVirtualState(
            kind: CloneActivityClientPolicy.MethodKind,
            args: Array<Any?>?,
        ) {
            if (args.isNullOrEmpty()) return
            try {
                when (kind) {
                    CloneActivityClientPolicy.MethodKind.ACTIVITY_RESUMED -> {
                        val token = args[0] as? IBinder ?: return
                        BActivityManager.get().onActivityResumed(token)
                    }
                    CloneActivityClientPolicy.MethodKind.ACTIVITY_DESTROYED -> {
                        val token = args[0] as? IBinder ?: return
                        BActivityManager.get().onActivityDestroyed(token)
                    }
                    CloneActivityClientPolicy.MethodKind.FINISH_ACTIVITY -> {
                        val token = args[0] as? IBinder ?: return
                        BActivityManager.get().onFinishActivity(token)
                    }
                    CloneActivityClientPolicy.MethodKind.SET_TASK_DESCRIPTION -> {
                        if (args.size >= 2) {
                            val td = args[1] as? ActivityManager.TaskDescription
                            if (td != null) {
                                args[1] = TaskDescriptionCompat.fix(td)
                            }
                        }
                    }
                    else -> {}
                }
            } catch (_: Throwable) {}
        }
    }
}
