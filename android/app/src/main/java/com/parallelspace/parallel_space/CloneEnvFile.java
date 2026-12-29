package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code files/clone_env.json} 的原子读写与跨进程缓存（纯 Java，无 Android SDK 依赖）。
 */
public final class CloneEnvFile {
    public static final String FILE_NAME = "clone_env.json";
    private static final String LOCK_NAME = "clone_env.lock";
    private static final Object LOCK = new Object();
    private static final Map<String, CacheEntry> CACHE = new HashMap<String, CacheEntry>();

    private static final class CacheEntry {
        final String stamp;
        final Map<String, CloneEnvPolicy.Record> clones;

        CacheEntry(String stamp, Map<String, CloneEnvPolicy.Record> clones) {
            this.stamp = stamp;
            this.clones = clones;
        }
    }

    private CloneEnvFile() {}

    public static File storeFile(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    private static File lockFile(File filesDir) {
        return filesDir == null ? null : new File(filesDir, LOCK_NAME);
    }

    public static CloneEnvPolicy.Record get(File filesDir, String pkg, int userId) {
        String key = CloneEnvPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return CloneEnvPolicy.Record.defaults();
        Map<String, CloneEnvPolicy.Record> map = readCached(filesDir);
        CloneEnvPolicy.Record rec = map.get(key);
        return rec == null ? CloneEnvPolicy.Record.defaults() : rec;
    }

    public static Map<String, CloneEnvPolicy.Record> listAll(File filesDir) {
        if (filesDir == null) return Collections.emptyMap();
        return Collections.unmodifiableMap(new LinkedHashMap<String, CloneEnvPolicy.Record>(readCached(filesDir)));
    }

    public static CloneEnvPolicy.Record set(
            final File filesDir,
            String pkg,
            int userId,
            final boolean secureScreen,
            final String localeTag,
            final String timeZoneId,
            final long nowMs) {
        final String key = CloneEnvPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) throw new IllegalArgumentException("pkg");
        return FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<CloneEnvPolicy.Record>() {
            @Override
            public CloneEnvPolicy.Record run() {
                synchronized (LOCK) {
                    Loaded loaded = load(filesDir);
                    if (!loaded.ok) throw new IllegalStateException("分身环境配置损坏，已停止写入");
                    CloneEnvPolicy.Record next = new CloneEnvPolicy.Record(secureScreen, localeTag, timeZoneId, nowMs);
                    if (!CloneEnvPolicy.isActive(next)) {
                        loaded.clones.remove(key);
                    } else {
                        loaded.clones.put(key, next);
                    }
                    write(filesDir, loaded.clones);
                    updateCacheLocked(storeFile(filesDir), loaded.clones);
                    return next;
                }
            }
        });
    }

    public static void remove(final File filesDir, String pkg, int userId) {
        final String key = CloneEnvPolicy.normalizeKey(pkg, userId);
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

    private static Map<String, CloneEnvPolicy.Record> readCached(File filesDir) {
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

    private static void updateCacheLocked(File file, Map<String, CloneEnvPolicy.Record> map) {
        CACHE.put(
                file.getAbsolutePath(),
                new CacheEntry(FileIoCompat.fileStamp(file), new LinkedHashMap<String, CloneEnvPolicy.Record>(map)));
    }

    private static final class Loaded {
        final boolean ok;
        final Map<String, CloneEnvPolicy.Record> clones;

        Loaded(boolean ok, Map<String, CloneEnvPolicy.Record> clones) {
            this.ok = ok;
            this.clones = clones;
        }
    }

    @SuppressWarnings("unchecked")
    private static Loaded load(File filesDir) {
        File f = storeFile(filesDir);
        if (!f.isFile()) {
            return new Loaded(true, new LinkedHashMap<String, CloneEnvPolicy.Record>());
        }
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) {
                return new Loaded(true, new LinkedHashMap<String, CloneEnvPolicy.Record>());
            }
            Object parsed = CloneSandboxMcpPolicy.parseJson(text);
            if (!(parsed instanceof Map)) {
                return new Loaded(false, new LinkedHashMap<String, CloneEnvPolicy.Record>());
            }
            Map<String, Object> root = (Map<String, Object>) parsed;
            Object clonesObj = root.get("clones");
            Map<String, CloneEnvPolicy.Record> out = new LinkedHashMap<String, CloneEnvPolicy.Record>();
            if (clonesObj instanceof Map) {
                Map<String, Object> clonesMap = (Map<String, Object>) clonesObj;
                for (Map.Entry<String, Object> e : clonesMap.entrySet()) {
                    if (!(e.getValue() instanceof Map)) continue;
                    Map<String, Object> item = (Map<String, Object>) e.getValue();
                    boolean sec = item.get("secureScreen") == Boolean.TRUE;
                    String loc = item.get("localeTag") instanceof String ? (String) item.get("localeTag") : "";
                    String tz = item.get("timeZoneId") instanceof String ? (String) item.get("timeZoneId") : "";
                    long upd = item.get("updatedAt") instanceof Number ? ((Number) item.get("updatedAt")).longValue() : 0L;
                    CloneEnvPolicy.Record r = new CloneEnvPolicy.Record(sec, loc, tz, upd);
                    if (CloneEnvPolicy.isActive(r)) {
                        out.put(e.getKey(), r);
                    }
                }
            }
            return new Loaded(true, out);
        } catch (Throwable t) {
            return new Loaded(false, new LinkedHashMap<String, CloneEnvPolicy.Record>());
        }
    }

    private static void write(File filesDir, Map<String, CloneEnvPolicy.Record> clones) {
        if (filesDir == null) throw new IllegalArgumentException("dir");
        File dest = storeFile(filesDir);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":1,\"clones\":{");
        boolean first = true;
        for (Map.Entry<String, CloneEnvPolicy.Record> e : clones.entrySet()) {
            CloneEnvPolicy.Record r = e.getValue();
            if (e.getKey() == null || e.getKey().isEmpty() || r == null) continue;
            if (!first) sb.append(',');
            first = false;
            sb.append(CloneSandboxMcpPolicy.quote(e.getKey())).append(":{")
                    .append("\"secureScreen\":").append(r.secureScreen ? "true" : "false")
                    .append(",\"localeTag\":").append(CloneSandboxMcpPolicy.quote(r.localeTag))
                    .append(",\"timeZoneId\":").append(CloneSandboxMcpPolicy.quote(r.timeZoneId))
                    .append(",\"updatedAt\":").append(r.updatedAtMs)
                    .append('}');
        }
        sb.append("}}");
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        try {
            FileIoCompat.writeAtomic(dest, bytes);
        } catch (IOException e) {
            throw new IllegalStateException("写入环境配置失败", e);
        }
    }
}
