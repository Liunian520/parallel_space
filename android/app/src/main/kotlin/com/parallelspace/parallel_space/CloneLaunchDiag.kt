package com.parallelspace.parallel_space

import android.app.Activity
import android.app.Application
import android.content.ContentProviderClient
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.BActivityThread
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Guest-process (`:pN`) lightweight black-box startup, crash, and stall tracer.
 * Records Application fallback detection, Activity lifecycle, uncaught exceptions,
 * and 4.5s/9.5s main-thread stall stack snapshots into host `toolbox_crash.log`.
 */
object CloneLaunchDiag {
    private const val TAG = "CloneLaunchDiag"
    private const val PROVIDER_SUFFIX = ".proxy_content_provider_bridge"
    private const val MAX_ACT_LOGS = 30

    private val installed = AtomicBoolean(false)
    private val handlingUncaught = ThreadLocal<Boolean>()
    private val logPool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ae-guest-log").apply { isDaemon = true }
    }
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ae-guest-watchdog").apply { isDaemon = true }
    }

    private val timerLock = Any()
    private val actLock = Any()
    private val liveActs = Collections.newSetFromMap(IdentityHashMap<Activity, Boolean>())

    @Volatile private var appCreateStartMs = 0L
    @Volatile private var everResumed = false
    @Volatile private var lastPhase = "init"
    @Volatile private var lastAct = ""
    @Volatile private var resumedCount = 0
    private val actLogCount = AtomicInteger(0)

    private var stall4sFuture: ScheduledFuture<*>? = null
    private var stall9sFuture: ScheduledFuture<*>? = null
    private var noNextActFuture: ScheduledFuture<*>? = null
    private var healthyFuture: ScheduledFuture<*>? = null
    private val stallCrashRecorded = AtomicBoolean(false)
    private val healthyRecorded = AtomicBoolean(false)

    fun install() {
        val isBlack = try {
            BlackBoxCore.get().isBlackProcess
        } catch (_: Throwable) {
            false
        }
        if (!isBlack) return
        ensureUncaughtHandler()
        ClientTransactionCompat.setDiagnosticSink { level, msg ->
            logHost(level, msg)
        }
        if (!installed.compareAndSet(false, true)) return
        try {
            BlackBoxCore.get().addAppLifecycleCallback(object : AppLifecycleCallback() {
                override fun beforeApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                    onBeforeAppCreate(p, pn, a, u)
                }

                override fun afterApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                    onAfterAppCreate(p, pn, a, u)
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    onActEvent("created", activity)
                }

                override fun onActivityStarted(activity: Activity) {
                    onActEvent("started", activity)
                }

                override fun onActivityResumed(activity: Activity) {
                    onActResumed(activity)
                }

                override fun onActivityPaused(activity: Activity) {
                    onActPaused(activity)
                }

                override fun onActivityDestroyed(activity: Activity) {
                    onActDestroyed(activity)
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "addAppLifecycleCallback failed", t)
        }
    }

    fun logHost(level: String, msg: String) {
        val isBlack = try {
            BlackBoxCore.get().isBlackProcess
        } catch (_: Throwable) {
            false
        }
        if (!isBlack) return
        try {
            logPool.execute {
                writeHostOrDirect(level, msg)
            }
        } catch (_: Throwable) {
        }
    }

    private fun writeHostOrDirect(level: String, msg: String) {
        val ctx = try {
            BlackBoxCore.getContext()
        } catch (_: Throwable) {
            null
        } ?: return
        var delivered = false
        var client: ContentProviderClient? = null
        try {
            val uri = Uri.parse("content://${ctx.packageName}$PROVIDER_SUFFIX")
            client = ctx.contentResolver.acquireUnstableContentProviderClient(uri)
            if (client != null) {
                val extras = Bundle().apply {
                    putString("level", level)
                    putString("msg", msg)
                }
                val reply = client.call("log", null, extras)
                delivered = reply?.getBoolean("ok", false) == true
            }
        } catch (_: Throwable) {
        } finally {
            if (client != null) {
                try {
                    if (Build.VERSION.SDK_INT >= 24) client.close()
                    else @Suppress("DEPRECATION") client.release()
                } catch (_: Throwable) {
                }
            }
        }
        if (!delivered) {
            try {
                ToolboxCrashLog.append(ctx, level, msg)
            } catch (_: Throwable) {
            }
        }
    }

    private class GuestExceptionHandler(
        val prev: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            if (handlingUncaught.get() != true) {
                handlingUncaught.set(true)
                try {
                    val ctx = try {
                        BlackBoxCore.getContext()
                    } catch (_: Throwable) {
                        null
                    }
                    if (ctx != null) {
                        val pkg = safeGuestPkg()
                        val uid = safeGuestUserId()
                        val stack = CloneLaunchDiagPolicy.formatStackSummary(e.stackTrace, 14)
                        val msg = "guest_uncaught pkg=$pkg pid=${Process.myPid()} thread=${t.name} " +
                            "phase=$lastPhase act=$lastAct ex=${e.javaClass.name}:${e.message} stack=$stack"
                        ToolboxCrashLog.append(ctx, "FATAL", msg, e)
                        if (pkg.isNotEmpty()) {
                            val elapsed = if (appCreateStartMs > 0L) {
                                SystemClock.elapsedRealtime() - appCreateStartMs
                            } else {
                                0L
                            }
                            if (CloneCrashGuardPolicy.isStartupCrash(elapsed, everResumed)) {
                                val alreadyCompat = CloneCompatModePolicy.shouldSkipOptionalHooks(
                                    CloneCompatModeFile.getEffective(ctx.filesDir, pkg, uid),
                                )
                                val next = CloneCrashGuardFile.recordCrash(
                                    ctx.filesDir,
                                    pkg,
                                    uid,
                                    "uncaught:${e.javaClass.simpleName}",
                                    alreadyCompat,
                                    System.currentTimeMillis(),
                                )
                                if (next.autoRescued || next.recommendShizuku) {
                                    ToolboxCrashLog.append(
                                        ctx,
                                        "WARN",
                                        "crash_guard pkg=$pkg u=$uid count=${next.consecutiveCrashes} " +
                                            "autoRescued=${next.autoRescued} recommendShizuku=${next.recommendShizuku} " +
                                            "reason=${next.lastReason}",
                                    )
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    handlingUncaught.set(false)
                }
            }
            try {
                prev?.uncaughtException(t, e)
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureUncaughtHandler() {
        try {
            val cur = Thread.getDefaultUncaughtExceptionHandler()
            if (cur !is GuestExceptionHandler) {
                Thread.setDefaultUncaughtExceptionHandler(GuestExceptionHandler(cur))
            }
        } catch (_: Throwable) {
        }
    }

    private fun onBeforeAppCreate(p: String?, pn: String?, a: Application?, u: Int) {
        ensureUncaughtHandler()
        appCreateStartMs = SystemClock.elapsedRealtime()
        lastPhase = "app_before_create"
        val pkg = p?.takeIf { it.isNotBlank() } ?: safeGuestPkg()
        val userId = if (u >= 0) u else safeGuestUserId()
        val declaredCls = try {
            BlackBoxCore.getBPackageManager().getApplicationInfo(pkg, 0, userId)?.className
        } catch (_: Throwable) {
            null
        }
        val actualCls = a?.javaClass?.name
        val bareFallback = CloneLaunchDiagPolicy.isBareApplicationClass(actualCls, declaredCls)
        val soCount = countSoFiles(a?.applicationInfo?.nativeLibraryDir)
        val compat = CloneUniversalBinderFix.currentCompatRecord()
        val compatSummary =
            "compatMode=${compat.compatMode} " +
                "ubinder=${CloneCompatModePolicy.shouldUseUniversalBinderGuard(compat)} " +
                "skipInsets=${CloneCompatModePolicy.shouldSkipWindowInsets(compat)} " +
                CloneUniversalBinderFix.diagSummary()
        logHost(
            if (bareFallback) "WARN" else "INFO",
            "guest_app_before pkg=$pkg proc=$pn u=$userId pid=${Process.myPid()} " +
                "actualCls=$actualCls declaredCls=$declaredCls bareFallback=$bareFallback " +
                "nativeLibSo=$soCount $compatSummary",
        )
        scheduleInitialStallWatch(pkg)
    }

    private fun onAfterAppCreate(p: String?, pn: String?, a: Application?, u: Int) {
        ensureUncaughtHandler()
        lastPhase = "app_after_create"
        val elapsed = if (appCreateStartMs > 0L) SystemClock.elapsedRealtime() - appCreateStartMs else -1L
        val pkg = p?.takeIf { it.isNotBlank() } ?: safeGuestPkg()
        logHost(
            "INFO",
            "guest_app_after pkg=$pkg proc=$pn u=$u elapsedMs=$elapsed actualCls=${a?.javaClass?.name}",
        )
    }

    private fun onActEvent(ev: String, act: Activity) {
        val cls = act.javaClass.name
        lastPhase = "act_$ev"
        lastAct = cls
        val liveCount = synchronized(actLock) {
            liveActs.add(act)
            liveActs.size
        }
        if (ev == "created") {
            synchronized(timerLock) {
                noNextActFuture?.cancel(false)
                noNextActFuture = null
            }
        }
        val idx = actLogCount.getAndIncrement()
        if (CloneLaunchDiagPolicy.shouldEmitLifecycleLog(idx, MAX_ACT_LOGS)) {
            logHost(
                "INFO",
                "guest_act ev=$ev pkg=${safeGuestPkg()} cls=$cls finishing=${act.isFinishing} live=$liveCount",
            )
        }
    }

    private fun onActResumed(act: Activity) {
        val cls = act.javaClass.name
        everResumed = true
        lastPhase = "act_resumed"
        lastAct = cls
        resumedCount++
        val liveCount = synchronized(actLock) {
            liveActs.add(act)
            liveActs.size
        }
        synchronized(timerLock) {
            stall4sFuture?.cancel(false)
            stall4sFuture = null
            stall9sFuture?.cancel(false)
            stall9sFuture = null
            noNextActFuture?.cancel(false)
            noNextActFuture = null
            if (!healthyRecorded.get() && healthyFuture == null) {
                val gPkg = safeGuestPkg()
                val gUid = safeGuestUserId()
                if (gPkg.isNotBlank()) {
                    healthyFuture = scheduler.schedule(
                        {
                            if (everResumed && healthyRecorded.compareAndSet(false, true)) {
                                val ctx = try { BlackBoxCore.getContext() } catch (_: Throwable) { null }
                                if (ctx != null) {
                                    CloneCrashGuardFile.recordHealthy(ctx.filesDir, gPkg, gUid)
                                }
                            }
                        },
                        15_000L,
                        TimeUnit.MILLISECONDS,
                    )
                }
            }
        }
        val idx = actLogCount.getAndIncrement()
        if (CloneLaunchDiagPolicy.shouldEmitLifecycleLog(idx, MAX_ACT_LOGS)) {
            logHost(
                "INFO",
                "guest_act ev=resumed pkg=${safeGuestPkg()} cls=$cls finishing=${act.isFinishing} live=$liveCount",
            )
        }
    }

    private fun onActPaused(act: Activity) {
        val cls = act.javaClass.name
        lastPhase = "act_paused"
        lastAct = cls
        val liveCount = synchronized(actLock) { liveActs.size }
        val idx = actLogCount.getAndIncrement()
        if (CloneLaunchDiagPolicy.shouldEmitLifecycleLog(idx, MAX_ACT_LOGS)) {
            logHost(
                "INFO",
                "guest_act ev=paused pkg=${safeGuestPkg()} cls=$cls finishing=${act.isFinishing} live=$liveCount",
            )
        }
    }

    private fun onActDestroyed(act: Activity) {
        val cls = act.javaClass.name
        lastPhase = "act_destroyed"
        lastAct = cls
        val liveCount = synchronized(actLock) {
            liveActs.remove(act)
            liveActs.size
        }
        val idx = actLogCount.getAndIncrement()
        if (CloneLaunchDiagPolicy.shouldEmitLifecycleLog(idx, MAX_ACT_LOGS)) {
            logHost(
                "INFO",
                "guest_act ev=destroyed pkg=${safeGuestPkg()} cls=$cls finishing=${act.isFinishing} live=$liveCount",
            )
        }
        if (liveCount == 0 && resumedCount == 0 && !everResumed) {
            val pkg = safeGuestPkg()
            synchronized(timerLock) {
                noNextActFuture?.cancel(false)
                noNextActFuture = scheduler.schedule(
                    { dumpStallIfNotResumed(pkg, "GUEST_NO_NEXT_ACT") },
                    3500L,
                    TimeUnit.MILLISECONDS,
                )
            }
        }
    }

    private fun scheduleInitialStallWatch(pkg: String) {
        synchronized(timerLock) {
            if (everResumed) return
            stall4sFuture?.cancel(false)
            stall9sFuture?.cancel(false)
            stall4sFuture = scheduler.schedule(
                { dumpStallIfNotResumed(pkg, "GUEST_STALL_4.5S") },
                4500L,
                TimeUnit.MILLISECONDS,
            )
            stall9sFuture = scheduler.schedule(
                { dumpStallIfNotResumed(pkg, "GUEST_STALL_9.5S") },
                9500L,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun dumpStallIfNotResumed(pkg: String, tag: String) {
        if (everResumed) return
        try {
            val frames = Looper.getMainLooper().thread.stackTrace
            val stack = CloneLaunchDiagPolicy.formatStackSummary(frames, 16)
            val liveCount = synchronized(actLock) { liveActs.size }
            logHost(
                "WARN",
                "$tag pkg=$pkg pid=${Process.myPid()} phase=$lastPhase lastAct=$lastAct " +
                    "actEvents=${actLogCount.get()} live=$liveCount mainStack=$stack",
            )
            if ((tag == "GUEST_NO_NEXT_ACT" || tag == "GUEST_STALL_9.5S") &&
                pkg.isNotBlank() &&
                stallCrashRecorded.compareAndSet(false, true)
            ) {
                val ctx = try { BlackBoxCore.getContext() } catch (_: Throwable) { null }
                if (ctx != null) {
                    val uid = safeGuestUserId()
                    val alreadyCompat = CloneCompatModePolicy.shouldSkipOptionalHooks(
                        CloneCompatModeFile.getEffective(ctx.filesDir, pkg, uid),
                    )
                    val next = CloneCrashGuardFile.recordCrash(
                        ctx.filesDir,
                        pkg,
                        uid,
                        tag,
                        alreadyCompat,
                        System.currentTimeMillis(),
                    )
                    if (next.autoRescued || next.recommendShizuku) {
                        logHost(
                            "WARN",
                            "crash_guard pkg=$pkg u=$uid count=${next.consecutiveCrashes} " +
                                "autoRescued=${next.autoRescued} recommendShizuku=${next.recommendShizuku} reason=$tag",
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            logHost("WARN", "$tag pkg=$pkg failed=${t.javaClass.simpleName}:${t.message}")
        }
    }

    private fun safeGuestPkg(): String = try {
        BActivityThread.getAppPackageName()?.trim().orEmpty()
    } catch (_: Throwable) {
        ""
    }

    private fun safeGuestUserId(): Int = try {
        BActivityThread.getUserId().coerceAtLeast(0)
    } catch (_: Throwable) {
        0
    }

    private fun countSoFiles(dirPath: String?): Int {
        if (dirPath.isNullOrBlank()) return 0
        return try {
            File(dirPath).listFiles()?.count { it.isFile && it.name.endsWith(".so") } ?: 0
        } catch (_: Throwable) {
            0
        }
    }
}
