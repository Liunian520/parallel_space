package com.parallelspace.parallel_space

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * 原生系统克隆引擎（进阶第二引擎）：
 * 支持「内置无线调试 ADB 引擎（免装 Shizuku）」与「外部 Shizuku」双后端，
 * 使用系统 `profile.CLONE` / `--managed` 多用户执行原生隔离，全程严格校验定长 argv 数组。
 */
object ShizukuCloneEngine {
    private const val REQ_CODE = 4128
    private val USER_ID_CREATED_PATTERN = Pattern.compile("created user id:\\s*(\\d+)", Pattern.CASE_INSENSITIVE)
    @Volatile private var pendingPermListener: Shizuku.OnRequestPermissionResultListener? = null

    private data class CmdResult(val exitCode: Int, val stdout: String, val stderr: String)

    fun isGranted(): Boolean = A11yKeeper.shizukuGranted()

    private fun hasAnyReadyBackend(ctx: Context): Boolean =
        WirelessAdbEngine.isConnected() || A11yKeeper.shizukuGranted() || WirelessAdbEngine.isPaired(ctx)

    fun status(ctx: Context): Map<String, Any?> {
        val installed = A11yKeeper.shizukuInstalled(ctx)
        val running = A11yKeeper.shizukuRunning()
        val shizukuGranted = running && A11yKeeper.shizukuGranted()
        val wireless = WirelessAdbEngine.status(ctx)
        val wirelessConnected = wireless["connected"] == true
        val anyGranted = shizukuGranted || wirelessConnected
        val users = if (anyGranted) listUsers(ctx).map {
            mapOf("id" to it.id, "name" to it.name, "flags" to it.flagsHex, "kind" to it.kind)
        } else {
            emptyList()
        }
        return mapOf(
            "installed" to installed,
            "running" to running,
            "granted" to anyGranted,
            "shizukuGranted" to shizukuGranted,
            "backend" to WirelessAdbPolicy.chooseActiveBackend(wirelessConnected, shizukuGranted),
            "wirelessAdb" to wireless,
            "users" to users,
        )
    }

    fun requestPermission(onAsync: (String) -> Unit): String {
        if (!A11yKeeper.shizukuRunning()) return "not_running"
        if (A11yKeeper.shizukuGranted()) return "ok"
        var listener: Shizuku.OnRequestPermissionResultListener? = null
        return try {
            pendingPermListener?.let {
                try {
                    Shizuku.removeRequestPermissionResultListener(it)
                } catch (_: Throwable) {
                }
            }
            val l = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    if (requestCode != REQ_CODE) return
                    Shizuku.removeRequestPermissionResultListener(this)
                    if (pendingPermListener === this) pendingPermListener = null
                    onAsync(if (grantResult == PackageManager.PERMISSION_GRANTED) "ok" else "denied")
                }
            }
            listener = l
            pendingPermListener = l
            Shizuku.addRequestPermissionResultListener(l)
            Shizuku.requestPermission(REQ_CODE)
            "requested"
        } catch (t: Throwable) {
            listener?.let {
                try {
                    Shizuku.removeRequestPermissionResultListener(it)
                } catch (_: Throwable) {
                }
                if (pendingPermListener === it) pendingPermListener = null
            }
            "error:${t.message}"
        }
    }

    fun listUsers(ctx: Context): List<ShizukuClonePolicy.SystemUser> {
        if (!hasAnyReadyBackend(ctx)) return emptyList()
        val res = runArgv(ctx, ShizukuClonePolicy.buildListUsersCmd())
        if (res.exitCode != 0) return emptyList()
        return ShizukuClonePolicy.parsePmUsers(res.stdout)
    }

    fun ensureCloneUser(ctx: Context): Map<String, Any?> {
        if (!hasAnyReadyBackend(ctx)) {
            return mapOf("r" to "not_granted", "detail" to "请先激活内置无线调试或授权 Shizuku")
        }
        val beforeRes = runArgv(ctx, ShizukuClonePolicy.buildListUsersCmd())
        if (beforeRes.exitCode != 0 && !WirelessAdbEngine.isConnected() && !A11yKeeper.shizukuGranted()) {
            return mapOf(
                "r" to "not_granted",
                "detail" to beforeRes.stderr.ifBlank { "内置无线调试未连接，请点「一键重连」或授权 Shizuku" },
            )
        }
        val beforeUsers = if (beforeRes.exitCode == 0) ShizukuClonePolicy.parsePmUsers(beforeRes.stdout) else emptyList()
        val existing = beforeUsers.firstOrNull { it.kind == "clone" || it.kind == "managed" }
        if (existing != null) {
            runArgv(ctx, ShizukuClonePolicy.buildStartUserCmd(existing.id))
            return mapOf("r" to "ok", "userId" to existing.id, "kind" to existing.kind, "created" to false)
        }
        val beforeIds = beforeUsers.map { it.id }.toSet()
        var createRes = runArgv(ctx, ShizukuClonePolicy.buildCreateCloneUserCmd("AlterEgoClone", true))
        if (createRes.exitCode != 0) {
            createRes = runArgv(ctx, ShizukuClonePolicy.buildCreateCloneUserCmd("AlterEgoClone", false))
        }
        val createdId = extractCreatedUserId(createRes.stdout)
            ?: if (createRes.exitCode == 0) {
                val afterUsers = listUsers(ctx)
                (afterUsers.firstOrNull { it.id !in beforeIds && ShizukuClonePolicy.isValidCloneUserId(it.id) }
                    ?: afterUsers.firstOrNull {
                        it.name == "AlterEgoClone" || it.kind == "clone" || it.kind == "managed"
                    })?.id
            } else {
                null
            }
        if (createdId == null || !ShizukuClonePolicy.isValidCloneUserId(createdId)) {
            val msg = createRes.stderr.ifBlank { createRes.stdout }.ifBlank { "无法创建原生分身用户" }
            return mapOf("r" to "create_failed", "detail" to msg.take(180))
        }
        runArgv(ctx, ShizukuClonePolicy.buildStartUserCmd(createdId))
        return mapOf("r" to "ok", "userId" to createdId, "created" to true)
    }

    fun listUserApps(ctx: Context, userId: Int): Map<String, Any?> {
        if (!hasAnyReadyBackend(ctx)) {
            return mapOf("r" to "not_granted", "apps" to emptyList<Any>(), "detail" to "请先激活内置无线调试或授权 Shizuku")
        }
        if (!ShizukuClonePolicy.isValidCloneUserId(userId)) {
            return mapOf("r" to "invalid_user", "apps" to emptyList<Any>(), "detail" to "无效的原生用户 ID")
        }
        val res = runArgv(ctx, ShizukuClonePolicy.buildListUserPackagesCmd(userId))
        if (res.exitCode != 0) {
            return mapOf(
                "r" to "cmd_failed",
                "apps" to emptyList<Any>(),
                "detail" to res.stderr.ifBlank { res.stdout }.take(160),
            )
        }
        val pm = ctx.packageManager
        val pkgs = ShizukuClonePolicy.parsePmPackages(res.stdout)
        val apps = pkgs.map { pkg ->
            val label = try {
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
            } catch (_: Throwable) {
                pkg
            }
            mapOf("pkg" to pkg, "label" to label)
        }
        return mapOf("r" to "ok", "userId" to userId, "apps" to apps)
    }

    fun installApp(ctx: Context, pkg: String, userId: Int): Map<String, Any?> {
        if (!hasAnyReadyBackend(ctx)) {
            return mapOf("r" to "not_granted", "detail" to "请先激活内置无线调试或授权 Shizuku")
        }
        return try {
            runArgv(ctx, ShizukuClonePolicy.buildStartUserCmd(userId))
            val res = runArgv(ctx, ShizukuClonePolicy.buildInstallExistingCmd(pkg, userId))
            if (res.exitCode == 0 && !res.stdout.contains("not installed", ignoreCase = true)) {
                mapOf("r" to "ok", "pkg" to pkg.trim(), "userId" to userId)
            } else {
                mapOf("r" to "install_failed", "detail" to (res.stderr.ifBlank { res.stdout }).take(180))
            }
        } catch (e: IllegalArgumentException) {
            mapOf("r" to "invalid", "detail" to (e.message ?: "参数无效"))
        }
    }

    fun launchApp(ctx: Context, pkg: String, userId: Int): Map<String, Any?> {
        if (!hasAnyReadyBackend(ctx)) {
            return mapOf("r" to "not_granted", "detail" to "请先激活内置无线调试或授权 Shizuku")
        }
        return try {
            if (!ShizukuClonePolicy.isValidPackageName(pkg) || !ShizukuClonePolicy.isValidCloneUserId(userId)) {
                return mapOf("r" to "invalid", "detail" to "无效的包名或用户 ID")
            }
            val launchIntent = ctx.packageManager.getLaunchIntentForPackage(pkg.trim())
                ?: return mapOf("r" to "no_launcher", "detail" to "未找到可启动入口")
            val cmp = launchIntent.component?.flattenToShortString()
                ?: return mapOf("r" to "no_component", "detail" to "未解析到启动组件")
            runArgv(ctx, ShizukuClonePolicy.buildStartUserCmd(userId))
            val res = runArgv(ctx, ShizukuClonePolicy.buildLaunchCmd(cmp, userId))
            if (res.exitCode == 0 &&
                !res.stderr.contains("Error:", ignoreCase = true) &&
                !res.stdout.contains("Error:", ignoreCase = true)
            ) {
                mapOf("r" to "ok")
            } else {
                mapOf("r" to "launch_failed", "detail" to (res.stderr.ifBlank { res.stdout }).take(180))
            }
        } catch (t: Throwable) {
            mapOf("r" to "error", "detail" to (t.message ?: t.javaClass.simpleName))
        }
    }

    fun uninstallApp(ctx: Context, pkg: String, userId: Int): Map<String, Any?> {
        if (!hasAnyReadyBackend(ctx)) {
            return mapOf("r" to "not_granted", "detail" to "请先激活内置无线调试或授权 Shizuku")
        }
        return try {
            val res = runArgv(ctx, ShizukuClonePolicy.buildUninstallCmd(pkg, userId))
            if (res.exitCode == 0 || res.stdout.contains("Success", ignoreCase = true)) {
                mapOf("r" to "ok")
            } else {
                mapOf("r" to "uninstall_failed", "detail" to (res.stderr.ifBlank { res.stdout }).take(180))
            }
        } catch (e: IllegalArgumentException) {
            mapOf("r" to "invalid", "detail" to (e.message ?: "参数无效"))
        }
    }

    private fun extractCreatedUserId(stdout: String): Int? {
        val m = USER_ID_CREATED_PATTERN.matcher(stdout)
        return if (m.find()) m.group(1)?.toIntOrNull() else null
    }

    private fun runArgv(ctx: Context, argv: Array<String>): CmdResult {
        if (WirelessAdbEngine.isConnected()) {
            val w = WirelessAdbEngine.runArgv(ctx, argv)
            return CmdResult(w.exitCode, w.stdout, w.stderr)
        }
        if (A11yKeeper.shizukuGranted()) {
            return runShizukuArgv(argv)
        }
        if (WirelessAdbEngine.isPaired(ctx)) {
            val w = WirelessAdbEngine.runArgv(ctx, argv)
            return CmdResult(w.exitCode, w.stdout, w.stderr)
        }
        return CmdResult(-1, "", "请先激活内置无线调试或授权 Shizuku")
    }

    private fun runShizukuArgv(argv: Array<String>): CmdResult {
        var proc: Process? = null
        return try {
            val m = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            )
            m.isAccessible = true
            proc = m.invoke(null, argv, null, null) as Process
            val p = proc
            try {
                p.outputStream.close()
            } catch (_: Throwable) {
            }
            val outBuf = StringBuffer()
            val errBuf = StringBuffer()
            val tOut = Thread {
                try {
                    BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).useLines { lines ->
                        lines.forEach { outBuf.append(it).append('\n') }
                    }
                } catch (_: Throwable) {
                }
            }.apply { isDaemon = true; start() }
            val tErr = Thread {
                try {
                    BufferedReader(InputStreamReader(p.errorStream, Charsets.UTF_8)).useLines { lines ->
                        lines.forEach { errBuf.append(it).append('\n') }
                    }
                } catch (_: Throwable) {
                }
            }.apply { isDaemon = true; start() }
            val latch = CountDownLatch(1)
            val waiter = Thread {
                try {
                    p.waitFor()
                } catch (_: Throwable) {
                } finally {
                    latch.countDown()
                }
            }.apply { isDaemon = true; start() }
            val finished = try {
                latch.await(15L, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                false
            }
            if (!finished) {
                if (Build.VERSION.SDK_INT >= 26) {
                    p.destroyForcibly()
                } else {
                    p.destroy()
                }
                return CmdResult(-1, "", "command timed out")
            }
            waiter.join(200L)
            tOut.join(1000L)
            tErr.join(1000L)
            CmdResult(p.exitValue(), outBuf.toString(), errBuf.toString())
        } catch (t: Throwable) {
            CmdResult(-1, "", t.message ?: t.javaClass.simpleName)
        } finally {
            proc?.let { p ->
                try { p.inputStream.close() } catch (_: Throwable) {}
                try { p.errorStream.close() } catch (_: Throwable) {}
                try {
                    if (Build.VERSION.SDK_INT >= 26) p.destroyForcibly() else p.destroy()
                } catch (_: Throwable) {
                }
            }
        }
    }
}
