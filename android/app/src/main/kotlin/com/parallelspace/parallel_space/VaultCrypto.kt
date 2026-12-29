package com.parallelspace.parallel_space

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore 加解密：
 * - `tryDecrypt`: 兼容 1.3.4/1.3.5 旧版 `vault.enc` 迁移；
 * - `encryptV2` / `decryptV2`: 可选硬件加密保险箱与 WebDAV 口令保护（AES-256-GCM，`AEV2` 信封）。
 */
object VaultCrypto {
    private const val ALIAS_V1 = "parallel_space_vault_v1"
    private const val ALIAS_V2 = "parallel_space_vault_v2"
    private const val STORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    fun tryDecrypt(blob: ByteArray): ByteArray? {
        if (blob.size <= IV_LEN) return null
        return try {
            val ks = KeyStore.getInstance(STORE).apply { load(null) }
            if (!ks.containsAlias(ALIAS_V1)) return null
            val key = ks.getKey(ALIAS_V1, null) as? SecretKey ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(TAG_BITS, blob.copyOfRange(0, IV_LEN)),
            )
            cipher.doFinal(blob.copyOfRange(IV_LEN, blob.size))
        } catch (_: Throwable) {
            null
        }
    }

    fun encryptV2(plain: ByteArray): ByteArray? {
        return try {
            val key = getOrCreateV2Key()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain)
            VaultSecurityPolicy.packV2(iv, ct)
        } catch (_: Throwable) {
            null
        }
    }

    fun decryptV2(blob: ByteArray): ByteArray? {
        val unpacked = VaultSecurityPolicy.unpackV2(blob) ?: return null
        return try {
            val ks = KeyStore.getInstance(STORE).apply { load(null) }
            if (!ks.containsAlias(ALIAS_V2)) return null
            val key = ks.getKey(ALIAS_V2, null) as? SecretKey ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(TAG_BITS, unpacked.iv),
            )
            cipher.doFinal(unpacked.cipherText)
        } catch (_: Throwable) {
            null
        }
    }

    private fun getOrCreateV2Key(): SecretKey {
        val ks = KeyStore.getInstance(STORE).apply { load(null) }
        if (ks.containsAlias(ALIAS_V2)) {
            (ks.getKey(ALIAS_V2, null) as? SecretKey)?.let { return it }
        }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS_V2,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    @Deprecated("plaintext vault; kept for binary compat")
    fun encrypt(plain: ByteArray): ByteArray = plain

    @Deprecated("plaintext vault; kept for binary compat")
    fun decrypt(blob: ByteArray): ByteArray = tryDecrypt(blob) ?: blob
}
