package com.parallelspace.parallel_space

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

/** 以后加工具：实现这个接口并在 [ToolboxCatalog.register] 注册。悬浮窗按列表渲染。 */
interface ToolboxTool {
    val id: String
    val title: String
    val summary: String
}

object ToolboxCatalog {
    private val tools = mutableListOf<ToolboxTool>(PasswordVaultTool())

    fun register(tool: ToolboxTool) {
        if (tools.none { it.id == tool.id }) tools += tool
    }

    fun tools(): List<ToolboxTool> = tools.toList()
}

class PasswordVaultTool : ToolboxTool {
    override val id = "vault"
    override val title = "密码本"
    override val summary = "查看本分身账号，一键填入或复制；添加请到 App 密码本"
}

/**
 * 工具箱开关、剪贴板回退、无障碍被系统关掉时的提醒。
 * 悬浮窗本身在 [ToolboxOverlayService]。
 */
object ToolboxController {
    private const val PREFS = "toolbox"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_ONLY_IN_CLONE = "only_in_clone"
    private const val KEY_A11Y_WAS_ON = "a11y_was_on"
    private const val KEY_A11Y_WARNED = "a11y_warned"
    private const val KEY_LAST_PKG = "last_pkg"
    private const val KEY_LAST_UID = "last_uid"
    const val CHANNEL_PERM = "toolbox_perm"
    private const val NOTIFY_A11Y = 1002
    private const val NOTIFY_OVERLAY = 1003

    private val handler = Handler(Looper.getMainLooper())
    var onVaultAuthedListener: (() -> Unit)? = null
    @Volatile var onOnlyInCloneChangedListener: ((Boolean) -> Unit)? = null
    @Volatile private var hostUiForeground = false
    @Volatile private var vaultAuthActive = false

    fun install(app: Application) {
        try {
            val am = app.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
            am.addAccessibilityStateChangeListener {
                noteAccessibility(app, OemAdapter.accessibilityOn(app))
            }
        } catch (_: Throwable) {
        }
    }

    fun enabled(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun onlyInClone(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ONLY_IN_CLONE, true)

    fun setOnlyInClone(ctx: Context, onlyInClone: Boolean, syncFlutter: Boolean = false) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!syncFlutter && prefs.contains(KEY_ONLY_IN_CLONE) && prefs.getBoolean(KEY_ONLY_IN_CLONE, true) == onlyInClone) {
            return
        }
        val ok = prefs
            .edit()
            .putBoolean(KEY_ONLY_IN_CLONE, onlyInClone)
            .commit()
        if (syncFlutter) {
            try {
                app.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("flutter.s.toolboxOnlyInClone", onlyInClone)
                    .apply()
            } catch (_: Throwable) {
            }
            onOnlyInCloneChangedListener?.invoke(onlyInClone)
        }
        ToolboxCrashLog.append(app, "INFO", "setOnlyInClone onlyInClone=$onlyInClone sync=$syncFlutter commit=$ok")
        ToolboxOverlayService.notifyStateChanged("only_in_clone=$onlyInClone")
    }

    fun isHostUiForeground(): Boolean = hostUiForeground

    fun setHostUiForeground(ctx: Context, fg: Boolean) {
        val changed = hostUiForeground != fg
        hostUiForeground = fg
        if (changed) {
            ToolboxCrashLog.append(ctx.applicationContext, "INFO", "hostUiForeground=$fg")
            ToolboxOverlayService.notifyStateChanged("host_fg=$fg")
        }
    }

    fun isVaultAuthActive(): Boolean = vaultAuthActive

    fun setVaultAuthActive(active: Boolean) {
        val changed = vaultAuthActive != active
        vaultAuthActive = active
        if (changed) {
            ToolboxOverlayService.notifyStateChanged("vault_auth=$active")
        }
    }

    /**
     * 开关写入用 [SharedPreferences.Editor.commit] 同步落盘，避免 tick 读到旧值。
     * 关闭时发 [ToolboxOverlayService.ACTION_USER_STOP]，不要只靠 tick 轮询。
     */
    fun setEnabled(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (on && prefs.contains(KEY_ENABLED) && prefs.getBoolean(KEY_ENABLED, false)) {
            return
        }
        val ok = prefs
            .edit()
            .putBoolean(KEY_ENABLED, on)
            .commit()
        ToolboxCrashLog.append(app, "INFO", "setEnabled on=$on commit=$ok")
        if (!on) {
            try {
                val stop = Intent(app, ToolboxOverlayService::class.java)
                    .setAction(ToolboxOverlayService.ACTION_USER_STOP)
                app.startService(stop)
            } catch (t: Throwable) {
                ToolboxCrashLog.append(app, "WARN", "ACTION_USER_STOP startService failed", t)
            }
            try {
                app.stopService(Intent(app, ToolboxOverlayService::class.java))
            } catch (_: Throwable) {
            }
        }
    }

    fun lastPackage(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_PKG, "").orEmpty()

    /** 最近启动的分身实例 id（w:包名 或 w:包名#userId）。 */
    fun lastUid(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_UID, "").orEmpty()

    fun onCloneLaunched(ctx: Context, pkg: String, userId: Int = 0) {
        val app = ctx.applicationContext
        val uid = CloneId.of(pkg, userId)
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_PKG, pkg).putString(KEY_LAST_UID, uid).apply()
        if (!enabled(app)) {
            ToolboxCrashLog.append(app, "INFO", "clone launched but toolbox off pkg=$pkg")
            return
        }
        if (!OemAdapter.canDrawOverlay(app)) {
            ToolboxCrashLog.append(app, "WARN", "clone launched without overlay permission pkg=$pkg")
            notifyOverlay(app)
            return
        }
        startOverlayForClone(app, pkg, userId, "launch")
    }

    fun onCloneForegroundChanged(ctx: Context?, fg: CloneViewBridge.ForegroundClone?) {
        if (fg != null) {
            val app = ctx?.applicationContext
            if (app != null) {
                val uid = CloneId.of(fg.pkg, fg.userId)
                if (fg.pkg.isNotBlank()) {
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(KEY_LAST_PKG, fg.pkg)
                        .putString(KEY_LAST_UID, uid)
                        .apply()
                }
                if (ToolboxOverlayService.isRunning()) {
                    ToolboxOverlayService.notifyCloneActive(fg.pkg, uid)
                } else if (fg.pkg.isNotBlank() && enabled(app) && OemAdapter.canDrawOverlay(app)) {
                    startOverlayForClone(app, fg.pkg, fg.userId, "bridge_resume")
                }
            } else if (ToolboxOverlayService.isRunning()) {
                ToolboxOverlayService.notifyCloneActive(fg.pkg, CloneId.of(fg.pkg, fg.userId))
            }
        } else {
            ToolboxOverlayService.notifyStateChanged("clone_bg")
        }
    }

    private fun startOverlayForClone(app: Context, pkg: String, userId: Int, reason: String) {
        val uid = CloneId.of(pkg, userId)
        val i = Intent(app, ToolboxOverlayService::class.java).putExtra("pkg", pkg).putExtra("uid", uid)
        try {
            ContextCompat.startForegroundService(app, i)
            ToolboxCrashLog.append(app, "INFO", "start overlay for pkg=$pkg reason=$reason")
        } catch (t: Throwable) {
            ToolboxCrashLog.append(app, "ERROR", "start overlay failed pkg=$pkg reason=$reason", t)
        }
    }

    fun onVaultAuthed() {
        handler.post { onVaultAuthedListener?.invoke() }
    }

    /** 用户从本应用打开过无障碍页，或服务曾经连上。之后若被系统关掉，提醒一次。 */
    fun armAccessibility(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_A11Y_WAS_ON, true).apply()
    }

    fun accessibilityLikelyKilled(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return p.getBoolean(KEY_A11Y_WAS_ON, false) && !OemAdapter.accessibilityOn(ctx)
    }

    fun noteAccessibility(ctx: Context, enabled: Boolean) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (enabled) {
            p.edit().putBoolean(KEY_A11Y_WAS_ON, true).putBoolean(KEY_A11Y_WARNED, false).apply()
            return
        }
        if (!p.getBoolean(KEY_A11Y_WAS_ON, false) || p.getBoolean(KEY_A11Y_WARNED, false)) return
        p.edit().putBoolean(KEY_A11Y_WARNED, true).apply()
        notifyA11y(ctx)
    }

    private val actionExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "toolbox-ctl").apply { isDaemon = true }
    }

    /** 复制到剪贴板，不自动清除。必须在主线程调用 ClipboardManager（HyperOS 上后台线程常无反应）。 */
    fun copyText(ctx: Context, text: String, sensitive: Boolean = false): Boolean {
        if (text.isEmpty()) return false
        val app = ctx.applicationContext
        fun doCopy(): Boolean {
            fun write(target: Context, tag: String): Boolean = try {
                val cm = target.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText("Alter Ego", text)
                if (sensitive && Build.VERSION.SDK_INT >= 33) {
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                }
                cm.setPrimaryClip(clip)
                runCatching {
                    ClonePrivacyFile.grantGlobalClipboardWindow(app.filesDir, 15_000L, System.currentTimeMillis())
                }
                ToolboxCrashLog.append(app, "INFO", "copyText ok via=$tag len=${text.length}")
                true
            } catch (t: Throwable) {
                ToolboxCrashLog.append(app, "ERROR", "copyText failed via=$tag", t)
                false
            }
            if (write(app, "app")) return true
            // BlackBox / 厂商 hook 偶发搞挂 application 的 ClipboardManager，换包上下文再试
            return try {
                val pkgCtx = app.createPackageContext(app.packageName, 0)
                write(pkgCtx, "package_ctx")
            } catch (t: Throwable) {
                ToolboxCrashLog.append(app, "ERROR", "copyText package_ctx create failed", t)
                false
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) return doCopy()
        val box = booleanArrayOf(false)
        val latch = java.util.concurrent.CountDownLatch(1)
        handler.post {
            try {
                box[0] = doCopy()
            } finally {
                latch.countDown()
            }
        }
        return try {
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
            box[0]
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * 无障碍不可用时的退路：把密码（没有则用户名）放进剪贴板，不自动清除。
     */
    fun copySecret(ctx: Context, password: String, username: String) {
        copyText(ctx, password.ifEmpty { username }, sensitive = password.isNotEmpty())
    }

    /** "filled_direct" | "filled" | "copied" | "copied_no_field" | "copied_user" | "copied_pass" */
    fun fill(ctx: Context, username: String, password: String): String {
        val direct = try {
            CloneViewBridge.fillFromHost(ctx, username, password)
        } catch (t: Throwable) {
            ToolboxCrashLog.append(ctx, "WARN", "CloneViewBridge fillFromHost", t)
            CloneViewBridge.HostResult.UNAVAILABLE
        }
        if (direct == CloneViewBridge.HostResult.FILLED) return "filled_direct"

        val svc = ToolboxAccessibilityService.instance
        if (svc != null) {
            val ok = try {
                ToolboxAccessibilityService.fillOffMain(svc, username, password)
            } catch (t: Throwable) {
                ToolboxCrashLog.append(ctx, "ERROR", "fillOffMain", t)
                false
            }
            if (ok) return "filled"
            // 填入失败：优先复制密码，方便长按粘贴
            if (password.isNotEmpty() && copyText(ctx, password, sensitive = true)) return "copied_no_field"
            if (username.isNotEmpty() && copyText(ctx, username, sensitive = false)) return "copied_no_field"
            return "copied_no_field"
        }
        val fallbackResult = if (direct == CloneViewBridge.HostResult.NO_FIELD) "copied_no_field" else "copied"
        if (password.isNotEmpty() && copyText(ctx, password, sensitive = true)) return fallbackResult
        if (username.isNotEmpty() && copyText(ctx, username, sensitive = false)) return fallbackResult
        return fallbackResult
    }

    /** "filled_totp" | "copied_totp" | "error" */
    fun fillTotpCode(ctx: Context, code: String): String {
        if (code.isEmpty()) return "error"
        val direct = try {
            CloneViewBridge.fillOtpFromHost(ctx, code)
        } catch (t: Throwable) {
            ToolboxCrashLog.append(ctx, "WARN", "CloneViewBridge fillOtpFromHost", t)
            CloneViewBridge.HostResult.UNAVAILABLE
        }
        if (direct == CloneViewBridge.HostResult.FILLED) return "filled_totp"

        val svc = ToolboxAccessibilityService.instance
        if (svc != null) {
            val ok = try {
                ToolboxAccessibilityService.fillOtpOffMain(svc, code)
            } catch (t: Throwable) {
                ToolboxCrashLog.append(ctx, "ERROR", "fillOtpOffMain", t)
                false
            }
            if (ok) return "filled_totp"
        }
        return if (copyText(ctx, code, sensitive = true)) "copied_totp" else "error"
    }

    fun handle(activity: MainActivity, call: MethodCall, result: MethodChannel.Result): Boolean {
        when (call.method) {
            "setToolboxEnabled" -> {
                setEnabled(activity, call.argument<Boolean>("on") == true)
                result.success("ok")
            }
            "toolboxEnabled" -> result.success(enabled(activity))
            "setToolboxOnlyInClone" -> {
                setOnlyInClone(activity, call.argument<Boolean>("onlyInClone") != false)
                result.success("ok")
            }
            "toolboxOnlyInClone" -> result.success(onlyInClone(activity))
            "overlayGranted" -> result.success(OemAdapter.canDrawOverlay(activity))
            "toolboxCurrentPackage" -> result.success(lastPackage(activity))
            "toolboxCurrentUid" -> result.success(lastUid(activity))
            "a11yStatus" -> result.success(A11yJump.status(activity))
            "a11yOpen" -> result.success(A11yJump.open(activity, call.argument<Boolean>("force") == true))
            "compatReport" -> result.success(OemAdapter.report(activity))
            "permissionStatus" -> result.success(PermissionStatus.report(activity))
            "compatOpen" -> result.success(OemAdapter.openCheck(activity, call.argument<String>("id") ?: ""))
            "openUrl" -> result.success(openUrl(activity, call.argument<String>("url") ?: ""))
            "vaultUnlock" -> VaultAuth.prompt(activity) { code ->
                if (code == "ok") VaultStore.invalidateCache()
                result.success(code)
            }
            "vaultLock" -> {
                VaultStore.lock()
                result.success("ok")
            }
            "vaultSecurityStatus" -> result.success(
                mapOf(
                    "encrypted" to VaultStore.isEncrypted(activity),
                    "locked" to VaultStore.isLocked(activity),
                    "deviceSecure" to VaultAuth.deviceSecure(activity),
                )
            )
            "vaultSetEncrypted" -> {
                val enable = call.argument<Boolean>("enabled") == true
                if (enable) {
                    val code = VaultStore.enableEncryption(activity)
                    result.success(
                        mapOf(
                            "r" to code,
                            "encrypted" to VaultStore.isEncrypted(activity),
                            "locked" to VaultStore.isLocked(activity),
                        )
                    )
                } else {
                    if (VaultStore.isLocked(activity)) {
                        VaultAuth.prompt(activity) { authCode ->
                            if (authCode != "ok") {
                                result.success(mapOf("r" to authCode, "encrypted" to true, "locked" to true))
                            } else {
                                val code = VaultStore.disableEncryption(activity)
                                result.success(
                                    mapOf(
                                        "r" to code,
                                        "encrypted" to VaultStore.isEncrypted(activity),
                                        "locked" to VaultStore.isLocked(activity),
                                    )
                                )
                            }
                        }
                    } else {
                        val code = VaultStore.disableEncryption(activity)
                        result.success(
                            mapOf(
                                "r" to code,
                                "encrypted" to VaultStore.isEncrypted(activity),
                                "locked" to VaultStore.isLocked(activity),
                            )
                        )
                    }
                }
            }
            "vaultList" -> result.success(listPayload(activity))
            "vaultAppLabels" -> result.success(vaultAppLabels(activity, call.argument<List<*>>("pkgs")))
            "vaultUpsert" -> result.success(mutate(activity) { VaultStore.upsert(activity, call.arguments as? Map<*, *> ?: emptyMap<String, Any>()) })
            "vaultDelete" -> result.success(mutate(activity) { VaultStore.delete(activity, call.argument<String>("id") ?: "") })
            "vaultFill" -> {
                val id = call.argument<String>("id") ?: ""
                val app = activity.applicationContext
                actionExecutor.execute {
                    val res = fillEntry(app, id)
                    handler.post { result.success(res) }
                }
            }
            "vaultFillTotp" -> {
                val id = call.argument<String>("id") ?: ""
                val app = activity.applicationContext
                actionExecutor.execute {
                    val res = fillTotp(app, id)
                    handler.post { result.success(res) }
                }
            }
            "vaultCopy" -> result.success(copyEntry(activity, call.argument<String>("id") ?: "", call.argument<String>("which") ?: "pass"))
            "cloneBridgeStatus" -> result.success(
                mapOf(
                    "virtual" to VirtualEngine.available,
                    "ready" to CloneViewBridge.isReadyForForeground(activity),
                    "accessibility" to OemAdapter.accessibilityOn(activity),
                )
            )
            "compatChains" -> result.success(
                OemAdapter.allFamilies().associate { fam ->
                    fam.name to mapOf(
                        "overlay" to OemAdapter.overlayChainLabels(fam),
                        "accessibility" to OemAdapter.accessibilityChainLabels(fam),
                        "autostart" to OemAdapter.autoStartChainLabels(fam),
                        "shortcut" to OemAdapter.shortcutChainLabels(fam),
                        "notification" to OemAdapter.chainLabels("notification", fam),
                        "battery" to OemAdapter.chainLabels("battery", fam),
                    )
                }
            )
            "a11yGuideSeen" -> result.success(
                activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("a11y_guide_seen", false)
            )
            "a11yGuideMark" -> {
                activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("a11y_guide_seen", true).apply()
                result.success("ok")
            }
            "toolboxCrashLog" -> result.success(ToolboxCrashLog.read(activity))
            "toolboxCrashLogClear" -> result.success(if (ToolboxCrashLog.clear(activity)) "ok" else "error")
            "toolboxCrashLogShare" -> {
                val body = ToolboxCrashLog.read(activity)
                result.success(
                    try {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Alter Ego 工具箱日志")
                            putExtra(Intent.EXTRA_TEXT, body)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        activity.startActivity(Intent.createChooser(send, "分享工具箱日志"))
                        "ok"
                    } catch (t: Throwable) {
                        ToolboxCrashLog.append(activity, "ERROR", "share log", t)
                        "error"
                    }
                )
            }
            else -> return false
        }
        return true
    }

    /**
     * 只读应用名。找不到包和其他失败都交给 kindFromLookup，结果只有 named 或 unavailable。
     * 不记录查询词；这个方法也收不到查询词。
     */
    private fun vaultAppLabels(ctx: Context, pkgs: List<*>?): Map<String, Any> {
        val labels = linkedMapOf<String, Map<String, String>>()
        if (pkgs != null) {
            for (raw in pkgs) {
                val pkg = raw?.toString()?.trim().orEmpty()
                if (pkg.isEmpty() || labels.containsKey(pkg)) continue
                labels[pkg] = appLabelState(ctx, pkg)
            }
        }
        return mapOf("labels" to labels)
    }

    private fun appLabelState(ctx: Context, pkg: String): Map<String, String> {
        val lookup = try {
            val info = ctx.packageManager.getApplicationInfo(pkg, 0)
            val resolved = ctx.packageManager.getApplicationLabel(info)?.toString()?.trim().orEmpty()
            AppLabelLookup(VaultAppHeading.kindFromLookup(true, resolved, false, false), resolved)
        } catch (e: PackageManager.NameNotFoundException) {
            AppLabelLookup(VaultAppHeading.kindFromLookup(false, null, true, false), "")
        } catch (t: Throwable) {
            AppLabelLookup(VaultAppHeading.kindFromLookup(false, null, false, true), "")
        }
        val published = VaultAppHeading.channelLabel(lookup.kind, lookup.label)
        return mapOf("state" to published.state, "label" to published.label)
    }

    private class AppLabelLookup(val kind: VaultAppHeading.Kind, val label: String)

    private fun listPayload(ctx: Context): Map<String, Any?> {
        return try {
            val enc = VaultStore.isEncrypted(ctx)
            val locked = VaultStore.isLocked(ctx)
            if (locked) {
                mapOf("locked" to true, "encrypted" to enc, "entries" to emptyList<Any>())
            } else {
                mapOf("locked" to false, "encrypted" to enc, "entries" to VaultStore.list(ctx).map { it.toMap() })
            }
        } catch (e: Throwable) {
            mapOf("locked" to false, "encrypted" to false, "error" to (e.message ?: "error"), "entries" to emptyList<Any>())
        }
    }

    private fun mutate(ctx: Context, block: () -> String): String {
        return try {
            block()
        } catch (e: Throwable) {
            "error"
        }
    }

    private fun fillEntry(ctx: Context, id: String): String {
        val entry = try {
            VaultStore.find(ctx, id)
        } catch (_: Throwable) {
            return "error"
        } ?: return "not_found"
        return fill(ctx, entry.username, entry.password)
    }

    private fun fillTotp(ctx: Context, id: String): String {
        val entry = try {
            VaultStore.find(ctx, id)
        } catch (_: Throwable) {
            return "error"
        } ?: return "not_found"
        if (entry.totp.isEmpty()) return "empty"
        val code = TotpEngine.generate(entry.totp, System.currentTimeMillis() / 1000L)?.code ?: return "error"
        return fillTotpCode(ctx, code)
    }

    private fun copyEntry(ctx: Context, id: String, which: String): String {
        val entry = try {
            VaultStore.find(ctx, id)
        } catch (_: Throwable) {
            return "error"
        } ?: return "not_found"
        val text = when (which) {
            "user", "username", "account" -> entry.username
            "totp", "otp" -> {
                if (entry.totp.isEmpty()) return "empty"
                TotpEngine.generate(entry.totp, System.currentTimeMillis() / 1000L)?.code.orEmpty()
            }
            else -> entry.password
        }
        if (text.isEmpty()) return "empty"
        val sensitive = which !in setOf("user", "username", "account")
        return if (copyText(ctx, text, sensitive = sensitive)) {
            when (which) {
                "user", "username", "account" -> "copied_user"
                "totp", "otp" -> "copied_totp"
                else -> "copied_pass"
            }
        } else {
            "error"
        }
    }

    private fun openUrl(activity: Activity, url: String): String {
        if (!url.startsWith("https://")) return "error"
        return try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, url.toAndroidUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "ok"
        } catch (_: Throwable) {
            "error"
        }
    }

    private fun String.toAndroidUri() = android.net.Uri.parse(this)

    private fun notifyOverlay(ctx: Context) {
        if (!canNotify(ctx)) return
        val open = PendingIntent.getActivity(
            ctx,
            21,
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("open_compat", "overlay"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        post(ctx, NOTIFY_OVERLAY, "需要悬浮窗权限", "打开分身时才能显示工具箱。点此前往悬浮窗权限页。", open)
    }

    private fun notifyA11y(ctx: Context) {
        if (!canNotify(ctx)) return
        val open = PendingIntent.getActivity(
            ctx,
            22,
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        post(ctx, NOTIFY_A11Y, "无障碍服务已关闭", "一键填入已改为复制到剪贴板。点此可重新开启。", open)
    }

    private fun canNotify(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun post(ctx: Context, id: Int, title: String, text: String, tap: PendingIntent) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL_PERM, "权限提醒", NotificationManager.IMPORTANCE_DEFAULT))
            }
            val n = NotificationCompat.Builder(ctx, CHANNEL_PERM)
                .setSmallIcon(R.drawable.ic_toolbox)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
            nm.notify(id, n)
        } catch (_: Throwable) {
        }
    }
}
