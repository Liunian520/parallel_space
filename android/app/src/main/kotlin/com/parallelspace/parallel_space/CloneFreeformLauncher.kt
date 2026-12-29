package com.parallelspace.parallel_space;

import android.app.ActivityOptions;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import top.niunaijun.blackbox.BlackBoxCore;

/**
 * 分身「自由小窗」与旁路同屏启动。
 *
 * 仅在 BlackBox `:black` 服务端进程内包装 `BlackBoxCore.sContext` 的 `startActivity`，
 * 消费一次性的 [CloneWindowLaunchPolicy.PENDING_FILE] 票据，为匹配 `ProxyActivity` 的启动挂载
 * Freeform WindowingMode + Bounds（Android 9+ 支持窗口模式，Android 7/8 支持 Bounds）。
 */
object CloneFreeformLauncher {
    private const val TAG = "CloneFreeform"
    @Volatile private var installed = false

    fun installServerHook() {
        try {
            if (!BlackBoxCore.get().isServerProcess) return
        } catch (_: Throwable) {
            return
        }
        if (installed) return
        synchronized(this) {
            if (installed) return
            try {
                val f = BlackBoxCore::class.java.getDeclaredField("sContext").apply { isAccessible = true }
                val orig = f.get(null) as? Context ?: return
                if (orig is FreeformContextWrapper) {
                    installed = true
                    return
                }
                f.set(null, FreeformContextWrapper(orig))
                installed = true
                Log.i(TAG, "installed server freeform wrapper")
            } catch (t: Throwable) {
                Log.w(TAG, "installServerHook", t)
            }
        }
    }

    fun launchFreeform(
        ctx: Context,
        pkg: String,
        userId: Int,
        mode: String = CloneWindowLaunchPolicy.MODE_FREEFORM,
    ): Map<String, Any?> {
        val normMode = CloneWindowLaunchPolicy.normalizeMode(mode)
        val dm = ctx.resources.displayMetrics
        val bounds = CloneWindowLaunchPolicy.computeFreeformBounds(dm.widthPixels, dm.heightPixels)
        val req = CloneWindowLaunchPolicy.PendingRequest(
            pkg,
            userId.coerceAtLeast(0),
            normMode,
            bounds.left,
            bounds.top,
            bounds.right,
            bounds.bottom,
            System.currentTimeMillis() + CloneWindowLaunchPolicy.TTL_MS,
        )
        CloneWindowLaunchPolicy.writePending(ctx.filesDir, req)
        val res = VirtualEngine.launch(pkg, userId.coerceAtLeast(0))
        if (res["r"] != "ok") {
            CloneWindowLaunchPolicy.clearIfMatches(ctx.filesDir, req)
        }
        return res + ("mode" to normMode)
    }

    private class FreeformContextWrapper(base: Context) : ContextWrapper(base) {
        override fun startActivity(intent: Intent) {
            startActivityInternal(intent, null)
        }

        override fun startActivity(intent: Intent, options: Bundle?) {
            startActivityInternal(intent, options)
        }

        private fun startActivityInternal(intent: Intent, options: Bundle?) {
            val comp = intent.component?.className
            if (comp == null || !comp.contains("ProxyActivity")) {
                if (options != null) super.startActivity(intent, options) else super.startActivity(intent)
                return
            }
            val req = CloneWindowLaunchPolicy.consumePending(filesDir, System.currentTimeMillis())
            if (req == null) {
                if (options != null) super.startActivity(intent, options) else super.startActivity(intent)
                return
            }
            try {
                val launchedIntent = Intent(intent)
                val bundle = if (req.mode == CloneWindowLaunchPolicy.MODE_FREEFORM) {
                    buildFreeformBundle(req)
                } else {
                    if (req.mode == CloneWindowLaunchPolicy.MODE_ADJACENT) {
                        launchedIntent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    options
                }
                if (bundle != null) {
                    super.startActivity(launchedIntent, bundle)
                } else {
                    super.startActivity(launchedIntent)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "startActivity freeform fallback", t)
                if (options != null) super.startActivity(intent, options) else super.startActivity(intent)
            }
        }

        private fun buildFreeformBundle(req: CloneWindowLaunchPolicy.PendingRequest): Bundle {
            val opts = ActivityOptions.makeBasic()
            opts.setLaunchBounds(Rect(req.left, req.top, req.right, req.bottom))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    val m = ActivityOptions::class.java.getMethod(
                        "setLaunchWindowingMode",
                        Int::class.javaPrimitiveType,
                    )
                    m.invoke(opts, CloneWindowLaunchPolicy.WINDOWING_MODE_FREEFORM)
                } catch (_: Throwable) {
                }
            }
            return opts.toBundle()
        }
    }
}
