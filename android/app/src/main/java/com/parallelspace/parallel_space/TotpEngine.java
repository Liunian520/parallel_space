package com.parallelspace.parallel_space;

import java.io.ByteArrayOutputStream;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 离线 RFC 6238 TOTP 生成与密钥解析（支持裸 Base32 密钥与 otpauth://totp/... URI）。
 * 纯 Java 实现，不依赖 Android SDK，供 VaultStore / VaultLive 与单元测试共用。
 */
public final class TotpEngine {
    public static final int DEFAULT_DIGITS = 6;
    public static final int DEFAULT_PERIOD = 30;
    public static final String DEFAULT_ALGORITHM = "SHA1";
    private static final int MIN_SECRET_BYTES = 4;

    private static final int[] BASE32_LUT = new int[128];

    static {
        Arrays.fill(BASE32_LUT, -1);
        for (int i = 0; i < 26; i++) {
            BASE32_LUT['A' + i] = i;
        }
        for (int i = 0; i < 6; i++) {
            BASE32_LUT['2' + i] = 26 + i;
        }
    }

    public static final class Spec {
        public final String secretBase32;
        public final int digits;
        public final int period;
        public final String algorithm;

        public Spec(String secretBase32, int digits, int period, String algorithm) {
            this.secretBase32 = secretBase32;
            this.digits = digits;
            this.period = period;
            this.algorithm = algorithm;
        }
    }

    public static final class Code {
        public final String code;
        public final int remainingSeconds;
        public final int period;

        public Code(String code, int remainingSeconds, int period) {
            this.code = code;
            this.remainingSeconds = remainingSeconds;
            this.period = period;
        }
    }

    private TotpEngine() {}

    public static Spec parseInput(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;

        if (trimmed.toLowerCase(Locale.US).startsWith("otpauth://")) {
            return parseOtpAuth(trimmed);
        }
        String clean = cleanBase32(trimmed);
        if (clean == null || decodeBase32(clean) == null) return null;
        return new Spec(clean, DEFAULT_DIGITS, DEFAULT_PERIOD, DEFAULT_ALGORITHM);
    }

    private static Spec parseOtpAuth(String raw) {
        URI uri;
        try {
            uri = URI.create(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || !"otpauth".equalsIgnoreCase(scheme)) return null;
        if (host == null || !"totp".equalsIgnoreCase(host)) return null;

        String query = uri.getRawQuery();
        if (query == null || query.isEmpty()) return null;

        String secret = null;
        int digits = DEFAULT_DIGITS;
        int period = DEFAULT_PERIOD;
        String algorithm = DEFAULT_ALGORITHM;

        String[] pairs = query.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = urlDecode(pair.substring(0, eq)).toLowerCase(Locale.US);
            String v = urlDecode(pair.substring(eq + 1));
            if ("secret".equals(k)) {
                secret = v;
            } else if ("digits".equals(k)) {
                try {
                    digits = Integer.parseInt(v.trim());
                } catch (NumberFormatException e) {
                    return null;
                }
                if (digits != 6 && digits != 8) return null;
            } else if ("period".equals(k)) {
                try {
                    period = Integer.parseInt(v.trim());
                } catch (NumberFormatException e) {
                    return null;
                }
                if (period < 10 || period > 300) return null;
            } else if ("algorithm".equals(k)) {
                String alg = v.trim().toUpperCase(Locale.US);
                if (!"SHA1".equals(alg) && !"SHA256".equals(alg) && !"SHA512".equals(alg)) {
                    return null;
                }
                algorithm = alg;
            }
        }
        String clean = cleanBase32(secret);
        if (clean == null || decodeBase32(clean) == null) return null;
        return new Spec(clean, digits, period, algorithm);
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    public static String canonicalize(String raw) {
        Spec spec = parseInput(raw);
        if (spec == null) return null;
        if (spec.digits == DEFAULT_DIGITS
                && spec.period == DEFAULT_PERIOD
                && DEFAULT_ALGORITHM.equals(spec.algorithm)) {
            return spec.secretBase32;
        }
        return "otpauth://totp/AlterEgo?secret="
                + spec.secretBase32
                + "&digits="
                + spec.digits
                + "&period="
                + spec.period
                + "&algorithm="
                + spec.algorithm;
    }

    public static Code generate(String raw, long epochSeconds) {
        Spec spec = parseInput(raw);
        if (spec == null) return null;
        byte[] key = decodeBase32(spec.secretBase32);
        if (key == null) return null;

        long period = spec.period;
        long counter = epochSeconds >= 0
                ? epochSeconds / period
                : (epochSeconds - period + 1) / period;
        int elapsed = (int) (((epochSeconds % period) + period) % period);
        int remaining = spec.period - elapsed;

        byte[] msg = new byte[8];
        long c = counter;
        for (int i = 7; i >= 0; i--) {
            msg[i] = (byte) (c & 0xffL);
            c >>>= 8;
        }

        byte[] hash;
        try {
            String jcaAlg = hmacAlgorithmName(spec.algorithm);
            Mac mac = Mac.getInstance(jcaAlg);
            mac.init(new SecretKeySpec(key, jcaAlg));
            hash = mac.doFinal(msg);
        } catch (GeneralSecurityException e) {
            return null;
        }

        int offset = hash[hash.length - 1] & 0x0f;
        int binary = ((hash[offset] & 0x7f) << 24)
                | ((hash[offset + 1] & 0xff) << 16)
                | ((hash[offset + 2] & 0xff) << 8)
                | (hash[offset + 3] & 0xff);
        long mod = 1L;
        for (int i = 0; i < spec.digits; i++) mod *= 10L;
        long otp = (binary & 0x7fffffffL) % mod;
        StringBuilder code = new StringBuilder(Long.toString(otp));
        while (code.length() < spec.digits) {
            code.insert(0, '0');
        }
        return new Code(code.toString(), remaining, spec.period);
    }

    public static String formatCode(String code) {
        if (code == null) return "";
        if (code.length() == 6) {
            return code.substring(0, 3) + " " + code.substring(3);
        }
        if (code.length() == 8) {
            return code.substring(0, 4) + " " + code.substring(4);
        }
        return code;
    }

    private static String hmacAlgorithmName(String algorithm) {
        if ("SHA256".equals(algorithm)) return "HmacSHA256";
        if ("SHA512".equals(algorithm)) return "HmacSHA512";
        return "HmacSHA1";
    }

    static String cleanBase32(String input) {
        if (input == null) return null;
        StringBuilder sb = new StringBuilder();
        boolean sawPadding = false;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n' || ch == '-') {
                continue;
            }
            if (ch == '=') {
                sawPadding = true;
                continue;
            }
            if (sawPadding) {
                return null;
            }
            char upper = Character.toUpperCase(ch);
            if (upper >= 128 || BASE32_LUT[upper] < 0) {
                return null;
            }
            sb.append(upper);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    static byte[] decodeBase32(String cleanUpper) {
        if (cleanUpper == null || cleanUpper.isEmpty()) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream((cleanUpper.length() * 5) / 8 + 1);
        int buffer = 0;
        int bitsLeft = 0;
        for (int i = 0; i < cleanUpper.length(); i++) {
            char ch = cleanUpper.charAt(i);
            int val = ch < 128 ? BASE32_LUT[ch] : -1;
            if (val < 0) return null;
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                bitsLeft -= 8;
                out.write((buffer >> bitsLeft) & 0xff);
            }
        }
        byte[] bytes = out.toByteArray();
        if (bytes.length < MIN_SECRET_BYTES) return null;
        return bytes;
    }
}
