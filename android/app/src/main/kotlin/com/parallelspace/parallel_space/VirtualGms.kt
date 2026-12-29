package com.parallelspace.parallel_space

import android.content.pm.PackageManager
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore

internal object VirtualGms {
    private const val TAG = "VirtualGms"
    private val packages = listOf(
        "com.google.android.gsf",
        "com.google.android.gms",
        "com.android.vending",
    )

    fun isComponent(pkg: String): Boolean = pkg in packages

    // One setup at a time; Bcore stores package metadata across virtual users.
    @Synchronized
    fun configure(pm: PackageManager, pkg: String, userId: Int, install: Boolean): Map<String, String> {
        val core = BlackBoxCore.get()
        return try {
            if (userId < 0 || isComponent(pkg) || !core.isInstalled(pkg, userId)) {
                return mapOf("r" to "unavailable")
            }
            val pending = packages.filterNot { core.isInstalled(it, userId) }
            if (pending.isEmpty()) return mapOf("r" to "installed")

            val missing = pending.filter { component ->
                try {
                    !pm.getApplicationInfo(component, 0).enabled
                } catch (_: PackageManager.NameNotFoundException) {
                    true
                }
            }
            if (missing.isNotEmpty()) return failure("missing_host", missing.joinToString())
            if (!install) return mapOf("r" to "available")

            // Do not use Bcore's bulk installer: it skips invisible packages and its rollback
            // uninstalls even Google components that were already present in this virtual user.
            for (component in pending) {
                if (!core.isInstalled(pkg, userId)) return mapOf("r" to "unavailable")
                val result = core.installPackageAsUser(component, userId)
                if (!result.success || !core.isInstalled(component, userId)) {
                    Log.w(TAG, "Install failed for $component: ${result.msg}")
                    return failure("install_failed", component)
                }
            }
            val remaining = packages.filterNot { core.isInstalled(it, userId) }
            if (remaining.isEmpty()) mapOf("r" to "installed")
            else failure("install_failed", remaining.joinToString())
        } catch (e: Exception) {
            Log.w(TAG, "Google services setup failed", e)
            failure(if (install) "install_failed" else "unavailable", "无法读取或安装 Google 组件")
        }
    }

    private fun failure(code: String, detail: String) = mapOf("r" to code, "detail" to detail)
}
