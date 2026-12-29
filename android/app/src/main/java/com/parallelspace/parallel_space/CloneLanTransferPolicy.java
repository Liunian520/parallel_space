package com.parallelspace.parallel_space;

import java.util.Locale;
import java.util.Random;

/**
 * 分身「局域网极速快传」纯策略规则（不依赖 Android SDK）。
 * 负责 6 位配对 PIN 码、aebak:// 传输链接编解码、局域网 IP 筛选、常量时间比对与元数据 JSON 读写。
 */
public final class CloneLanTransferPolicy {
    public static final String SCHEME = "aebak";
    public static final int PIN_LEN = 6;
    public static final long DEFAULT_TTL_MS = 10L * 60L * 1000L;

    public static final class Endpoint {
        public final String host;
        public final int port;
        public final String pin;

        public Endpoint(String host, int port, String pin) {
            this.host = host;
            this.port = port;
            this.pin = pin;
        }
    }

    public static final class TransferMeta {
        public final String fileName;
        public final long fileSize;
        public final String sha256;
        public final String pkg;
        public final String label;
        public final String appVersion;
        public final long expiresAtMs;

        public TransferMeta(
                String fileName,
                long fileSize,
                String sha256,
                String pkg,
                String label,
                String appVersion,
                long expiresAtMs) {
            this.fileName = fileName == null ? "" : fileName;
            this.fileSize = Math.max(0L, fileSize);
            this.sha256 = sha256 == null ? "" : sha256.toLowerCase(Locale.US);
            this.pkg = pkg == null ? "" : pkg;
            this.label = label == null ? "" : label;
            this.appVersion = appVersion == null ? "" : appVersion;
            this.expiresAtMs = Math.max(0L, expiresAtMs);
        }
    }

    private CloneLanTransferPolicy() {}

    public static String generatePin(Random rng) {
        if (rng == null) throw new IllegalArgumentException("rng");
        int n = rng.nextInt(1_000_000);
        return String.format(Locale.US, "%06d", n);
    }

    public static boolean isValidPin(String pin) {
        if (pin == null || pin.length() != PIN_LEN) return false;
        for (int i = 0; i < pin.length(); i++) {
            char c = pin.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    public static boolean isValidHost(String host) {
        if (host == null) return false;
        String h = host.trim();
        if (h.isEmpty() || h.length() > 253) return false;
        if (h.startsWith(".") || h.endsWith(".") || h.contains("..")) return false;
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    public static boolean isValidPort(int port) {
        return port >= 1024 && port <= 65535;
    }

    public static String buildTransferUri(String host, int port, String pin) {
        if (!isValidHost(host) || !isValidPort(port) || !isValidPin(pin)) {
            throw new IllegalArgumentException("endpoint");
        }
        return SCHEME + "://" + host.trim() + ":" + port + "/" + pin;
    }

    public static Endpoint parseTransferInput(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;

        if (s.regionMatches(true, 0, "aebak://", 0, 8)) {
            s = s.substring(8);
        } else if (s.regionMatches(true, 0, "http://", 0, 7)) {
            s = s.substring(7);
        }

        String hostPort;
        String pin;
        int slash = s.indexOf('/');
        if (slash >= 0) {
            hostPort = s.substring(0, slash).trim();
            String tail = s.substring(slash + 1).trim();
            int q = tail.indexOf('?');
            if (q >= 0) tail = tail.substring(0, q).trim();
            int endSlash = tail.indexOf('/');
            if (endSlash >= 0) tail = tail.substring(0, endSlash).trim();
            pin = tail;
        } else {
            String[] parts = s.split("\\s+");
            if (parts.length != 2) return null;
            hostPort = parts[0].trim();
            pin = parts[1].trim();
        }

        int colon = hostPort.lastIndexOf(':');
        if (colon <= 0 || colon >= hostPort.length() - 1) return null;
        String host = hostPort.substring(0, colon).trim();
        int port;
        try {
            port = Integer.parseInt(hostPort.substring(colon + 1).trim());
        } catch (NumberFormatException e) {
            return null;
        }
        if (!isValidHost(host) || !isValidPort(port) || !isValidPin(pin)) {
            return null;
        }
        return new Endpoint(host, port, pin);
    }

    public static boolean isPreferredLanIpv4(String ip) {
        if (ip == null) return false;
        String[] parts = ip.trim().split("\\.", -1);
        if (parts.length != 4) return false;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            try {
                octets[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                return false;
            }
            if (octets[i] < 0 || octets[i] > 255) return false;
        }
        if (octets[0] == 192 && octets[1] == 168) return true;
        if (octets[0] == 10) return true;
        return octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31;
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        int diff = a.length() ^ b.length();
        int len = Math.min(a.length(), b.length());
        for (int i = 0; i < len; i++) {
            diff |= a.charAt(i) ^ b.charAt(i);
        }
        return diff == 0;
    }

    public static String buildMetaJson(
            String fileName,
            long fileSize,
            String sha256,
            String pkg,
            String label,
            String appVersion,
            long expiresAtMs) {
        return new StringBuilder()
                .append("{\"fileName\":").append(quote(fileName == null ? "" : fileName))
                .append(",\"fileSize\":").append(Math.max(0L, fileSize))
                .append(",\"sha256\":").append(quote(sha256 == null ? "" : sha256.toLowerCase(Locale.US)))
                .append(",\"pkg\":").append(quote(pkg == null ? "" : pkg))
                .append(",\"label\":").append(quote(label == null ? "" : label))
                .append(",\"appVersion\":").append(quote(appVersion == null ? "" : appVersion))
                .append(",\"expiresAt\":").append(Math.max(0L, expiresAtMs))
                .append('}')
                .toString();
    }

    public static TransferMeta parseMetaJson(String json) {
        if (json == null) return null;
        String s = json.trim();
        if (!s.startsWith("{") || !s.endsWith("}")) return null;
        try {
            String fileName = "";
            long fileSize = 0L;
            String sha256 = "";
            String pkg = "";
            String label = "";
            String appVersion = "";
            long expires = 0L;
            int i = 1;
            while (i < s.length()) {
                while (i < s.length() && (s.charAt(i) <= ' ' || s.charAt(i) == ',')) i++;
                if (i >= s.length() || s.charAt(i) == '}') break;
                if (s.charAt(i) != '"') return null;
                int kStart = ++i;
                while (i < s.length() && s.charAt(i) != '"') {
                    if (s.charAt(i) == '\\') i++;
                    i++;
                }
                String k = unescape(s.substring(kStart, Math.min(i, s.length())));
                if (i < s.length() && s.charAt(i) == '"') i++;
                while (i < s.length() && s.charAt(i) <= ' ') i++;
                if (i >= s.length() || s.charAt(i) != ':') return null;
                i++;
                while (i < s.length() && s.charAt(i) <= ' ') i++;
                if (i < s.length() && s.charAt(i) == '"') {
                    int vStart = ++i;
                    while (i < s.length() && s.charAt(i) != '"') {
                        if (s.charAt(i) == '\\') i++;
                        i++;
                    }
                    String val = unescape(s.substring(vStart, Math.min(i, s.length())));
                    if (i < s.length() && s.charAt(i) == '"') i++;
                    if ("fileName".equals(k)) fileName = val;
                    else if ("sha256".equals(k)) sha256 = val;
                    else if ("pkg".equals(k)) pkg = val;
                    else if ("label".equals(k)) label = val;
                    else if ("appVersion".equals(k)) appVersion = val;
                } else {
                    int vStart = i;
                    while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '-')) i++;
                    long num = Long.parseLong(s.substring(vStart, i));
                    if ("fileSize".equals(k)) fileSize = num;
                    else if ("expiresAt".equals(k)) expires = num;
                }
            }
            if (fileName.isEmpty() || fileSize <= 0L || sha256.length() != 64) {
                return null;
            }
            return new TransferMeta(fileName, fileSize, sha256, pkg, label, appVersion, expires);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 4);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '"') sb.append('\\').append(c);
            else if (c == '\n') sb.append("\\n");
            else if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
            else sb.append(c);
        }
        sb.append('"');
        return sb.toString();
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 'n') sb.append('\n');
                else if (n == 'u' && i + 4 < s.length()) {
                    sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                    i += 4;
                } else {
                    sb.append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
