package com.parallelspace.parallel_space;

import java.util.Random;

/**
 * CloneLanTransferPolicy 纯 Java 单元测试。
 */
public final class CloneLanTransferPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        pinHostPortUriChecks();
        parseAndMetaRoundtripChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneLanTransferPolicyTest ok");
    }

    private static void pinHostPortUriChecks() {
        Random rng = new Random(42L);
        String pin = CloneLanTransferPolicy.generatePin(rng);
        check(CloneLanTransferPolicy.isValidPin(pin), "generated 6-digit PIN valid");
        check(CloneLanTransferPolicy.isValidPin("000123"), "leading zero PIN valid");
        check(!CloneLanTransferPolicy.isValidPin("12345"), "5-digit PIN invalid");
        check(!CloneLanTransferPolicy.isValidPin("12a456"), "alpha PIN invalid");

        check(CloneLanTransferPolicy.isPreferredLanIpv4("192.168.1.8"), "192.168 preferred LAN");
        check(CloneLanTransferPolicy.isPreferredLanIpv4("10.1.2.3"), "10.x preferred LAN");
        check(CloneLanTransferPolicy.isPreferredLanIpv4("172.20.0.5"), "172.20 preferred LAN");
        check(!CloneLanTransferPolicy.isPreferredLanIpv4("127.0.0.1"), "loopback rejected");
        check(!CloneLanTransferPolicy.isPreferredLanIpv4("169.254.1.2"), "link-local rejected");
        check(!CloneLanTransferPolicy.isPreferredLanIpv4("172.32.0.1"), "172.32 rejected");

        check(CloneLanTransferPolicy.constantTimeEquals("123456", "123456"), "ct equals true");
        check(!CloneLanTransferPolicy.constantTimeEquals("123456", "123457"), "ct equals false");
        check(!CloneLanTransferPolicy.constantTimeEquals("123456", "12345"), "ct diff len false");

        String uri = CloneLanTransferPolicy.buildTransferUri("192.168.1.8", 45678, "042007");
        check("aebak://192.168.1.8:45678/042007".equals(uri), "buildTransferUri matches scheme");
    }

    private static void parseAndMetaRoundtripChecks() {
        CloneLanTransferPolicy.Endpoint e1 = CloneLanTransferPolicy.parseTransferInput("aebak://192.168.1.8:45678/042007");
        check(e1 != null && "192.168.1.8".equals(e1.host) && e1.port == 45678 && "042007".equals(e1.pin),
                "parses aebak:// URI");

        CloneLanTransferPolicy.Endpoint e2 = CloneLanTransferPolicy.parseTransferInput("http://10.0.0.5:18080/654321");
        check(e2 != null && "10.0.0.5".equals(e2.host) && e2.port == 18080 && "654321".equals(e2.pin),
                "parses http:// URI");

        CloneLanTransferPolicy.Endpoint e3 = CloneLanTransferPolicy.parseTransferInput("192.168.31.9:22334/112233");
        check(e3 != null && e3.port == 22334 && "112233".equals(e3.pin), "parses host:port/pin");

        CloneLanTransferPolicy.Endpoint e4 = CloneLanTransferPolicy.parseTransferInput("192.168.31.9:22334 998877");
        check(e4 != null && "998877".equals(e4.pin), "parses space-separated input");

        check(CloneLanTransferPolicy.parseTransferInput("aebak://192.168.1.8:80/123456") == null, "rejects privileged port <1024");
        check(CloneLanTransferPolicy.parseTransferInput("aebak://192.168.1.8:45678/123") == null, "rejects short pin");
        check(CloneLanTransferPolicy.parseTransferInput("") == null, "rejects empty input");

        String sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String metaJson = CloneLanTransferPolicy.buildMetaJson(
                "snap_1.aebak", 4096L, sha, "com.tencent.mm", "微信·\"主号\"", "1.3.49", 9999999L);
        CloneLanTransferPolicy.TransferMeta meta = CloneLanTransferPolicy.parseMetaJson(metaJson);
        check(meta != null
                && "snap_1.aebak".equals(meta.fileName)
                && meta.fileSize == 4096L
                && sha.equals(meta.sha256)
                && "com.tencent.mm".equals(meta.pkg)
                && "微信·\"主号\"".equals(meta.label)
                && "1.3.49".equals(meta.appVersion),
                "meta JSON roundtrips escaped Chinese label and sha256");

        check(CloneLanTransferPolicy.parseMetaJson("{\"fileName\":\"a\",\"fileSize\":10,\"sha256\":\"short\"}") == null,
                "rejects invalid sha256 meta");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
