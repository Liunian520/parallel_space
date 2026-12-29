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
 * {@code files/clone_privacy.json} 的原子读写与跨进程文件锁缓存。
 * 宿主切换剪贴板护盾 / 独立断网开关或点击工具箱复制密码时写入，
 * 分身进程无需重启即可在 1 次 IPC 读取内感知最新策略。纯 Java 实现，不依赖 Android SDK。
 */
public final class ClonePrivacyFile {
    public static final String FILE_NAME = "clone_privacy.json";
    private static final String LOCK_NAME = "clone_privacy.lock";
    private static final String KEY_GLOBAL_ALLOW_UNTIL = "globalAllowClipUntil";
    private static final Object LOCK = new Object();
    private static final Map<String, CacheEntry> CACHE = new HashMap<String, CacheEntry>();

    private static final class StoreState {
        long globalAllowClipUntilMs;
        final Map<String, ClonePrivacyPolicy.Record> clones;

        StoreState(long globalAllowClipUntilMs, Map<String, ClonePrivacyPolicy.Record> clones) {
            this.globalAllowClipUntilMs = Math.max(0L, globalAllowClipUntilMs);
            this.clones = clones;
        }
    }

    private static final class CacheEntry {
        final String stamp;
        final StoreState state;

        CacheEntry(String stamp, StoreState state) {
            this.stamp = stamp;
            this.state = state;
        }
    }

    private ClonePrivacyFile() {}

    public static File storeFile(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    private static File lockFile(File filesDir) {
        return filesDir == null ? null : new File(filesDir, LOCK_NAME);
    }

    public static ClonePrivacyPolicy.Record get(File filesDir, String pkg, int userId) {
        String key = ClonePrivacyPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return ClonePrivacyPolicy.Record.defaults();
        StoreState state = readCached(filesDir);
        ClonePrivacyPolicy.Record rec = state.clones.get(key);
        long globalAllow = state.globalAllowClipUntilMs;
        if (rec == null) {
            return new ClonePrivacyPolicy.Record(false, false, globalAllow, 0L, 0L);
        }
        long effectiveAllow = Math.max(rec.allowClipboardUntilMs, globalAllow);
        if (effectiveAllow == rec.allowClipboardUntilMs) return rec;
        return new ClonePrivacyPolicy.Record(
                rec.clipboardShield,
                rec.networkBlocked,
                effectiveAllow,
                rec.blockedClipCount,
                rec.updatedAtMs,
                rec.proxyMode,
                rec.proxyHost,
                rec.proxyPort,
                rec.proxyUser,
                rec.proxyPass,
                rec.proxyBypassLan,
                rec.albumIsolation,
                rec.blockedMediaCount);
    }

    public static Map<String, ClonePrivacyPolicy.Record> listAll(File filesDir) {
        if (filesDir == null) return Collections.emptyMap();
        StoreState state = readCached(filesDir);
        return Collections.unmodifiableMap(new LinkedHashMap<String, ClonePrivacyPolicy.Record>(state.clones));
    }

    public static ClonePrivacyPolicy.Record set(
            File filesDir,
            String pkg,
            int userId,
            boolean clipboardShield,
            boolean networkBlocked,
            long nowMs) {
        return set(filesDir, pkg, userId, clipboardShield, networkBlocked, null, nowMs);
    }

    public static ClonePrivacyPolicy.Record set(
            File filesDir,
            String pkg,
            int userId,
            boolean clipboardShield,
            boolean networkBlocked,
            boolean albumIsolation,
            long nowMs) {
        return set(filesDir, pkg, userId, clipboardShield, networkBlocked, Boolean.valueOf(albumIsolation), nowMs);
    }

    private static ClonePrivacyPolicy.Record set(
            final File filesDir,
            final String pkg,
            final int userId,
            final boolean clipboardShield,
            final boolean networkBlocked,
            final Boolean albumIsolationOpt,
            final long nowMs) {
        final String key = ClonePrivacyPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) throw new IllegalArgumentException("pkg");
        return FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<ClonePrivacyPolicy.Record>() {
            @Override
            public ClonePrivacyPolicy.Record run() {
                synchronized (LOCK) {
                    Loaded loaded = load(filesDir);
                    if (!loaded.ok) throw new IllegalStateException("隐私围栏配置损坏，已停止写入");
                    ClonePrivacyPolicy.Record prev = loaded.state.clones.get(key);
                    long prevAllow = prev == null ? 0L : prev.allowClipboardUntilMs;
                    long prevCount = prev == null ? 0L : prev.blockedClipCount;
                    String mode = prev == null ? ClonePrivacyPolicy.PROXY_NONE : prev.proxyMode;
                    String host = prev == null ? "" : prev.proxyHost;
                    int port = prev == null ? 0 : prev.proxyPort;
                    String user = prev == null ? "" : prev.proxyUser;
                    String pass = prev == null ? "" : prev.proxyPass;
                    boolean bypass = prev == null || prev.proxyBypassLan;
                    boolean albumIso = albumIsolationOpt != null ? albumIsolationOpt.booleanValue() : (prev != null && prev.albumIsolation);
                    long mediaCount = prev == null ? 0L : prev.blockedMediaCount;
                    ClonePrivacyPolicy.Record next = new ClonePrivacyPolicy.Record(
                            clipboardShield,
                            networkBlocked,
                            clipboardShield ? prevAllow : 0L,
                            prevCount,
                            nowMs,
                            mode,
                            host,
                            port,
                            user,
                            pass,
                            bypass,
                            albumIso,
                            mediaCount);
                    if (!ClonePrivacyPolicy.isActive(next)) {
                        loaded.state.clones.remove(key);
                    } else {
                        loaded.state.clones.put(key, next);
                    }
                    write(filesDir, loaded.state);
                    updateCacheLocked(storeFile(filesDir), loaded.state);
                    return getFromStateLocked(loaded.state, key);
                }
            }
        });
    }

    public static ClonePrivacyPolicy.Record setProxy(
            final File filesDir,
            String pkg,
            int userId,
            String proxyMode,
            String proxyHost,
            int proxyPort,
            String proxyUser,
            String proxyPass,
            final boolean bypassLan,
            final long nowMs) {
        final String key = ClonePrivacyPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) throw new IllegalArgumentException("pkg");
        final String normMode = ClonePrivacyPolicy.normalizeProxyMode(proxyMode);
        final String cleanHost;
        final int cleanPort;
        final String cleanUser;
        final String cleanPass;
        if (!ClonePrivacyPolicy.PROXY_NONE.equals(normMode)) {
            if (!ClonePrivacyPolicy.isValidProxyHost(proxyHost) || !ClonePrivacyPolicy.isValidProxyPort(proxyPort)) {
                throw new IllegalArgumentException("无效的代理地址或端口");
            }
            cleanHost = proxyHost.trim();
            cleanPort = proxyPort;
            cleanUser = proxyUser == null ? "" : proxyUser.trim();
            cleanPass = proxyPass == null ? "" : proxyPass;
        } else {
            cleanHost = "";
            cleanPort = 0;
            cleanUser = "";
            cleanPass = "";
        }
        return FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<ClonePrivacyPolicy.Record>() {
            @Override
            public ClonePrivacyPolicy.Record run() {
                synchronized (LOCK) {
                    Loaded loaded = load(filesDir);
                    if (!loaded.ok) throw new IllegalStateException("隐私围栏配置损坏，已停止写入");
                    ClonePrivacyPolicy.Record prev = loaded.state.clones.get(key);
                    boolean shield = prev != null && prev.clipboardShield;
                    boolean net = prev != null && prev.networkBlocked;
                    long allow = prev == null ? 0L : prev.allowClipboardUntilMs;
                    long count = prev == null ? 0L : prev.blockedClipCount;
                    boolean albumIso = prev != null && prev.albumIsolation;
                    long mediaCount = prev == null ? 0L : prev.blockedMediaCount;
                    ClonePrivacyPolicy.Record next = new ClonePrivacyPolicy.Record(
                            shield, net, allow, count, nowMs,
                            normMode, cleanHost, cleanPort, cleanUser, cleanPass, bypassLan, albumIso, mediaCount);
                    if (!ClonePrivacyPolicy.isActive(next)) {
                        loaded.state.clones.remove(key);
                    } else {
                        loaded.state.clones.put(key, next);
                    }
                    write(filesDir, loaded.state);
                    updateCacheLocked(storeFile(filesDir), loaded.state);
                    return getFromStateLocked(loaded.state, key);
                }
            }
        });
    }

    public static ClonePrivacyPolicy.Record grantClipboardWindow(
            final File filesDir,
            String pkg,
            int userId,
            long durationMs,
            final long nowMs) {
        final String key = ClonePrivacyPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) throw new IllegalArgumentException("pkg");
        final long until = Math.max(0L, nowMs) + Math.max(0L, durationMs);
        return FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<ClonePrivacyPolicy.Record>() {
            @Override
            public ClonePrivacyPolicy.Record run() {
                synchronized (LOCK) {
                    Loaded loaded = load(filesDir);
                    if (!loaded.ok) throw new IllegalStateException("隐私围栏配置损坏，已停止写入");
                    ClonePrivacyPolicy.Record prev = loaded.state.clones.get(key);
                    boolean shield = prev != null && prev.clipboardShield;
                    boolean net = prev != null && prev.networkBlocked;
                    long count = prev == null ? 0L : prev.blockedClipCount;
                    long effective = Math.max(prev == null ? 0L : prev.allowClipboardUntilMs, until);
                    ClonePrivacyPolicy.Record next = new ClonePrivacyPolicy.Record(
                            shield, net, effective, count, nowMs,
                            prev == null ? ClonePrivacyPolicy.PROXY_NONE : prev.proxyMode,
                            prev == null ? "" : prev.proxyHost,
                            prev == null ? 0 : prev.proxyPort,
                            prev == null ? "" : prev.proxyUser,
                            prev == null ? "" : prev.proxyPass,
                            prev == null || prev.proxyBypassLan,
                            prev != null && prev.albumIsolation,
                            prev == null ? 0L : prev.blockedMediaCount);
                    loaded.state.clones.put(key, next);
                    write(filesDir, loaded.state);
                    updateCacheLocked(storeFile(filesDir), loaded.state);
                    return getFromStateLocked(loaded.state, key);
                }
            }
        });
    }

    public static void grantGlobalClipboardWindow(final File filesDir, long durationMs, long nowMs) {
        if (filesDir == null) return;
        final long until = Math.max(0L, nowMs) + Math.max(0L, durationMs);
        FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<Void>() {
            @Override
            public Void run() {
                synchronized (LOCK) {
                    Loaded loaded = load(filesDir);
                    if (!loaded.ok) return null;
                    if (until > loaded.state.globalAllowClipUntilMs) {
                        loaded.state.globalAllowClipUntilMs = until;
                        write(filesDir, loaded.state);
                        updateCacheLocked(storeFile(filesDir), loaded.state);
                    }
                    return null;
                }
            }
        });
    }

    public static long incrementBlockedClip(final File filesDir, String pkg, int userId, final long nowMs) {
        final String key = ClonePrivacyPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return 0L;
        return FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<Long>() {
            @Override
            public Long run() {
                synchronized (LOCK) {
                    Loaded loaded = load(filesDir);
                    if (!loaded.ok) return 0L;
                    ClonePrivacyPolicy.Record prev = loaded.state.clones.get(key);
                    if (prev == null || !prev.clipboardShield) return 0L;
                    long count = prev.blockedClipCount + 1L;
                    ClonePrivacyPolicy.Record next = new ClonePrivacyPolicy.Record(
                            true, prev.networkBlocked, prev.allowClipboardUntilMs, count, nowMs,
                            prev.proxyMode, prev.proxyHost, prev.proxyPort, prev.proxyUser, prev.proxyPass,
                            prev.proxyBypassLan, prev.albumIsolation, prev.blockedMediaCount);
                    loaded.state.clones.put(key, next);
                    write(filesDir, loaded.state);
                    updateCacheLocked(storeFile(filesDir), loaded.state);
                    return count;
                }
            }
        });
    }

    public static long incrementBlockedMedia(final File filesDir, String pkg, int userId, final long nowMs) {
        final String key = ClonePrivacyPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return 0L;
        return FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<Long>() {
            @Override
            public Long run() {
                synchronized (LOCK) {
                    Loaded loaded = load(filesDir);
                    if (!loaded.ok) return 0L;
                    ClonePrivacyPolicy.Record prev = loaded.state.clones.get(key);
                    if (prev == null || !prev.albumIsolation) return 0L;
                    long mediaCount = prev.blockedMediaCount + 1L;
                    ClonePrivacyPolicy.Record next = new ClonePrivacyPolicy.Record(
                            prev.clipboardShield, prev.networkBlocked, prev.allowClipboardUntilMs,
                            prev.blockedClipCount, nowMs, prev.proxyMode, prev.proxyHost, prev.proxyPort,
                            prev.proxyUser, prev.proxyPass, prev.proxyBypassLan, true, mediaCount);
                    loaded.state.clones.put(key, next);
                    write(filesDir, loaded.state);
                    updateCacheLocked(storeFile(filesDir), loaded.state);
                    return mediaCount;
                }
            }
        });
    }

    public static void remove(final File filesDir, String pkg, int userId) {
        final String key = ClonePrivacyPolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return;
        FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<Void>() {
            @Override
            public Void run() {
                synchronized (LOCK) {
                    Loaded loaded = load(filesDir);
                    if (!loaded.ok || !loaded.state.clones.containsKey(key)) return null;
                    loaded.state.clones.remove(key);
                    write(filesDir, loaded.state);
                    updateCacheLocked(storeFile(filesDir), loaded.state);
                    return null;
                }
            }
        });
    }

    private static ClonePrivacyPolicy.Record getFromStateLocked(StoreState state, String key) {
        ClonePrivacyPolicy.Record rec = state.clones.get(key);
        long globalAllow = state.globalAllowClipUntilMs;
        if (rec == null) return new ClonePrivacyPolicy.Record(false, false, globalAllow, 0L, 0L);
        long effective = Math.max(rec.allowClipboardUntilMs, globalAllow);
        if (effective == rec.allowClipboardUntilMs) return rec;
        return new ClonePrivacyPolicy.Record(
                rec.clipboardShield, rec.networkBlocked, effective, rec.blockedClipCount, rec.updatedAtMs,
                rec.proxyMode, rec.proxyHost, rec.proxyPort, rec.proxyUser, rec.proxyPass, rec.proxyBypassLan,
                rec.albumIsolation, rec.blockedMediaCount);
    }

    private static StoreState readCached(File filesDir) {
        File file = storeFile(filesDir);
        synchronized (LOCK) {
            String path = file.getAbsolutePath();
            if (!file.isFile()) {
                CACHE.remove(path);
                return new StoreState(0L, Collections.<String, ClonePrivacyPolicy.Record>emptyMap());
            }
            String stamp = FileIoCompat.fileStamp(file);
            CacheEntry cached = CACHE.get(path);
            if (cached != null && stamp.equals(cached.stamp)) {
                return cached.state;
            }
            Loaded loaded = load(filesDir);
            if (!loaded.ok) {
                return new StoreState(0L, Collections.<String, ClonePrivacyPolicy.Record>emptyMap());
            }
            CACHE.put(path, new CacheEntry(FileIoCompat.fileStamp(file), loaded.state));
            return loaded.state;
        }
    }

    private static void updateCacheLocked(File file, StoreState state) {
        CACHE.put(
                file.getAbsolutePath(),
                new CacheEntry(
                        FileIoCompat.fileStamp(file),
                        new StoreState(state.globalAllowClipUntilMs, new LinkedHashMap<String, ClonePrivacyPolicy.Record>(state.clones))));
    }

    private static final class Loaded {
        final boolean ok;
        final StoreState state;

        Loaded(boolean ok, StoreState state) {
            this.ok = ok;
            this.state = state;
        }
    }

    private static Loaded load(File filesDir) {
        File f = storeFile(filesDir);
        if (!f.isFile()) {
            return new Loaded(true, new StoreState(0L, new LinkedHashMap<String, ClonePrivacyPolicy.Record>()));
        }
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) {
                return new Loaded(true, new StoreState(0L, new LinkedHashMap<String, ClonePrivacyPolicy.Record>()));
            }
            return new Loaded(true, parseState(text));
        } catch (Throwable t) {
            return new Loaded(false, new StoreState(0L, new LinkedHashMap<String, ClonePrivacyPolicy.Record>()));
        }
    }

    private static void write(File filesDir, StoreState state) {
        if (filesDir == null) throw new IllegalArgumentException("dir");
        File dest = storeFile(filesDir);
        byte[] bytes = toJsonState(state).getBytes(StandardCharsets.UTF_8);
        try {
            FileIoCompat.writeAtomic(dest, bytes);
        } catch (IOException e) {
            throw new IllegalStateException("写入隐私配置失败", e);
        }
    }

    private static String toJsonState(StoreState state) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":1,\"");
        sb.append(KEY_GLOBAL_ALLOW_UNTIL).append("\":").append(state.globalAllowClipUntilMs);
        sb.append(",\"clones\":{");
        boolean first = true;
        for (Map.Entry<String, ClonePrivacyPolicy.Record> e : state.clones.entrySet()) {
            if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null) continue;
            ClonePrivacyPolicy.Record r = e.getValue();
            if (!first) sb.append(',');
            first = false;
            sb.append(quote(e.getKey())).append(":{");
            sb.append("\"clipboardShield\":").append(r.clipboardShield ? "true" : "false");
            sb.append(",\"networkBlocked\":").append(r.networkBlocked ? "true" : "false");
            sb.append(",\"allowClipUntil\":").append(r.allowClipboardUntilMs);
            sb.append(",\"blockedClipCount\":").append(r.blockedClipCount);
            if (r.albumIsolation) sb.append(",\"albumIsolation\":true");
            if (r.blockedMediaCount > 0L) sb.append(",\"blockedMediaCount\":").append(r.blockedMediaCount);
            sb.append(",\"updatedAt\":").append(r.updatedAtMs);
            if (!ClonePrivacyPolicy.PROXY_NONE.equals(r.proxyMode)) {
                sb.append(",\"proxyMode\":").append(quote(r.proxyMode));
                sb.append(",\"proxyHost\":").append(quote(r.proxyHost));
                sb.append(",\"proxyPort\":").append(r.proxyPort);
                if (!r.proxyUser.isEmpty()) sb.append(",\"proxyUser\":").append(quote(r.proxyUser));
                if (!r.proxyPass.isEmpty()) sb.append(",\"proxyPass\":").append(quote(r.proxyPass));
                sb.append(",\"proxyBypassLan\":").append(r.proxyBypassLan ? "true" : "false");
            } else if (!r.proxyBypassLan) {
                sb.append(",\"proxyBypassLan\":false");
            }
            sb.append('}');
        }
        sb.append("}}");
        return sb.toString();
    }

    private static StoreState parseState(String json) {
        Json p = new Json(json.trim());
        p.expect('{');
        long globalAllow = 0L;
        Map<String, ClonePrivacyPolicy.Record> clones = new LinkedHashMap<String, ClonePrivacyPolicy.Record>();
        boolean sawClones = false;
        while (true) {
            if (p.peek('}')) {
                p.expect('}');
                break;
            }
            String key = p.string();
            p.expect(':');
            if (KEY_GLOBAL_ALLOW_UNTIL.equals(key)) {
                globalAllow = Math.max(0L, p.longVal());
            } else if ("clones".equals(key)) {
                sawClones = true;
                clones = p.clones();
            } else {
                p.skip();
            }
            if (p.peek(',')) {
                p.expect(',');
                continue;
            }
            p.expect('}');
            break;
        }
        if (!sawClones && json.contains("\"clones\"")) {
            throw new IllegalArgumentException("clones");
        }
        return new StoreState(globalAllow, clones);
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

    private static final class Json {
        final String s;
        int i;

        Json(String s) {
            this.s = s;
        }

        void skipWs() {
            while (i < s.length() && s.charAt(i) <= ' ') i++;
        }

        boolean peek(char c) {
            skipWs();
            return i < s.length() && s.charAt(i) == c;
        }

        void expect(char c) {
            skipWs();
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
                    else if (n == 'r') sb.append('\r');
                    else if (n == 't') sb.append('\t');
                    else sb.append(n);
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("string");
        }

        long longVal() {
            skipWs();
            int start = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            if (i == start) throw new IllegalArgumentException("num");
            return Long.parseLong(s.substring(start, i));
        }

        boolean boolVal() {
            skipWs();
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

        void skip() {
            skipWs();
            if (i >= s.length()) throw new IllegalArgumentException("eof");
            char c = s.charAt(i);
            if (c == '"') string();
            else if (c == '{') skipObject();
            else if (c == '[') skipArray();
            else if (c == 't' || c == 'f') boolVal();
            else if (s.startsWith("null", i)) i += 4;
            else skipNumber();
        }

        void skipNumber() {
            skipWs();
            int start = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.' || s.charAt(i) == 'e' || s.charAt(i) == 'E' || s.charAt(i) == '+' || s.charAt(i) == '-')) {
                i++;
            }
            if (i == start) throw new IllegalArgumentException("num");
        }

        void skipObject() {
            expect('{');
            while (true) {
                if (peek('}')) {
                    expect('}');
                    return;
                }
                string();
                expect(':');
                skip();
                if (peek(',')) {
                    expect(',');
                    continue;
                }
                expect('}');
                return;
            }
        }

        void skipArray() {
            expect('[');
            while (true) {
                if (peek(']')) {
                    expect(']');
                    return;
                }
                skip();
                if (peek(',')) {
                    expect(',');
                    continue;
                }
                expect(']');
                return;
            }
        }

        Map<String, ClonePrivacyPolicy.Record> clones() {
            expect('{');
            Map<String, ClonePrivacyPolicy.Record> out = new LinkedHashMap<String, ClonePrivacyPolicy.Record>();
            while (true) {
                if (peek('}')) {
                    expect('}');
                    return out;
                }
                String key = string();
                expect(':');
                out.put(key, record());
                if (peek(',')) {
                    expect(',');
                    continue;
                }
                expect('}');
                return out;
            }
        }

        ClonePrivacyPolicy.Record record() {
            expect('{');
            boolean shield = false;
            boolean net = false;
            long allow = 0L;
            long count = 0L;
            long updated = 0L;
            String pMode = ClonePrivacyPolicy.PROXY_NONE;
            String pHost = "";
            int pPort = 0;
            String pUser = "";
            String pPass = "";
            boolean bypass = true;
            boolean albumIso = false;
            long mediaCount = 0L;
            while (true) {
                if (peek('}')) {
                    expect('}');
                    return new ClonePrivacyPolicy.Record(
                            shield, net, allow, count, updated, pMode, pHost, pPort, pUser, pPass, bypass, albumIso, mediaCount);
                }
                String k = string();
                expect(':');
                if ("clipboardShield".equals(k)) shield = boolVal();
                else if ("networkBlocked".equals(k)) net = boolVal();
                else if ("allowClipUntil".equals(k)) allow = Math.max(0L, longVal());
                else if ("blockedClipCount".equals(k)) count = Math.max(0L, longVal());
                else if ("albumIsolation".equals(k)) albumIso = boolVal();
                else if ("blockedMediaCount".equals(k)) mediaCount = Math.max(0L, longVal());
                else if ("updatedAt".equals(k)) updated = Math.max(0L, longVal());
                else if ("proxyMode".equals(k)) pMode = string();
                else if ("proxyHost".equals(k)) pHost = string();
                else if ("proxyPort".equals(k)) pPort = (int) Math.max(0L, Math.min(65535L, longVal()));
                else if ("proxyUser".equals(k)) pUser = string();
                else if ("proxyPass".equals(k)) pPass = string();
                else if ("proxyBypassLan".equals(k)) bypass = boolVal();
                else skip();
                if (peek(',')) {
                    expect(',');
                    continue;
                }
                expect('}');
                return new ClonePrivacyPolicy.Record(
                        shield, net, allow, count, updated, pMode, pHost, pPort, pUser, pPass, bypass, albumIso, mediaCount);
            }
        }
    }
}
