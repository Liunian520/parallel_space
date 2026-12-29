package com.parallelspace.parallel_space

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackbox.fake.frameworks.BActivityManager
import java.io.File

/**
 * 分身进程运行状态、PSS/RSS 内存占用、数据/快照空间统计与一键清理。
 */
object CloneProcessMonitor {
    private const val MAX_WALK_DEPTH = 24
    private const val MAX_WALK_FILES = 25_000

    fun statsForClone(ctx: Context, pkg: String, userId: Int): Map<String, Any?> {
        val cleanPkg = pkg.trim()
        val uid = userId.coerceAtLeast(0)
        if (cleanPkg.isEmpty()) return emptyStats("", uid)

        val pids = findClonePids(cleanPkg, uid)
        val isRunning = pids.isNotEmpty() || runCatching {
            BlackBoxCore.isRunningApplication(cleanPkg, uid)
        }.getOrDefault(false)

        val memoryKb = measureMemoryKb(ctx, pids)
        val dataBytes = measureCloneDataBytes(cleanPkg, uid)
        val snapshotBytes = CloneSnapshotStore.totalBytesForClone(ctx.filesDir, cleanPkg, uid)

        return mapOf(
            "pkg" to cleanPkg,
            "userId" to uid,
            "running" to isRunning,
            "pids" to pids,
            "memoryKb" to memoryKb,
            "dataBytes" to dataBytes,
            "snapshotBytes" to snapshotBytes,
        )
    }

    fun runningSummary(ctx: Context, clones: List<Pair<String, Int>>): Map<String, Any?> {
        val items = ArrayList<Map<String, Any?>>(clones.size)
        var runningCount = 0
        var totalMemoryKb = 0L

        for ((pkg, uidRaw) in clones) {
            val cleanPkg = pkg.trim()
            val uid = uidRaw.coerceAtLeast(0)
            if (cleanPkg.isEmpty()) continue

            val pids = findClonePids(cleanPkg, uid)
            val isRunning = pids.isNotEmpty() || runCatching {
                BlackBoxCore.isRunningApplication(cleanPkg, uid)
            }.getOrDefault(false)
            val memoryKb = if (isRunning && pids.isNotEmpty()) measureMemoryKb(ctx, pids) else 0L
            if (isRunning) runningCount++
            totalMemoryKb += memoryKb
            items += mapOf(
                "pkg" to cleanPkg,
                "userId" to uid,
                "running" to isRunning,
                "memoryKb" to memoryKb,
            )
        }
        return mapOf(
            "r" to "ok",
            "items" to items,
            "runningCount" to runningCount,
            "totalMemoryKb" to totalMemoryKb,
        )
    }

    fun statsAll(ctx: Context, clones: List<Pair<String, Int>>): Map<String, Any?> {
        val items = ArrayList<Map<String, Any?>>(clones.size)
        var runningCount = 0
        var totalMemoryKb = 0L
        var totalDataBytes = 0L
        var totalSnapshotBytes = 0L

        for ((pkg, uid) in clones) {
            val st = statsForClone(ctx, pkg, uid)
            items += st
            if (st["running"] == true) runningCount++
            totalMemoryKb += (st["memoryKb"] as? Number)?.toLong() ?: 0L
            totalDataBytes += (st["dataBytes"] as? Number)?.toLong() ?: 0L
            totalSnapshotBytes += (st["snapshotBytes"] as? Number)?.toLong() ?: 0L
        }
        return mapOf(
            "r" to "ok",
            "items" to items,
            "runningCount" to runningCount,
            "totalMemoryKb" to totalMemoryKb,
            "totalDataBytes" to totalDataBytes,
            "totalSnapshotBytes" to totalSnapshotBytes,
        )
    }

    fun stopAllRunning(ctx: Context, clones: List<Pair<String, Int>>): Map<String, Any?> {
        if (!VirtualEngine.available) {
            return mapOf("r" to "engine_unavailable", "detail" to (VirtualEngine.error ?: "引擎未就绪"))
        }
        var stopped = 0
        var freedKb = 0L
        for ((pkg, uid) in clones) {
            val pids = findClonePids(pkg, uid)
            val isRunning = pids.isNotEmpty() || runCatching {
                BlackBoxCore.isRunningApplication(pkg, uid)
            }.getOrDefault(false)
            if (!isRunning) continue
            val memKb = measureMemoryKb(ctx, pids)
            val r = VirtualEngine.stop(pkg, uid)
            if (r["r"] == "ok") {
                stopped++
                freedKb += memKb
            }
        }
        return mapOf("r" to "ok", "stopped" to stopped, "freedMemoryKb" to freedKb)
    }

    private fun emptyStats(pkg: String, userId: Int): Map<String, Any?> = mapOf(
        "pkg" to pkg,
        "userId" to userId,
        "running" to false,
        "pids" to emptyList<Int>(),
        "memoryKb" to 0L,
        "dataBytes" to 0L,
        "snapshotBytes" to 0L,
    )

    private fun findClonePids(pkg: String, userId: Int): List<Int> {
        val out = ArrayList<Int>()
        try {
            val info = BActivityManager.get().getRunningAppProcesses(pkg, userId)
            val list = info?.mAppProcessInfoList
            if (list != null) {
                for (p in list) {
                    if (p != null && p.pid > 0 && p.pid != Process.myPid()) {
                        out += p.pid
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return out.distinct()
    }

    private fun measureMemoryKb(ctx: Context, pids: List<Int>): Long {
        if (pids.isEmpty()) return 0L
        val samples = LongArray(pids.size)
        try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val memInfos = am.getProcessMemoryInfo(pids.toIntArray())
                for (i in pids.indices) {
                    val pss = memInfos.getOrNull(i)?.totalPss ?: 0
                    if (pss > 0) samples[i] = pss.toLong()
                }
            }
        } catch (_: Throwable) {
        }
        for (i in pids.indices) {
            if (samples[i] <= 0L) {
                samples[i] = readProcVmRssKb(pids[i])
            }
        }
        return CloneProcessPolicy.summarizeMemoryKb(samples)
    }

    private fun readProcVmRssKb(pid: Int): Long {
        if (pid <= 0) return 0L
        return try {
            val f = File("/proc/$pid/status")
            if (!f.isFile) return 0L
            val text = f.readText(Charsets.UTF_8)
            CloneProcessPolicy.parseVmRssKb(text)
        } catch (_: Throwable) {
            0L
        }
    }

    private fun measureCloneDataBytes(pkg: String, userId: Int): Long {
        if (!VirtualEngine.available) return 0L
        var sum = 0L
        val roots = listOf(
            runCatching { BEnvironment.getDataDir(pkg, userId) }.getOrNull(),
            runCatching { BEnvironment.getDeDataDir(pkg, userId) }.getOrNull(),
            runCatching { BEnvironment.getExternalDataDir(pkg, userId) }.getOrNull(),
        )
        val counter = intArrayOf(0)
        for (r in roots) {
            if (r != null && r.exists()) {
                sum += dirSize(r, 0, counter)
            }
        }
        return sum
    }

    private fun dirSize(dir: File, depth: Int, counter: IntArray): Long {
        if (depth > MAX_WALK_DEPTH || counter[0] >= MAX_WALK_FILES) return 0L
        if (isSymlink(dir)) return 0L
        if (dir.isFile) {
            counter[0]++
            return dir.length()
        }
        val list = dir.listFiles() ?: return 0L
        var total = 0L
        for (f in list) {
            if (counter[0] >= MAX_WALK_FILES) break
            if (depth == 0 && f.name == "lib") continue
            total += dirSize(f, depth + 1, counter)
        }
        return total
    }

    private fun isSymlink(f: File): Boolean = FileIoCompat.isSymlink(f)
}
