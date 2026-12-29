package com.parallelspace.parallel_space

import android.app.Application
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.BActivityThread
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub
import java.io.FileDescriptor
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * 通用系统服务 Binder 守卫（仅在 `:pN` 分身进程生效）。
 *
 * 拦截 `ServiceManager` 的 `getService` / `checkService` / `getService2` / `checkService2`：
 * 对 Bcore 与各专用 Fix 未专门接管的系统服务透明套上一层身份守卫代理，
 * 自动改写参数里的 guest 包名、`AttributionSource`、UID/UserId，并在触发 `SecurityException` 时
 * 按返回类型安全兜底，避免高版本 Android 上不同应用因冷门系统服务鉴权失败而闪退。
 */
object CloneUniversalBinderFix {
    private const val TAG = "CloneUBinder"

    @Volatile private var installed = false
    @Volatile private var lifecycleAdded = false
    private val inWrap = ThreadLocal<Boolean>()
    private val wrappedBinders = ConcurrentHashMap<String, UniversalGuardBinder>()
    private val guardedServices = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val warnLoggedKeys = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    fun install() {
        if (!isBlackProcessSafe()) return
        installed = true
        if (lifecycleAdded) return
        lifecycleAdded = true
        try {
            BlackBoxCore.get().addAppLifecycleCallback(object : AppLifecycleCallback() {
                override fun beforeApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                    installServiceManagerProxy()
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "lifecycle", t)
        }
    }

    fun onProcessCreated() {
        if (!isBlackProcessSafe()) return
        if (!installed) install() else installServiceManagerProxy()
    }

    fun diagSummary(): String = "ubinder_svcs=${guardedServices.size}"

    internal fun currentCompatRecord(): CloneCompatModePolicy.Record {
        return try {
            if (!isBlackProcessSafe()) return CloneCompatModePolicy.Record.defaults()
            val pkg = BActivityThread.getAppPackageName()?.trim().orEmpty()
            val host = BlackBoxCore.getHostPkg()?.trim().orEmpty()
            if (pkg.isEmpty() || pkg == host) return CloneCompatModePolicy.Record.defaults()
            val uid = BActivityThread.getUserId().coerceAtLeast(0)
            val dir = BlackBoxCore.getContext()?.filesDir ?: return CloneCompatModePolicy.Record.defaults()
            CloneCompatModeFile.getEffective(dir, pkg, uid)
        } catch (_: Throwable) {
            CloneCompatModePolicy.Record.defaults()
        }
    }

    private fun isGuestBound(): Boolean = try {
        val pkg = BActivityThread.getAppPackageName()?.trim().orEmpty()
        val host = BlackBoxCore.getHostPkg()?.trim().orEmpty()
        pkg.isNotEmpty() && pkg != host
    } catch (_: Throwable) {
        false
    }

    private fun isBlackProcessSafe(): Boolean = try {
        BlackBoxCore.get().isBlackProcess
    } catch (_: Throwable) {
        false
    }

    private fun installServiceManagerProxy() {
        try {
            val smCls = Class.forName("android.os.ServiceManager")
            runCatching {
                smCls.getDeclaredMethod("getIServiceManager")
                    .apply { isAccessible = true }
                    .invoke(null)
            }
            val field = smCls.getDeclaredField("sServiceManager").apply { isAccessible = true }
            val orig = field.get(null) ?: return
            if (Proxy.isProxyClass(orig.javaClass) &&
                runCatching { Proxy.getInvocationHandler(orig) }.getOrNull() is UniversalServiceManagerHandler
            ) {
                return
            }
            val ismCls = Class.forName("android.os.IServiceManager")
            if (!ismCls.isInterface || !ismCls.isInstance(orig)) return
            val proxy = Proxy.newProxyInstance(
                ismCls.classLoader,
                arrayOf(ismCls),
                UniversalServiceManagerHandler(orig),
            )
            field.set(null, proxy)
        } catch (t: Throwable) {
            Log.w(TAG, "installServiceManagerProxy", t)
        }
    }

    private class UniversalServiceManagerHandler(
        private val orig: Any,
    ) : InvocationHandler {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            if (method.declaringClass == Any::class.java || method.name == "asBinder") {
                return invokeRaw(orig, method, args)
            }
            val result = invokeRaw(orig, method, args)
            if (!CloneUniversalBinderPolicy.isServiceManagerLookupMethod(method.name) ||
                result == null ||
                args.isNullOrEmpty()
            ) {
                return result
            }
            val serviceName = args[0] as? String ?: return result
            when (method.name) {
                "getService", "checkService" -> {
                    if (result is IBinder) {
                        return wrapBinderIfEligible(serviceName, result)
                    }
                }
                "getService2", "checkService2" -> {
                    runCatching {
                        val meta = result.javaClass.getMethod("getServiceWithMetadata").invoke(result)
                        if (meta != null) {
                            val svcField = runCatching {
                                meta.javaClass.getField("service")
                            }.getOrElse {
                                meta.javaClass.getDeclaredField("service")
                            }.apply { isAccessible = true }
                            val raw = svcField.get(meta) as? IBinder
                            if (raw != null) {
                                val wrapped = wrapBinderIfEligible(serviceName, raw)
                                if (wrapped !== raw) {
                                    svcField.set(meta, wrapped)
                                }
                            }
                        }
                    }
                }
            }
            return result
        }
    }

    private fun wrapBinderIfEligible(serviceName: String, raw: IBinder): IBinder {
        if (inWrap.get() == true) return raw
        if (!CloneUniversalBinderPolicy.isServiceEligible(serviceName)) return raw
        if (raw is UniversalGuardBinder || raw is BinderInvocationStub || Proxy.isProxyClass(raw.javaClass)) {
            return raw
        }
        val cached = wrappedBinders[serviceName]
        if (cached != null && cached.baseBinder === raw) {
            return cached
        }
        inWrap.set(true)
        return try {
            if (isGuestBound() && !CloneCompatModePolicy.shouldUseUniversalBinderGuard(currentCompatRecord())) {
                return raw
            }
            val desc = raw.interfaceDescriptor?.trim().orEmpty()
            if (!CloneUniversalBinderPolicy.isDescriptorEligible(desc)) return raw
            if (raw.queryLocalInterface(desc) != null) return raw

            val ifaceCls = Class.forName(desc)
            if (!ifaceCls.isInterface) return raw
            val stubCls = Class.forName("$desc\$Stub")
            val realIface = stubCls.getMethod("asInterface", IBinder::class.java).invoke(null, raw)
                ?: return raw
            if (!ifaceCls.isInstance(realIface)) return raw

            val guard = UniversalGuardBinder(raw, serviceName, desc, ifaceCls, realIface)
            val prev = wrappedBinders.putIfAbsent(serviceName, guard)
            val chosen = if (prev != null && prev.baseBinder === raw) prev else guard.also {
                wrappedBinders[serviceName] = it
            }
            if (guardedServices.add(serviceName) &&
                warnLoggedKeys.add("wrap:$serviceName") &&
                guardedServices.size <= 12
            ) {
                CloneLaunchDiag.logHost("INFO", "ubinder_wrap svc=$serviceName desc=$desc")
            }
            chosen
        } catch (_: Throwable) {
            raw
        } finally {
            inWrap.set(false)
        }
    }

    private class UniversalGuardBinder(
        val baseBinder: IBinder,
        private val serviceName: String,
        private val descriptor: String,
        private val ifaceCls: Class<*>,
        private val realIface: Any,
    ) : IBinder {
        private val proxyIface: Any by lazy(LazyThreadSafetyMode.PUBLICATION) {
            Proxy.newProxyInstance(
                ifaceCls.classLoader,
                arrayOf(ifaceCls),
                UniversalInterfaceHandler(serviceName, baseBinder, realIface),
            )
        }

        override fun getInterfaceDescriptor(): String? = baseBinder.interfaceDescriptor

        override fun pingBinder(): Boolean = baseBinder.pingBinder()

        override fun isBinderAlive(): Boolean = baseBinder.isBinderAlive()

        override fun queryLocalInterface(descriptor: String): IInterface? {
            if (this.descriptor == descriptor) {
                return proxyIface as? IInterface
            }
            return baseBinder.queryLocalInterface(descriptor)
        }

        override fun dump(fd: FileDescriptor, args: Array<out String>?) {
            baseBinder.dump(fd, args)
        }

        override fun dumpAsync(fd: FileDescriptor, args: Array<out String>?) {
            baseBinder.dumpAsync(fd, args)
        }

        override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            return baseBinder.transact(code, data, reply, flags)
        }

        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
            baseBinder.linkToDeath(recipient, flags)
        }

        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean {
            return baseBinder.unlinkToDeath(recipient, flags)
        }
    }

    private class UniversalInterfaceHandler(
        private val serviceName: String,
        private val baseBinder: IBinder,
        private val realIface: Any,
    ) : InvocationHandler {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            if (method.name == "asBinder") {
                return baseBinder
            }
            if (method.declaringClass == Any::class.java) {
                return invokeRaw(realIface, method, args)
            }
            if (!CloneCompatModePolicy.shouldUseUniversalBinderGuard(currentCompatRecord())) {
                return invokeRaw(realIface, method, args)
            }
            return CloneLoginCompatFix.invokeWithHostIdentity(
                target = realIface,
                method = method,
                args = args,
                tag = "ubinder:$serviceName",
                rewriteUid = CloneUniversalBinderPolicy.shouldRewriteUidMethod(method.name),
                rewriteUserId = CloneUniversalBinderPolicy.shouldRewriteUserIdMethod(method.name),
                fallbackOnSecurityException = CloneUniversalBinderPolicy.shouldFallbackOnSecurityException(
                    serviceName,
                    method.name,
                ),
            )
        }
    }

    private fun invokeRaw(target: Any, method: Method, args: Array<Any?>?): Any? {
        return try {
            method.invoke(target, *(args ?: emptyArray()))
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e.cause ?: e
        }
    }
}
