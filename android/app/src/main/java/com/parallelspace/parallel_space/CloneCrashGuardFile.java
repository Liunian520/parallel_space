package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code files/clone_crash_guard.json} 的原子读写与跨进程缓存（纯 Java，无 Android SDK 依赖）。
 */
public final class CloneCrashGuardFile {
    public static final String FILE_NAME = "clone_crash_guard.json";
    private static final String LOCK_NAME = "clone_crash_guard.lock";
    private static final Object LOCK = new Object();
    private static final Map<String, CacheEntry> CACHE = new HashMap<String, CacheEntry>();

    private static final class CacheEntry {
        final String stamp;
        final Map<String, CloneCrashGuardPolicy.Record> clones;

        CacheEntry(String stamp, Map<String, CloneCrashGuardPolicy.Record> clones) {
            this.stamp = stamp;
            this.clones = clones;
        }
    }

    private CloneCrashGuardFile() {}

    public static File storeFile(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    private static File lockFile(File filesDir) {
        return filesDir == null ? null : new File(filesDir, LOCK_NAME);
    }

    public static CloneCrashGuardPolicy.Record get(File filesDir, String pkg, int userId) {
        String key = CloneCompatModePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return CloneCrashGuardPolicy.Record.empty();
        Map<String, CloneCrashGuardPolicy.Record> map = readCached(filesDir);
        CloneCrashGuardPolicy.Record rec = map.get(key);
        return rec == null ? CloneCrashGuardPolicy.Record.empty() : rec;
    }

    public static CloneCrashGuardPolicy.Record recordCrash(
            final File filesDir,
            final String pkg,
            final int userId,
            final String reason,
            final boolean alreadyInCompatMode,
            final long nowMs) {
        final String key = CloneCompatModePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return CloneCrashGuardPolicy.Record.empty();
        final CloneCrashGuardPolicy.Record[] resultHolder =
                new CloneCrashGuardPolicy.Record[]{CloneCrashGuardPolicy.Record.empty()};
        final boolean[] shouldAutoCompat = new boolean[]{false};
        try {
            FileIoCompat.withFileLock(
                    lockFile(filesDir),
                    new FileIoCompat.LockAction<Void>() {
                        @Override
                        public Void run() {
                            synchronized (LOCK) {
                                Map<String, CloneCrashGuardPolicy.Record> map = loadSafe(filesDir);
                                CloneCrashGuardPolicy.Record prev = map.get(key);
                                CloneCrashGuardPolicy.Record next = CloneCrashGuardPolicy.nextOnCrash(
                                        prev, reason, alreadyInCompatMode, nowMs);
                                if (CloneCrashGuardPolicy.isActive(next)) {
                                    map.put(key, next);
                                } else {
                                    map.remove(key);
                                }
                                writeSafe(filesDir, map);
                                updateCacheLocked(storeFile(filesDir), map);
                                resultHolder[0] = next;
                                shouldAutoCompat[0] = CloneCrashGuardPolicy.shouldAutoEnableCompat(
                                        prev, next, alreadyInCompatMode);
                                return null;
                            }
                        }
                    });
            if (shouldAutoCompat[0]) {
                try {
                    CloneCompatModeFile.setAutoRescued(filesDir, pkg, userId, nowMs);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return resultHolder[0];
    }

    public static void recordHealthy(final File filesDir, String pkg, int userId) {
        final String key = CloneCompatModePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return;
        try {
            FileIoCompat.withFileLock(
                    lockFile(filesDir),
                    new FileIoCompat.LockAction<Void>() {
                        @Override
                        public Void run() {
                            synchronized (LOCK) {
                                Map<String, CloneCrashGuardPolicy.Record> map = loadSafe(filesDir);
                                CloneCrashGuardPolicy.Record prev = map.get(key);
                                if (prev == null || prev.consecutiveCrashes <= 0) return null;
                                CloneCrashGuardPolicy.Record next = CloneCrashGuardPolicy.nextOnHealthy(prev);
                                if (CloneCrashGuardPolicy.isActive(next)) {
                                    map.put(key, next);
                                } else {
                                    map.remove(key);
                                }
                                writeSafe(filesDir, map);
                                updateCacheLocked(storeFile(filesDir), map);
                                return null;
                            }
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    public static void clear(final File filesDir, String pkg, int userId) {
        final String key = CloneCompatModePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return;
        try {
            FileIoCompat.withFileLock(
                    lockFile(filesDir),
                    new FileIoCompat.LockAction<Void>() {
                        @Override
                        public Void run() {
                            synchronized (LOCK) {
                                Map<String, CloneCrashGuardPolicy.Record> map = loadSafe(filesDir);
                                if (!map.containsKey(key)) return null;
                                map.remove(key);
                                writeSafe(filesDir, map);
                                updateCacheLocked(storeFile(filesDir), map);
                                return null;
                            }
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    private static Map<String, CloneCrashGuardPolicy.Record> readCached(File filesDir) {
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
            Map<String, CloneCrashGuardPolicy.Record> map = loadSafe(filesDir);
            CACHE.put(path, new CacheEntry(FileIoCompat.fileStamp(file), map));
            return map;
        }
    }

    private static void updateCacheLocked(File file, Map<String, CloneCrashGuardPolicy.Record> map) {
        CACHE.put(
                file.getAbsolutePath(),
                new CacheEntry(
                        FileIoCompat.fileStamp(file),
                        new LinkedHashMap<String, CloneCrashGuardPolicy.Record>(map)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, CloneCrashGuardPolicy.Record> loadSafe(File filesDir) {
        Map<String, CloneCrashGuardPolicy.Record> out =
                new LinkedHashMap<String, CloneCrashGuardPolicy.Record>();
        File f = storeFile(filesDir);
        if (!f.isFile()) return out;
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return out;
            Object parsed = CloneSandboxMcpPolicy.parseJson(text);
            if (!(parsed instanceof Map)) return out;
            Map<String, Object> root = (Map<String, Object>) parsed;
            Object clonesObj = root.get("clones");
            if (clonesObj instanceof Map) {
                Map<String, Object> clonesMap = (Map<String, Object>) clonesObj;
                for (Map.Entry<String, Object> e : clonesMap.entrySet()) {
                    if (!(e.getValue() instanceof Map)) continue;
                    Map<String, Object> item = (Map<String, Object>) e.getValue();
                    int cnt = item.get("consecutiveCrashes") instanceof Number
                            ? ((Number) item.get("consecutiveCrashes")).intValue()
                            : 0;
                    long lastAt = item.get("lastCrashAtMs") instanceof Number
                            ? ((Number) item.get("lastCrashAtMs")).longValue()
                            : 0L;
                    String reason = item.get("lastReason") instanceof String
                            ? (String) item.get("lastReason")
                            : "";
                    boolean autoRescued = item.get("autoRescued") == Boolean.TRUE;
                    boolean recShizuku = item.get("recommendShizuku") == Boolean.TRUE;
                    CloneCrashGuardPolicy.Record r = new CloneCrashGuardPolicy.Record(
                            cnt, lastAt, reason, autoRescued, recShizuku);
                    if (CloneCrashGuardPolicy.isActive(r)) {
                        out.put(e.getKey(), r);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void writeSafe(File filesDir, Map<String, CloneCrashGuardPolicy.Record> map) {
        if (filesDir == null) return;
        File dest = storeFile(filesDir);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":1,\"clones\":{");
        boolean first = true;
        for (Map.Entry<String, CloneCrashGuardPolicy.Record> e : map.entrySet()) {
            CloneCrashGuardPolicy.Record r = e.getValue();
            if (e.getKey() == null || e.getKey().isEmpty() || r == null) continue;
            if (!first) sb.append(',');
            first = false;
            sb.append(CloneSandboxMcpPolicy.quote(e.getKey())).append(":{")
                    .append("\"consecutiveCrashes\":").append(r.consecutiveCrashes)
                    .append(",\"lastCrashAtMs\":").append(r.lastCrashAtMs)
                    .append(",\"lastReason\":").append(CloneSandboxMcpPolicy.quote(r.lastReason))
                    .append(",\"autoRescued\":").append(r.autoRescued ? "true" : "false")
                    .append(",\"recommendShizuku\":").append(r.recommendShizuku ? "true" : "false")
                    .append('}');
        }
        sb.append("}}");
        try {
            FileIoCompat.writeAtomic(dest, sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }
}
