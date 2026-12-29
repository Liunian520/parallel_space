package com.parallelspace.parallel_space

import android.app.Activity
import android.app.Application
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub
import top.niunaijun.blackbox.fake.hook.HookManager
import top.niunaijun.blackbox.fake.hook.IInjectHook
import top.niunaijun.blackbox.fake.hook.MethodHook
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 分身 Activity 窗口兼容性修复：
 *
 * 1. **应用内通知小弹窗 / 浮窗白屏修复**：
 *    - 浮窗 / 对话框 / 透明主题的客户 Activity 显式保持窗口透明，且不添加状态栏/导航栏 padding，
 *      避免 `BTheme` 或 insets 重算把弹窗撑坏或铺出不透明白底。
 *    - 包装 Bcore 的 `IWindowManager.openSession` 与 `WindowManagerGlobal.sWindowSession`，
 *      补齐 Android 11–17 `addToDisplayWithoutInputChannel` / `relayoutAsync` 等调用中的
 *      `LayoutParams.packageName` 重写；并在应用内弹出通知浮窗 / Toast / 悬浮提示条未获宿主
 *      悬浮窗权限或抛出 `BadTokenException` 时，自动降级并绑定当前前台 Activity token 为
 *      应用内 Panel（`TYPE_APPLICATION_PANEL`）重试，避免弹窗卡死或整页白屏。
 * 2. **状态栏 / 刘海 / 导航栏重叠修复（Android 15+ edge-to-edge）**：
 *    - 普通非全屏页通过幂等 `OnApplyWindowInsetsListener` 给 `android.R.id.content` 加真实 insets，
 *      防止弹窗关闭回到原 Activity 时重复触发 relayout。
 */
object CloneWindowFix {
    private const val TAG = "CloneWinFix"
    @Volatile private var lifecycleAdded = false
    @Volatile private var sessionHookAttempted = false
    private val liveActivities = ArrayList<WeakReference<Activity>>()
    @Volatile private var resumedActivityRef: WeakReference<Activity>? = null
    private val translucentApplied = Collections.synchronizedMap(WeakHashMap<Activity, Boolean>())
    private val insetLogged = Collections.synchronizedSet(HashSet<String>())
    private val sessionLogKeys = Collections.synchronizedSet(HashSet<String>())
    private val insetListenersInstalled = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val appliedManualPadding = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val hostInsetLogCount = AtomicInteger(0)

    fun install() {
        try {
            if (!BlackBoxCore.get().isBlackProcess) return
        } catch (_: Throwable) {
            return
        }
        installWindowSessionFix()
        if (lifecycleAdded) return
        lifecycleAdded = true
        try {
            BlackBoxCore.get().addAppLifecycleCallback(object :
                top.niunaijun.blackbox.app.configuration.AppLifecycleCallback() {
                override fun beforeApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                    installWindowSessionFix()
                }

                override fun afterApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                    installWindowSessionFix()
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    pushLiveActivity(activity)
                    installWindowSessionFix()
                    apply(activity, "created")
                }

                override fun onActivityStarted(activity: Activity) {
                    pushLiveActivity(activity)
                }

                override fun onActivityResumed(activity: Activity) {
                    resumedActivityRef = WeakReference(activity)
                    pushLiveActivity(activity)
                    installWindowSessionFix()
                    apply(activity, "resume")
                }

                override fun onActivityDestroyed(activity: Activity) {
                    removeLiveActivity(activity)
                    if (resumedActivityRef?.get() === activity) {
                        resumedActivityRef = null
                    }
                    translucentApplied.remove(activity)
                }
            })
            Log.i(TAG, "window compat & inset fix installed")
        } catch (t: Throwable) {
            Log.w(TAG, "install", t)
        }
    }

    private fun pushLiveActivity(activity: Activity) {
        synchronized(liveActivities) {
            liveActivities.removeAll { ref ->
                val a = ref.get()
                a == null || a === activity || a.isFinishing || a.isDestroyed
            }
            liveActivities.add(WeakReference(activity))
        }
    }

    private fun removeLiveActivity(activity: Activity) {
        synchronized(liveActivities) {
            liveActivities.removeAll { ref ->
                val a = ref.get()
                a == null || a === activity || a.isDestroyed
            }
        }
    }

    private fun decorWindowTokenOf(act: Activity?): IBinder? {
        if (act == null || act.isFinishing || act.isDestroyed) return null
        return try {
            val decor = act.window?.decorView ?: return null
            if (!decor.isAttachedToWindow) return null
            decor.windowToken
        } catch (_: Throwable) {
            null
        }
    }

    private fun currentActivityWindowToken(): IBinder? {
        decorWindowTokenOf(resumedActivityRef?.get())?.let { return it }
        synchronized(liveActivities) {
            val it = liveActivities.listIterator(liveActivities.size)
            while (it.hasPrevious()) {
                val a = it.previous().get()
                if (a == null || a.isFinishing || a.isDestroyed) {
                    it.remove()
                    continue
                }
                decorWindowTokenOf(a)?.let { token -> return token }
            }
        }
        return findActivityThreadWindowToken()
    }

    private fun findActivityThreadWindowToken(): IBinder? {
        return try {
            val atCls = Class.forName("android.app.ActivityThread")
            val at = atCls.getMethod("currentActivityThread").invoke(null) ?: return null
            val f = atCls.getDeclaredField("mActivities").apply { isAccessible = true }
            val map = f.get(at) as? Map<*, *> ?: return null
            var fallbackToken: IBinder? = null
            for (rec in map.values) {
                if (rec == null) continue
                val rc = rec.javaClass
                val act = runCatching {
                    rc.getDeclaredField("activity").apply { isAccessible = true }.get(rec) as? Activity
                }.getOrNull()
                val token = decorWindowTokenOf(act) ?: continue
                val paused = runCatching {
                    rc.getDeclaredField("paused").apply { isAccessible = true }.getBoolean(rec)
                }.getOrDefault(false)
                if (!paused) return token
                if (fallbackToken == null) fallbackToken = token
            }
            fallbackToken
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun installWindowSessionFix() {
        try {
            if (!sessionHookAttempted) {
                val f = HookManager::class.java.getDeclaredField("mInjectors").apply { isAccessible = true }
                val injectors = f.get(HookManager.get()) as? Map<Class<*>, IInjectHook>
                val wmPair = injectors?.entries?.firstOrNull { it.key.simpleName == "IWindowManagerProxy" }
                val stub = wmPair?.value as? ClassInvocationStub
                if (stub != null) {
                    val mapF = ClassInvocationStub::class.java.getDeclaredField("mMethodHookMap")
                        .apply { isAccessible = true }
                    val map = mapF.get(stub) as? MutableMap<String, MethodHook>
                    if (map != null) {
                        val old = map["openSession"]
                        if (old !is OpenSessionHook) {
                            stub.addMethodHook("openSession", OpenSessionHook(old))
                        }
                        sessionHookAttempted = true
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "installWindowSessionFix hook", t)
        }
        wrapCachedGlobalSession()
    }

    private fun wrapCachedGlobalSession() {
        try {
            val wmgCls = Class.forName("android.view.WindowManagerGlobal")
            val f = wmgCls.getDeclaredField("sWindowSession").apply { isAccessible = true }
            val cur = f.get(null) ?: return
            val wrapped = wrapSessionIfNeeded(cur)
            if (wrapped != null && wrapped !== cur) {
                f.set(null, wrapped)
                CameraDiag.log("win@session wrapped cached WindowManagerGlobal.sWindowSession")
            }
        } catch (_: Throwable) {
        }
    }

    private fun wrapSessionIfNeeded(raw: Any?): Any? {
        if (raw == null) return null
        return try {
            if (Proxy.isProxyClass(raw.javaClass) && Proxy.getInvocationHandler(raw) is WindowSessionHandler) {
                return raw
            }
            val iface = Class.forName("android.view.IWindowSession")
            if (!iface.isInstance(raw)) return raw
            Proxy.newProxyInstance(
                iface.classLoader,
                arrayOf(iface),
                WindowSessionHandler(raw),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "wrapSessionIfNeeded", t)
            raw
        }
    }

    private class OpenSessionHook(private val old: MethodHook?) : MethodHook() {
        override fun hook(who: Any?, method: Method, args: Array<Any?>?): Any? {
            val res = if (old != null) {
                old.hook(who, method, args)
            } else {
                try {
                    method.invoke(who, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.cause ?: e
                }
            }
            return wrapSessionIfNeeded(res)
        }
    }

    private class WindowSessionHandler(private val base: Any) : InvocationHandler {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            if (method.declaringClass == Any::class.java) {
                return when (method.name) {
                    "equals" -> proxy === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "CloneWindowSessionProxy($base)"
                    else -> try {
                        method.invoke(base, *(args ?: emptyArray()))
                    } catch (e: InvocationTargetException) {
                        throw e.cause ?: e
                    }
                }
            }

            val lp = args?.firstOrNull { it is WindowManager.LayoutParams } as? WindowManager.LayoutParams
            val origType = lp?.type ?: 0
            val origToken = lp?.token
            val hostPkg = runCatching { BlackBoxCore.getHostPkg() }.getOrNull().orEmpty()
            var activeToken: IBinder? = null

            if (lp != null) {
                if (hostPkg.isNotEmpty()) {
                    lp.packageName = hostPkg
                }
                if (CloneWindowSessionPolicy.isWindowAddMethod(method.name)) {
                    val hostCtx = runCatching { BlackBoxCore.getContext() }.getOrNull()
                    val canDraw = hostCtx?.let { runCatching { OemAdapter.canDrawOverlay(it) }.getOrDefault(false) } ?: false
                    activeToken = currentActivityWindowToken()
                    val plan = CloneWindowSessionPolicy.planWindowParams(
                        origType,
                        Build.VERSION.SDK_INT,
                        canDraw,
                        origToken != null,
                        activeToken != null,
                    )
                    if (plan.changed) {
                        lp.type = plan.targetType
                        if (plan.attachActivityToken && activeToken != null) {
                            lp.token = activeToken
                        }
                        logSessionAdjust("plan", method.name, origType, lp.type, lp.token != null, canDraw)
                    }
                }
            }

            return try {
                val res = method.invoke(base, *(args ?: emptyArray()))
                if (res is Int &&
                    lp != null &&
                    CloneWindowSessionPolicy.isWindowAddMethod(method.name)
                ) {
                    val retryToken = activeToken ?: currentActivityWindowToken()
                    val alreadySame = (lp.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL &&
                        retryToken != null &&
                        (lp.token === retryToken || origToken === retryToken))
                    if (retryToken != null &&
                        CloneWindowSessionPolicy.shouldRetryAddResultAsAppPanel(
                            origType,
                            res,
                            true,
                            alreadySame,
                        )
                    ) {
                        lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                        lp.token = retryToken
                        if (hostPkg.isNotEmpty()) {
                            lp.packageName = hostPkg
                        }
                        logSessionAdjust("retry-ret($res)", method.name, origType, lp.type, true, false)
                        try {
                            return method.invoke(base, *(args ?: emptyArray()))
                        } catch (e2: InvocationTargetException) {
                            throw e2.cause ?: e2
                        }
                    }
                }
                res
            } catch (e: InvocationTargetException) {
                val cause = e.cause ?: e
                val retryToken = activeToken ?: currentActivityWindowToken()
                val alreadySame = (lp?.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL &&
                    retryToken != null &&
                    (lp.token === retryToken || origToken === retryToken))
                if (lp != null &&
                    CloneWindowSessionPolicy.isWindowAddMethod(method.name) &&
                    retryToken != null &&
                    !alreadySame &&
                    CloneWindowSessionPolicy.shouldRetryAsAppPanel(
                        origType,
                        true,
                        cause.javaClass.name,
                        cause.message,
                    )
                ) {
                    lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                    lp.token = retryToken
                    if (hostPkg.isNotEmpty()) {
                        lp.packageName = hostPkg
                    }
                    logSessionAdjust("retry-panel", method.name, origType, lp.type, true, false)
                    try {
                        return method.invoke(base, *args)
                    } catch (e2: InvocationTargetException) {
                        throw e2.cause ?: e2
                    }
                }
                throw cause
            }
        }
    }

    private fun logSessionAdjust(
        tag: String,
        methodName: String,
        origType: Int,
        newType: Int,
        hasToken: Boolean,
        canDraw: Boolean,
    ) {
        val key = "$tag|$methodName|$origType|$newType|$hasToken|$canDraw"
        if (sessionLogKeys.add(key)) {
            CameraDiag.log(
                "win@session $tag method=$methodName type=$origType->$newType hasToken=$hasToken canDraw=$canDraw",
            )
        }
    }

    fun apply(activity: Activity, where: String) {
        if (CloneCompatModePolicy.shouldSkipWindowInsets(CloneUniversalBinderFix.currentCompatRecord())) {
            return
        }
        try {
            val w = activity.window ?: return
            val styledFloating = readThemeBoolAttr(activity, android.R.attr.windowIsFloating)
            val styledTranslucent = readThemeBoolAttr(activity, android.R.attr.windowIsTranslucent)
            val isFloating = w.isFloating || styledFloating
            val attrs = w.attributes
            val isPopupOrTranslucent = CloneInsetPolicy.shouldSkipManualInsets(
                isFloating,
                styledTranslucent,
                attrs.width,
                attrs.height,
            )
            if (CloneInsetPolicy.shouldApplyTranslucentAtLifecycle(
                    where == "created",
                    isFloating,
                    styledTranslucent,
                ) && translucentApplied[activity] != true
            ) {
                translucentApplied[activity] = true
                ensureActivityTranslucent(activity, w)
            }
            if (isPopupOrTranslucent) {
                val key = "popup|${activity.javaClass.name}"
                if (insetLogged.add(key)) {
                    CameraDiag.log(
                        "win@$where ${activity.javaClass.simpleName} popup/floating/translucent " +
                            "(floating=$isFloating translucent=$styledTranslucent w=${attrs.width} h=${attrs.height}) — skip insets",
                    )
                }
                return
            }

            val enforced = readEdgeToEdgeEnforced(w)
            val manual = CloneInsetPolicy.useManualInsets(enforced, Build.VERSION.SDK_INT)
            val target = try { activity.applicationInfo.targetSdkVersion } catch (_: Throwable) { -1 }
            if (where == "created" || where == "resume") {
                val key = "log|$where|${activity.javaClass.name}"
                if (insetLogged.add(key)) {
                    CameraDiag.log(
                        "win@$where ${activity.javaClass.name} sdk=${Build.VERSION.SDK_INT} target=$target " +
                            "e2e=$enforced manual=$manual flags=0x${Integer.toHexString(attrs.flags)}",
                    )
                }
            }
            if (!manual) {
                if (isLegacyFullscreen(activity)) {
                    if (where == "created" || where == "resume") {
                        CameraDiag.log("win@$where ${activity.javaClass.simpleName} legacy fullscreen — skip insets")
                    }
                    return
                }
                applyLegacyDecorFits(w)
                return
            }
            val content = w.decorView.findViewById<View>(android.R.id.content)
            if (content == null) {
                CameraDiag.log("win@$where ${activity.javaClass.simpleName} no android.R.id.content")
                return
            }
            if (insetListenersInstalled[content] == true) {
                if (where == "resume" && content.isAttachedToWindow) {
                    content.requestApplyInsets()
                }
                return
            }
            insetListenersInstalled[content] = true
            // 使用原生 View.OnApplyWindowInsetsListener，避免宿主 androidx.core ViewCompat 向客户 View 写入 tag ID 冲突崩溃
            content.setOnApplyWindowInsetsListener { v, insets ->
                onNativeInsets(activity, v, insets)
            }
            if (content.isAttachedToWindow) {
                content.requestApplyInsets()
            } else {
                content.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        v.removeOnAttachStateChangeListener(this)
                        v.requestApplyInsets()
                    }
                    override fun onViewDetachedFromWindow(v: View) {}
                })
            }
        } catch (t: Throwable) {
            Log.w(TAG, "apply $where", t)
            CameraDiag.log("win@$where FAIL $t")
        }
    }

    private fun readThemeBoolAttr(activity: Activity, attr: Int): Boolean = try {
        val ta = activity.obtainStyledAttributes(intArrayOf(attr))
        val value = ta.getBoolean(0, false)
        ta.recycle()
        value
    } catch (_: Throwable) {
        false
    }

    private fun ensureActivityTranslucent(activity: Activity, w: Window) {
        try {
            w.setFormat(PixelFormat.TRANSLUCENT)
        } catch (_: Throwable) {
        }
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching { activity.setTranslucent(true) }
        } else {
            runCatching {
                val m = Activity::class.java.declaredMethods.firstOrNull {
                    it.name == "convertToTranslucent" && it.parameterTypes.size == 2
                }
                m?.apply { isAccessible = true }?.invoke(activity, null, null)
            }
        }
    }

    private fun readGuestLayoutHints(activity: Activity, content: View): CloneInsetPolicy.GuestLayoutHints {
        val guestTargetSdk = try {
            activity.applicationInfo.targetSdkVersion
        } catch (_: Throwable) {
            0
        }
        val w = activity.window
        val decor = w?.decorView
        @Suppress("DEPRECATION")
        val ui = decor?.systemUiVisibility ?: 0
        val attrs = w?.attributes
        val flags = attrs?.flags ?: 0
        @Suppress("DEPRECATION")
        val layoutFullscreen = (ui and View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN) != 0
        @Suppress("DEPRECATION")
        val layoutHideNavigation = (ui and View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION) != 0
        @Suppress("DEPRECATION")
        val translucentStatus = (flags and WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS) != 0 ||
            readThemeBoolAttr(activity, android.R.attr.windowTranslucentStatus)
        @Suppress("DEPRECATION")
        val translucentNavigation = (flags and WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION) != 0 ||
            readThemeBoolAttr(activity, android.R.attr.windowTranslucentNavigation)
        val shortEdgesCutout = Build.VERSION.SDK_INT >= 28 &&
            attrs?.layoutInDisplayCutoutMode == WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        val childFitsSystemWindows = (content as? ViewGroup)?.let { vg ->
            (0 until vg.childCount).any { idx -> vg.getChildAt(idx)?.fitsSystemWindows == true }
        } == true
        return CloneInsetPolicy.GuestLayoutHints(
            guestTargetSdk,
            layoutFullscreen,
            layoutHideNavigation,
            translucentStatus,
            translucentNavigation,
            shortEdgesCutout,
            childFitsSystemWindows,
        )
    }

    private fun onNativeInsets(activity: Activity, v: View, insets: WindowInsets): WindowInsets {
        val bars = if (Build.VERSION.SDK_INT >= 30) {
            val st = insets.getInsets(WindowInsets.Type.statusBars())
            val nv = insets.getInsets(WindowInsets.Type.navigationBars())
            val dc = insets.getInsets(WindowInsets.Type.displayCutout())
            val sb = insets.getInsets(WindowInsets.Type.systemBars())
            CloneInsetPolicy.Bars(
                insets.isVisible(WindowInsets.Type.statusBars()),
                insets.isVisible(WindowInsets.Type.navigationBars()),
                st.top,
                nv.bottom,
                dc.top,
                dc.bottom,
                dc.left,
                dc.right,
                sb.left,
                sb.right,
            )
        } else {
            @Suppress("DEPRECATION")
            val sysTop = insets.systemWindowInsetTop
            @Suppress("DEPRECATION")
            val sysBot = insets.systemWindowInsetBottom
            @Suppress("DEPRECATION")
            val sysLeft = insets.systemWindowInsetLeft
            @Suppress("DEPRECATION")
            val sysRight = insets.systemWindowInsetRight
            val dc = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
            CloneInsetPolicy.Bars(
                sysTop > 0,
                sysBot > 0,
                sysTop,
                sysBot,
                dc?.safeInsetTop ?: 0,
                dc?.safeInsetBottom ?: 0,
                dc?.safeInsetLeft ?: 0,
                dc?.safeInsetRight ?: 0,
                sysLeft,
                sysRight,
            )
        }
        val hints = readGuestLayoutHints(activity, v)
        val pad = CloneInsetPolicy.paddingForGuest(bars, hints)
        val hasPad = CloneInsetPolicy.consumeSystemBars(pad)
        if (hasPad) {
            if (v.paddingLeft != pad.left ||
                v.paddingTop != pad.top ||
                v.paddingRight != pad.right ||
                v.paddingBottom != pad.bottom
            ) {
                v.setPadding(pad.left, pad.top, pad.right, pad.bottom)
            }
            appliedManualPadding[v] = true
        } else if (appliedManualPadding.remove(v) == true) {
            if (v.paddingLeft != 0 || v.paddingTop != 0 || v.paddingRight != 0 || v.paddingBottom != 0) {
                v.setPadding(0, 0, 0, 0)
            }
        }
        val key = "${activity.javaClass.name}|$pad|${hints.layoutFullscreen}|${hints.layoutHideNavigation}"
        if (insetLogged.add(key)) {
            val diagLine = "win@insets ${activity.javaClass.simpleName} target=${hints.guestTargetSdk} " +
                "lfs=${hints.layoutFullscreen} lhn=${hints.layoutHideNavigation} " +
                "ts=${hints.translucentStatus} tn=${hints.translucentNavigation} " +
                "se=${hints.shortEdgesCutout} fits=${hints.childFitsSystemWindows} " +
                "stVis=${bars.statusVisible} nvVis=${bars.navVisible} pad=$pad"
            CameraDiag.log(diagLine)
            if (hostInsetLogCount.getAndIncrement() < 8) {
                CloneLaunchDiag.logHost("INFO", diagLine)
            }
        }
        if (!hasPad) {
            return insets
        }
        return if (Build.VERSION.SDK_INT >= 30) {
            val origSys = insets.getInsets(WindowInsets.Type.systemBars())
            val origSt = insets.getInsets(WindowInsets.Type.statusBars())
            val origNv = insets.getInsets(WindowInsets.Type.navigationBars())
            val origDc = insets.getInsets(WindowInsets.Type.displayCutout())
            val b = WindowInsets.Builder(insets)
            if (pad.top > 0) {
                b.setInsets(
                    WindowInsets.Type.statusBars(),
                    android.graphics.Insets.of(origSt.left, 0, origSt.right, origSt.bottom),
                )
            }
            if (pad.bottom > 0) {
                b.setInsets(
                    WindowInsets.Type.navigationBars(),
                    android.graphics.Insets.of(origNv.left, origNv.top, origNv.right, 0),
                )
            }
            b.setInsets(
                WindowInsets.Type.systemBars(),
                android.graphics.Insets.of(
                    if (pad.left > 0) 0 else origSys.left,
                    if (pad.top > 0) 0 else origSys.top,
                    if (pad.right > 0) 0 else origSys.right,
                    if (pad.bottom > 0) 0 else origSys.bottom,
                ),
            )
            b.setInsets(
                WindowInsets.Type.displayCutout(),
                android.graphics.Insets.of(
                    if (pad.left > 0) 0 else origDc.left,
                    if (pad.top > 0) 0 else origDc.top,
                    if (pad.right > 0) 0 else origDc.right,
                    if (pad.bottom > 0) 0 else origDc.bottom,
                ),
            )
            b.build()
        } else {
            @Suppress("DEPRECATION")
            insets.consumeSystemWindowInsets()
        }
    }

    /** API 34 及未强制 edge-to-edge 的窗口：decorFits 仍然有效，不要再叠加手动 padding。 */
    private fun applyLegacyDecorFits(w: Window) {
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching { w.setDecorFitsSystemWindows(true) }
        }
        try {
            @Suppress("DEPRECATION")
            w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
            @Suppress("DEPRECATION")
            w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        } catch (_: Throwable) {}
        val decor = w.decorView
        @Suppress("DEPRECATION")
        val ui = decor.systemUiVisibility
        @Suppress("DEPRECATION")
        val cleared = ui and (
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            ).inv()
        if (cleared != ui) {
            @Suppress("DEPRECATION")
            decor.systemUiVisibility = cleared
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                val lp = w.attributes
                if (lp.layoutInDisplayCutoutMode ==
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                ) {
                    lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                    w.attributes = lp
                }
            } catch (_: Throwable) {}
        }
    }

    private fun readEdgeToEdgeEnforced(window: Window): Boolean? {
        var c: Class<*>? = window.javaClass
        while (c != null) {
            try {
                val f = c.getDeclaredField("mEdgeToEdgeEnforced")
                f.isAccessible = true
                return f.getBoolean(window)
            } catch (_: Throwable) {}
            c = c.superclass
        }
        return null
    }

    /** 仅用于尚未强制 edge-to-edge 的系统。旗标为真且状态栏真被藏起时不改。 */
    private fun isLegacyFullscreen(activity: Activity): Boolean {
        val w = activity.window ?: return false
        val attrs = w.attributes
        @Suppress("DEPRECATION")
        if (attrs.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN != 0) return true
        if (readThemeBoolAttr(activity, android.R.attr.windowFullscreen)) return true
        val decor = w.decorView
        @Suppress("DEPRECATION")
        val ui = decor.systemUiVisibility
        @Suppress("DEPRECATION")
        if (ui and View.SYSTEM_UI_FLAG_IMMERSIVE != 0) return true
        @Suppress("DEPRECATION")
        if (ui and View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY != 0) return true
        @Suppress("DEPRECATION")
        if (ui and View.SYSTEM_UI_FLAG_FULLSCREEN != 0 &&
            ui and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0
        ) return true
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val root = decor.rootWindowInsets
                if (root != null && !root.isVisible(android.view.WindowInsets.Type.statusBars())) {
                    return true
                }
            } catch (_: Throwable) {}
        }
        return false
    }
}
