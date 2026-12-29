package com.parallelspace.parallel_space

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import top.niunaijun.blackbox.core.env.BEnvironment
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

/**
 * Synchronizes native `.so` libraries from host Split APKs (`splitSourceDirs`) into
 * BlackBox's virtual lib directory and collects APK layout telemetry for diagnostics.
 */
object CloneSplitApkFix {
    private const val IO_BUF_SIZE = 32 * 1024

    fun syncAndInspect(ctx: Context, pkg: String): String {
        val ai = try {
            ctx.packageManager.getApplicationInfo(pkg, 0)
        } catch (t: Throwable) {
            return "pmErr=${t.javaClass.simpleName}:${t.message}"
        }
        val splitPaths = ai.splitSourceDirs?.filter { CloneSplitApkPolicy.isSplitApkPath(it) }.orEmpty()
        val bcoreLibDir = try {
            BEnvironment.getAppLibDir(pkg)
        } catch (_: Throwable) {
            null
        }
        var copied = 0
        if (bcoreLibDir != null && splitPaths.isNotEmpty()) {
            val supportedAbis = Build.SUPPORTED_ABIS ?: emptyArray()
            val buf = ByteArray(IO_BUF_SIZE)
            for (path in splitPaths) {
                copied += syncSplitFile(File(path), bcoreLibDir, supportedAbis, buf)
            }
        }
        val bcoreSoCount = countSoFiles(bcoreLibDir)
        val hostSoCount = ai.nativeLibraryDir?.let { countSoFiles(File(it)) } ?: 0
        val splitNames = splitPaths.take(4).joinToString(",") { File(it).name }
        val extractNative = (ai.flags and ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS) != 0
        val appCls = ai.className ?: "default"
        return "targetSdk=${ai.targetSdkVersion} appCls=$appCls extractNative=$extractNative " +
            "splits=${splitPaths.size}[$splitNames] copiedSplitSo=$copied bcoreLibSo=$bcoreSoCount hostLibSo=$hostSoCount"
    }

    private fun syncSplitFile(
        apkFile: File,
        libDir: File,
        supportedAbis: Array<String>,
        buf: ByteArray,
    ): Int {
        if (!apkFile.isFile || !apkFile.canRead()) return 0
        var copied = 0
        try {
            ZipFile(apkFile).use { zip ->
                val names = ArrayList<String>()
                val en = zip.entries()
                while (en.hasMoreElements()) {
                    names.add(en.nextElement().name)
                }
                val abi = CloneSplitApkPolicy.selectBestAbiForZipEntries(supportedAbis, names) ?: return 0
                if (!libDir.exists() && !libDir.mkdirs()) return 0
                for (name in names) {
                    if (!CloneSplitApkPolicy.shouldExtractSoEntry(name, abi)) continue
                    val baseName = CloneSplitApkPolicy.soFileName(name) ?: continue
                    val entry = zip.getEntry(name) ?: continue
                    val outFile = File(libDir, baseName)
                    val expectedSize = entry.size
                    if (outFile.isFile && expectedSize >= 0L && outFile.length() == expectedSize) {
                        continue
                    }
                    val tmpFile = File(libDir, "$baseName.tmp")
                    try {
                        zip.getInputStream(entry).use { input ->
                            FileOutputStream(tmpFile).use { output ->
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                }
                            }
                        }
                        if (outFile.exists()) outFile.delete()
                        if (tmpFile.renameTo(outFile)) {
                            outFile.setReadable(true, false)
                            outFile.setExecutable(true, false)
                            copied++
                        }
                    } finally {
                        if (tmpFile.exists()) tmpFile.delete()
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return copied
    }

    private fun countSoFiles(dir: File?): Int {
        if (dir == null || !dir.isDirectory) return 0
        return try {
            dir.listFiles()?.count { it.isFile && it.name.endsWith(".so") } ?: 0
        } catch (_: Throwable) {
            0
        }
    }
}
