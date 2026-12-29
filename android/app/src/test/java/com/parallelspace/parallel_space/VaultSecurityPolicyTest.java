package com.parallelspace.parallel_space;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * VaultSecurityPolicy 纯 Java 单元测试。
 */
public final class VaultSecurityPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        check(VaultSecurityPolicy.isSessionValid(false, 0L, 1000L), "plaintext mode always unlocked");
        check(!VaultSecurityPolicy.isSessionValid(true, 1000L, 1000L), "expired session invalid");
        check(VaultSecurityPolicy.isSessionValid(true, 2000L, 1000L), "active session valid");
        check(!VaultSecurityPolicy.shouldRequireAuth(false, false), "plaintext never requires auth");
        check(VaultSecurityPolicy.shouldRequireAuth(true, false), "encrypted locked requires auth");
        check(!VaultSecurityPolicy.shouldRequireAuth(true, true), "encrypted unlocked skips auth");

        byte[] iv = new byte[VaultSecurityPolicy.IV_LEN];
        Arrays.fill(iv, (byte) 7);
        byte[] cipher = "0123456789abcdef_payload".getBytes(StandardCharsets.UTF_8);
        byte[] packed = VaultSecurityPolicy.packV2(iv, cipher);
        VaultSecurityPolicy.UnpackedV2 unpacked = VaultSecurityPolicy.unpackV2(packed);
        check(unpacked != null && Arrays.equals(iv, unpacked.iv) && Arrays.equals(cipher, unpacked.cipherText),
                "v2 pack/unpack preserves IV and ciphertext");

        packed[0] = 'X';
        check(VaultSecurityPolicy.unpackV2(packed) == null, "corrupt magic rejected");
        check(VaultSecurityPolicy.unpackV2(new byte[10]) == null, "short blob rejected");

        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("VaultSecurityPolicyTest ok");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
