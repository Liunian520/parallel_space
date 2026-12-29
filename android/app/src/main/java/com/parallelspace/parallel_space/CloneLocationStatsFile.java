package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * {@code files/clone_location_stats.json} 的跨进程安全累计与查询。
 * 分身进程对侧信道（Wi-Fi / 基站）和定位推送进行防抖累加，宿主页面读取并展示真实拦截战绩。
 * 纯 Java 实现，不依赖 Android SDK，可直接单测。
 */
public final class CloneLocationStatsFile {
    public static final String FILE_NAME = "clone_location_stats.json";
    private static final String LOCK_NAME = "clone_location_stats.lock";
    private static final Object LOCK = new Object();
    private static final Map<String, CacheEntry> CACHE = new HashMap<String, CacheEntry>();

    public static final class Stats {
        public final long wifiBlocked;
        public final long cellBlocked;
        public final long locationServed;
        public final long updatedAtMs;

        public Stats(long wifiBlocked, long cellBlocked, long locationServed, long updatedAtMs) {
            this.wifiBlocked = Math.max(0L, wifiBlocked);
            this.cellBlocked = Math.max(0L, cellBlocked);
            this.locationServed = Math.max(0L, locationServed);
            this.updatedAtMs = Math.max(0L, updatedAtMs);
        }

        public static Stats empty() {
            return new Stats(0L, 0L, 0L, 0L);
        }
    }

    private static final class CacheEntry {
        final String stamp;
        final Map<String, Stats> stats;

        CacheEntry(String stamp, Map<String, Stats> stats) {
            this.stamp = stamp;
            this.stats = stats;
        }
    }

    private CloneLocationStatsFile() {}

    public static File storeFile(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    private static File lockFile(File filesDir) {
        return filesDir == null ? null : new File(filesDir, LOCK_NAME);
    }

    public static Stats get(File filesDir, String pkg, int userId) {
        String key = CloneLocationPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return Stats.empty();
        Stats st = readCached(filesDir).get(key);
        return st == null ? Stats.empty() : st;
    }

    public static Stats addDelta(
            final File filesDir,
            String pkg,
            int userId,
            long wifiDelta,
            long cellDelta,
            long locationDelta,
            final long nowMs) {
        final String key = CloneLocationPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return Stats.empty();
        final long wAdd = Math.max(0L, wifiDelta);
        final long cAdd = Math.max(0L, cellDelta);
        final long lAdd = Math.max(0L, locationDelta);
        if (wAdd == 0L && cAdd == 0L && lAdd == 0L) {
            return get(filesDir, pkg, userId);
        }
        return FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<Stats>() {
            @Override
            public Stats run() {
                synchronized (LOCK) {
                    Map<String, Stats> all = loadTolerant(filesDir);
                    Stats cur = all.get(key);
                    if (cur == null) cur = Stats.empty();
                    Stats next = new Stats(
                            safeAdd(cur.wifiBlocked, wAdd),
                            safeAdd(cur.cellBlocked, cAdd),
                            safeAdd(cur.locationServed, lAdd),
                            Math.max(cur.updatedAtMs, nowMs));
                    all.put(key, next);
                    write(filesDir, all);
                    updateCacheLocked(storeFile(filesDir), all);
                    return next;
                }
            }
        });
    }

    public static void reset(final File filesDir, String pkg, int userId) {
        final String key = CloneLocationPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return;
        FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<Void>() {
            @Override
            public Void run() {
                synchronized (LOCK) {
                    Map<String, Stats> all = loadTolerant(filesDir);
                    if (!all.containsKey(key)) return null;
                    all.remove(key);
                    write(filesDir, all);
                    updateCacheLocked(storeFile(filesDir), all);
                    return null;
                }
            }
        });
    }

    private static long safeAdd(long a, long b) {
        if (Long.MAX_VALUE - a < b) return Long.MAX_VALUE;
        return a + b;
    }

    public static String toJson(Map<String, Stats> stats) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":1,\"stats\":{");
        boolean first = true;
        if (stats != null) {
            for (Map.Entry<String, Stats> e : stats.entrySet()) {
                if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null) continue;
                Stats s = e.getValue();
                if (!first) sb.append(',');
                first = false;
                sb.append(quote(e.getKey())).append(":{");
                sb.append("\"wifi\":").append(s.wifiBlocked);
                sb.append(",\"cell\":").append(s.cellBlocked);
                sb.append(",\"loc\":").append(s.locationServed);
                sb.append(",\"updatedAt\":").append(s.updatedAtMs);
                sb.append('}');
            }
        }
        sb.append("}}");
        return sb.toString();
    }

    public static Map<String, Stats> parse(String json) {
        if (json == null || json.trim().isEmpty()) return new LinkedHashMap<String, Stats>();
        Json p = new Json(json.trim());
        p.skip();
        p.expect('{');
        Map<String, Stats> stats = new LinkedHashMap<String, Stats>();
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
            if ("stats".equals(key)) {
                stats = p.statsMap();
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
        return stats;
    }

    private static Map<String, Stats> readCached(File filesDir) {
        File file = storeFile(filesDir);
        synchronized (LOCK) {
            String path = file.getAbsolutePath();
            if (!file.isFile()) {
                CACHE.remove(path);
                return Collections.emptyMap();
            }
            String stamp = FileIoCompat.fileStamp(file);
            CacheEntry cached = CACHE.get(path);
            if (cached != null && stamp.equals(cached.stamp)) {
                return cached.stats;
            }
            Map<String, Stats> loaded = loadTolerant(filesDir);
            CACHE.put(path, new CacheEntry(FileIoCompat.fileStamp(file), loaded));
            return loaded;
        }
    }

    private static void updateCacheLocked(File file, Map<String, Stats> stats) {
        CACHE.put(
                file.getAbsolutePath(),
                new CacheEntry(FileIoCompat.fileStamp(file), new LinkedHashMap<String, Stats>(stats)));
    }

    private static Map<String, Stats> loadTolerant(File filesDir) {
        File f = storeFile(filesDir);
        if (!f.isFile()) return new LinkedHashMap<String, Stats>();
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return new LinkedHashMap<String, Stats>();
            return new LinkedHashMap<String, Stats>(parse(text));
        } catch (Throwable ignored) {
            return new LinkedHashMap<String, Stats>();
        }
    }

    private static void write(File filesDir, Map<String, Stats> stats) {
        if (filesDir == null) return;
        File dest = storeFile(filesDir);
        byte[] bytes = toJson(stats).getBytes(StandardCharsets.UTF_8);
        try {
            FileIoCompat.writeAtomic(dest, bytes);
        } catch (IOException ignored) {
        }
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2);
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

    private static final class Json {
        final String s;
        int i;

        Json(String s) {
            this.s = s;
        }

        void skip() {
            while (i < s.length() && s.charAt(i) <= ' ') i++;
        }

        boolean peek(char c) {
            skip();
            return i < s.length() && s.charAt(i) == c;
        }

        void expect(char c) {
            skip();
            if (i >= s.length() || s.charAt(i) != c) throw new IllegalArgumentException("expected " + c);
            i++;
        }

        String string() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) break;
                    char n = s.charAt(i++);
                    if (n == 'u') {
                        if (i + 4 > s.length()) throw new IllegalArgumentException("unicode");
                        sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                    } else if (n == 'n') sb.append('\n');
                    else sb.append(n);
                } else sb.append(c);
            }
            throw new IllegalArgumentException("string");
        }

        Map<String, Stats> statsMap() {
            expect('{');
            Map<String, Stats> out = new LinkedHashMap<String, Stats>();
            while (true) {
                skip();
                if (peek('}')) {
                    expect('}');
                    return out;
                }
                String key = string();
                expect(':');
                out.put(key, statsEntry());
                skip();
                if (peek(',')) {
                    expect(',');
                    continue;
                }
                expect('}');
                return out;
            }
        }

        Stats statsEntry() {
            expect('{');
            long wifi = 0L;
            long cell = 0L;
            long loc = 0L;
            long updatedAt = 0L;
            while (true) {
                skip();
                if (peek('}')) {
                    expect('}');
                    break;
                }
                String key = string();
                expect(':');
                skip();
                if ("wifi".equals(key)) {
                    wifi = (long) number();
                } else if ("cell".equals(key)) {
                    cell = (long) number();
                } else if ("loc".equals(key)) {
                    loc = (long) number();
                } else if ("updatedAt".equals(key)) {
                    updatedAt = (long) number();
                } else {
                    skipValue();
                }
                skip();
                if (peek(',')) {
                    expect(',');
                    continue;
                }
                expect('}');
                break;
            }
            return new Stats(wifi, cell, loc, updatedAt);
        }

        double number() {
            skip();
            int start = i;
            while (i < s.length()) {
                char c = s.charAt(i);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    i++;
                } else {
                    break;
                }
            }
            if (i == start) throw new IllegalArgumentException("number");
            return Double.parseDouble(s.substring(start, i));
        }

        void skipPrimitive() {
            skip();
            if (peek('"')) {
                string();
                return;
            }
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ',' || c == '}' || c == ']') break;
                i++;
            }
        }

        void skipValue() {
            skip();
            if (peek('{') || peek('[')) {
                char open = s.charAt(i);
                char close = open == '{' ? '}' : ']';
                int depth = 0;
                boolean inStr = false;
                while (i < s.length()) {
                    char c = s.charAt(i++);
                    if (inStr) {
                        if (c == '\\' && i < s.length()) i++;
                        else if (c == '"') inStr = false;
                        continue;
                    }
                    if (c == '"') inStr = true;
                    else if (c == open) depth++;
                    else if (c == close) {
                        depth--;
                        if (depth == 0) return;
                    }
                }
                throw new IllegalArgumentException("nest");
            }
            skipPrimitive();
        }
    }
}
