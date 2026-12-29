package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code files/clone_compat_mode.json} 的原子读写与跨进程缓存（纯 Java，无 Android SDK 依赖）。
 */
public final class CloneCompatModeFile {
    public static final String FILE_NAME = "clone_compat_mode.json";
    private static final String LOCK_NAME = "clone_compat_mode.lock";
    private static final Object LOCK = new Object();
    private static final Map<String, CacheEntry> CACHE = new HashMap<String, CacheEntry>();

    private static final class CacheEntry {
        final String stamp;
        final Map<String, CloneCompatModePolicy.Record> clones;

        CacheEntry(String stamp, Map<String, CloneCompatModePolicy.Record> clones) {
            this.stamp = stamp;
            this.clones = clones;
        }
    }

    private CloneCompatModeFile() {}

    public static File storeFile(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    private static File lockFile(File filesDir) {
        return filesDir == null ? null : new File(filesDir, LOCK_NAME);
    }

    public static CloneCompatModePolicy.Record get(File filesDir, String pkg, int userId) {
        String key = CloneCompatModePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return CloneCompatModePolicy.Record.defaults();
        Map<String, CloneCompatModePolicy.Record> map = readCached(filesDir);
        CloneCompatModePolicy.Record rec = map.get(key);
        return rec == null ? CloneCompatModePolicy.Record.defaults() : rec;
    }

    public static boolean hasLocalOverride(File filesDir, String pkg, int userId) {
        String key = CloneCompatModePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return false;
        return readCached(filesDir).containsKey(key);
    }

    /**
     * 解析实际生效配置：本地显式/自救覆盖 > 云端应用兼容规则 > 默认值。
     */
    public static CloneCompatModePolicy.Record getEffective(File filesDir, String pkg, int userId) {
        String key = CloneCompatModePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return CloneCompatModePolicy.Record.defaults();
        CloneCompatModePolicy.Record local = readCached(filesDir).get(key);
        if (local != null) return local;
        AppCompatRulePolicy.AppRule cloud = AppCompatRuleFile.getRule(filesDir, pkg);
        if (cloud != null) {
            return new CloneCompatModePolicy.Record(
                    cloud.compatMode,
                    cloud.universalBinderGuard,
                    cloud.skipWindowInsets,
                    0L,
                    false);
        }
        return CloneCompatModePolicy.Record.defaults();
    }

    public static Map<String, CloneCompatModePolicy.Record> listAll(File filesDir) {
        if (filesDir == null) return Collections.emptyMap();
        return Collections.unmodifiableMap(
                new LinkedHashMap<String, CloneCompatModePolicy.Record>(readCached(filesDir)));
    }

    public static CloneCompatModePolicy.Record set(
            final File filesDir,
            String pkg,
            int userId,
            final boolean compatMode,
            final boolean universalBinderGuard,
            final boolean skipWindowInsets,
            final long nowMs) {
        final String key = CloneCompatModePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) throw new IllegalArgumentException("pkg");
        final boolean hasCloudRule = filesDir != null && AppCompatRuleFile.getRule(filesDir, pkg) != null;
        return FileIoCompat.withFileLock(
                lockFile(filesDir),
                new FileIoCompat.LockAction<CloneCompatModePolicy.Record>() {
                    @Override
                    public CloneCompatModePolicy.Record run() {
                        synchronized (LOCK) {
                            Loaded loaded = load(filesDir);
                            if (!loaded.ok) {
                                throw new IllegalStateException("分身兼容模式配置损坏，已停止写入");
                            }
                            CloneCompatModePolicy.Record next = new CloneCompatModePolicy.Record(
                                    compatMode, universalBinderGuard, skipWindowInsets, nowMs, true);
                            if (!hasCloudRule && !CloneCompatModePolicy.isCustom(next)) {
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

    public static CloneCompatModePolicy.Record setAutoRescued(
            final File filesDir,
            String pkg,
            int userId,
            final long nowMs) {
        final String key = CloneCompatModePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return CloneCompatModePolicy.Record.defaults();
        return FileIoCompat.withFileLock(
                lockFile(filesDir),
                new FileIoCompat.LockAction<CloneCompatModePolicy.Record>() {
                    @Override
                    public CloneCompatModePolicy.Record run() {
                        synchronized (LOCK) {
                            Loaded loaded = load(filesDir);
                            if (!loaded.ok) {
                                return CloneCompatModePolicy.Record.defaults();
                            }
                            CloneCompatModePolicy.Record prev = loaded.clones.get(key);
                            boolean ubg = prev == null || prev.universalBinderGuard;
                            boolean skipInsets = prev != null && prev.skipWindowInsets;
                            boolean explicit = prev != null && prev.userExplicit;
                            CloneCompatModePolicy.Record next = new CloneCompatModePolicy.Record(
                                    true, ubg, skipInsets, nowMs, explicit);
                            loaded.clones.put(key, next);
                            write(filesDir, loaded.clones);
                            updateCacheLocked(storeFile(filesDir), loaded.clones);
                            return next;
                        }
                    }
                });
    }

    public static void remove(final File filesDir, String pkg, int userId) {
        final String key = CloneCompatModePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return;
        FileIoCompat.withFileLock(
                lockFile(filesDir),
                new FileIoCompat.LockAction<Void>() {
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

    private static Map<String, CloneCompatModePolicy.Record> readCached(File filesDir) {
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

    private static void updateCacheLocked(File file, Map<String, CloneCompatModePolicy.Record> map) {
        CACHE.put(
                file.getAbsolutePath(),
                new CacheEntry(
                        FileIoCompat.fileStamp(file),
                        new LinkedHashMap<String, CloneCompatModePolicy.Record>(map)));
    }

    private static final class Loaded {
        final boolean ok;
        final Map<String, CloneCompatModePolicy.Record> clones;

        Loaded(boolean ok, Map<String, CloneCompatModePolicy.Record> clones) {
            this.ok = ok;
            this.clones = clones;
        }
    }

    @SuppressWarnings("unchecked")
    private static Loaded load(File filesDir) {
        File f = storeFile(filesDir);
        if (!f.isFile()) {
            return new Loaded(true, new LinkedHashMap<String, CloneCompatModePolicy.Record>());
        }
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) {
                return new Loaded(true, new LinkedHashMap<String, CloneCompatModePolicy.Record>());
            }
            Object parsed = CloneSandboxMcpPolicy.parseJson(text);
            if (!(parsed instanceof Map)) {
                return new Loaded(false, new LinkedHashMap<String, CloneCompatModePolicy.Record>());
            }
            Map<String, Object> root = (Map<String, Object>) parsed;
            Object clonesObj = root.get("clones");
            Map<String, CloneCompatModePolicy.Record> out =
                    new LinkedHashMap<String, CloneCompatModePolicy.Record>();
            if (clonesObj instanceof Map) {
                Map<String, Object> clonesMap = (Map<String, Object>) clonesObj;
                for (Map.Entry<String, Object> e : clonesMap.entrySet()) {
                    if (!(e.getValue() instanceof Map)) continue;
                    Map<String, Object> item = (Map<String, Object>) e.getValue();
                    boolean compat = item.get("compatMode") == Boolean.TRUE;
                    boolean ubg = item.get("universalBinderGuard") != Boolean.FALSE;
                    boolean skipInsets = item.get("skipWindowInsets") == Boolean.TRUE;
                    boolean userExplicit = item.get("userExplicit") == Boolean.TRUE;
                    long upd = item.get("updatedAt") instanceof Number
                            ? ((Number) item.get("updatedAt")).longValue()
                            : 0L;
                    CloneCompatModePolicy.Record r = new CloneCompatModePolicy.Record(
                            compat, ubg, skipInsets, upd, userExplicit);
                    if (CloneCompatModePolicy.isStored(r)) {
                        out.put(e.getKey(), r);
                    }
                }
            }
            return new Loaded(true, out);
        } catch (Throwable t) {
            return new Loaded(false, new LinkedHashMap<String, CloneCompatModePolicy.Record>());
        }
    }

    private static void write(File filesDir, Map<String, CloneCompatModePolicy.Record> clones) {
        if (filesDir == null) throw new IllegalArgumentException("dir");
        File dest = storeFile(filesDir);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":1,\"clones\":{");
        boolean first = true;
        for (Map.Entry<String, CloneCompatModePolicy.Record> e : clones.entrySet()) {
            CloneCompatModePolicy.Record r = e.getValue();
            if (e.getKey() == null || e.getKey().isEmpty() || r == null) continue;
            if (!first) sb.append(',');
            first = false;
            sb.append(CloneSandboxMcpPolicy.quote(e.getKey())).append(":{")
                    .append("\"compatMode\":").append(r.compatMode ? "true" : "false")
                    .append(",\"universalBinderGuard\":").append(r.universalBinderGuard ? "true" : "false")
                    .append(",\"skipWindowInsets\":").append(r.skipWindowInsets ? "true" : "false")
                    .append(",\"userExplicit\":").append(r.userExplicit ? "true" : "false")
                    .append(",\"updatedAt\":").append(r.updatedAtMs)
                    .append('}');
        }
        sb.append("}}");
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        try {
            FileIoCompat.writeAtomic(dest, bytes);
        } catch (IOException e) {
            throw new IllegalStateException("写入分身兼容模式配置失败", e);
        }
    }
}
