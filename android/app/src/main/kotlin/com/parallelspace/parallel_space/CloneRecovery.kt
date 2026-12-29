package com.parallelspace.parallel_space

import android.content.Context
import androidx.core.content.pm.ShortcutManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 从还在的磁盘目录、名称文件和已固定快捷方式里读回分身身份。
 * 只读，不创建、不搬移、不覆盖那些目录里的数据。
 */
object CloneRecovery {
    private data class Hit(val pkg: String, val userId: Int, val label: String)
    data class DiskClone(val pkg: String, val userId: Int)

    fun diskHasClones(ctx: Context): Boolean = scanDiskClones(ctx).isNotEmpty()

    fun scanDiskClones(ctx: Context): List<DiskClone> {
        val seen = LinkedHashMap<String, DiskClone>()
        for (hit in scanDisk(ctx)) {
            if (!validPkg(hit.pkg) || hit.userId !in 0..63) continue
            if (hit.pkg == ctx.packageName || VirtualGms.isComponent(hit.pkg)) continue
            val key = "${hit.pkg}#${hit.userId}"
            if (!seen.containsKey(key)) {
                seen[key] = DiskClone(hit.pkg, hit.userId)
            }
        }
        return seen.values.toList()
    }

    /** 从 Flutter 已保存的分身列表里读取身份（仅 pkg + userId，不读写任何密码或应用数据）。 */
    fun scanSavedClones(ctx: Context): List<DiskClone> = try {
        val app = ctx.applicationContext ?: ctx
        val raw = app.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
            .getString("flutter.clones.v1", null) ?: return emptyList()
        val start = raw.indexOf('[')
        if (start < 0) return emptyList()
        val arr = JSONArray(raw.substring(start))
        val seen = LinkedHashMap<String, DiskClone>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val pkg = o.optString("pkg").trim()
            if (!validPkg(pkg) || pkg == app.packageName || VirtualGms.isComponent(pkg)) continue
            val uid = o.optString("uid")
            val fallbackUserId = CloneId.userId(uid)
            val userId = when {
                o.has("u") -> o.optInt("u", fallbackUserId)
                o.has("userId") -> o.optInt("userId", fallbackUserId)
                else -> fallbackUserId
            }
            if (userId !in 0..63) continue
            val key = "$pkg#$userId"
            if (!seen.containsKey(key)) {
                seen[key] = DiskClone(pkg, userId)
            }
        }
        seen.values.toList()
    } catch (_: Throwable) {
        emptyList()
    }

    /** 只读诊断摘要：仅统计目录名和子项数量，不读取文件内容或隐私数据。 */
    fun inspectStorage(ctx: Context): String = try {
        val app = ctx.applicationContext ?: ctx
        val parent = app.filesDir?.parentFile
        val appDirs = parent?.let {
            File(it, "blackbox/data/app").listFiles()
                ?.filter { d -> d.isDirectory }
                ?.map { d -> d.name }
                ?.sorted()
                ?.take(10)
        } ?: emptyList()
        val userDirs = ArrayList<String>()
        if (parent != null) {
            for ((rel, tag) in listOf("blackbox/data/user" to "u", "blackbox/data/user_de" to "de")) {
                val users = File(parent, rel).listFiles() ?: continue
                for (userDir in users.sortedBy { it.name }) {
                    if (!userDir.isDirectory) continue
                    if (userDir.name.toIntOrNull() == null) continue
                    val pkgs = userDir.listFiles() ?: continue
                    for (pkgDir in pkgs.sortedBy { it.name }) {
                        if (!pkgDir.isDirectory) continue
                        if (userDirs.size >= 16) break
                        userDirs += "$tag/${userDir.name}/${pkgDir.name}(${pkgDir.list()?.size ?: -1})"
                    }
                }
            }
        }
        val saved = scanSavedClones(app).take(16).map { "${it.pkg}#${it.userId}" }
        val names = scanNames(app).take(16).map { "${it.pkg}#${it.userId}" }
        val shortcuts = scanShortcuts(app).take(16).map { "${it.pkg}#${it.userId}" }
        "appDirs=$appDirs userDirs=$userDirs saved=$saved names=$names shortcuts=$shortcuts"
    } catch (t: Throwable) {
        "inspectErr=${t.javaClass.simpleName}:${t.message}"
    }

    fun scan(ctx: Context): List<Map<String, Any?>> {
        val merged = LinkedHashMap<String, Hit>()
        fun put(hit: Hit, preferLabel: Boolean) {
            if (!validPkg(hit.pkg) || hit.userId !in 0..63) return
            if (hit.pkg == ctx.packageName || VirtualGms.isComponent(hit.pkg)) return
            val key = "${hit.pkg}#${hit.userId}"
            val prev = merged[key]
            val label = hit.label.trim()
            merged[key] = when {
                prev == null -> Hit(hit.pkg, hit.userId, label)
                preferLabel && label.isNotEmpty() -> prev.copy(label = label)
                prev.label.isEmpty() && label.isNotEmpty() -> prev.copy(label = label)
                else -> prev
            }
        }
        for (hit in scanDisk(ctx)) put(hit, false)
        for (hit in scanNames(ctx)) put(hit, false)
        for (hit in scanShortcuts(ctx)) put(hit, true)
        return merged.values.map { mapOf("pkg" to it.pkg, "userId" to it.userId, "label" to it.label) }
    }

    private fun scanDisk(ctx: Context): List<Hit> {
        val parent = ctx.filesDir?.parentFile ?: return emptyList()
        val out = ArrayList<Hit>()
        for (rel in listOf("blackbox/data/user", "blackbox/data/user_de")) {
            val users = File(parent, rel).listFiles() ?: continue
            for (userDir in users) {
                if (!userDir.isDirectory) continue
                val userId = userDir.name.toIntOrNull() ?: continue
                val pkgs = userDir.listFiles() ?: continue
                for (pkgDir in pkgs) {
                    if (!pkgDir.isDirectory) continue
                    val children = pkgDir.list()
                    if (children == null || children.isEmpty()) continue
                    out += Hit(pkgDir.name, userId, "")
                }
            }
        }
        return out
    }

    private fun scanNames(ctx: Context): List<Hit> {
        val file = File(ctx.filesDir, CloneNames.FILE)
        if (!file.isFile) return emptyList()
        return try {
            val json = JSONObject(file.readText())
            val out = ArrayList<Hit>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val split = key.lastIndexOf('#')
                if (split <= 0) continue
                val pkg = key.substring(0, split)
                val userId = key.substring(split + 1).toIntOrNull() ?: continue
                out += Hit(pkg, userId, json.optString(key))
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun scanShortcuts(ctx: Context): List<Hit> {
        return try {
            val pinned = ShortcutManagerCompat.getShortcuts(ctx, ShortcutManagerCompat.FLAG_MATCH_PINNED)
            val out = ArrayList<Hit>()
            for (info in pinned) {
                val intent = info.intent ?: continue
                if (intent.component?.className != ShortcutTrampolineActivity::class.java.name) continue
                val rawDataId = intent.data?.lastPathSegment?.let { android.net.Uri.decode(it) }
                val rawCloneId = intent.getStringExtra(MainActivity.EXTRA_CLONE_ID)?.takeIf { it.isNotBlank() }
                    ?: rawDataId
                val pkg = intent.getStringExtra(Shortcuts.EXTRA_PKG)?.takeIf { it.isNotBlank() }
                    ?: CloneId.pkg(rawCloneId).takeIf { it.isNotBlank() }
                    ?: continue
                val userId = CloneId.userId(rawCloneId)
                out += Hit(pkg, userId, info.shortLabel?.toString() ?: "")
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun validPkg(pkg: String): Boolean =
        pkg.matches(Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$"))
}
