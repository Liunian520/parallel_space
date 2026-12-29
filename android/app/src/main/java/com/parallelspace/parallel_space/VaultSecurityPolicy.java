package com.parallelspace.parallel_space;

import java.nio.charset.StandardCharsets;

/**
 * 密码本可选硬件加密锁策略（纯 Java，不依赖 Android SDK）。
 */
public final class VaultSecurityPolicy {
    public static final byte[] MAGIC_V2 = "AEV2".getBytes(StandardCharsets.US_ASCII);
    public static final int IV_LEN = 12;
    public static final int TAG_LEN = 16;
    public static final int MIN_V2_BLOB_LEN = MAGIC_V2.length + IV_LEN + TAG_LEN;
    public static final long DEFAULT_UNLOCK_TTL_MS = 300_000L;

    public static final class UnpackedV2 {
        public final byte[] iv;
        public final byte[] cipherText;

        public UnpackedV2(byte[] iv, byte[] cipherText) {
            this.iv = iv;
            this.cipherText = cipherText;
        }
    }

    private VaultSecurityPolicy() {}

    public static boolean isSessionValid(boolean encryptedMode, long unlockedUntilMs, long nowMs) {
        if (!encryptedMode) return true;
        return unlockedUntilMs > 0L && nowMs < unlockedUntilMs;
    }

    public static boolean shouldRequireAuth(boolean encryptedMode, boolean sessionValid) {
        return encryptedMode && !sessionValid;
    }

    public static byte[] packV2(byte[] iv, byte[] cipherText) {
        if (iv == null || iv.length != IV_LEN) throw new IllegalArgumentException("iv");
        if (cipherText == null || cipherText.length < TAG_LEN) throw new IllegalArgumentException("cipherText");
        byte[] out = new byte[MAGIC_V2.length + IV_LEN + cipherText.length];
        System.arraycopy(MAGIC_V2, 0, out, 0, MAGIC_V2.length);
        System.arraycopy(iv, 0, out, MAGIC_V2.length, IV_LEN);
        System.arraycopy(cipherText, 0, out, MAGIC_V2.length + IV_LEN, cipherText.length);
        return out;
    }

    public static UnpackedV2 unpackV2(byte[] blob) {
        if (blob == null || blob.length < MIN_V2_BLOB_LEN) return null;
        for (int i = 0; i < MAGIC_V2.length; i++) {
            if (blob[i] != MAGIC_V2[i]) return null;
        }
        byte[] iv = new byte[IV_LEN];
        int cipherLen = blob.length - MAGIC_V2.length - IV_LEN;
        byte[] cipher = new byte[cipherLen];
        System.arraycopy(blob, MAGIC_V2.length, iv, 0, IV_LEN);
        System.arraycopy(blob, MAGIC_V2.length + IV_LEN, cipher, 0, cipherLen);
        return new UnpackedV2(iv, cipher);
    }
}
