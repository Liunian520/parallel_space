package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 分身「时间机器」快照索引 {@code files/clone_snapshots/index.json} 的原子读写。
 * 纯 Java 实现（不依赖 Android SDK），损坏时拒绝覆盖以免丢失历史元数据。
 */
public final class CloneSnapshotIndex {
    public static final String DIR_NAME = "clone_snapshots";
    public static final String INDEX_NAME = "index.json";
    private static final Object LOCK = new Object();

    private CloneSnapshotIndex() {}

    public static File rootDir(File filesDir) {
        return new File(filesDir, DIR_NAME);
    }

    public static File cloneDir(File filesDir, String pkg, int userId) {
        String seg = CloneSnapshotPolicy.safeCloneDir(pkg, userId);
        if (seg.isEmpty()) throw new IllegalArgumentException("pkg");
        return new File(rootDir(filesDir), seg);
    }

    public static File indexFile(File filesDir) {
        return new File(rootDir(filesDir), INDEX_NAME);
    }

    public static List<CloneSnapshotPolicy.Record> listAll(File filesDir) {
        if (filesDir == null) return Collections.emptyList();
        synchronized (LOCK) {
            Loaded loaded = load(filesDir);
            if (!loaded.ok) return Collections.emptyList();
            return sortNewestFirst(loaded.records);
        }
    }

    public static List<CloneSnapshotPolicy.Record> list(File filesDir, String pkg, int userId) {
        String key = CloneSnapshotPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return Collections.emptyList();
        synchronized (LOCK) {
            Loaded loaded = load(filesDir);
            if (!loaded.ok) return Collections.emptyList();
            List<CloneSnapshotPolicy.Record> out = new ArrayList<CloneSnapshotPolicy.Record>();
            for (CloneSnapshotPolicy.Record r : loaded.records) {
                if (key.equals(CloneSnapshotPolicy.normalizeKey(r.pkg, r.userId))) {
                    out.add(r);
                }
            }
            return sortNewestFirst(out);
        }
    }

    public static CloneSnapshotPolicy.Record find(File filesDir, String pkg, int userId, String snapId) {
        if (filesDir == null || snapId == null || snapId.trim().isEmpty()) return null;
        String key = CloneSnapshotPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) return null;
        String target = snapId.trim();
        for (CloneSnapshotPolicy.Record r : list(filesDir, pkg, userId)) {
            if (target.equals(r.id)) return r;
        }
        return null;
    }

    public static CloneSnapshotPolicy.Record add(File filesDir, CloneSnapshotPolicy.Record rec) {
        if (filesDir == null || rec == null) throw new IllegalArgumentException("arg");
        String key = CloneSnapshotPolicy.normalizeKey(rec.pkg, rec.userId);
        if (key.isEmpty() || rec.id.isEmpty() || !CloneSnapshotPolicy.isSafeSnapshotFileName(rec.fileName)) {
            throw new IllegalArgumentException("record");
        }
        synchronized (LOCK) {
            Loaded loaded = load(filesDir);
            if (!loaded.ok) throw new IllegalStateException("快照索引损坏，已停止写入");
            List<CloneSnapshotPolicy.Record> next = new ArrayList<CloneSnapshotPolicy.Record>(loaded.records.size() + 1);
            for (CloneSnapshotPolicy.Record r : loaded.records) {
                if (!rec.id.equals(r.id)) next.add(r);
            }
            next.add(rec);
            write(filesDir, next);
            return rec;
        }
    }

    public static CloneSnapshotPolicy.Record rename(
            File filesDir,
            String pkg,
            int userId,
            String snapId,
            String newName) {
        if (filesDir == null || snapId == null) return null;
        String key = CloneSnapshotPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) return null;
        String target = snapId.trim();
        synchronized (LOCK) {
            Loaded loaded = load(filesDir);
            if (!loaded.ok) throw new IllegalStateException("快照索引损坏，已停止写入");
            CloneSnapshotPolicy.Record updated = null;
            List<CloneSnapshotPolicy.Record> next = new ArrayList<CloneSnapshotPolicy.Record>(loaded.records.size());
            for (CloneSnapshotPolicy.Record r : loaded.records) {
                if (target.equals(r.id) && key.equals(CloneSnapshotPolicy.normalizeKey(r.pkg, r.userId))) {
                    String cleanName = CloneSnapshotPolicy.normalizeName(newName, r.name);
                    updated = new CloneSnapshotPolicy.Record(
                            r.id,
                            r.pkg,
                            r.userId,
                            cleanName,
                            r.fileName,
                            r.createdAtMs,
                            r.sizeBytes,
                            r.appVersion,
                            r.hasIdentity,
                            r.hasLocation);
                    next.add(updated);
                } else {
                    next.add(r);
                }
            }
            if (updated != null) {
                write(filesDir, next);
            }
            return updated;
        }
    }

    public static CloneSnapshotPolicy.Record remove(
            File filesDir,
            String pkg,
            int userId,
            String snapId) {
        if (filesDir == null || snapId == null) return null;
        String key = CloneSnapshotPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) return null;
        String target = snapId.trim();
        synchronized (LOCK) {
            Loaded loaded = load(filesDir);
            if (!loaded.ok) throw new IllegalStateException("快照索引损坏，已停止写入");
            CloneSnapshotPolicy.Record removed = null;
            List<CloneSnapshotPolicy.Record> next = new ArrayList<CloneSnapshotPolicy.Record>(loaded.records.size());
            for (CloneSnapshotPolicy.Record r : loaded.records) {
                if (target.equals(r.id) && key.equals(CloneSnapshotPolicy.normalizeKey(r.pkg, r.userId))) {
                    removed = r;
                } else {
                    next.add(r);
                }
            }
            if (removed != null) {
                write(filesDir, next);
            }
            return removed;
        }
    }

    public static List<CloneSnapshotPolicy.Record> removeAllForClone(File filesDir, String pkg, int userId) {
        if (filesDir == null) return Collections.emptyList();
        String key = CloneSnapshotPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) return Collections.emptyList();
        synchronized (LOCK) {
            Loaded loaded = load(filesDir);
            if (!loaded.ok) return Collections.emptyList();
            List<CloneSnapshotPolicy.Record> removed = new ArrayList<CloneSnapshotPolicy.Record>();
            List<CloneSnapshotPolicy.Record> next = new ArrayList<CloneSnapshotPolicy.Record>(loaded.records.size());
            for (CloneSnapshotPolicy.Record r : loaded.records) {
                if (key.equals(CloneSnapshotPolicy.normalizeKey(r.pkg, r.userId))) {
                    removed.add(r);
                } else {
                    next.add(r);
                }
            }
            if (!removed.isEmpty()) {
                write(filesDir, next);
            }
            return removed;
        }
    }

    private static List<CloneSnapshotPolicy.Record> sortNewestFirst(List<CloneSnapshotPolicy.Record> src) {
        List<CloneSnapshotPolicy.Record> copy = new ArrayList<CloneSnapshotPolicy.Record>(src);
        Collections.sort(copy, new Comparator<CloneSnapshotPolicy.Record>() {
            @Override
            public int compare(CloneSnapshotPolicy.Record a, CloneSnapshotPolicy.Record b) {
                int c = Long.compare(b.createdAtMs, a.createdAtMs);
                if (c != 0) return c;
                return b.id.compareTo(a.id);
            }
        });
        return Collections.unmodifiableList(copy);
    }

    private static final class Loaded {
        final boolean ok;
        final List<CloneSnapshotPolicy.Record> records;

        Loaded(boolean ok, List<CloneSnapshotPolicy.Record> records) {
            this.ok = ok;
            this.records = records;
        }
    }

    private static Loaded load(File filesDir) {
        File file = indexFile(filesDir);
        if (!file.exists()) {
            return new Loaded(true, new ArrayList<CloneSnapshotPolicy.Record>());
        }
        try {
            byte[] bytes = FileIoCompat.readAllBytes(file);
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) {
                return new Loaded(true, new ArrayList<CloneSnapshotPolicy.Record>());
            }
            return new Loaded(true, parse(text));
        } catch (Throwable t) {
            return new Loaded(false, new ArrayList<CloneSnapshotPolicy.Record>());
        }
    }

    private static void write(File filesDir, List<CloneSnapshotPolicy.Record> records) {
        File file = indexFile(filesDir);
        String json = toJson(records);
        try {
            FileIoCompat.writeAtomic(file, json.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("write snapshot index failed", e);
        }
    }

    public static String toJson(List<CloneSnapshotPolicy.Record> records) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":1,\"snapshots\":[");
        boolean first = true;
        if (records != null) {
            for (CloneSnapshotPolicy.Record r : records) {
                if (r == null || r.id.isEmpty()) continue;
                if (!first) sb.append(',');
                first = false;
                sb.append('{');
                sb.append("\"id\":").append(quote(r.id));
                sb.append(",\"pkg\":").append(quote(r.pkg));
                sb.append(",\"userId\":").append(r.userId);
                sb.append(",\"name\":").append(quote(r.name));
                sb.append(",\"fileName\":").append(quote(r.fileName));
                sb.append(",\"createdAt\":").append(r.createdAtMs);
                sb.append(",\"sizeBytes\":").append(r.sizeBytes);
                sb.append(",\"appVersion\":").append(quote(r.appVersion));
                sb.append(",\"hasIdentity\":").append(r.hasIdentity ? "true" : "false");
                sb.append(",\"hasLocation\":").append(r.hasLocation ? "true" : "false");
                sb.append('}');
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    public static List<CloneSnapshotPolicy.Record> parse(String json) {
        if (json == null) throw new IllegalArgumentException("empty");
        Json p = new Json(json.trim());
        p.skip();
        p.expect('{');
        List<CloneSnapshotPolicy.Record> out = new ArrayList<CloneSnapshotPolicy.Record>();
        boolean sawList = false;
        while (true) {
            p.skip();
            if (p.peek('}')) {
                p.expect('}');
                break;
            }
            String key = p.string();
            p.skip();
            p.expect(':');
            p.skip();
            if ("snapshots".equals(key)) {
                sawList = true;
                out = p.snapshotsArray();
            } else {
                p.skipValue();
            }
            p.skip();
            if (p.peek(',')) {
                p.expect(',');
                continue;
            }
            if (p.peek('}')) {
                p.expect('}');
                break;
            }
            throw new IllegalArgumentException("object");
        }
        if (!sawList && json.contains("\"snapshots\"")) {
            throw new IllegalArgumentException("snapshots");
        }
        return out;
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 4);
        sb.append('"');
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
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static final class Json {
        final String s;
        int pos;

        Json(String s) {
            this.s = s;
        }

        void skip() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos++;
                else break;
            }
        }

        boolean peek(char c) {
            return pos < s.length() && s.charAt(pos) == c;
        }

        void expect(char c) {
            if (pos >= s.length() || s.charAt(pos) != c) {
                throw new IllegalArgumentException("expected " + c);
            }
            pos++;
        }

        List<CloneSnapshotPolicy.Record> snapshotsArray() {
            expect('[');
            List<CloneSnapshotPolicy.Record> list = new ArrayList<CloneSnapshotPolicy.Record>();
            while (true) {
                skip();
                if (peek(']')) {
                    expect(']');
                    break;
                }
                Map<String, Object> m = objectMap();
                String id = str(m, "id", "");
                String pkg = str(m, "pkg", "");
                int userId = Math.max(0, (int) num(m, "userId", 0L));
                String name = str(m, "name", "快照");
                String fileName = str(m, "fileName", "");
                long created = Math.max(0L, num(m, "createdAt", 0L));
                long size = Math.max(0L, num(m, "sizeBytes", 0L));
                String ver = str(m, "appVersion", "");
                boolean hasId = bool(m, "hasIdentity", false);
                boolean hasLoc = bool(m, "hasLocation", false);
                if (!id.isEmpty() && !pkg.isEmpty() && CloneSnapshotPolicy.isSafeSnapshotFileName(fileName)) {
                    list.add(new CloneSnapshotPolicy.Record(
                            id, pkg, userId, name, fileName, created, size, ver, hasId, hasLoc));
                }
                skip();
                if (peek(',')) {
                    expect(',');
                    continue;
                }
                if (peek(']')) {
                    expect(']');
                    break;
                }
                throw new IllegalArgumentException("array");
            }
            return list;
        }

        Map<String, Object> objectMap() {
            expect('{');
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            while (true) {
                skip();
                if (peek('}')) {
                    expect('}');
                    break;
                }
                String k = string();
                skip();
                expect(':');
                skip();
                m.put(k, value());
                skip();
                if (peek(',')) {
                    expect(',');
                    continue;
                }
                if (peek('}')) {
                    expect('}');
                    break;
                }
                throw new IllegalArgumentException("object");
            }
            return m;
        }

        Object value() {
            skip();
            if (pos >= s.length()) throw new IllegalArgumentException("eof");
            char c = s.charAt(pos);
            if (c == '"') return string();
            if (c == '{') return objectMap();
            if (c == '[') {
                skipArray();
                return null;
            }
            if (c == 't') {
                expectLiteral("true");
                return Boolean.TRUE;
            }
            if (c == 'f') {
                expectLiteral("false");
                return Boolean.FALSE;
            }
            if (c == 'n') {
                expectLiteral("null");
                return null;
            }
            return number();
        }

        void skipValue() {
            value();
        }

        void skipArray() {
            expect('[');
            while (true) {
                skip();
                if (peek(']')) {
                    expect(']');
                    break;
                }
                skipValue();
                skip();
                if (peek(',')) {
                    expect(',');
                    continue;
                }
                if (peek(']')) {
                    expect(']');
                    break;
                }
                throw new IllegalArgumentException("array");
            }
        }

        void expectLiteral(String lit) {
            if (!s.startsWith(lit, pos)) throw new IllegalArgumentException(lit);
            pos += lit.length();
        }

        Number number() {
            int start = pos;
            if (pos < s.length() && s.charAt(pos) == '-') pos++;
            boolean hasDigits = false;
            boolean isReal = false;
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                hasDigits = true;
                pos++;
            }
            if (pos < s.length() && s.charAt(pos) == '.') {
                isReal = true;
                pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                    hasDigits = true;
                    pos++;
                }
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                isReal = true;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            if (!hasDigits) throw new IllegalArgumentException("num");
            String raw = s.substring(start, pos);
            if (isReal) return Double.parseDouble(raw);
            return Long.parseLong(raw);
        }

        String string() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw new IllegalArgumentException("escape");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) throw new IllegalArgumentException("u");
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("escape");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("string");
        }

        static String str(Map<String, Object> m, String k, String def) {
            Object v = m.get(k);
            return v instanceof String ? (String) v : def;
        }

        static long num(Map<String, Object> m, String k, long def) {
            Object v = m.get(k);
            return v instanceof Number ? ((Number) v).longValue() : def;
        }

        static boolean bool(Map<String, Object> m, String k, boolean def) {
            Object v = m.get(k);
            return v instanceof Boolean ? (Boolean) v : def;
        }
    }
}
