package com.parallelspace.parallel_space

import android.content.Context
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * 生物识别 / 系统锁屏鉴权（开启可选硬件加密保险箱时生效，默认明文模式直接放行）。
 */
object VaultAuth {
    private const val ALLOWED_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    fun deviceSecure(ctx: Context): Boolean {
        return try {
            val res = BiometricManager.from(ctx).canAuthenticate(ALLOWED_AUTHENTICATORS)
            res == BiometricManager.BIOMETRIC_SUCCESS
        } catch (_: Throwable) {
            false
        }
    }

    fun prompt(activity: FragmentActivity, done: (String) -> Unit) {
        if (!VaultStore.isEncrypted(activity)) {
            done("ok")
            return
        }
        if (!deviceSecure(activity)) {
            done("unavailable")
            return
        }
        val exec = ContextCompat.getMainExecutor(activity)
        var finished = false
        val finish: (String) -> Unit = { code ->
            if (!finished) {
                finished = true
                if (code == "ok") VaultSession.open()
                done(code)
            }
        }
        val prompt = BiometricPrompt(
            activity,
            exec,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    finish("ok")
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    val code = if (errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                        errorCode == BiometricPrompt.ERROR_CANCELED
                    ) {
                        "cancelled"
                    } else {
                        "error"
                    }
                    finish(code)
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("解锁 Alter Ego 密码本")
            .setSubtitle("验证指纹或设备锁屏以读取硬件加密保险箱")
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .build()
        try {
            prompt.authenticate(info)
        } catch (_: Throwable) {
            finish("error")
        }
    }
}

/** 硬件加密保险箱会话窗口（默认 5 分钟免重复验证）。 */
object VaultSession {
    @Volatile private var unlockedUntilMs = 0L

    fun open(seconds: Int = (VaultSecurityPolicy.DEFAULT_UNLOCK_TTL_MS / 1000L).toInt()) {
        val sec = seconds.coerceIn(30, 3600)
        unlockedUntilMs = SystemClock.elapsedRealtime() + sec * 1000L
    }

    fun valid(encryptedMode: Boolean = true): Boolean =
        VaultSecurityPolicy.isSessionValid(encryptedMode, unlockedUntilMs, SystemClock.elapsedRealtime())

    fun close() {
        unlockedUntilMs = 0L
    }

    fun touch() {
        if (unlockedUntilMs > SystemClock.elapsedRealtime()) {
            open()
        }
    }
}
