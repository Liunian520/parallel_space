package com.parallelspace.parallel_space

import android.app.Application
import android.content.Context

/**
 * 初始化 BlackBox 虚拟引擎（NewBlackbox / Bcore）。
 * 失败时 [VirtualEngine.available] 为 false，UI 会诚实提示。
 */
class ParallelSpaceApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // 解封 Android 隐藏 API（libadb-android / Conscrypt / BlackBox 在宿主机与子进程中均依赖反射访问）
        try {
            me.weishu.reflection.Reflection.unseal(base)
        } catch (_: Throwable) {
        }
        VirtualEngine.attach(base)
    }

    override fun onCreate() {
        super.onCreate()
        try {
            ToolboxCrashLog.installHandler(this, "app")
        } catch (_: Throwable) {
        }
        VirtualEngine.create(this)
        try {
            val proc = try { ProcessNameCompat.get(this) } catch (_: Throwable) { "?" }
            ToolboxCrashLog.append(
                this,
                "INFO",
                "engine create proc=$proc sdk=${android.os.Build.VERSION.SDK_INT} ready=${VirtualEngine.available} err=${VirtualEngine.error ?: "none"}",
            )
        } catch (_: Throwable) {
        }
        try {
            ToolboxController.install(this)
            A11yKeeper.ensure(this, "app")
        } catch (_: Throwable) {
        }
    }
}
