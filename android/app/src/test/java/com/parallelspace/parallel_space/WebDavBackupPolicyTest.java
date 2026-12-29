package com.parallelspace.parallel_space;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import javax.crypto.AEADBadTagException;

/**
 * WebDavBackupPolicy 纯 Java 单元测试。
 */
public final class WebDavBackupPolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        urlAndPathChecks();
        encryptionRoundtripChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("WebDavBackupPolicyTest ok");
    }

    private static void urlAndPathChecks() {
        check("https://dav.jianguoyun.com/dav".equals(
                WebDavBackupPolicy.normalizeServerUrl("https://dav.jianguoyun.com/dav/")),
                "strips trailing slash on https");
        check("http://192.168.1.10:5005/webdav".equals(
                WebDavBackupPolicy.normalizeServerUrl("http://192.168.1.10:5005/webdav/")),
                "allows LAN http");
        checkThrows(new Runnable() {
            @Override
            public void run() {
                WebDavBackupPolicy.normalizeServerUrl("http://example.com/dav");
            }
        }, "rejects public http");
        checkThrows(new Runnable() {
            @Override
            public void run() {
                WebDavBackupPolicy.normalizeServerUrl("https://u:p@example.com/dav");
            }
        }, "rejects embedded userinfo in URL");
        check("/AlterEgo/b.enc".equals(WebDavBackupPolicy.normalizeRemotePath("AlterEgo//b.enc")),
                "normalizes remote path");
        checkThrows(new Runnable() {
            @Override
            public void run() {
                WebDavBackupPolicy.normalizeRemotePath("/../secret");
            }
        }, "rejects traversal in remote path");
        check("Basic YWxpY2U6c2VjcmV0".equals(WebDavBackupPolicy.buildBasicAuthHeader("alice", "secret")),
                "encodes Basic auth header");
        check("Basic YWxpY2U6".equals(WebDavBackupPolicy.buildBasicAuthHeader("alice", "")),
                "encodes empty password Basic auth header");
        check("".equals(FileIoCompat.encodeBase64(new byte[0])), "RFC4648 empty base64");
        check("Zg==".equals(FileIoCompat.encodeBase64("f".getBytes(StandardCharsets.UTF_8))), "RFC4648 'f' base64");
        check("Zm8=".equals(FileIoCompat.encodeBase64("fo".getBytes(StandardCharsets.UTF_8))), "RFC4648 'fo' base64");
        check("Zm9v".equals(FileIoCompat.encodeBase64("foo".getBytes(StandardCharsets.UTF_8))), "RFC4648 'foo' base64");
        check(("Basic " + FileIoCompat.encodeBase64("用户:密码".getBytes(StandardCharsets.UTF_8)))
                .equals(WebDavBackupPolicy.buildBasicAuthHeader("用户", "密码")),
                "encodes UTF-8 non-ASCII credentials cleanly");
    }

    private static void encryptionRoundtripChecks() throws Exception {
        byte[] plain = "{\"clones\":[],\"title\":\"Alter Ego\"}".getBytes(StandardCharsets.UTF_8);
        byte[] enc = WebDavBackupPolicy.encryptEnvelope(plain, "strong-pass-123", new SecureRandom());
        byte[] dec = WebDavBackupPolicy.decryptEnvelope(enc, "strong-pass-123");
        check(java.util.Arrays.equals(plain, dec), "AES-GCM envelope decrypts identically");

        boolean badPassFailed = false;
        try {
            WebDavBackupPolicy.decryptEnvelope(enc, "wrong-pass");
        } catch (AEADBadTagException e) {
            badPassFailed = true;
        }
        check(badPassFailed, "wrong passphrase fails GCM tag verification");
    }

    private static void checkThrows(Runnable r, String msg) {
        boolean threw = false;
        try {
            r.run();
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check(threw, msg);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
