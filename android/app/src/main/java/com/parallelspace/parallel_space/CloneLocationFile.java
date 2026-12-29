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
 * {@code files/clone_locations.json} 的原子读写与跨进程文件锁缓存。
 * 宿主界面写入坐标后，分身进程无需重启即可实时读取到最新位置或路线推进点。
 * 纯 Java 实现，不依赖 Android SDK，单测可直接跑。
 */
public final class CloneLocationFile {
    public static final String FILE_NAME = "clone_locations.json";
    private static final String LOCK_NAME = "clone_locations.lock";
    private static final Object LOCK = new Object();
    private static final Map<String, CacheEntry> CACHE = new HashMap<String, CacheEntry>();

    private static final class CacheEntry {
        final String stamp;
        final Map<String, CloneLocationPolicy.Record> clones;

        CacheEntry(String stamp, Map<String, CloneLocationPolicy.Record> clones) {
            this.stamp = stamp;
            this.clones = clones;
        }
    }

    private CloneLocationFile() {}

    public static File storeFile(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    private static File lockFile(File filesDir) {
        return filesDir == null ? null : new File(filesDir, LOCK_NAME);
    }

    public static CloneLocationPolicy.Record get(File filesDir, String pkg, int userId) {
        String key = CloneLocationPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return CloneLocationPolicy.Record.disabled();
        Map<String, CloneLocationPolicy.Record> all = readCached(filesDir);
        CloneLocationPolicy.Record rec = all.get(key);
        return rec == null ? CloneLocationPolicy.Record.disabled() : rec;
    }

    public static Map<String, CloneLocationPolicy.Record> listAll(File filesDir) {
        if (filesDir == null) return Collections.emptyMap();
        return Collections.unmodifiableMap(new LinkedHashMap<String, CloneLocationPolicy.Record>(readCached(filesDir)));
    }

    public static CloneLocationPolicy.Record set(
            final File filesDir,
            String pkg,
            int userId,
            final CloneLocationPolicy.Record record) {
        final String key = CloneLocationPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) throw new IllegalArgumentException("pkg");
        if (record == null) throw new IllegalArgumentException("record");
        if (record.enabled && !CloneLocationPolicy.isValidCoords(record.lat, record.lng)) {
            throw new IllegalArgumentException("coords");
        }
        return FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<CloneLocationPolicy.Record>() {
            @Override
            public CloneLocationPolicy.Record run() {
                synchronized (LOCK) {
                    Loaded loaded = load(filesDir);
                    if (!loaded.ok) {
                        throw new IllegalStateException("定位配置损坏，已停止写入");
                    }
                    CloneLocationPolicy.Record clean = new CloneLocationPolicy.Record(
                            record.enabled,
                            record.lat,
                            record.lng,
                            Float.isFinite(record.bearing) ? record.bearing : 0f,
                            Float.isFinite(record.speed) ? Math.max(0f, record.speed) : 0f,
                            Float.isFinite(record.accuracy) && record.accuracy > 0f ? record.accuracy : 8f,
                            Double.isFinite(record.altitude) ? record.altitude : 35.0,
                            record.updatedAtMs,
                            Float.isFinite(record.jitterMeters) ? Math.max(0f, Math.min(50f, record.jitterMeters)) : 0f,
                            record.isolateSideChannels);
                    loaded.clones.put(key, clean);
                    write(filesDir, loaded.clones);
                    updateCacheLocked(storeFile(filesDir), loaded.clones);
                    return clean;
                }
            }
        });
    }

    public static void remove(final File filesDir, String pkg, int userId) {
        final String key = CloneLocationPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return;
        FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<Void>() {
            @Override
            public Void run() {
                synchronized (LOCK) {
                    Loaded loaded = load(filesDir);
                    if (!loaded.ok || !loaded.clones.containsKey(key)) return null;
                    loaded.clones.remove(key);
                    write(filesDir, loaded.clones);
                    updateCacheLocked(storeFile(filesDir), loaded.clones);
                    return null;
                }
            }
        });
    }

    public static String toJson(Map<String, CloneLocationPolicy.Record> clones) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":1,\"clones\":{");
        boolean first = true;
        if (clones != null) {
            for (Map.Entry<String, CloneLocationPolicy.Record> e : clones.entrySet()) {
                if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null) continue;
                CloneLocationPolicy.Record r = e.getValue();
                if (!first) sb.append(',');
                first = false;
                sb.append(quote(e.getKey())).append(":{");
                sb.append("\"enabled\":").append(r.enabled ? "true" : "false");
                sb.append(",\"lat\":").append(String.format(Locale.US, "%.7f", r.lat));
                sb.append(",\"lng\":").append(String.format(Locale.US, "%.7f", r.lng));
                sb.append(",\"bearing\":").append(String.format(Locale.US, "%.2f", r.bearing));
                sb.append(",\"speed\":").append(String.format(Locale.US, "%.2f", r.speed));
                sb.append(",\"accuracy\":").append(String.format(Locale.US, "%.2f", r.accuracy));
                sb.append(",\"altitude\":").append(String.format(Locale.US, "%.2f", r.altitude));
                sb.append(",\"updatedAt\":").append(r.updatedAtMs);
                sb.append(",\"jitterMeters\":").append(String.format(Locale.US, "%.2f", r.jitterMeters));
                sb.append(",\"isolateSideChannels\":").append(r.isolateSideChannels ? "true" : "false");
                sb.append('}');
            }
        }
        sb.append("}}");
        return sb.toString();
    }

    public static Map<String, CloneLocationPolicy.Record> parse(String json) {
        if (json == null) throw new IllegalArgumentException("empty");
        Json p = new Json(json.trim());
        p.skip();
        p.expect('{');
        Map<String, CloneLocationPolicy.Record> clones = new LinkedHashMap<String, CloneLocationPolicy.Record>();
        boolean sawClones = false;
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
            if ("clones".equals(key)) {
                sawClones = true;
                clones = p.clones();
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
        if (!sawClones && json.contains("\"clones\"")) {
            throw new IllegalArgumentException("clones");
        }
        return clones;
    }

    private static Map<String, CloneLocationPolicy.Record> readCached(File filesDir) {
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
                return cached.clones;
            }
            Loaded loaded = load(filesDir);
            if (!loaded.ok) return Collections.emptyMap();
            CACHE.put(path, new CacheEntry(FileIoCompat.fileStamp(file), loaded.clones));
            return loaded.clones;
        }
    }

    private static void updateCacheLocked(File file, Map<String, CloneLocationPolicy.Record> clones) {
        CACHE.put(
                file.getAbsolutePath(),
                new CacheEntry(FileIoCompat.fileStamp(file), new LinkedHashMap<String, CloneLocationPolicy.Record>(clones)));
    }

    private static Loaded load(File filesDir) {
        File f = storeFile(filesDir);
        if (!f.isFile()) return Loaded.ok(new LinkedHashMap<String, CloneLocationPolicy.Record>());
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return Loaded.ok(new LinkedHashMap<String, CloneLocationPolicy.Record>());
            return Loaded.ok(new LinkedHashMap<String, CloneLocationPolicy.Record>(parse(text)));
        } catch (RuntimeException | IOException e) {
            return Loaded.bad();
        }
    }

    private static void write(File filesDir, Map<String, CloneLocationPolicy.Record> clones) {
        if (filesDir == null) throw new IllegalArgumentException("dir");
        File dest = storeFile(filesDir);
        byte[] bytes = toJson(clones).getBytes(StandardCharsets.UTF_8);
        try {
            FileIoCompat.writeAtomic(dest, bytes);
        } catch (IOException e) {
            throw new IllegalStateException("写入定位配置失败", e);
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

    private static final class Loaded {
        final boolean ok;
        final Map<String, CloneLocationPolicy.Record> clones;

        private Loaded(boolean ok, Map<String, CloneLocationPolicy.Record> clones) {
            this.ok = ok;
            this.clones = clones;
        }

        static Loaded ok(Map<String, CloneLocationPolicy.Record> clones) {
            return new Loaded(true, clones);
        }

        static Loaded bad() {
            return new Loaded(false, new LinkedHashMap<String, CloneLocationPolicy.Record>());
        }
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

        Map<String, CloneLocationPolicy.Record> clones() {
            expect('{');
            Map<String, CloneLocationPolicy.Record> out = new LinkedHashMap<String, CloneLocationPolicy.Record>();
            while (true) {
                skip();
                if (peek('}')) {
                    expect('}');
                    return out;
                }
                String key = string();
                expect(':');
                out.put(key, record());
                skip();
                if (peek(',')) {
                    expect(',');
                    continue;
                }
                expect('}');
                return out;
            }
        }

        CloneLocationPolicy.Record record() {
            expect('{');
            boolean enabled = false;
            double lat = 0.0;
            double lng = 0.0;
            float bearing = 0f;
            float speed = 0f;
            float accuracy = 8f;
            double altitude = 35.0;
            long updatedAt = 0L;
            float jitterMeters = 0f;
            boolean isolateSideChannels = true;
            boolean any = false;
            while (true) {
                skip();
                if (peek('}')) {
                    expect('}');
                    break;
                }
                String key = string();
                expect(':');
                skip();
                any = true;
                if ("enabled".equals(key)) {
                    enabled = bool();
                } else if ("lat".equals(key)) {
                    lat = number();
                } else if ("lng".equals(key)) {
                    lng = number();
                } else if ("bearing".equals(key)) {
                    bearing = (float) number();
                } else if ("speed".equals(key)) {
                    speed = (float) number();
                } else if ("accuracy".equals(key)) {
                    accuracy = (float) number();
                } else if ("altitude".equals(key)) {
                    altitude = number();
                } else if ("updatedAt".equals(key)) {
                    updatedAt = (long) number();
                } else if ("jitterMeters".equals(key)) {
                    jitterMeters = (float) number();
                } else if ("isolateSideChannels".equals(key)) {
                    isolateSideChannels = bool();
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
            if (!any) throw new IllegalArgumentException("record");
            if (!CloneLocationPolicy.isValidCoords(lat, lng)) {
                enabled = false;
                lat = 0.0;
                lng = 0.0;
            }
            return new CloneLocationPolicy.Record(
                    enabled,
                    lat,
                    lng,
                    bearing,
                    speed,
                    accuracy,
                    altitude,
                    updatedAt,
                    jitterMeters,
                    isolateSideChannels);
        }

        boolean bool() {
            skip();
            if (s.startsWith("true", i)) {
                i += 4;
                return true;
            }
            if (s.startsWith("false", i)) {
                i += 5;
                return false;
            }
            throw new IllegalArgumentException("bool");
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
