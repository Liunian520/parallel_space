package com.parallelspace.parallel_space;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 更新下载断点续传、分片调度与 Cloudflare CDN 边缘节点优选纯策略（不依赖 Android SDK）。
 */
public final class UpdateDownloadPolicy {
    public static final int DEFAULT_CHUNK_SIZE_BYTES = 1024 * 1024; // 1 MiB
    public static final int MIN_THREADS = 1;
    public static final int MAX_THREADS = 6;
    public static final long MIN_PARALLEL_SIZE_BYTES = 512L * 1024L;

    private static final Pattern CF_RAY_COLO_PATTERN = Pattern.compile("^[A-Za-z0-9]+-([A-Za-z]{2,8})$");
    private static final Pattern EXP_PARAM_PATTERN = Pattern.compile("(?:^|[?&])exp=(\\d{1,16})(?:&|$)");
    private static final Pattern CONTENT_RANGE_PATTERN =
            Pattern.compile("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern INT_TYPE_PATTERN = Pattern.compile("\"type\"\\s*:\\s*(\\d+)");
    private static final Pattern DATA_FIELD_PATTERN = Pattern.compile("\"data\"\\s*:\\s*\"([^\"]+)\"");

    private static final List<String> CF_IPV6_PREFIXES = Arrays.asList(
            "2606:4700:",
            "2400:cb00:",
            "2803:f800:",
            "2405:b500:",
            "2405:8100:",
            "2a06:98c0:",
            "2c0f:f248:"
    );

    private static final long[][] CF_IPV4_CIDRS = {
            cidr("104.16.0.0", 13),
            cidr("104.24.0.0", 14),
            cidr("172.64.0.0", 13),
            cidr("162.158.0.0", 15),
            cidr("188.114.96.0", 20),
            cidr("198.41.128.0", 17),
            cidr("141.101.64.0", 18),
            cidr("108.162.192.0", 18),
            cidr("190.93.240.0", 20),
            cidr("173.245.48.0", 20),
            cidr("103.21.244.0", 22),
            cidr("103.22.200.0", 22),
            cidr("103.31.4.0", 22),
            cidr("197.234.240.0", 22),
            cidr("131.0.72.0", 22)
    };

    private static final List<String> DEFAULT_CF_ANYCAST = Collections.unmodifiableList(Arrays.asList(
            "104.16.132.229",
            "104.16.133.229",
            "104.17.148.22",
            "104.18.2.161",
            "104.19.240.93",
            "104.20.157.5",
            "104.21.49.253",
            "162.159.135.42",
            "162.159.136.42",
            "172.64.155.209",
            "172.67.198.22",
            "188.114.97.3"
    ));

    public static final class ChunkRange {
        public final int index;
        public final long start;
        public final long end;

        public ChunkRange(int index, long start, long end) {
            this.index = index;
            this.start = start;
            this.end = end;
        }

        public long length() {
            return end >= start ? (end - start + 1L) : 0L;
        }
    }

    public static final class EdgeProbeResult {
        public final String ip;
        public final String colo;
        public final long rttMs;
        public final long bytesPerSec;
        public final boolean ok;
        public final double score;

        public EdgeProbeResult(String ip, String colo, long rttMs, long bytesPerSec, boolean ok, double score) {
            this.ip = ip == null ? "" : ip.trim();
            this.colo = colo == null ? "" : colo.trim().toUpperCase(Locale.US);
            this.rttMs = Math.max(0L, rttMs);
            this.bytesPerSec = Math.max(0L, bytesPerSec);
            this.ok = ok;
            this.score = score;
        }
    }

    private UpdateDownloadPolicy() {}

    private static long[] cidr(String ip, int prefixLen) {
        long val = parseIpv4ToLong(ip);
        long mask = prefixLen == 0 ? 0L : (0xFFFFFFFFL << (32 - prefixLen)) & 0xFFFFFFFFL;
        return new long[]{val & mask, mask};
    }

    public static boolean isCloudflareIp(String ip) {
        String clean = stripIpBrackets(ip);
        if (clean.isEmpty()) return false;
        long v4 = parseIpv4ToLong(clean);
        if (v4 >= 0L) {
            for (long[] entry : CF_IPV4_CIDRS) {
                if ((v4 & entry[1]) == entry[0]) return true;
            }
            return false;
        }
        String lower = clean.toLowerCase(Locale.US);
        if (!isValidIpv6Literal(lower)) return false;
        for (String prefix : CF_IPV6_PREFIXES) {
            if (lower.startsWith(prefix)) return true;
        }
        return false;
    }

    public static List<String> defaultCloudflareAnycastCandidates() {
        return DEFAULT_CF_ANYCAST;
    }

    public static boolean isValidIpLiteral(String s) {
        String clean = stripIpBrackets(s);
        if (clean.isEmpty()) return false;
        return parseIpv4ToLong(clean) >= 0L || isValidIpv6Literal(clean);
    }

    public static String formatUrlWithPinnedIp(String originalUrl, String pinnedIp) {
        if (originalUrl == null || originalUrl.trim().isEmpty()) return "";
        String cleanIp = stripIpBrackets(pinnedIp);
        if (cleanIp.isEmpty() || !isValidIpLiteral(cleanIp)) return originalUrl;
        try {
            URI uri = URI.create(originalUrl.trim());
            String scheme = uri.getScheme();
            String rawHost = uri.getHost();
            if (scheme == null || rawHost == null || rawHost.isEmpty()) return originalUrl;
            String hostLiteral = cleanIp.indexOf(':') >= 0 ? "[" + cleanIp + "]" : cleanIp;
            String authority = uri.getRawUserInfo() != null ? uri.getRawUserInfo() + "@" + hostLiteral : hostLiteral;
            if (uri.getPort() > 0) {
                authority = authority + ":" + uri.getPort();
            }
            StringBuilder sb = new StringBuilder();
            sb.append(scheme).append("://").append(authority);
            if (uri.getRawPath() != null && !uri.getRawPath().isEmpty()) {
                sb.append(uri.getRawPath());
            }
            if (uri.getRawQuery() != null) {
                sb.append('?').append(uri.getRawQuery());
            }
            if (uri.getRawFragment() != null) {
                sb.append('#').append(uri.getRawFragment());
            }
            return sb.toString();
        } catch (IllegalArgumentException e) {
            return originalUrl;
        }
    }

    public static String parseCfColo(String cfRayHeader) {
        if (cfRayHeader == null) return "";
        Matcher m = CF_RAY_COLO_PATTERN.matcher(cfRayHeader.trim());
        if (!m.matches()) return "";
        return m.group(1).toUpperCase(Locale.US);
    }

    public static long parseSignedExpiryEpochSec(String url) {
        if (url == null || url.trim().isEmpty()) return -1L;
        int q = url.indexOf('?');
        if (q < 0 || q + 1 >= url.length()) return -1L;
        String query = url.substring(q);
        int hash = query.indexOf('#');
        if (hash >= 0) query = query.substring(0, hash);
        Matcher m = EXP_PARAM_PATTERN.matcher(query);
        if (!m.find()) return -1L;
        try {
            long parsed = Long.parseLong(m.group(1));
            return parsed > 0L ? parsed : -1L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    public static boolean isSignedUrlExpiring(String url, long nowEpochSec, long marginSec) {
        long exp = parseSignedExpiryEpochSec(url);
        if (exp <= 0L) return false;
        return nowEpochSec + Math.max(0L, marginSec) >= exp;
    }

    public static List<ChunkRange> planChunks(long totalSize, int chunkSizeBytes) {
        if (totalSize <= 0L) return Collections.emptyList();
        int step = chunkSizeBytes > 0 ? chunkSizeBytes : DEFAULT_CHUNK_SIZE_BYTES;
        List<ChunkRange> out = new ArrayList<>();
        long start = 0L;
        int idx = 0;
        while (start < totalSize) {
            long end = Math.min(totalSize - 1L, start + step - 1L);
            out.add(new ChunkRange(idx++, start, end));
            start = end + 1L;
        }
        return out;
    }

    public static int chooseConcurrency(long totalSize, int requestedThreads, boolean rangeSupported) {
        if (!rangeSupported || totalSize < MIN_PARALLEL_SIZE_BYTES) {
            return MIN_THREADS;
        }
        if (requestedThreads < MIN_THREADS) return MIN_THREADS;
        return Math.min(requestedThreads, MAX_THREADS);
    }

    public static double scoreEdgeCandidate(long rttMs, long bytesPerSec, boolean ok) {
        if (!ok) return -1.0;
        long clampedRtt = Math.max(0L, rttMs);
        double kbps = Math.max(0L, bytesPerSec) / 1024.0;
        double latencyBonus = 200.0 / (1.0 + (clampedRtt / 25.0));
        return Math.max(0.001, kbps + latencyBonus);
    }

    public static List<EdgeProbeResult> rankEdgeProbes(List<EdgeProbeResult> results) {
        if (results == null || results.isEmpty()) return Collections.emptyList();
        List<EdgeProbeResult> ranked = new ArrayList<>();
        for (EdgeProbeResult r : results) {
            if (r != null && r.ok) {
                ranked.add(r);
            }
        }
        ranked.sort(new Comparator<EdgeProbeResult>() {
            @Override
            public int compare(EdgeProbeResult a, EdgeProbeResult b) {
                int byScore = Double.compare(b.score, a.score);
                if (byScore != 0) return byScore;
                int byRtt = Long.compare(a.rttMs, b.rttMs);
                if (byRtt != 0) return byRtt;
                return a.ip.compareTo(b.ip);
            }
        });
        return ranked;
    }

    public static List<String> parseDohAnswers(String jsonBody) {
        if (jsonBody == null || jsonBody.trim().isEmpty()) return Collections.emptyList();
        int ansKey = jsonBody.indexOf("\"Answer\"");
        if (ansKey < 0) return Collections.emptyList();
        int arrStart = jsonBody.indexOf('[', ansKey);
        if (arrStart < 0) return Collections.emptyList();
        Set<String> ips = new LinkedHashSet<>();
        int depth = 0;
        int objStart = -1;
        boolean inString = false;
        boolean escaped = false;
        for (int i = arrStart; i < jsonBody.length(); i++) {
            char ch = jsonBody.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (inString) {
                if (ch == '\\') escaped = true;
                else if (ch == '"') inString = false;
                continue;
            }
            if (ch == '"') {
                inString = true;
                continue;
            }
            if (ch == '{') {
                if (depth == 1) objStart = i;
                depth++;
            } else if (ch == '}') {
                depth--;
                if (depth == 1 && objStart >= 0) {
                    String obj = jsonBody.substring(objStart, i + 1);
                    extractAnswerIp(obj, ips);
                    objStart = -1;
                }
            } else if (ch == '[') {
                depth++;
            } else if (ch == ']') {
                depth--;
                if (depth <= 0) break;
            }
        }
        return new ArrayList<>(ips);
    }

    private static void extractAnswerIp(String obj, Set<String> out) {
        Matcher tm = INT_TYPE_PATTERN.matcher(obj);
        if (!tm.find()) return;
        int type;
        try {
            type = Integer.parseInt(tm.group(1));
        } catch (NumberFormatException e) {
            return;
        }
        if (type != 1 && type != 28) return;
        Matcher dm = DATA_FIELD_PATTERN.matcher(obj);
        if (!dm.find()) return;
        String candidate = stripIpBrackets(dm.group(1));
        if (isValidIpLiteral(candidate)) {
            out.add(candidate);
        }
    }

    public static boolean shouldReuseResumeMeta(
            String metaSha,
            long metaSize,
            int metaChunkSize,
            String wantSha,
            long wantSize,
            int wantChunkSize,
            long partFileLen) {
        if (metaSha == null || wantSha == null) return false;
        String ms = metaSha.trim().toLowerCase(Locale.US);
        String ws = wantSha.trim().toLowerCase(Locale.US);
        if (!SHA256_PATTERN.matcher(ws).matches() || !ms.equals(ws)) return false;
        if (wantSize <= 0L || metaSize != wantSize || partFileLen != wantSize) return false;
        return wantChunkSize > 0 && metaChunkSize == wantChunkSize;
    }

    public static boolean isValidContentRangeForChunk(
            String contentRangeHeader,
            long expectedStart,
            long expectedEnd,
            long expectedTotal) {
        if (contentRangeHeader == null || expectedStart < 0L || expectedEnd < expectedStart) return false;
        Matcher m = CONTENT_RANGE_PATTERN.matcher(contentRangeHeader.trim());
        if (!m.matches()) return false;
        try {
            long start = Long.parseLong(m.group(1));
            long end = Long.parseLong(m.group(2));
            String totalToken = m.group(3);
            if (start != expectedStart || end != expectedEnd) return false;
            if (!"*".equals(totalToken)) {
                long total = Long.parseLong(totalToken);
                if (total <= end) return false;
                if (expectedTotal > 0L && total != expectedTotal) return false;
            }
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static String sanitizeCustomHost(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) <= ' ') return "";
        }
        String lower = s.toLowerCase(Locale.US);
        if (lower.startsWith("https://")) s = s.substring(8);
        else if (lower.startsWith("http://")) s = s.substring(7);
        int cut = indexOfAny(s, '/', '?', '#');
        if (cut >= 0) s = s.substring(0, cut);
        if (s.isEmpty()) return "";
        if (s.startsWith("[")) {
            int close = s.indexOf(']');
            if (close <= 1) return "";
            String inner = s.substring(1, close);
            return isValidIpv6Literal(inner) ? inner : "";
        }
        if (isValidIpv6Literal(s)) return s;
        int colon = s.indexOf(':');
        if (colon >= 0) {
            // Strip single trailing port on hostname/IPv4 (reject malformed multiple colons)
            if (s.indexOf(':', colon + 1) >= 0) return "";
            String portPart = s.substring(colon + 1);
            if (!portPart.isEmpty()) {
                for (int i = 0; i < portPart.length(); i++) {
                    if (!Character.isDigit(portPart.charAt(i))) return "";
                }
            }
            s = s.substring(0, colon);
        }
        if (s.isEmpty() || s.length() > 253) return "";
        if (parseIpv4ToLong(s) >= 0L) return s;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '-';
            if (!ok) return "";
        }
        if (s.startsWith(".") || s.endsWith(".")) return "";
        return s.toLowerCase(Locale.US);
    }

    private static int indexOfAny(String s, char a, char b, char c) {
        int best = -1;
        for (char target : new char[]{a, b, c}) {
            int idx = s.indexOf(target);
            if (idx >= 0 && (best < 0 || idx < best)) best = idx;
        }
        return best;
    }

    private static String stripIpBrackets(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.length() >= 2 && t.startsWith("[") && t.endsWith("]")) {
            return t.substring(1, t.length() - 1).trim();
        }
        return t;
    }

    private static long parseIpv4ToLong(String s) {
        if (s == null || s.isEmpty()) return -1L;
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return -1L;
        long out = 0L;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) return -1L;
            int val = 0;
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                if (c < '0' || c > '9') return -1L;
                val = val * 10 + (c - '0');
            }
            if (val > 255) return -1L;
            out = (out << 8) | val;
        }
        return out;
    }

    private static boolean isValidIpv6Literal(String s) {
        if (s == null || s.indexOf(':') < 0 || s.length() > 45) return false;
        if (s.indexOf(":::") >= 0) return false;
        if (!s.startsWith("::") && s.startsWith(":")) return false;
        if (!s.endsWith("::") && s.endsWith(":")) return false;
        int dcolon = s.indexOf("::");
        if (dcolon >= 0 && s.indexOf("::", dcolon + 2) >= 0) return false;

        int totalHextets = 0;
        if (dcolon < 0) {
            String[] groups = s.split(":", -1);
            if (groups.length > 8) return false;
            totalHextets = countIpv6Groups(groups, true);
            return totalHextets == 8;
        }

        String left = s.substring(0, dcolon);
        String right = s.substring(dcolon + 2);
        int leftHextets = 0;
        if (!left.isEmpty()) {
            leftHextets = countIpv6Groups(left.split(":", -1), right.isEmpty());
            if (leftHextets < 0) return false;
        }
        int rightHextets = 0;
        if (!right.isEmpty()) {
            rightHextets = countIpv6Groups(right.split(":", -1), true);
            if (rightHextets < 0) return false;
        }
        totalHextets = leftHextets + rightHextets;
        return totalHextets < 8;
    }

    private static int countIpv6Groups(String[] groups, boolean allowTrailingIpv4) {
        int hextets = 0;
        for (int i = 0; i < groups.length; i++) {
            String g = groups[i];
            if (g.isEmpty()) return -1;
            if (g.indexOf('.') >= 0) {
                if (!allowTrailingIpv4 || i != groups.length - 1 || parseIpv4ToLong(g) < 0L) {
                    return -1;
                }
                hextets += 2;
                continue;
            }
            if (g.length() > 4) return -1;
            for (int j = 0; j < g.length(); j++) {
                char c = g.charAt(j);
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
                if (!hex) return -1;
            }
            hextets += 1;
        }
        return hextets;
    }
}
