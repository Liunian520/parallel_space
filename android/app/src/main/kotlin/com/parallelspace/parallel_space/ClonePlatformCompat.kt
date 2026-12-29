package com.parallelspace.parallel_space

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.LocaleList
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.BActivityThread
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub
import top.niunaijun.blackbox.fake.hook.HookManager
import top.niunaijun.blackbox.fake.hook.MethodHook
import top.niunaijun.blackbox.fake.service.IActivityManagerProxy
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

internal object ClonePlatformCompat {
    private const val TAG = "ClonePlatformCompat"
    private const val PLAY_SERVICES = "com.google.android.gms"
    private const val USER_ALL = -1

    fun install() {
        if (!BlackBoxCore.get().isBlackProcess) return
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                val manager = Class.forName("android.os.ServiceManager")
                val binder = manager.getMethod("getService", String::class.java)
                    .invoke(null, Context.LOCALE_SERVICE) as? IBinder
                if (binder != null && binder !is CloneLocaleService) CloneLocaleService(binder).injectHook()
            } catch (e: Exception) {
                Log.w(TAG, "Clone locale fallback unavailable", e)
            }
        }
        try {
            wrapBroadcasts()
        } catch (e: Exception) {
            Log.w(TAG, "Virtual broadcast compatibility unavailable", e)
        }
    }

    private class CloneLocaleService(private val binder: IBinder) : BinderInvocationStub(binder) {
        override fun getWho(): Any? = Class.forName("android.app.ILocaleManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)

        override fun inject(base: Any?, proxy: Any?) = replaceSystemService(Context.LOCALE_SERVICE)

        override fun isBadEnv() = false

        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            val pkg = BActivityThread.getAppPackageName()
            if (pkg != null && pkg != BlackBoxCore.getHostPkg() && args?.firstOrNull() == pkg) {
                // Like Dual Space's locale fallback, inherit system defaults without reading
                // or changing the installed app's locale under the host UID.
                when (method.name) {
                    "getApplicationLocales" -> return LocaleList.getEmptyLocaleList()
                    "setApplicationLocales" -> return null
                }
            }
            return super.invoke(proxy, method, args)
        }
    }

    private fun wrapBroadcasts() {
        val injectors = HookManager::class.java.getDeclaredField("mInjectors").apply { isAccessible = true }
            .get(HookManager.get()) as? Map<*, *> ?: return
        val stub = injectors[IActivityManagerProxy::class.java] as? ClassInvocationStub ?: return
        val hooks = ClassInvocationStub::class.java.getDeclaredField("mMethodHookMap").apply { isAccessible = true }
            .get(stub) as? Map<*, *> ?: return
        for (name in listOf("broadcastIntent", "broadcastIntentWithFeature")) {
            val original = hooks[name] as? IActivityManagerProxy.BroadcastIntent ?: continue
            stub.addMethodHook(name, GmsBroadcast(original))
        }
    }

    private class GmsBroadcast(private val original: IActivityManagerProxy.BroadcastIntent) : MethodHook() {
        override fun hook(who: Any?, method: Method, args: Array<Any?>?): Any? {
            if (args == null || args.lastOrNull() != USER_ALL || method.parameterTypes.lastOrNull() != Int::class.javaPrimitiveType ||
                BActivityThread.getAppPackageName() != PLAY_SERVICES
            ) return original.hook(who, method, args)

            val index = original.getIntentIndex(args)
            val intent = args.getOrNull(index) as? Intent ?: return -1
            val app = BActivityThread.getApplication() ?: return -1
            val virtualUser = BActivityThread.getUserId()
            val hostPkg = BlackBoxCore.getHostPkg()
            val hostUser = BlackBoxCore.getHostUserId()
            if (virtualUser < 0 || hostUser < 0) return -1
            val relay = BlackBoxCore.getBActivityManager().sendBroadcast(intent, args.getOrNull(index + 1) as? String, virtualUser)
                ?: return -1
            // Only Bcore's host-package relay may go to the real ActivityManager, and only
            // in the host's Android user. Never forward the original all-user broadcast.
            if (relay === intent || relay.`package` != hostPkg || relay.component != null || relay.selector != null) return -1
            relay.setExtrasClassLoader(app.classLoader)
            ProxyBroadcastRecord.saveStub(relay, intent, virtualUser)
            val local = args.copyOf()
            local[index] = relay
            local[local.lastIndex] = hostUser
            return try {
                method.invoke(who, *local)
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        }
    }
}
