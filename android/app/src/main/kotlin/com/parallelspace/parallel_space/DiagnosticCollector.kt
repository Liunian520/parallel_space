package com.parallelspace.parallel_space

import android.content.Context
import android.os.Build
import java.security.MessageDigest

/**
 * 收集并脱敏用于用户主动反馈的设备元数据与诊断日志。
 * 不采集安装列表、账号或密码本内容；在原生与 Dart 双重脱敏后再上传。
 */
object DiagnosticCollector {
    private const val MAX_LOG_LINES = 200
    private const val MAX_LOG_CHARS = 64 * 1024
    private const val MAX_CRASH_CHARS = 16 * 1024

    private val bearerRegex = Regex("Bearer\\s+[A-Za-z0-9._-]+", RegexOption.IGNORE_CASE)
    private val agentTokenRegex = Regex(("lnau" + "_") + "[A-Za-z0-9_]+")
    private val headerSecretRegex = Regex(
        "(Authorization|Cookie|Set-Cookie|X-Analytics-Ingest-Key)\\s*[:=]\\s*[^\\r\\n,;]+",
        RegexOption.IGNORE_CASE,
    )
    private val kvSecretRegex = Regex(
        "[\"']?(password|passwd|pwd|token|gate_token|session_token|secret|totp|pin)[\"']?\\s*[:=]\\s*[\"']?([^\\s&,;\"'\\}\\]]+)[\"']?",
        RegexOption.IGNORE_CASE,
    )
    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val phoneRegex = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")

    fun deviceMeta(ctx: Context): Map<String, Any?> = mapOf(
        "brand" to (Build.BRAND ?: ""),
        "manufacturer" to (Build.MANUFACTURER ?: ""),
        "model" to (Build.MODEL ?: ""),
        "release" to (Build.VERSION.RELEASE ?: ""),
        "sdk" to Build.VERSION.SDK_INT,
        "abi" to (Build.SUPPORTED_ABIS.firstOrNull() ?: ""),
        "rom" to OemAdapter.rom,
        "romLabel" to OemAdapter.label,
    )

    fun sanitizeText(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
        text = bearerRegex.replace(text, "Bearer [REDACTED]")
        text = agentTokenRegex.replace(text, "[REDACTED]")
        text = headerSecretRegex.replace(text) { mr -> "${mr.groupValues[1]}: [REDACTED]" }
        text = kvSecretRegex.replace(text) { mr -> "${mr.groupValues[1]}=[REDACTED]" }
        text = emailRegex.replace(text, "[EMAIL_REDACTED]")
        text = phoneRegex.replace(text, "[PHONE_REDACTED]")
        return text
    }

    fun collect(ctx: Context): Map<String, Any?> {
        val app = ctx.applicationContext
        val engineStatus = try {
            VirtualEngine.status()
        } catch (_: Throwable) {
            emptyMap<String, Any?>()
        }
        val workState = try {
            WorkProfile.status(app)["state"]?.toString() ?: "unknown"
        } catch (_: Throwable) {
            "unknown"
        }
        val overlayGranted = try {
            OemAdapter.canDrawOverlay(app)
        } catch (_: Throwable) {
            false
        }
        val a11yOn = try {
            OemAdapter.accessibilityOn(app)
        } catch (_: Throwable) {
            false
        }

        val rawLogs = try {
            val f = ToolboxCrashLog.file(app)
            if (f.isFile) f.readText(Charsets.UTF_8) else ""
        } catch (_: Throwable) {
            ""
        }

        val tailLogs = sanitizeText(tailLines(rawLogs, MAX_LOG_LINES, MAX_LOG_CHARS))
        val lastCrashBlock = extractLatestFatalBlock(rawLogs)
        val sanitizedCrash = sanitizeText(lastCrashBlock).take(MAX_CRASH_CHARS)
        val hasRecentCrash = sanitizedCrash.isNotBlank()
        val fingerprint = if (hasRecentCrash) sha256Prefix(lastCrashBlock) else ""

        val device = linkedMapOf<String, Any?>()
        device.putAll(deviceMeta(app))
        device["engineAvailable"] = engineStatus["available"] == true
        device["engineName"] = engineStatus["engine"]?.toString() ?: ""
        device["engineError"] = sanitizeText(engineStatus["error"]?.toString() ?: "")
        device["workState"] = workState
        device["overlayGranted"] = overlayGranted
        device["accessibilityOn"] = a11yOn

        return mapOf(
            "device" to device,
            "logs" to tailLogs,
            "last_crash" to sanitizedCrash,
            "hasRecentCrash" to hasRecentCrash,
            "latestCrashFingerprint" to fingerprint,
        )
    }

    private fun tailLines(raw: String, maxLines: Int, maxChars: Int): String {
        if (raw.isBlank()) return ""
        val lines = raw.lineSequence().toList()
        val start = (lines.size - maxLines).coerceAtLeast(0)
        val joined = lines.subList(start, lines.size).joinToString("\n")
        return if (joined.length > maxChars) joined.substring(joined.length - maxChars) else joined
    }

    private fun extractLatestFatalBlock(raw: String): String {
        if (raw.isBlank()) return ""
        val marker = "FATAL["
        val idx = raw.lastIndexOf(marker)
        if (idx < 0) return ""
        val lineStart = raw.lastIndexOf('\n', idx).let { if (it < 0) 0 else it + 1 }
        val endIdx = raw.indexOf("\n---\n", idx)
        return if (endIdx > lineStart) {
            raw.substring(lineStart, endIdx).trim()
        } else {
            raw.substring(lineStart).trim()
        }
    }

    private fun sha256Prefix(text: String): String = try {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        digest.joinToString("") { "%02x".format(it) }.take(16)
    } catch (_: Throwable) {
        ""
    }
}
