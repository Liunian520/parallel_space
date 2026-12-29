package com.parallelspace.parallel_space

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * 分身「时间机器」快照宿主管家（创建 / 列举 / 3 秒原地回滚 / 改名 / 删除）。
 * 复用 [CloneDataBackup] 打包与还原管线，默认跳过 APK 体积以实现轻量极速快照，
 * 同时连带保存设备标识、单分身定位与隐私围栏状态。
 */
object CloneSnapshotStore {
    private val seq = AtomicInteger(0)
    private val lock = Any()

    fun list(ctx: Context, pkg: String, userId: Int): Map<String, Any?> {
        val cleanPkg = pkg.trim()
        val uid = userId.coerceAtLeast(0)
        if (cleanPkg.isEmpty()) return mapOf("r" to "error", "detail" to "包名不能为空")
        val dir = CloneSnapshotIndex.cloneDir(ctx.filesDir, cleanPkg, uid)
        val records = CloneSnapshotIndex.list(ctx.filesDir, cleanPkg, uid)
        val items = ArrayList<Map<String, Any?>>(records.size)
        var totalBytes = 0L
        for (r in records) {
            val f = File(dir, r.fileName)
            if (!f.isFile) {
                runCatching { CloneSnapshotIndex.remove(ctx.filesDir, cleanPkg, uid, r.id) }
                continue
            }
            val actualSize = f.length().coerceAtLeast(r.sizeBytes)
            totalBytes += actualSize
            items += toMap(r, actualSize)
        }
        return mapOf(
            "r" to "ok",
            "items" to items,
            "totalBytes" to totalBytes,
            "maxCount" to CloneSnapshotPolicy.MAX_SNAPSHOTS_PER_CLONE,
        )
    }

    fun create(
        ctx: Context,
        pkg: String,
        userId: Int,
        appName: String,
        customLabel: String?,
        name: String?,
        appVersion: String,
    ): Map<String, Any?> {
        val cleanPkg = pkg.trim()
        val uid = userId.coerceAtLeast(0)
        if (!VirtualEngine.available) {
            return mapOf("r" to "engine_unavailable", "detail" to (VirtualEngine.error ?: "引擎未就绪"))
        }
        if (cleanPkg.isEmpty()) return mapOf("r" to "error", "detail" to "包名不能为空")
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val id = CloneSnapshotPolicy.newSnapshotId(now, seq.incrementAndGet())
            val fileName = "$id.aebak"
            val dir = CloneSnapshotIndex.cloneDir(ctx.filesDir, cleanPkg, uid)
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)

            val packed = CloneDataBackup.pack(
                ctx,
                listOf(CloneDataBackup.Item(cleanPkg, uid, customLabel, appName.ifEmpty { cleanPkg })),
                outFile,
                appVersion,
                includeApk = false,
            )
            if (packed["r"] != "ok") {
                outFile.delete()
                return packed
            }

            val defaultName = "快照 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(now))
            val cleanName = CloneSnapshotPolicy.normalizeName(name, defaultName)
            val hasId = CloneIdentityFile.get(ctx.filesDir, cleanPkg, uid).enabled
            val hasLoc = CloneLocationFile.get(ctx.filesDir, cleanPkg, uid).isActive
            val record = CloneSnapshotPolicy.Record(
                id,
                cleanPkg,
                uid,
                cleanName,
                fileName,
                now,
                outFile.length(),
                appVersion,
                hasId,
                hasLoc,
            )
            CloneSnapshotIndex.add(ctx.filesDir, record)

            val all = CloneSnapshotIndex.list(ctx.filesDir, cleanPkg, uid)
            val toPrune = CloneSnapshotPolicy.planPrune(all, CloneSnapshotPolicy.MAX_SNAPSHOTS_PER_CLONE)
            for (old in toPrune) {
                File(dir, old.fileName).delete()
                CloneSnapshotIndex.remove(ctx.filesDir, cleanPkg, uid, old.id)
            }
            return mapOf(
                "r" to "ok",
                "snapshot" to toMap(record, record.sizeBytes),
            )
        }
    }

    fun restore(ctx: Context, pkg: String, userId: Int, snapId: String): Map<String, Any?> {
        val cleanPkg = pkg.trim()
        val uid = userId.coerceAtLeast(0)
        if (!VirtualEngine.available) {
            return mapOf("r" to "engine_unavailable", "detail" to (VirtualEngine.error ?: "引擎未就绪"))
        }
        synchronized(lock) {
            val rec = CloneSnapshotIndex.find(ctx.filesDir, cleanPkg, uid, snapId)
                ?: return mapOf("r" to "missing", "detail" to "找不到这个快照")
            val dir = CloneSnapshotIndex.cloneDir(ctx.filesDir, cleanPkg, uid)
            val file = File(dir, rec.fileName)
            if (!file.isFile) {
                runCatching { CloneSnapshotIndex.remove(ctx.filesDir, cleanPkg, uid, rec.id) }
                return mapOf("r" to "missing", "detail" to "快照文件已丢失")
            }
            val result = CloneDataBackup.restore(ctx, file, CloneDataPolicy.MODE_OVERWRITE, emptyList())
            val out = LinkedHashMap(result)
            out["snapshotName"] = rec.name
            return out
        }
    }

    fun rename(ctx: Context, pkg: String, userId: Int, snapId: String, newName: String): Map<String, Any?> {
        val cleanPkg = pkg.trim()
        val uid = userId.coerceAtLeast(0)
        val updated = CloneSnapshotIndex.rename(ctx.filesDir, cleanPkg, uid, snapId, newName)
            ?: return mapOf("r" to "missing", "detail" to "找不到这个快照")
        return mapOf("r" to "ok", "snapshot" to toMap(updated, updated.sizeBytes))
    }

    fun delete(ctx: Context, pkg: String, userId: Int, snapId: String): Map<String, Any?> {
        val cleanPkg = pkg.trim()
        val uid = userId.coerceAtLeast(0)
        synchronized(lock) {
            val removed = CloneSnapshotIndex.remove(ctx.filesDir, cleanPkg, uid, snapId)
                ?: return mapOf("r" to "missing", "detail" to "找不到这个快照")
            val dir = CloneSnapshotIndex.cloneDir(ctx.filesDir, cleanPkg, uid)
            File(dir, removed.fileName).delete()
            return mapOf("r" to "ok")
        }
    }

    fun deleteAllForClone(filesDir: File, pkg: String, userId: Int) {
        val cleanPkg = pkg.trim()
        val uid = userId.coerceAtLeast(0)
        if (cleanPkg.isEmpty()) return
        synchronized(lock) {
            runCatching {
                CloneSnapshotIndex.removeAllForClone(filesDir, cleanPkg, uid)
                val dir = CloneSnapshotIndex.cloneDir(filesDir, cleanPkg, uid)
                if (dir.exists()) dir.deleteRecursively()
            }
        }
    }

    fun totalBytesForClone(filesDir: File, pkg: String, userId: Int): Long {
        val cleanPkg = pkg.trim()
        val uid = userId.coerceAtLeast(0)
        if (cleanPkg.isEmpty()) return 0L
        return try {
            val dir = CloneSnapshotIndex.cloneDir(filesDir, cleanPkg, uid)
            if (!dir.isDirectory) return 0L
            var sum = 0L
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".aebak")) sum += f.length()
            }
            sum
        } catch (_: Throwable) {
            0L
        }
    }

    private fun toMap(r: CloneSnapshotPolicy.Record, actualSize: Long): Map<String, Any?> = mapOf(
        "id" to r.id,
        "pkg" to r.pkg,
        "userId" to r.userId,
        "name" to r.name,
        "createdAtMs" to r.createdAtMs,
        "sizeBytes" to actualSize,
        "appVersion" to r.appVersion,
        "hasIdentity" to r.hasIdentity,
        "hasLocation" to r.hasLocation,
    )
}
