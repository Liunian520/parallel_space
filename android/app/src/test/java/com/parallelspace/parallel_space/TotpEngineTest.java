package com.parallelspace.parallel_space;

import java.nio.charset.StandardCharsets;

/**
 * TotpEngine 纯 Java 单元测试（含 RFC 6238 标准测试向量）。
 */
public final class TotpEngineTest {
    private static int failed;

    private static final String SECRET_20 = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"; // "12345678901234567890"
    private static final String SECRET_32 = toBase32("12345678901234567890123456789012".getBytes(StandardCharsets.US_ASCII));
    private static final String SECRET_64 = toBase32(
            "1234567890123456789012345678901234567890123456789012345678901234".getBytes(StandardCharsets.US_ASCII));

    public static void main(String[] args) {
        rfc6238Vectors();
        parseAndCanonicalize();
        rejectInvalidInputs();
        countdownAndFormat();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("TotpEngineTest ok");
    }

    private static void rfc6238Vectors() {
        long[] times = {59L, 1111111109L, 1111111111L, 1234567890L, 2000000000L};
        String[] sha1_8 = {"94287082", "07081804", "14050471", "89005924", "69279037"};
        String[] sha256_8 = {"46119246", "68084774", "67062674", "91819424", "90698825"};
        String[] sha512_8 = {"90693936", "25091201", "99943326", "93441116", "38618901"};

        for (int i = 0; i < times.length; i++) {
            String uri1 = "otpauth://totp/Test?secret=" + SECRET_20 + "&digits=8&period=30&algorithm=SHA1";
            String uri256 = "otpauth://totp/Test?secret=" + SECRET_32 + "&digits=8&period=30&algorithm=SHA256";
            String uri512 = "otpauth://totp/Test?secret=" + SECRET_64 + "&digits=8&period=30&algorithm=SHA512";

            TotpEngine.Code c1 = TotpEngine.generate(uri1, times[i]);
            TotpEngine.Code c256 = TotpEngine.generate(uri256, times[i]);
            TotpEngine.Code c512 = TotpEngine.generate(uri512, times[i]);

            check(c1 != null && sha1_8[i].equals(c1.code), "SHA1 t=" + times[i] + " expected " + sha1_8[i]);
            check(c256 != null && sha256_8[i].equals(c256.code), "SHA256 t=" + times[i] + " expected " + sha256_8[i]);
            check(c512 != null && sha512_8[i].equals(c512.code), "SHA512 t=" + times[i] + " expected " + sha512_8[i]);
        }

        TotpEngine.Code c6 = TotpEngine.generate(SECRET_20, 59L);
        check(c6 != null && "287082".equals(c6.code), "6-digit SHA1 t=59");
    }

    private static void parseAndCanonicalize() {
        check("JBSWY3DPEHPK3PXP".equals(TotpEngine.canonicalize(" jbsw y3dp-ehpk 3pxp == ")),
                "clean lowercase/space/dash/padding Base32");

        String defaultUri = "otpauth://totp/Google:alice%40example.com?secret=" + SECRET_20
                + "&issuer=Google&digits=6&period=30&algorithm=SHA1";
        check(SECRET_20.equals(TotpEngine.canonicalize(defaultUri)),
                "default SHA1/6/30 uri simplifies to bare Base32");

        String customUri = "otpauth://totp/Custom?secret=jbswy3dpehpk3pxp&digits=8&period=60&algorithm=sha256";
        String canon = TotpEngine.canonicalize(customUri);
        check("otpauth://totp/AlterEgo?secret=JBSWY3DPEHPK3PXP&digits=8&period=60&algorithm=SHA256".equals(canon),
                "custom params preserved in canonical URI");

        TotpEngine.Spec spec = TotpEngine.parseInput(canon);
        check(spec != null && spec.digits == 8 && spec.period == 60 && "SHA256".equals(spec.algorithm),
                "re-parse canonical URI");
    }

    private static void rejectInvalidInputs() {
        check(TotpEngine.parseInput(null) == null, "null rejected");
        check(TotpEngine.parseInput("   ") == null, "blank rejected");
        check(TotpEngine.parseInput("12345678") == null, "invalid Base32 digits 1/8 rejected");
        check(TotpEngine.parseInput("JBSW=3DP") == null, "mid-string padding rejected");
        check(TotpEngine.parseInput("GEZD") == null, "too short (<4 bytes) rejected");
        check(TotpEngine.parseInput("otpauth://hotp/Foo?secret=" + SECRET_20) == null, "hotp rejected");
        check(TotpEngine.parseInput("otpauth://totp/Foo?secret=" + SECRET_20 + "&digits=7") == null, "digits=7 rejected");
        check(TotpEngine.parseInput("otpauth://totp/Foo?secret=" + SECRET_20 + "&period=5") == null, "period<10 rejected");
        check(TotpEngine.parseInput("otpauth://totp/Foo?secret=" + SECRET_20 + "&period=301") == null, "period>300 rejected");
        check(TotpEngine.parseInput("otpauth://totp/Foo?secret=" + SECRET_20 + "&algorithm=MD5") == null, "MD5 rejected");
        check(TotpEngine.generate("invalid!", 100L) == null, "generate invalid returns null");
    }

    private static void countdownAndFormat() {
        TotpEngine.Code at0 = TotpEngine.generate(SECRET_20, 0L);
        TotpEngine.Code at29 = TotpEngine.generate(SECRET_20, 29L);
        TotpEngine.Code at30 = TotpEngine.generate(SECRET_20, 30L);
        check(at0 != null && at0.remainingSeconds == 30 && at0.period == 30, "t=0 remaining=30");
        check(at29 != null && at29.remainingSeconds == 1, "t=29 remaining=1");
        check(at30 != null && at30.remainingSeconds == 30, "t=30 remaining=30");

        TotpEngine.Code custom = TotpEngine.generate(
                "otpauth://totp/X?secret=" + SECRET_20 + "&period=60", 61L);
        check(custom != null && custom.remainingSeconds == 59 && custom.period == 60, "custom period=60 t=61 remaining=59");

        check("081 804".equals(TotpEngine.formatCode("081804")), "format 6 digits");
        check("9428 7082".equals(TotpEngine.formatCode("94287082")), "format 8 digits");
        check("12345".equals(TotpEngine.formatCode("12345")), "format other len passthrough");
        check("".equals(TotpEngine.formatCode(null)), "format null");
    }

    private static String toBase32(byte[] data) {
        final char[] alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();
        StringBuilder sb = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                sb.append(alphabet[(buffer >> bits) & 0x1f]);
            }
        }
        if (bits > 0) {
            sb.append(alphabet[(buffer << (5 - bits)) & 0x1f]);
        }
        return sb.toString();
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            failed++;
            System.err.println("FAIL: " + msg);
        }
    }
}
