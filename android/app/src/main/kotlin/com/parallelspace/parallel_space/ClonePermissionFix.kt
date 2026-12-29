package com.parallelspace.parallel_space

import android.os.Build
import android.os.IBinder
import android.os.Process
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub
import top.niunaijun.blackbox.fake.hook.HookManager
import top.niunaijun.blackbox.fake.hook.IInjectHook
import top.niunaijun.blackbox.fake.hook.MethodHook
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * 分身进程里的运行时权限 / 相机修复（1.3.28–1.3.31）。
 *
 * 根因：
 * - 分身进程真实 uid 是宿主 uid，但 Bcore 把 Binder 调用里的 uid 换成虚拟 BUid、包名是分身包名。
 * - Android 14/15 的 checkSelfPermission 走 IActivityManager.checkPermissionForDevice /
 *   IPermissionManager.checkPermission，Bcore 没挂这些方法 → DENIED，授权弹窗又不弹。
 * - Bcore 完全没代理 media.camera → cameraserver 拒连 → 预览全黑。
 * - Bcore 的 AppOps NoteOp 只对麦克风类 op 直接放行，CAMERA 的 noteOp 仍带分身身份走系统 →
 *   部分机型（尤其 HyperOS）在 connect 成功后 noteOp 失败，画面仍黑。
 *
 * 1.3.32：真正的黑屏根因是我们把 cameraserver 调用里的 AttributionSourceState.uid/pid 从
 * USE_CALLING_UID/PID(-1) 改成了宿主 uid / myPid，Android 16 cameraserver 视为非可信转发
 * （errorNotTrusted）。见 CameraAttributionPolicy。
 *
 * 1.3.30：AppOps CAMERA 曾无条件 MODE_ALLOWED。宿主拒绝时那是假授权，1.3.31 去掉。
 * 分身第一次 resume 只记录相机 id，不再 openCamera（1.3.30 的探测会占住相机，
 * 但 1.3.28/29 没有这段也黑屏，所以这不是黑屏根因）。
 */
object ClonePermissionFix {
    private const val TAG = "ClonePermFix"

    val DANGEROUS: Set<String> = setOf(
        "android.permission.CAMERA",
        "android.permission.RECORD_AUDIO",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_BACKGROUND_LOCATION",
        "android.permission.ACCESS_MEDIA_LOCATION",
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.WRITE_EXTERNAL_STORAGE",
        "android.permission.READ_MEDIA_IMAGES",
        "android.permission.READ_MEDIA_VIDEO",
        "android.permission.READ_MEDIA_AUDIO",
        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
        "android.permission.READ_CONTACTS",
        "android.permission.WRITE_CONTACTS",
        "android.permission.GET_ACCOUNTS",
        "android.permission.READ_CALENDAR",
        "android.permission.WRITE_CALENDAR",
        "android.permission.READ_PHONE_STATE",
        "android.permission.READ_PHONE_NUMBERS",
        "android.permission.CALL_PHONE",
        "android.permission.BODY_SENSORS",
        "android.permission.ACTIVITY_RECOGNITION",
        "android.permission.BLUETOOTH_CONNECT",
        "android.permission.BLUETOOTH_SCAN",
        "android.permission.BLUETOOTH_ADVERTISE",
        "android.permission.NEARBY_WIFI_DEVICES",
        "android.permission.POST_NOTIFICATIONS",
    )

    /** 宿主启动分身前需要向系统申请的（不含后台定位，需单独授权）。 */
    val REQUESTABLE: Set<String> = DANGEROUS - "android.permission.ACCESS_BACKGROUND_LOCATION"

    @Volatile private var lifecycleAdded = false
    @Volatile private var cameraStub: CameraServiceStub? = null
    @Volatile private var appOpsStub: AppOpsServiceStub? = null
    @Volatile private var probed = false
    private var opLogged = 0
    private var appOpsDiagLogs = 0

    /**
     * Camera1（android.hardware.Camera.open）在 native 里直接连 cameraserver，不经 Java 代理，
     * 包名来自 ActivityThread.currentOpPackageName() / Context.getOpPackageName()。
     */
    fun checkOpPackage(ctx: android.content.Context?, where: String) {
        if (ctx == null) return
        try {
            val host = BlackBoxCore.getHostPkg()
            val op = try { ctx.opPackageName } catch (_: Throwable) { null }
            val cur = try {
                Class.forName("android.app.ActivityThread").getMethod("currentOpPackageName").invoke(null) as? String
            } catch (_: Throwable) { null }
            val attr = if (Build.VERSION.SDK_INT >= 31) try {
                ctx.attributionSource.let { "${it.packageName}/${it.uid}" }
            } catch (_: Throwable) { "?" } else "-"
            val bad = (op != null && op != host) || (cur != null && cur != host)
            if (bad || opLogged < 3) {
                opLogged++
                CameraDiag.log(
                    "opPkg@$where op=$op current=$cur attr=$attr host=$host/${BlackBoxCore.getHostUid()} " +
                        "bUid=${try { BlackBoxCore.getBUid() } catch (_: Throwable) { -1 }} " +
                        "sdk=${Build.VERSION.SDK_INT} ${Build.MANUFACTURER}/${Build.MODEL}"
                )
            }
            if (bad) {
                var c: android.content.Context? = ctx
                while (c is android.content.ContextWrapper) {
                    try { top.niunaijun.blackbox.utils.compat.ContextCompat.fix(c) } catch (_: Throwable) {}
                    c = c.baseContext
                }
                try { top.niunaijun.blackbox.utils.compat.ContextCompat.fix(ctx.applicationContext) } catch (_: Throwable) {}
                CameraDiag.log("opPkg fixed → ${try { ctx.opPackageName } catch (_: Throwable) { "?" }}")
            }
        } catch (t: Throwable) { CameraDiag.log("checkOpPackage $where: $t") }
    }

    fun install() {
        try {
            if (!BlackBoxCore.get().isBlackProcess) return
        } catch (_: Throwable) { return }
        apply()
        if (!lifecycleAdded) {
            lifecycleAdded = true
            try {
                BlackBoxCore.get().addAppLifecycleCallback(object :
                    top.niunaijun.blackbox.app.configuration.AppLifecycleCallback() {
                    override fun beforeApplicationOnCreate(p: String?, pn: String?, a: android.app.Application?, u: Int) {
                        apply()
                        checkOpPackage(a, "beforeOnCreate")
                    }
                    override fun afterApplicationOnCreate(p: String?, pn: String?, a: android.app.Application?, u: Int) {
                        apply()
                        checkOpPackage(a, "afterOnCreate")
                    }
                    override fun onActivityCreated(act: android.app.Activity, b: android.os.Bundle?) {
                        checkOpPackage(act, "created ${act.javaClass.simpleName}")
                        ensureAppOpsProxy(act)
                    }
                    override fun onActivityResumed(act: android.app.Activity) {
                        checkOpPackage(act, "resume ${act.javaClass.simpleName}")
                        // 代理可能被其它代码清掉，resume 时再确保一次
                        ensureAppOpsProxy(act)
                        ensureCameraProxy()
                        probeOnce(act)
                    }
                })
            } catch (t: Throwable) { Log.w(TAG, "lifecycle", t) }
        }
    }

    private fun apply() {
        try {
            val injectors = injectors() ?: return
            for ((cls, hook) in injectors) {
                val stub = hook as? ClassInvocationStub ?: continue
                when (cls.simpleName) {
                    "IActivityManagerProxy" -> listOf(
                        "checkPermission", "checkPermissionForDevice", "checkPermissionWithToken",
                    ).forEach { wrap(stub, it, Kind.UID) }
                    "IPackageManagerProxy" -> {
                        wrap(stub, "checkPermission", Kind.PKG_USER)
                        wrap(stub, "checkUidPermission", Kind.UID)
                    }
                    "IPermissionManagerProxy" -> {
                        wrap(stub, "checkPermission", Kind.PKG_USER)
                        wrap(stub, "checkUidPermission", Kind.UID)
                    }
                    "IAppOpsManagerProxy" -> listOf(
                        "noteOp", "noteOpNoThrow", "noteOperation", "noteProxyOperation",
                        "startOp", "startOpNoThrow", "startOperation", "startProxyOperation",
                        "checkOp", "checkOpNoThrow", "checkOperation", "unsafeCheckOp",
                    ).forEach { wrapCameraOp(stub, it) }
                }
            }
        } catch (t: Throwable) { Log.w(TAG, "perm hooks", t) }
        ensureAppOpsProxy(null)
        ensureCameraProxy()
    }

    private fun logAppOpsDiag(msg: String) {
        synchronized(this) {
            if (appOpsDiagLogs >= 12) return
            appOpsDiagLogs++
        }
        Log.w(TAG, msg)
    }

    private fun ensureAppOpsProxy(ctx: android.content.Context?) {
        try {
            val sm = Class.forName("android.os.ServiceManager")
            val cur = appOpsStub
            if (cur != null) {
                if (!cur.isAlive()) {
                    try {
                        val cacheField = sm.getDeclaredField("sCache").apply { isAccessible = true }
                        @Suppress("UNCHECKED_CAST")
                        val cache = cacheField.get(null) as? MutableMap<String, Any?>
                        cache?.remove(AppOpsServiceStub.NAME)
                    } catch (_: Throwable) {}
                    appOpsStub = null
                } else {
                    try {
                        val b = sm.getMethod("getService", String::class.java).invoke(null, AppOpsServiceStub.NAME)
                        if (b !== cur) {
                            cur.injectHook()
                        }
                    } catch (_: Throwable) {}
                    patchAppOpsManagerService(ctx, cur.proxyInvocation)
                    return
                }
            }
            val s = AppOpsServiceStub.create() ?: return
            s.injectHook()
            appOpsStub = s
            patchAppOpsManagerService(ctx, s.proxyInvocation)
        } catch (t: Throwable) {
            logAppOpsDiag("appops hook FAIL: $t")
        }
    }

    private fun patchAppOpsManagerService(ctx: android.content.Context?, proxy: Any?) {
        if (proxy == null) return
        val targets = listOfNotNull(ctx, try { BlackBoxCore.getContext() } catch (_: Throwable) { null })
        for (c in targets) {
            try {
                val mgr = c.getSystemService(android.content.Context.APP_OPS_SERVICE) ?: continue
                var curCls: Class<*>? = mgr.javaClass
                while (curCls != null && curCls != Any::class.java) {
                    try {
                        val f = curCls.getDeclaredField("mService").apply { isAccessible = true }
                        if (f.get(mgr) !== proxy) f.set(mgr, proxy)
                        break
                    } catch (_: NoSuchFieldException) {
                        curCls = curCls.superclass
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    private fun ensureCameraProxy() {
        try {
            val sm = Class.forName("android.os.ServiceManager")
            val cur = cameraStub
            if (cur != null) {
                if (!cur.isAlive()) {
                    CameraDiag.log("media.camera binder dead, recreating")
                    try {
                        val cacheField = sm.getDeclaredField("sCache").apply { isAccessible = true }
                        @Suppress("UNCHECKED_CAST")
                        val cache = cacheField.get(null) as? MutableMap<String, Any?>
                        cache?.remove(CameraServiceStub.NAME)
                    } catch (_: Throwable) {}
                    cameraStub = null
                } else {
                    // 确认 ServiceManager 缓存仍是我们的代理
                    try {
                        val b = sm.getMethod("getService", String::class.java).invoke(null, CameraServiceStub.NAME)
                        if (b !== cur) {
                            CameraDiag.log("media.camera cache lost, re-inject")
                            cur.injectHook()
                            resetCameraManagerCache()
                        }
                    } catch (_: Throwable) {}
                    return
                }
            }
            val s = CameraServiceStub.create() ?: return
            s.injectHook()
            cameraStub = s
            resetCameraManagerCache()
            CameraDiag.log("media.camera proxy installed")
        } catch (t: Throwable) {
            Log.w(TAG, "camera hook", t)
            CameraDiag.log("camera hook FAIL $t")
        }
    }

    /**
     * 分身进程首次 resume：只列相机 id 和包名，不 openCamera。
     * 1.3.30 在这里打开相机会和扫码抢设备；1.3.28/29 没有打开也黑屏，所以打开不能当修复。
     */
    private fun probeOnce(act: android.app.Activity) {
        if (probed) return
        probed = true
        Thread({
            try {
                val host = BlackBoxCore.getHostPkg()
                val target = try { act.applicationInfo.targetSdkVersion } catch (_: Throwable) { -1 }
                val cm = act.applicationContext.getSystemService(android.hardware.camera2.CameraManager::class.java)
                val ids = try { cm.cameraIdList.toList() } catch (t: Throwable) {
                    CameraDiag.log("probe getCameraIdList FAIL $t"); return@Thread
                }
                CameraDiag.log(
                    "probe ids=${ids.joinToString()} op=${try { act.opPackageName } catch (_: Throwable) { "?" }} " +
                        "host=$host sdk=${Build.VERSION.SDK_INT} target=$target open=skipped"
                )
            } catch (t: Throwable) {
                CameraDiag.log("probe FAIL $t")
            }
        }, "alterego-cam-probe").start()
    }

    /** 宿主上下文上的真实授权。读不到就返回 null，调用方不得据此放行。 */
    private fun hostCameraGranted(): Boolean? = try {
        val ctx = BlackBoxCore.getContext() ?: return null
        ctx.checkSelfPermission(android.Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) { null }

    private var cameraOpLogs = 0

    private fun logCameraOp(msg: String) {
        synchronized(this) {
            if (cameraOpLogs >= 8) return
            cameraOpLogs++
        }
        CameraDiag.log(msg)
    }

    @Suppress("UNCHECKED_CAST")
    private fun injectors(): Map<Class<*>, IInjectHook>? {
        val f = HookManager::class.java.getDeclaredField("mInjectors").apply { isAccessible = true }
        return (f.get(HookManager.get()) as? Map<Class<*>, IInjectHook>)?.toMap()
    }

    private enum class Kind { UID, PKG_USER }

    @Suppress("UNCHECKED_CAST")
    private fun wrap(stub: ClassInvocationStub, name: String, kind: Kind) {
        val mapF = ClassInvocationStub::class.java.getDeclaredField("mMethodHookMap").apply { isAccessible = true }
        val map = mapF.get(stub) as? MutableMap<String, MethodHook> ?: return
        val old = map[name]
        if (old is PermHook) return
        stub.addMethodHook(name, PermHook(old, kind))
    }

    @Suppress("UNCHECKED_CAST")
    private fun wrapCameraOp(stub: ClassInvocationStub, name: String) {
        val mapF = ClassInvocationStub::class.java.getDeclaredField("mMethodHookMap").apply { isAccessible = true }
        val map = mapF.get(stub) as? MutableMap<String, MethodHook> ?: return
        val old = map[name]
        if (old is CameraOpHook) return
        stub.addMethodHook(name, CameraOpHook(old))
    }

    private val albumStatExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "ae-album-stat").apply { isDaemon = true }
    }
    @Volatile private var lastAlbumStatAt = 0L

    private fun currentAlbumIsolationRecord(): Triple<java.io.File, String, Int>? {
        return try {
            if (!BlackBoxCore.get().isBlackProcess) return null
            val pkg = top.niunaijun.blackbox.app.BActivityThread.getAppPackageName()?.trim().orEmpty()
            val host = BlackBoxCore.getHostPkg()
            if (pkg.isEmpty() || pkg == host) return null
            val uid = top.niunaijun.blackbox.app.BActivityThread.getUserId().coerceAtLeast(0)
            val dir = BlackBoxCore.getContext()?.filesDir ?: return null
            Triple(dir, pkg, uid)
        } catch (_: Throwable) {
            null
        }
    }

    private fun recordAlbumBlock(dir: java.io.File, pkg: String, uid: Int) {
        val now = System.currentTimeMillis()
        if (now - lastAlbumStatAt < 2000L) return
        lastAlbumStatAt = now
        albumStatExecutor.execute {
            runCatching { ClonePrivacyFile.incrementBlockedMedia(dir, pkg, uid, System.currentTimeMillis()) }
        }
    }

    private class PermHook(private val old: MethodHook?, private val kind: Kind) : MethodHook() {
        override fun hook(who: Any?, method: Method, args: Array<Any?>?): Any? {
            val perm = args?.firstOrNull { it is String && it.startsWith("android.permission.") } as? String
            if (perm != null) {
                val ctxInfo = currentAlbumIsolationRecord()
                if (ctxInfo != null) {
                    val rec = ClonePrivacyFile.get(ctxInfo.first, ctxInfo.second, ctxInfo.third)
                    if (ClonePrivacyPolicy.isAlbumPermissionBlocked(rec, perm)) {
                        recordAlbumBlock(ctxInfo.first, ctxInfo.second, ctxInfo.third)
                        return android.content.pm.PackageManager.PERMISSION_DENIED
                    }
                }
            }
            if (args != null && perm != null && perm in DANGEROUS) {
                val fixed = args.copyOf()
                val hostUid = BlackBoxCore.getHostUid()
                val bUid = try { BlackBoxCore.getBUid() } catch (_: Throwable) { -2 }
                val appPkg = try { BlackBoxCore.getAppPackageName() } catch (_: Throwable) { null }
                val types = method.parameterTypes
                var lastIntIdx = -1
                for (i in fixed.indices) {
                    val v = fixed[i]
                    if (v is String && v != perm && (v == appPkg)) fixed[i] = BlackBoxCore.getHostPkg()
                    if (types.getOrNull(i) == Int::class.javaPrimitiveType) {
                        lastIntIdx = i
                        if (kind == Kind.UID && (v == bUid || v == Process.myUid())) fixed[i] = hostUid
                    }
                }
                if (kind == Kind.PKG_USER && lastIntIdx >= 0) fixed[lastIntIdx] = BlackBoxCore.getHostUserId()
                return try {
                    method.invoke(who, *fixed)
                } catch (e: InvocationTargetException) {
                    throw e.cause ?: e
                }
            }
            return if (old != null) old.hook(who, method, args) else try {
                method.invoke(who, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) { throw e.cause ?: e }
        }
    }

    /**
     * AppOps 共享判定与跨版本返回对象构造：
     * Android 11-17 的 noteOperation / noteProxyOperation / startOperation / startProxyOperation
     * 返回 SyncNotedAppOp，绝对不能像 Bcore 原生 IAppOpsManagerProxy 那样直接返回 Integer(0)。
     */
    private fun safeModeResult(method: Method, mode: Int, opName: String?, hostPkg: String?, opCode: Int): Any? {
        return when (CloneAppOpsPolicy.classifyReturnType(method.returnType.name)) {
            CloneAppOpsPolicy.ReturnKind.INT_MODE -> mode
            CloneAppOpsPolicy.ReturnKind.BOOLEAN -> (mode == android.app.AppOpsManager.MODE_ALLOWED)
            CloneAppOpsPolicy.ReturnKind.SYNC_NOTED_OP -> buildSyncNotedAppOp(mode, opName, hostPkg, opCode)
            CloneAppOpsPolicy.ReturnKind.OTHER -> null
        }
    }

    private fun buildSyncNotedAppOp(mode: Int, opName: String?, hostPkg: String?, opCode: Int): Any? {
        return try {
            val cls = Class.forName("android.app.SyncNotedAppOp")
            val safeOp = opName ?: android.app.AppOpsManager.OPSTR_COARSE_LOCATION
            val safePkg = hostPkg ?: try { BlackBoxCore.getHostPkg() } catch (_: Throwable) { "android" }
            val safeCode = if (opCode >= 0) opCode else 0
            // 优先匹配 4 参 (int opMode, int opCode, String attributionTag, String packageName) —— API 31+；
            // 注意 API 30 的 2 参构造是 (int opCode, String attributionTag)，会固定填 MODE_ALLOWED。
            for (c in cls.declaredConstructors) {
                val p = c.parameterTypes
                if (p.size == 1 && p[0].name == "android.os.Parcel") continue
                try {
                    c.isAccessible = true
                    if (p.size == 4 && p[0] == java.lang.Integer.TYPE && p[1] == java.lang.Integer.TYPE &&
                        p[2] == String::class.java && p[3] == String::class.java
                    ) {
                        return c.newInstance(mode, safeCode, null, safePkg)
                    }
                    if (p.size == 4 && p[0] == java.lang.Integer.TYPE &&
                        p[1] == String::class.java && p[2] == String::class.java && p[3] == String::class.java
                    ) {
                        return c.newInstance(mode, safeOp, null, safePkg)
                    }
                    if (p.size == 3 && p[0] == java.lang.Integer.TYPE &&
                        p[1] == String::class.java && p[2] == String::class.java
                    ) {
                        return c.newInstance(mode, null, safePkg)
                    }
                    if (p.size == 2 && p[0] == java.lang.Integer.TYPE && p[1] == String::class.java) {
                        return c.newInstance(mode, safeOp)
                    }
                } catch (_: Throwable) {}
            }
            for (c in cls.declaredConstructors) {
                val p = c.parameterTypes
                if (p.isEmpty() || p[0] != java.lang.Integer.TYPE) continue
                if (p.any { it.name == "android.os.Parcel" }) continue
                try {
                    c.isAccessible = true
                    val ctorArgs = Array<Any?>(p.size) { idx ->
                        when {
                            idx == 0 -> mode
                            p[idx] == java.lang.Integer.TYPE -> safeCode
                            p[idx] == String::class.java -> if (idx == p.lastIndex) safePkg else safeOp
                            else -> null
                        }
                    }
                    return c.newInstance(*ctorArgs)
                } catch (_: Throwable) {}
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun opCodeArg(methodName: String, args: Array<Any?>?): Int {
        if (args.isNullOrEmpty()) return -1
        if (methodName == "checkPackage") return -1
        val a0 = args[0]
        if (a0 is Int && a0 in 0..500) return a0
        if (a0 is android.os.IBinder) {
            val a1 = args.getOrNull(1)
            if (a1 is Int && a1 in 0..500) return a1
        }
        return -1
    }

    private fun opPublicName(methodName: String, args: Array<Any?>?): String? {
        if (args.isNullOrEmpty() || methodName == "checkPackage") return null
        return try {
            val candidate = if (args[0] is android.os.IBinder) args.getOrNull(1) else args[0]
            when (candidate) {
                is Int -> {
                    if (candidate !in 0..500) return null
                    val m = Class.forName("android.app.AppOpsManager")
                        .getMethod("opToPublicName", Int::class.javaPrimitiveType)
                    m.invoke(null, candidate) as? String
                }
                is String -> candidate
                else -> null
            }
        } catch (_: Throwable) { null }
    }

    private fun rewriteAppOpsArgs(a: Array<Any?>) {
        val hostPkg = BlackBoxCore.getHostPkg()
        val hostUid = BlackBoxCore.getHostUid()
        val appPkg = try { BlackBoxCore.getAppPackageName() } catch (_: Throwable) { null }
        val bUid = try { BlackBoxCore.getBUid() } catch (_: Throwable) { -2 }
        for (i in a.indices) {
            when (val v = a[i]) {
                is String -> if (v == appPkg || (v != hostPkg && looksLikePackage(v))) a[i] = hostPkg
                is Int -> if (bUid > 0 && v == bUid) a[i] = hostUid
                else -> if (v != null) {
                    val n = v.javaClass.name
                    if (n.endsWith("AttributionSource") || n.endsWith("AttributionSourceState")) {
                        fixAttributionObject(v, hostPkg, hostUid)
                    }
                }
            }
        }
    }

    private fun handleAppOpsCall(
        who: Any?,
        method: Method,
        args: Array<Any?>?,
        fallbackOld: MethodHook?,
    ): Any? {
        val opName = opPublicName(method.name, args)
        val opCode = opCodeArg(method.name, args)
        val hostPkg = try { BlackBoxCore.getHostPkg() } catch (_: Throwable) { null }
        val callKind = CloneAppOpsPolicy.classifyCall(method.name)

        if (opName != null) {
            val ctxInfo = currentAlbumIsolationRecord()
            if (ctxInfo != null) {
                val rec = ClonePrivacyFile.get(ctxInfo.first, ctxInfo.second, ctxInfo.third)
                if (ClonePrivacyPolicy.isAlbumOpBlocked(rec, opName)) {
                    val res = safeModeResult(method, android.app.AppOpsManager.MODE_IGNORED, opName, hostPkg, opCode)
                    if (res != null || method.returnType == Void.TYPE) {
                        recordAlbumBlock(ctxInfo.first, ctxInfo.second, ctxInfo.third)
                        return res
                    }
                }
            }
        }

        val cameraOp = opName != null && opName.uppercase().contains("CAMERA")
        if (cameraOp && (callKind == CloneAppOpsPolicy.CallKind.CHECK_OR_NOTE ||
                callKind == CloneAppOpsPolicy.CallKind.START)) {
            val granted = hostCameraGranted()
            val forced = CameraOpDecision.forceModeAllowed(true, granted)
            if (forced != null) {
                val res = safeModeResult(method, forced, opName, hostPkg, opCode)
                if (res != null) {
                    logCameraOp("AppOps ${method.name} $opName → ALLOWED hostGranted=true")
                    return res
                }
            }
            logCameraOp("AppOps ${method.name} $opName hostGranted=$granted — system")
        }

        val fixed = args?.copyOf()
        if (fixed != null) {
            try { rewriteAppOpsArgs(fixed) } catch (_: Throwable) {}
        }

        return try {
            val rawRes = if (fallbackOld != null && !cameraOp &&
                CloneAppOpsPolicy.classifyReturnType(method.returnType.name) != CloneAppOpsPolicy.ReturnKind.SYNC_NOTED_OP
            ) {
                fallbackOld.hook(who, method, fixed)
            } else {
                method.invoke(who, *(fixed ?: emptyArray()))
            }
            if (rawRes == null &&
                CloneAppOpsPolicy.classifyReturnType(method.returnType.name) == CloneAppOpsPolicy.ReturnKind.SYNC_NOTED_OP
            ) {
                safeModeResult(method, android.app.AppOpsManager.MODE_ALLOWED, opName, hostPkg, opCode)
            } else {
                rawRes
            }
        } catch (e: InvocationTargetException) {
            val c = e.cause ?: e
            logAppOpsDiag("AppOps ${method.name} op=$opName FAIL ${c.javaClass.simpleName}: ${c.message}")
            if (CloneAppOpsPolicy.shouldFallbackAllowOnError(method.name, method.returnType.name)) {
                return safeModeResult(method, android.app.AppOpsManager.MODE_ALLOWED, opName, hostPkg, opCode)
            }
            if (CloneAppOpsPolicy.shouldSwallowOnError(method.name)) {
                return null
            }
            throw c
        } catch (t: Throwable) {
            logAppOpsDiag("AppOps ${method.name} op=$opName ERR ${t.javaClass.simpleName}: ${t.message}")
            if (CloneAppOpsPolicy.shouldFallbackAllowOnError(method.name, method.returnType.name)) {
                return safeModeResult(method, android.app.AppOpsManager.MODE_ALLOWED, opName, hostPkg, opCode)
            }
            if (CloneAppOpsPolicy.shouldSwallowOnError(method.name)) {
                return null
            }
            throw t
        }
    }

    /** AppOps 服务代理：直接接管 ServiceManager("appops") 与 AppOpsManager.mService，绕过 Bcore 的无条件 int 返回。 */
    class AppOpsServiceStub private constructor(private val raw: IBinder) : BinderInvocationStub(raw) {
        companion object {
            const val NAME = android.content.Context.APP_OPS_SERVICE

            fun create(): AppOpsServiceStub? {
                val sm = Class.forName("android.os.ServiceManager")
                val b = sm.getMethod("getService", String::class.java).invoke(null, NAME) as? IBinder ?: return null
                if (b is AppOpsServiceStub) return b
                val realBinder = unwrapBinder(b) ?: return null
                return AppOpsServiceStub(realBinder)
            }

            private fun unwrapBinder(binder: IBinder): IBinder? {
                var cur: IBinder? = binder
                var depth = 0
                while (cur is BinderInvocationStub && depth < 4) {
                    depth++
                    val next = try {
                        val f = BinderInvocationStub::class.java.getDeclaredField("mBaseBinder").apply { isAccessible = true }
                        f.get(cur) as? IBinder
                    } catch (_: Throwable) {
                        null
                    }
                    if (next == null || next === cur) break
                    cur = next
                }
                return cur
            }
        }

        override fun getWho(): Any? {
            val stub = Class.forName("com.android.internal.app.IAppOpsService\$Stub")
            return stub.getMethod("asInterface", IBinder::class.java).invoke(null, raw)
        }

        override fun inject(base: Any?, proxy: Any?) {
            patchAppOpsManagerService(null, proxy)
            replaceSystemService(NAME)
        }

        fun isAlive(): Boolean = try {
            raw.isBinderAlive
        } catch (_: Throwable) {
            false
        }

        override fun isBadEnv(): Boolean = !isAlive()

        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            return handleAppOpsCall(base, method, args, null)
        }
    }

    /** 兜底 hook（若仍有调用走到 Bcore 原有 IAppOpsManagerProxy 时生效）。 */
    private class CameraOpHook(private val old: MethodHook?) : MethodHook() {
        override fun hook(who: Any?, method: Method, args: Array<Any?>?): Any? {
            return handleAppOpsCall(who, method, args, old)
        }
    }

    /** cameraserver 代理：所有调用里的包名 / uid / AttributionSource* 改为宿主。 */
    class CameraServiceStub private constructor(binder: IBinder) : BinderInvocationStub(binder) {
        private val raw = binder
        companion object {
            const val NAME = "media.camera"
            fun create(): CameraServiceStub? {
                val sm = Class.forName("android.os.ServiceManager")
                val b = sm.getMethod("getService", String::class.java).invoke(null, NAME) as? IBinder ?: return null
                if (b is CameraServiceStub) return b
                if (b is BinderInvocationStub) {
                    CameraDiag.log("media.camera already proxied by ${b.javaClass.simpleName}")
                    // 仍包一层我们的，确保 fixArgs 生效
                }
                return CameraServiceStub(b)
            }
        }

        override fun getWho(): Any? {
            val stub = Class.forName("android.hardware.ICameraService\$Stub")
            return stub.getMethod("asInterface", IBinder::class.java).invoke(null, raw)
        }

        override fun inject(base: Any?, proxy: Any?) {
            replaceSystemService(NAME)
        }

        fun isAlive(): Boolean = try {
            raw.isBinderAlive
        } catch (_: Throwable) {
            false
        }

        override fun isBadEnv(): Boolean = !isAlive()

        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            val name = method.name
            val interesting = name.startsWith("connect") || name == "getNumberOfCameras" || name.startsWith("getCameraInfo") ||
                name == "getCameraCharacteristics" || name == "addListener" || name == "addListenerForDevice" ||
                name.startsWith("is") || name.startsWith("supports")
            val orig = args?.copyOf()
            val connect = name.startsWith("connect")
            val before = if (connect && args != null) args.filter { isAss(it) }.joinToString { CameraDiag.summarize(it) } else ""
            if (args != null) {
                try { fixArgs(name, args) } catch (t: Throwable) { CameraDiag.log("fixArgs $name: $t") }
            }
            if (interesting) CameraDiag.log("-> $name(" + (args?.joinToString { CameraDiag.summarize(it) } ?: "") + ")")
            if (connect && args != null) {
                // 改写后真正发给 cameraserver 的身份（含 next 链），便于以后对照 errorNotTrusted
                CameraDiag.log(
                    "   attr $name before=[$before] sent=[" +
                        args.filter { isAss(it) }.joinToString { CameraDiag.summarize(it) } + "]"
                )
            }
            return try {
                val r = method.invoke(base, *(args ?: emptyArray()))
                if (interesting) CameraDiag.log("<- $name ok ${CameraDiag.summarize(r)}")
                r
            } catch (e: InvocationTargetException) {
                val c = e.cause ?: e
                CameraDiag.log("<- $name FAIL ${c.javaClass.simpleName}: ${c.message}")
                if (orig != null && name.startsWith("connect") && !orig.contentEquals(args)) {
                    try {
                        val r2 = method.invoke(base, *orig)
                        CameraDiag.log("<- $name retry-orig ok")
                        return r2
                    } catch (e2: InvocationTargetException) {
                        CameraDiag.log("<- $name retry-orig FAIL ${e2.cause}")
                    }
                }
                throw c
            }
        }

        private fun isAss(v: Any?): Boolean = v != null && v.javaClass.name.endsWith("AttributionSourceState")

        private fun fixArgs(name: String, a: Array<Any?>) {
            val connect = name.startsWith("connect")
            val hostPkg = BlackBoxCore.getHostPkg()
            val hostUid = BlackBoxCore.getHostUid()
            val appPkg = try { BlackBoxCore.getAppPackageName() } catch (_: Throwable) { null }
            val bUid = try { BlackBoxCore.getBUid() } catch (_: Throwable) { -2 }
            for (i in a.indices) {
                when (val v = a[i]) {
                    is String -> {
                        if (v == appPkg) a[i] = hostPkg
                        else if (v != hostPkg && looksLikePackage(v)) a[i] = hostPkg
                    }
                    is Int -> a[i] = CameraAttributionPolicy.intArg(connect, v, bUid, hostUid)
                    else -> if (v != null) {
                        val n = v.javaClass.name
                        if (n.endsWith("AttributionSourceState")) {
                            a[i] = fixCameraState(v, hostPkg, hostUid, appPkg, bUid)
                        } else if (n.endsWith("AttributionSource")) {
                            fixAttributionObject(v, hostPkg, hostUid)
                        }
                    }
                }
            }
        }

        /**
         * 1.3.32：顶层 uid/pid 交回 USE_CALLING_UID/PID（-1），见 [CameraAttributionPolicy]。
         * 先复制一份再改：flag 打开时框架可能直接传 Context 的 AttributionSource 内部 state，原地改会污染它。
         */
        private fun fixCameraState(v: Any, hostPkg: String, hostUid: Int, appPkg: String?, bUid: Int): Any {
            val s = copyParcelable(v) ?: v
            val c = s.javaClass
            try { c.getField("packageName").set(s, hostPkg) } catch (_: Throwable) {}
            try {
                val f = c.getField("uid"); f.setInt(s, CameraAttributionPolicy.topLevelUid(f.getInt(s)))
            } catch (_: Throwable) {}
            try {
                val f = c.getField("pid"); f.setInt(s, CameraAttributionPolicy.topLevelPid(f.getInt(s)))
            } catch (_: Throwable) {}
            try {
                val next = c.getField("next").get(s) as? Array<*>
                next?.forEach { e ->
                    if (e == null) return@forEach
                    val ec = e.javaClass
                    try {
                        val pf = ec.getField("packageName")
                        if (appPkg != null && pf.get(e) == appPkg) pf.set(e, hostPkg)
                    } catch (_: Throwable) {}
                    try {
                        val uf = ec.getField("uid"); uf.setInt(e, CameraAttributionPolicy.nextUid(uf.getInt(e), bUid, hostUid))
                    } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {}
            return s
        }

        private fun copyParcelable(v: Any): Any? {
            if (v !is android.os.Parcelable) return null
            val p = android.os.Parcel.obtain()
            return try {
                v.writeToParcel(p, 0)
                p.setDataPosition(0)
                val creator = v.javaClass.getField("CREATOR").get(null) as android.os.Parcelable.Creator<*>
                creator.createFromParcel(p)
            } catch (_: Throwable) { null } finally { p.recycle() }
        }
    }

    private fun looksLikePackage(s: String): Boolean =
        s.length in 3..256 && s.contains('.') && s.any { it.isLetter() } &&
            !s.startsWith("/") && !s.startsWith("android.permission.") &&
            !s.startsWith("android.hardware.") && s != "android"

    private fun fixAttributionObject(obj: Any, hostPkg: String, hostUid: Int) {
        val n = obj.javaClass.name
        if (n.endsWith("AttributionSourceState")) {
            fixAttributionState(obj, hostPkg, hostUid)
            return
        }
        // AttributionSource：改内部 State，并递归 next
        try {
            val f = obj.javaClass.getDeclaredField("mAttributionSourceState").apply { isAccessible = true }
            val state = f.get(obj)
            if (state != null) fixAttributionState(state, hostPkg, hostUid)
        } catch (_: Throwable) {
            try {
                // 部分 OEM 字段名不同
                for (fn in listOf("mAttributionSourceState", "attributionSourceState", "mState")) {
                    try {
                        val f = obj.javaClass.getDeclaredField(fn).apply { isAccessible = true }
                        val state = f.get(obj) ?: continue
                        fixAttributionState(state, hostPkg, hostUid)
                        break
                    } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {}
        }
        try {
            val next = obj.javaClass.methods.firstOrNull { it.name == "getNext" && it.parameterTypes.isEmpty() }
                ?.invoke(obj)
            if (next != null) fixAttributionObject(next, hostPkg, hostUid)
        } catch (_: Throwable) {}
        // 再用 BlackBox 工具兜底
        try { top.niunaijun.blackbox.utils.compat.ContextCompat.fixAttributionSourceState(obj, hostUid) } catch (_: Throwable) {}
        try { top.niunaijun.blackbox.utils.AttributionSourceUtils.fixAttributionSourceUid(obj) } catch (_: Throwable) {}
    }

    private fun fixAttributionState(s: Any, hostPkg: String, hostUid: Int) {
        val c = s.javaClass
        fun setStr(field: String, value: String) {
            try { c.getField(field).set(s, value) } catch (_: Throwable) {
                try { c.getDeclaredField(field).apply { isAccessible = true }.set(s, value) } catch (_: Throwable) {}
            }
        }
        fun setInt(field: String, value: Int) {
            try { c.getField(field).setInt(s, value) } catch (_: Throwable) {
                try { c.getDeclaredField(field).apply { isAccessible = true }.setInt(s, value) } catch (_: Throwable) {}
            }
        }
        setStr("packageName", hostPkg)
        setInt("uid", hostUid)
        // pid：仅在无效时补成真实 pid（1.3.29 起不再强行改写有效 pid）
        try {
            val pidF = try { c.getField("pid") } catch (_: Throwable) { c.getDeclaredField("pid").apply { isAccessible = true } }
            val cur = pidF.getInt(s)
            if (cur <= 0) pidF.setInt(s, Process.myPid())
        } catch (_: Throwable) {}
    }

    /** 若 CameraManagerGlobal 已缓存原始 ICameraService，清掉让它重新取（拿到代理）。 */
    private fun resetCameraManagerCache() {
        try {
            val g = Class.forName("android.hardware.camera2.CameraManager\$CameraManagerGlobal")
            val inst = g.getDeclaredField("gCameraManager").apply { isAccessible = true }.get(null) ?: return
            val f = g.getDeclaredField("mCameraService").apply { isAccessible = true }
            val cur = f.get(inst) ?: return
            if (!java.lang.reflect.Proxy.isProxyClass(cur.javaClass)) {
                f.set(inst, null)
                CameraDiag.log("CameraManagerGlobal cache cleared")
            }
        } catch (t: Throwable) { CameraDiag.log("reset cache: ${t.javaClass.simpleName}") }
        // 同步清 ServiceManager.sCache 再写入由 injectHook/replaceSystemService 完成
    }
}
