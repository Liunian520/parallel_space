package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java policy for tracking, deduplicating, ranking, and serializing
 * active guest-process CloneViewBridge endpoints (:p0..:pN) without Android deps.
 */
public final class CloneViewEndpointPolicy {
    public static final int MAX_ENDPOINTS = 8;
    public static final long DEFAULT_MAX_AGE_MS = 6L * 60L * 60L * 1000L;

    public static final class Endpoint {
        public final int pid;
        public final int port;
        public final String token;
        public final String pkg;
        public final int userId;
        public final String activity;
        public final boolean resumed;
        public final long ts;
        public final boolean hasBinder;

        public Endpoint(
                int pid,
                int port,
                String token,
                String pkg,
                int userId,
                String activity,
                boolean resumed,
                long ts,
                boolean hasBinder) {
            this.pid = pid;
            this.port = Math.max(0, port);
            this.token = token == null ? "" : token;
            this.pkg = pkg == null ? "" : pkg;
            this.userId = userId;
            this.activity = activity == null ? "" : activity;
            this.resumed = resumed;
            this.ts = ts;
            this.hasBinder = hasBinder;
        }
    }

    private CloneViewEndpointPolicy() {}

    public static List<Endpoint> upsert(
            List<Endpoint> existing,
            Endpoint incoming,
            long nowMs,
            long maxAgeMs,
            int maxEntries) {
        Map<Integer, Endpoint> byPid = new LinkedHashMap<Integer, Endpoint>();
        if (existing != null) {
            for (Endpoint ep : existing) {
                if (isFresh(ep, nowMs, maxAgeMs)) {
                    Endpoint prev = byPid.get(ep.pid);
                    byPid.put(ep.pid, prev == null ? ep : mergeSamePid(prev, ep));
                }
            }
        }
        if (isFresh(incoming, nowMs, maxAgeMs)) {
            Endpoint prev = byPid.get(incoming.pid);
            byPid.put(incoming.pid, prev == null ? incoming : mergeSamePid(prev, incoming));
        }
        List<Endpoint> out = new ArrayList<Endpoint>(byPid.values());
        Collections.sort(out, new Comparator<Endpoint>() {
            @Override
            public int compare(Endpoint a, Endpoint b) {
                int c = Long.compare(b.ts, a.ts);
                if (c != 0) return c;
                return Integer.compare(b.pid, a.pid);
            }
        });
        int cap = maxEntries > 0 ? maxEntries : MAX_ENDPOINTS;
        if (out.size() > cap) {
            return new ArrayList<Endpoint>(out.subList(0, cap));
        }
        return out;
    }

    public static List<Endpoint> rank(
            List<Endpoint> endpoints,
            final String preferredPkg,
            final int preferredUserId) {
        if (endpoints == null || endpoints.isEmpty()) {
            return Collections.emptyList();
        }
        Map<Integer, Endpoint> merged = new LinkedHashMap<Integer, Endpoint>();
        for (Endpoint ep : endpoints) {
            if (ep == null || ep.pid <= 0) continue;
            Endpoint prev = merged.get(ep.pid);
            merged.put(ep.pid, prev == null ? ep : mergeSamePid(prev, ep));
        }
        if (merged.isEmpty()) {
            return Collections.emptyList();
        }
        final String cleanPkg = preferredPkg == null ? "" : preferredPkg.trim();
        List<Endpoint> out = new ArrayList<Endpoint>(merged.values());
        Collections.sort(out, new Comparator<Endpoint>() {
            @Override
            public int compare(Endpoint a, Endpoint b) {
                boolean aMatch = matchesPreferred(a, cleanPkg, preferredUserId);
                boolean bMatch = matchesPreferred(b, cleanPkg, preferredUserId);

                boolean aTier1 = a.resumed && aMatch;
                boolean bTier1 = b.resumed && bMatch;
                if (aTier1 != bTier1) return aTier1 ? -1 : 1;

                if (a.resumed != b.resumed) return a.resumed ? -1 : 1;

                if (aMatch != bMatch) return aMatch ? -1 : 1;

                if (a.hasBinder != b.hasBinder) return a.hasBinder ? -1 : 1;

                int tsCmp = Long.compare(b.ts, a.ts);
                if (tsCmp != 0) return tsCmp;

                return Integer.compare(b.pid, a.pid);
            }
        });
        return out;
    }

    public static boolean matchesPreferred(Endpoint ep, String preferredPkg, int preferredUserId) {
        if (ep == null || preferredPkg == null || preferredPkg.isEmpty()) return false;
        if (!preferredPkg.equals(ep.pkg)) return false;
        return preferredUserId < 0 || ep.userId == preferredUserId;
    }

    private static boolean isFresh(Endpoint ep, long nowMs, long maxAgeMs) {
        if (ep == null || ep.pid <= 0) return false;
        if (maxAgeMs < 0) return true;
        return nowMs - ep.ts <= maxAgeMs;
    }

    private static Endpoint mergeSamePid(Endpoint a, Endpoint b) {
        // Choose newest metadata while preserving valid TCP port/token, userId paired with pkg, and hasBinder.
        boolean bNewer = b.ts >= a.ts;
        Endpoint newest = bNewer ? b : a;
        Endpoint older = bNewer ? a : b;
        int port = newest.port > 0 ? newest.port : older.port;
        String token = !newest.token.isEmpty() ? newest.token : older.token;
        boolean useOlderPkg = newest.pkg.isEmpty() && !older.pkg.isEmpty();
        String pkg = useOlderPkg ? older.pkg : newest.pkg;
        int userId = useOlderPkg ? older.userId : (newest.userId >= 0 ? newest.userId : older.userId);
        String activity = !newest.activity.isEmpty() ? newest.activity : older.activity;
        boolean binder = a.hasBinder || b.hasBinder;
        return new Endpoint(
                newest.pid,
                port,
                token,
                pkg,
                userId,
                activity,
                newest.resumed,
                newest.ts,
                binder);
    }

    public static String encodeJson(List<Endpoint> endpoints) {
        if (endpoints == null || endpoints.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder(endpoints.size() * 140);
        sb.append('[');
        boolean first = true;
        for (Endpoint ep : endpoints) {
            if (ep == null || ep.pid <= 0) continue;
            if (!first) sb.append(',');
            first = false;
            sb.append('{');
            sb.append("\"pid\":").append(ep.pid);
            sb.append(",\"port\":").append(ep.port);
            sb.append(",\"token\":");
            appendJsonString(sb, ep.token);
            sb.append(",\"pkg\":");
            appendJsonString(sb, ep.pkg);
            sb.append(",\"userId\":").append(ep.userId);
            sb.append(",\"activity\":");
            appendJsonString(sb, ep.activity);
            sb.append(",\"resumed\":").append(ep.resumed);
            sb.append(",\"ts\":").append(ep.ts);
            sb.append(",\"hasBinder\":").append(ep.hasBinder);
            sb.append('}');
        }
        sb.append(']');
        return sb.toString();
    }

    public static List<Endpoint> decodeJson(String json) {
        if (json == null || json.isEmpty()) {
            return Collections.emptyList();
        }
        JsonScanner scanner = new JsonScanner(json);
        return scanner.parseEndpointArray();
    }

    private static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        if (s != null) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"': sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\b': sb.append("\\b"); break;
                    case '\f': sb.append("\\f"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
                    default:
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                        break;
                }
            }
        }
        sb.append('"');
    }

    /** Minimal allocation-light JSON scanner resilient to malformed entries. */
    private static final class JsonScanner {
        private final String s;
        private final int n;
        private int p;

        JsonScanner(String s) {
            this.s = s;
            this.n = s.length();
        }

        List<Endpoint> parseEndpointArray() {
            List<Endpoint> out = new ArrayList<Endpoint>();
            skipWs();
            if (p >= n || s.charAt(p) != '[') {
                return out;
            }
            p++; // skip '['
            while (p < n) {
                skipWs();
                if (p >= n) break;
                char c = s.charAt(p);
                if (c == ']') {
                    p++;
                    break;
                }
                if (c == ',') {
                    p++;
                    continue;
                }
                if (c == '{') {
                    Endpoint ep = parseObject();
                    if (ep != null && ep.pid > 0) {
                        out.add(ep);
                    }
                } else {
                    skipValue();
                }
            }
            return out;
        }

        private Endpoint parseObject() {
            if (p >= n || s.charAt(p) != '{') return null;
            p++; // skip '{'
            int pid = -1;
            int port = 0;
            String token = "";
            String pkg = "";
            int userId = 0;
            String activity = "";
            boolean resumed = false;
            long ts = 0L;
            boolean hasBinder = false;
            boolean valid = true;

            while (p < n) {
                skipWs();
                if (p >= n) {
                    valid = false;
                    break;
                }
                char c = s.charAt(p);
                if (c == '}') {
                    p++;
                    break;
                }
                if (c == ',') {
                    p++;
                    continue;
                }
                if (c != '"') {
                    // Malformed key; skip forward to '}' to avoid hanging
                    valid = false;
                    skipUntilObjectEnd();
                    break;
                }
                String key = readString();
                skipWs();
                if (p >= n || s.charAt(p) != ':') {
                    valid = false;
                    skipUntilObjectEnd();
                    break;
                }
                p++; // skip ':'
                skipWs();
                if (p >= n) {
                    valid = false;
                    break;
                }
                Object val = readValue();
                if ("pid".equals(key)) {
                    pid = toInt(val, -1);
                } else if ("port".equals(key)) {
                    port = toInt(val, 0);
                } else if ("token".equals(key)) {
                    token = val instanceof String ? (String) val : "";
                } else if ("pkg".equals(key)) {
                    pkg = val instanceof String ? (String) val : "";
                } else if ("userId".equals(key)) {
                    userId = toInt(val, 0);
                } else if ("activity".equals(key)) {
                    activity = val instanceof String ? (String) val : "";
                } else if ("resumed".equals(key)) {
                    resumed = val instanceof Boolean && (Boolean) val;
                } else if ("ts".equals(key)) {
                    ts = toLong(val, 0L);
                } else if ("hasBinder".equals(key)) {
                    hasBinder = val instanceof Boolean && (Boolean) val;
                }
            }
            if (!valid || pid <= 0) return null;
            return new Endpoint(pid, port, token, pkg, userId, activity, resumed, ts, hasBinder);
        }

        private void skipUntilObjectEnd() {
            int depth = 1;
            boolean inStr = false;
            while (p < n && depth > 0) {
                char c = s.charAt(p++);
                if (inStr) {
                    if (c == '\\' && p < n) p++;
                    else if (c == '"') inStr = false;
                } else {
                    if (c == '"') inStr = true;
                    else if (c == '{') depth++;
                    else if (c == '}') depth--;
                }
            }
        }

        private Object readValue() {
            if (p >= n) return null;
            char c = s.charAt(p);
            if (c == '"') return readString();
            if (c == '{' || c == '[') {
                skipValue();
                return null;
            }
            if (c == 't' && s.startsWith("true", p)) {
                p += 4;
                return Boolean.TRUE;
            }
            if (c == 'f' && s.startsWith("false", p)) {
                p += 5;
                return Boolean.FALSE;
            }
            if (c == 'n' && s.startsWith("null", p)) {
                p += 4;
                return null;
            }
            int start = p;
            while (p < n) {
                char ch = s.charAt(p);
                if (ch == ',' || ch == '}' || ch == ']' || Character.isWhitespace(ch)) break;
                p++;
            }
            String numStr = s.substring(start, p);
            try {
                return Long.valueOf(numStr);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        private void skipValue() {
            if (p >= n) return;
            char c = s.charAt(p);
            if (c == '"') {
                readString();
                return;
            }
            if (c == '{' || c == '[') {
                int depth = 0;
                boolean inStr = false;
                while (p < n) {
                    char ch = s.charAt(p++);
                    if (inStr) {
                        if (ch == '\\' && p < n) p++;
                        else if (ch == '"') inStr = false;
                    } else {
                        if (ch == '"') inStr = true;
                        else if (ch == '{' || ch == '[') depth++;
                        else if (ch == '}' || ch == ']') {
                            depth--;
                            if (depth <= 0) break;
                        }
                    }
                }
                return;
            }
            while (p < n) {
                char ch = s.charAt(p);
                if (ch == ',' || ch == '}' || ch == ']' || Character.isWhitespace(ch)) break;
                p++;
            }
        }

        private String readString() {
            if (p >= n || s.charAt(p) != '"') return "";
            p++; // skip opening '"'
            StringBuilder sb = new StringBuilder();
            while (p < n) {
                char c = s.charAt(p++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\' && p < n) {
                    char esc = s.charAt(p++);
                    switch (esc) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (p + 4 <= n) {
                                String hex = s.substring(p, p + 4);
                                try {
                                    sb.append((char) Integer.parseInt(hex, 16));
                                    p += 4;
                                } catch (NumberFormatException ignored) {
                                    sb.append("\\u");
                                }
                            } else {
                                sb.append("\\u");
                            }
                            break;
                        default:
                            sb.append(esc);
                            break;
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private void skipWs() {
            while (p < n && Character.isWhitespace(s.charAt(p))) {
                p++;
            }
        }

        private static int toInt(Object val, int fallback) {
            if (val instanceof Number) return ((Number) val).intValue();
            return fallback;
        }

        private static long toLong(Object val, long fallback) {
            if (val instanceof Number) return ((Number) val).longValue();
            return fallback;
        }
    }
}
