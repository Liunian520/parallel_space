package com.parallelspace.parallel_space

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import java.io.File
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.configuration.ClientConfiguration
import top.niunaijun.blackbox.entity.pm.InstallResult

/**
 * 进程内应用虚拟化（NewBlackbox Bcore，Apache-2.0）。
 * 用户空间实现，不要求 Root；不暴露指纹伪装 / 计算器伪装 / 隐藏最近任务 / Xposed。
 * HyperOS 上部分应用仍可能因系统限制无法克隆，失败时返回明确错误。
 */
object VirtualEngine {
    private const val TAG = "VirtualEngine"
    private const val USER = 0

    @Volatile
    private var appCtx: Context? = null

    @Volatile
    private var ready = false

    @Volatile
    private var attachOk = false

    @Volatile
    private var lastError: String? = null

    private data class ReconcileCandidate(
        val pkg: String,
        val userId: Int,
        var hasDisk: Boolean = false,
        var hasEvidence: Boolean = false,
    )

    @Volatile
    private var diskReconciled = false

    @Volatile
    private var reconcileAttempts = 0

    private val reconcileLock = Any()

    val available: Boolean get() = ready
    val error: String? get() = lastError

    fun attach(base: Context) {
        appCtx = base.applicationContext ?: base
        try {
            BlackBoxCore.get().doAttachBaseContext(base, object : ClientConfiguration() {
                override fun getHostPackageName(): String = base.packageName
                override fun isEnableLauncherActivity(): Boolean = false // 不用引擎自带启动器 UI
                override fun isEnableDaemonService(): Boolean = true
                // 不开启隐藏 Root / 额外伪装相关开关的默认行为以外的能力
            })
            attachOk = true
            try { ClonePermissionFix.install() } catch (t: Throwable) { Log.w(TAG, "perm fix", t) }
            try { CloneWindowFix.install() } catch (t: Throwable) { Log.w(TAG, "window fix", t) }
            try { ClonePlatformCompat.install() } catch (t: Throwable) { Log.w(TAG, "platform compat", t) }
            try { CloneActivityClientFix.install() } catch (t: Throwable) { Log.w(TAG, "act client fix", t) }
            try { CloneProviderFix.install() } catch (t: Throwable) { Log.w(TAG, "provider fix", t) }
            try { CloneViewBridge.install() } catch (t: Throwable) { Log.w(TAG, "view bridge", t) }
            try { CloneLaunchDiag.install() } catch (t: Throwable) { Log.w(TAG, "launch diag", t) }
            try { CloneLocationFix.install() } catch (t: Throwable) { Log.w(TAG, "location fix", t) }
            try { ClonePrivacyFix.install() } catch (t: Throwable) { Log.w(TAG, "privacy fix", t) }
            try { CloneLoginCompatFix.install() } catch (t: Throwable) { Log.w(TAG, "login compat fix", t) }
            try { CloneUniversalBinderFix.install() } catch (t: Throwable) { Log.w(TAG, "ubinder fix", t) }
            try { CloneEnvFix.install() } catch (t: Throwable) { Log.w(TAG, "env fix", t) }
            if (lastError?.startsWith("attach:") == true) lastError = null
        } catch (t: Throwable) {
            attachOk = false
            lastError = "attach: ${describe(t)}"
            Log.e(TAG, "attach failed", t)
            ready = false
        }
    }

    fun create(ctx: Context) {
        if (!attachOk) {
            if (lastError == null) lastError = "attach: not called"
            ready = false
            return
        }
        try {
            BlackBoxCore.get().doCreate()
            try { ClonePrivacyFix.install() } catch (t: Throwable) { Log.w(TAG, "privacy fix create", t) }
            try { CloneLoginCompatFix.onProcessCreated() } catch (t: Throwable) { Log.w(TAG, "login compat create", t) }
            try { CloneUniversalBinderFix.onProcessCreated() } catch (t: Throwable) { Log.w(TAG, "ubinder create", t) }
            try { CloneViewBridge.onProcessCreated() } catch (t: Throwable) { Log.w(TAG, "view bridge create", t) }
            try { CloneFreeformLauncher.installServerHook() } catch (t: Throwable) { Log.w(TAG, "freeform hook", t) }
            ready = true
            lastError = null
            Log.i(TAG, "BlackBox ready")
        } catch (t: Throwable) {
            lastError = "create: ${describe(t)}"
            Log.e(TAG, "create failed", t)
            ready = false
        }
    }

    /**
     * 冷启动 attach 失败后，从界面再试一次。
     * attach 已成功则只重跑 create，避免把已分类的进程再挂一次钩子。
     */
    fun retry(ctx: Context): Map<String, Any?> {
        if (!ready) {
            diskReconciled = false
            reconcileAttempts = 0
            val base = ctx.applicationContext ?: ctx
            if (!attachOk) attach(base)
            if (attachOk) create(base)
        }
        return status()
    }

    /**
     * 系统大版本升级后，Bcore 的 package.conf Parcel 反序列化可能失败并删除 app 登记目录，
     * 但用户数据目录或界面名单 / 名称 / 快捷方式仍在。
     * 在引擎就绪后原地补登记（CreateUserExecutor 只删 lib、保留用户数据）并记录诊断摘要。
     */
    fun reconcileDiskOrphans(ctx: Context): Int {
        synchronized(reconcileLock) {
            if (!ready || diskReconciled || reconcileAttempts >= 3) return 0
            val pmOk = try { BlackBoxCore.get().getService("package_manager") != null } catch (_: Throwable) { false }
            if (!pmOk) return 0
            reconcileAttempts++
            var restored = 0
            val (_, users) = readUserIds()
            var listedBefore = 0
            for (u in users.ifEmpty { listOf(USER) }) {
                try {
                    listedBefore += BlackBoxCore.get().getInstalledPackages(0, u)
                        .count { it.packageName != null && it.packageName != BlackBoxCore.getHostPkg() }
                } catch (_: Throwable) {
                }
            }
            try {
                ToolboxCrashLog.append(
                    ctx,
                    "INFO",
                    "reconcile#$reconcileAttempts start ${engineDiag()} listedBefore=$listedBefore ${CloneRecovery.inspectStorage(ctx)}",
                )
            } catch (_: Throwable) {
            }

            val candidates = LinkedHashMap<String, ReconcileCandidate>()
            fun ensureCandidate(pkg: String, userId: Int): ReconcileCandidate {
                val key = "$pkg#$userId"
                return candidates.getOrPut(key) { ReconcileCandidate(pkg, userId) }
            }
            try {
                for (d in CloneRecovery.scanDiskClones(ctx)) {
                    ensureCandidate(d.pkg, d.userId).hasDisk = true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "scanDiskClones", t)
            }
            try {
                for (s in CloneRecovery.scanSavedClones(ctx)) {
                    ensureCandidate(s.pkg, s.userId).hasEvidence = true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "scanSavedClones", t)
            }
            try {
                for (item in CloneRecovery.scan(ctx)) {
                    val pkg = item["pkg"] as? String ?: continue
                    val uid = (item["userId"] as? Number)?.toInt() ?: continue
                    ensureCandidate(pkg, uid).hasEvidence = true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "CloneRecovery.scan", t)
            }

            for (c in candidates.values) {
                val installed = isCloned(c.pkg, c.userId)
                val (hostOk, hostErr) = checkHostPackage(ctx, c.pkg)
                if (!CloneRetention.shouldReconcileEvidenceClone(ready, installed, hostOk, c.hasDisk, listedBefore, c.hasEvidence)) {
                    try {
                        ToolboxCrashLog.append(
                            ctx,
                            "INFO",
                            "reconcile skip pkg=${c.pkg} userId=${c.userId} disk=${c.hasDisk} ev=${c.hasEvidence} installed=$installed hostOk=$hostOk hostErr=$hostErr",
                        )
                    } catch (_: Throwable) {
                    }
                    continue
                }
                val res = try {
                    clone(c.pkg, c.userId)
                } catch (t: Throwable) {
                    mapOf("r" to "error", "detail" to describe(t))
                }
                val nowInstalled = isCloned(c.pkg, c.userId)
                if (res["r"] == "ok") restored++
                try {
                    ToolboxCrashLog.append(
                        ctx,
                        "INFO",
                        "reconcile clone pkg=${c.pkg} userId=${c.userId} disk=${c.hasDisk} ev=${c.hasEvidence} r=${res["r"]} nowInstalled=$nowInstalled detail=${res["detail"]}",
                    )
                } catch (_: Throwable) {
                }
            }
            if (pmOk) diskReconciled = true
            return restored
        }
    }

    private fun checkHostPackage(ctx: Context, pkg: String): Pair<Boolean, String> = try {
        ctx.packageManager.getApplicationInfo(pkg, 0)
        true to "ok"
    } catch (t: Throwable) {
        false to "${t.javaClass.simpleName}:${t.message ?: ""}"
    }

    private fun hasHostPackage(ctx: Context, pkg: String): Boolean = checkHostPackage(ctx, pkg).first

    private fun engineDiag(): String {
        val svcAvail = try {
            BlackBoxCore.get().areServicesAvailable().toString()
        } catch (t: Throwable) {
            "err:${t.javaClass.simpleName}"
        }
        val pmBinder = try {
            (BlackBoxCore.get().getService("package_manager") != null).toString()
        } catch (t: Throwable) {
            "err:${t.javaClass.simpleName}"
        }
        val (known, users) = readUserIds()
        return "sdk=${android.os.Build.VERSION.SDK_INT} ready=$ready svcAvail=$svcAvail pmBinder=$pmBinder usersKnown=$known users=$users"
    }

    /** 带上 cause，避免 ART 把失败的 <clinit> 收成一句 NoClassDefFoundError: BlackBoxCore。 */
    private fun describe(t: Throwable): String {
        val seen = HashSet<Throwable>()
        val parts = ArrayList<String>(4)
        var cur: Throwable? = t
        while (cur != null && seen.add(cur) && parts.size < 4) {
            val msg = cur.message?.trim().orEmpty()
            parts += if (msg.isEmpty()) cur.javaClass.simpleName else "${cur.javaClass.simpleName}: $msg"
            cur = cur.cause
        }
        return parts.joinToString(" ← ")
    }

    fun status(): Map<String, Any?> = mapOf(
        "available" to ready,
        "error" to lastError,
        "engine" to "NewBlackbox/Bcore",
        "license" to "Apache-2.0",
        "userId" to USER,
    )

    /** 已有的 BlackBox 用户 id（含 0）。每个 userId 是一份独立数据空间。读失败时只返回 0，调用方不能把它当成完整名单。 */
    fun userIds(): List<Int> = readUserIds().second.ifEmpty { listOf(USER) }

    /** first = 用户列表是否读全。失败时不能把「只有 0」当成其余 user 都没了。 */
    private fun readUserIds(): Pair<Boolean, List<Int>> = try {
        val extra = BlackBoxCore.get().getUsers().mapNotNull { u -> userIdOf(u) }
        true to (listOf(USER) + extra).distinct().sorted()
    } catch (t: Throwable) {
        Log.w(TAG, "userIds", t)
        false to emptyList()
    }

    private fun userIdOf(u: Any?): Int? = try {
        u?.javaClass?.getField("id")?.getInt(u)
    } catch (_: Throwable) {
        null
    }

    private fun ensureUser(userId: Int) {
        if (userId == USER) return
        if (userIds().contains(userId)) return
        try {
            BlackBoxCore.get().createUser(userId)
        } catch (t: Throwable) {
            Log.w(TAG, "createUser $userId", t)
        }
    }

    /**
     * 分身列举。complete=true 且没有 error，并且名单不是空的，缺席的才可以删。
     * 引擎未就绪、用户列表失败、某个 user 抛错，或空名单但磁盘上还有分身目录时，complete=false。
     * 空名单本身也不再删除已保存的分身：Binder 失败时 getInstalledPackages 返回空列表。
     */
    fun listReport(): Map<String, Any?> {
        if (!ready) {
            return mapOf("complete" to false, "error" to (lastError ?: "not_ready"), "apps" to emptyList<Any>())
        }
        val (known, users) = readUserIds()
        // 用户列表读失败时仍尽量列出 user 0，但 complete 必须是 false，避免把其他 user 当成已删除。
        val ids = if (known) users else listOf(USER)
        val out = ArrayList<Map<String, Any>>()
        var failed = 0
        for (uid in ids) {
            try {
                for (pi in BlackBoxCore.get().getInstalledPackages(0, uid)) {
                    val pkg = pi.packageName ?: continue
                    if (pkg == BlackBoxCore.getHostPkg() || VirtualGms.isComponent(pkg)) continue
                    val label = try {
                        pi.applicationInfo?.loadLabel(BlackBoxCore.getPackageManager())?.toString() ?: pkg
                    } catch (_: Exception) {
                        pkg
                    }
                    val system = (pi.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0
                    out += mapOf(
                        "pkg" to pkg,
                        "label" to label,
                        "ver" to (pi.versionName ?: ""),
                        "cat" to "other",
                        "system" to system,
                        "suspended" to false,
                        "inWork" to true,
                        "userId" to uid,
                    )
                }
            } catch (t: Throwable) {
                failed++
                Log.e(TAG, "listCloned user=$uid", t)
            }
        }
        val enumerated = CloneEnumPolicy.authoritative(true, known, failed)
        val diskRemains = appCtx?.let { CloneRecovery.diskHasClones(it) } == true
        val complete = CloneRetention.reportComplete(enumerated, out.size, diskRemains)
        val error = when {
            !known -> "users_unknown"
            failed > 0 -> "partial_users"
            out.isEmpty() && diskRemains -> "disk_remains"
            else -> null
        }
        val report = linkedMapOf<String, Any?>(
            "complete" to complete,
            "apps" to out,
        )
        if (error != null) report["error"] = error
        return report
    }

    /** 备份等只需要应用行。不完整时这里仍是已读到的部分，删除决定以 [listReport] 的 complete 为准。 */
    @Suppress("UNCHECKED_CAST")
    fun listCloned(): List<Map<String, Any>> =
        (listReport()["apps"] as? List<Map<String, Any>>) ?: emptyList()

    fun isCloned(pkg: String, userId: Int = USER): Boolean = try {
        ready && BlackBoxCore.get().isInstalled(pkg, userId)
    } catch (_: Throwable) {
        false
    }

    /** 下一个没装这个包的 userId（用于「再分身一个」）。 */
    fun nextFreeUser(pkg: String): Int {
        var id = USER
        while (id < 64) {
            if (!isCloned(pkg, id)) return id
            id++
        }
        return id
    }

    /**
     * @param userId <0 表示新开一个实例（取下一个空闲 userId）。
     */
    fun clone(pkg: String, userId: Int = USER): Map<String, Any?> {
        if (!ready) return mapOf("r" to "engine_unavailable", "detail" to (lastError ?: "not ready"))
        return try {
            val target = if (userId < 0) nextFreeUser(pkg) else userId
            if (BlackBoxCore.get().isInstalled(pkg, target)) {
                return mapOf("r" to "ok", "detail" to "already", "userId" to target)
            }
            ensureUser(target)
            val result: InstallResult? = BlackBoxCore.get().installPackageAsUser(pkg, target)
            if (result == null) {
                return mapOf("r" to "error", "detail" to "installPackageAsUser returned null", "userId" to target)
            }
            if (result.success) {
                appCtx?.let { runCatching { CloneSplitApkFix.syncAndInspect(it, pkg) } }
                mapOf("r" to "ok", "detail" to (result.packageName ?: pkg), "userId" to target)
            } else mapOf(
                "r" to "rejected",
                "detail" to (result.msg ?: "install failed — 该应用可能无法在当前系统上虚拟化"),
                "userId" to target,
            )
        } catch (t: Throwable) {
            mapOf("r" to "error", "detail" to "${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /**
     * 启动已经点名的 userId。卡片、快捷方式和通知都把实例传进来。
     * 不读取默认分身；省略时仍是 user 0，和升级前一样。
     */
    fun launch(pkg: String, userId: Int = USER): Map<String, Any?> {
        if (userId < 0) {
            return mapOf("r" to "error", "detail" to "无效的分身编号")
        }
        if (!ready) {
            appCtx?.let {
                try {
                    ToolboxCrashLog.append(it, "WARN", "launch engine_unavailable pkg=$pkg userId=$userId err=$lastError")
                } catch (_: Throwable) {
                }
            }
            return mapOf("r" to "engine_unavailable", "detail" to (lastError ?: "not ready"))
        }
        return try {
            val ctx = appCtx
            var installed = BlackBoxCore.get().isInstalled(pkg, userId)
            if (!installed) {
                val (hostOk, hostErr) = if (ctx != null) checkHostPackage(ctx, pkg) else (false to "no_ctx")
                if (ctx != null) {
                    try {
                        ToolboxCrashLog.append(
                            ctx,
                            "WARN",
                            "launch absent pkg=$pkg userId=$userId ${engineDiag()} hostOk=$hostOk hostErr=$hostErr",
                        )
                    } catch (_: Throwable) {
                    }
                }
                if (CloneRetention.shouldAutoRecloneOnLaunch(ready, false, hostOk)) {
                    val re = clone(pkg, userId)
                    installed = try {
                        BlackBoxCore.get().isInstalled(pkg, userId)
                    } catch (_: Throwable) {
                        false
                    }
                    if (ctx != null) {
                        try {
                            ToolboxCrashLog.append(
                                ctx,
                                "INFO",
                                "launch auto_reclone pkg=$pkg userId=$userId r=${re["r"]} nowInstalled=$installed detail=${re["detail"]}",
                            )
                        } catch (_: Throwable) {
                        }
                    }
                    if (!installed) {
                        return mapOf(
                            "r" to "error",
                            "detail" to "自动补登记失败(${re["r"]}): ${re["detail"] ?: "engine_absent"}",
                        )
                    }
                } else {
                    return mapOf("r" to "not_found", "detail" to "not cloned ($hostErr)")
                }
            }
            if (ctx != null) {
                try {
                    val envSummary = CloneSplitApkFix.syncAndInspect(ctx, pkg)
                    ToolboxCrashLog.append(ctx, "INFO", "launch_env pkg=$pkg u=$userId $envSummary")
                } catch (_: Throwable) {
                }
            }
            val ok = BlackBoxCore.get().launchApk(pkg, userId)
            if (ctx != null) {
                try {
                    ToolboxCrashLog.append(ctx, "INFO", "launch launchApk pkg=$pkg userId=$userId ok=$ok")
                } catch (_: Throwable) {
                }
            }
            if (ok) {
                try {
                    ctx?.let { ToolboxController.onCloneLaunched(it, pkg, userId) }
                } catch (_: Throwable) {
                }
                try {
                    ctx?.let { CloneAutoMacroRunner.onCloneLaunched(it, pkg, userId) }
                } catch (_: Throwable) {
                }
                mapOf("r" to "ok")
            } else {
                mapOf("r" to "error", "detail" to "launchApk returned false")
            }
        } catch (t: Throwable) {
            appCtx?.let {
                try {
                    ToolboxCrashLog.append(it, "ERROR", "launch exception pkg=$pkg userId=$userId", t)
                } catch (_: Throwable) {
                }
            }
            mapOf("r" to "error", "detail" to "${t.javaClass.simpleName}: ${t.message}")
        }
    }


    /** 停止这个实例里正在跑的进程，备份/覆盖数据前调用。 */
    fun stop(pkg: String, userId: Int = USER): Map<String, Any?> {
        if (!ready) return mapOf("r" to "engine_unavailable", "detail" to (lastError ?: "not ready"))
        return try {
            BlackBoxCore.get().stopPackage(pkg, userId)
            mapOf("r" to "ok")
        } catch (t: Throwable) {
            mapOf("r" to "error", "detail" to "${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** 从 APK 文件安装到指定虚拟用户（换机恢复用）。 */
    fun installFromFile(apk: File, userId: Int): Map<String, Any?> {
        if (!ready) return mapOf("r" to "engine_unavailable", "detail" to (lastError ?: "not ready"))
        if (!apk.isFile) return mapOf("r" to "missing", "detail" to "找不到安装包")
        return try {
            val target = if (userId < 0) 0 else userId
            ensureUser(target)
            val result: InstallResult? = BlackBoxCore.get().installPackageAsUser(apk, target)
            if (result == null) {
                return mapOf("r" to "error", "detail" to "installPackageAsUser returned null", "userId" to target)
            }
            if (result.success) mapOf("r" to "ok", "detail" to (result.packageName ?: apk.name), "userId" to target)
            else mapOf(
                "r" to "rejected",
                "detail" to (result.msg ?: "install from apk failed"),
                "userId" to target,
            )
        } catch (t: Throwable) {
            mapOf("r" to "error", "detail" to "${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** 只删除这个实例（该 userId 下的包和数据），不碰其他分身。 */
    fun delete(pkg: String, userId: Int = USER): Map<String, Any?> {
        if (!ready) return mapOf("r" to "engine_unavailable", "detail" to (lastError ?: "not ready"))
        return try {
            BlackBoxCore.get().uninstallPackageAsUser(pkg, userId)
            mapOf("r" to "ok")
        } catch (t: Throwable) {
            mapOf("r" to "error", "detail" to "${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
