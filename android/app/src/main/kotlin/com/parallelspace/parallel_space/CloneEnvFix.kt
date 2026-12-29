package com.parallelspace.parallel_space

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import android.util.Log
import android.view.Window
import android.view.WindowManager
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.BActivityThread
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.TimeZone
import java.util.WeakHashMap

/**
 * 分身独立环境沙盒（防截屏与多任务隐私、独立语言、独立时区），仅在 `:pN` 分身进程生效。
 */
object CloneEnvFix {
    private const val TAG = "CloneEnvFix"

    @Volatile private var lifecycleAdded = false
    @Volatile private var initialTimeZone: TimeZone? = null
    @Volatile private var initialLocale: Locale? = null
    @Volatile private var tzOverridden = false
    @Volatile private var localeOverridden = false
    private val securedWindows = Collections.synchronizedMap(WeakHashMap<Window, Boolean>())

    private fun captureInitialDefaultsOnce() {
        if (initialTimeZone == null) {
            initialTimeZone = TimeZone.getDefault()
        }
        if (initialLocale == null) {
            initialLocale = Locale.getDefault()
        }
    }

    fun install() {
        try {
            if (!BlackBoxCore.get().isBlackProcess) return
        } catch (_: Throwable) {
            return
        }
        applyProcessEnv(null)
        if (!lifecycleAdded) {
            lifecycleAdded = true
            try {
                BlackBoxCore.get().addAppLifecycleCallback(object : AppLifecycleCallback() {
                    override fun beforeApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                        applyProcessEnv(a?.resources)
                    }

                    override fun afterApplicationOnCreate(p: String?, pn: String?, a: Application?, u: Int) {
                        applyProcessEnv(a?.resources)
                    }

                    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                        applyActivityEnv(activity)
                    }

                    override fun onActivityResumed(activity: Activity) {
                        applyActivityEnv(activity)
                    }
                })
            } catch (t: Throwable) {
                Log.w(TAG, "lifecycle", t)
            }
        }
    }

    private fun currentRecord(): CloneEnvPolicy.Record? {
        return try {
            if (!BlackBoxCore.get().isBlackProcess) return null
            val pkg = BActivityThread.getAppPackageName()?.trim().orEmpty()
            val host = BlackBoxCore.getHostPkg()
            if (pkg.isEmpty() || pkg == host) return null
            val uid = BActivityThread.getUserId().coerceAtLeast(0)
            val dir: File = BlackBoxCore.getContext()?.filesDir ?: return null
            CloneEnvFile.get(dir, pkg, uid)
        } catch (_: Throwable) {
            null
        }
    }

    private fun applyProcessEnv(res: Resources?) {
        if (CloneCompatModePolicy.shouldSkipOptionalHooks(CloneUniversalBinderFix.currentCompatRecord())) {
            return
        }
        val rec = currentRecord()
        applyTimeZone(rec?.timeZoneId.orEmpty())
        applyLocale(rec?.localeTag.orEmpty(), res)
    }

    private fun applyActivityEnv(activity: Activity) {
        if (CloneCompatModePolicy.shouldSkipOptionalHooks(CloneUniversalBinderFix.currentCompatRecord())) {
            return
        }
        val rec = currentRecord()
        applyTimeZone(rec?.timeZoneId.orEmpty())
        applyLocale(rec?.localeTag.orEmpty(), activity.resources)
        val w = activity.window ?: return
        try {
            if (rec?.secureScreen == true) {
                if ((w.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) == 0) {
                    w.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    securedWindows[w] = true
                }
            } else if (securedWindows.remove(w) == true) {
                w.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "secureWindow", t)
        }
    }

    private fun applyTimeZone(tzId: String) {
        if (tzId.isEmpty()) {
            if (tzOverridden) {
                runCatching {
                    val orig = initialTimeZone ?: return@runCatching
                    TimeZone.setDefault(orig)
                    System.setProperty("user.timezone", orig.id)
                }
                tzOverridden = false
            }
            return
        }
        captureInitialDefaultsOnce()
        runCatching {
            val tz = TimeZone.getTimeZone(tzId)
            TimeZone.setDefault(tz)
            System.setProperty("user.timezone", tz.id)
            tzOverridden = true
        }
    }

    private fun applyLocale(localeTag: String, res: Resources?) {
        if (localeTag.isEmpty()) {
            if (localeOverridden) {
                runCatching {
                    val orig = initialLocale ?: return@runCatching
                    Locale.setDefault(orig)
                    if (res != null) {
                        val cfg = Configuration(res.configuration)
                        cfg.setLocale(orig)
                        @Suppress("DEPRECATION")
                        res.updateConfiguration(cfg, res.displayMetrics)
                    }
                }
                localeOverridden = false
            }
            return
        }
        captureInitialDefaultsOnce()
        runCatching {
            val locale = Locale.forLanguageTag(localeTag)
            if (locale.language.isNullOrEmpty()) return
            Locale.setDefault(locale)
            if (res != null) {
                val cfg = Configuration(res.configuration)
                cfg.setLocale(locale)
                @Suppress("DEPRECATION")
                res.updateConfiguration(cfg, res.displayMetrics)
            }
            localeOverridden = true
        }
    }
}
