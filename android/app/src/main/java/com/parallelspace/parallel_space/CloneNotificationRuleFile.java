package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code files/clone_notif_rules.json} 与 {@code files/clone_notif_history.json} 原子持久化（纯 Java）。
 */
public final class CloneNotificationRuleFile {
    public static final String RULES_FILE = "clone_notif_rules.json";
    public static final String HISTORY_FILE = "clone_notif_history.json";
    private static final String RULES_LOCK_FILE = "clone_notif_rules.lock";
    private static final String HISTORY_LOCK_FILE = "clone_notif_history.lock";

    private static final Object RULE_LOCK = new Object();
    private static final Object HISTORY_LOCK = new Object();
    private static final Map<String, RuleCacheEntry> RULE_CACHE = new HashMap<String, RuleCacheEntry>();

    private static final class RuleCacheEntry {
        final String stamp;
        final Map<String, CloneNotificationRulePolicy.Rule> rules;

        RuleCacheEntry(String stamp, Map<String, CloneNotificationRulePolicy.Rule> rules) {
            this.stamp = stamp;
            this.rules = rules;
        }
    }

    private CloneNotificationRuleFile() {}

    public static File rulesFile(File filesDir) {
        return new File(filesDir, RULES_FILE);
    }

    public static File historyFile(File filesDir) {
        return new File(filesDir, HISTORY_FILE);
    }

    private static File rulesLockFile(File filesDir) {
        return filesDir == null ? null : new File(filesDir, RULES_LOCK_FILE);
    }

    private static File historyLockFile(File filesDir) {
        return filesDir == null ? null : new File(filesDir, HISTORY_LOCK_FILE);
    }

    public static CloneNotificationRulePolicy.Rule getRule(File filesDir, String pkg, int userId) {
        String key = CloneNotificationRulePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return CloneNotificationRulePolicy.Rule.defaults();
        CloneNotificationRulePolicy.Rule r = readCachedRules(filesDir).get(key);
        return r == null ? CloneNotificationRulePolicy.Rule.defaults() : r;
    }

    public static Map<String, CloneNotificationRulePolicy.Rule> listAllRules(File filesDir) {
        if (filesDir == null) return Collections.emptyMap();
        return Collections.unmodifiableMap(new LinkedHashMap<String, CloneNotificationRulePolicy.Rule>(readCachedRules(filesDir)));
    }

    public static CloneNotificationRulePolicy.Rule setRule(
            final File filesDir,
            String pkg,
            int userId,
            final boolean mute,
            final boolean redact,
            final boolean recordHistory,
            final long nowMs) {
        final String key = CloneNotificationRulePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty()) throw new IllegalArgumentException("pkg");
        return FileIoCompat.withFileLock(rulesLockFile(filesDir), new FileIoCompat.LockAction<CloneNotificationRulePolicy.Rule>() {
            @Override
            public CloneNotificationRulePolicy.Rule run() {
                synchronized (RULE_LOCK) {
                    LoadedRules loaded = loadRules(filesDir);
                    if (!loaded.ok) throw new IllegalStateException("通知规则损坏，已停止写入");
                    CloneNotificationRulePolicy.Rule prev = loaded.rules.get(key);
                    long prevCount = prev == null ? 0L : prev.mutedCount;
                    long count = (mute || redact || recordHistory) ? prevCount : 0L;
                    CloneNotificationRulePolicy.Rule next =
                            new CloneNotificationRulePolicy.Rule(mute, redact, recordHistory, count, nowMs);
                    if (!CloneNotificationRulePolicy.isActive(next)) {
                        loaded.rules.remove(key);
                    } else {
                        loaded.rules.put(key, next);
                    }
                    writeRules(filesDir, loaded.rules);
                    updateRuleCacheLocked(rulesFile(filesDir), loaded.rules);
                    return next;
                }
            }
        });
    }

    public static long incrementMutedCount(final File filesDir, String pkg, int userId, final long nowMs) {
        final String key = CloneNotificationRulePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return 0L;
        return FileIoCompat.withFileLock(rulesLockFile(filesDir), new FileIoCompat.LockAction<Long>() {
            @Override
            public Long run() {
                synchronized (RULE_LOCK) {
                    LoadedRules loaded = loadRules(filesDir);
                    if (!loaded.ok) return 0L;
                    CloneNotificationRulePolicy.Rule prev = loaded.rules.get(key);
                    if (prev == null || !prev.mute) return 0L;
                    long count = prev.mutedCount + 1L;
                    loaded.rules.put(
                            key,
                            new CloneNotificationRulePolicy.Rule(prev.mute, prev.redact, prev.recordHistory, count, nowMs));
                    writeRules(filesDir, loaded.rules);
                    updateRuleCacheLocked(rulesFile(filesDir), loaded.rules);
                    return count;
                }
            }
        });
    }

    public static void removeRule(final File filesDir, String pkg, int userId) {
        final String key = CloneNotificationRulePolicy.normalizeKey(pkg, userId);
        if (key.isEmpty() || filesDir == null) return;
        FileIoCompat.withFileLock(rulesLockFile(filesDir), new FileIoCompat.LockAction<Void>() {
            @Override
            public Void run() {
                synchronized (RULE_LOCK) {
                    LoadedRules loaded = loadRules(filesDir);
                    if (!loaded.ok || !loaded.rules.containsKey(key)) return null;
                    loaded.rules.remove(key);
                    writeRules(filesDir, loaded.rules);
                    updateRuleCacheLocked(rulesFile(filesDir), loaded.rules);
                    return null;
                }
            }
        });
    }

    public static void appendHistory(final File filesDir, final CloneNotificationRulePolicy.HistoryItem item) {
        if (filesDir == null || item == null || item.pkg.isEmpty()) return;
        if (!CloneNotificationRulePolicy.shouldRecord(item.title, item.text)) return;
        FileIoCompat.withFileLock(historyLockFile(filesDir), new FileIoCompat.LockAction<Void>() {
            @Override
            public Void run() {
                synchronized (HISTORY_LOCK) {
                    List<CloneNotificationRulePolicy.HistoryItem> items = loadHistory(filesDir);
                    if (!items.isEmpty() && CloneNotificationRulePolicy.isDuplicate(items.get(0), item)) {
                        return null;
                    }
                    List<CloneNotificationRulePolicy.HistoryItem> updated =
                            new ArrayList<CloneNotificationRulePolicy.HistoryItem>(items.size() + 1);
                    updated.add(item);
                    for (int i = 0; i < items.size() && updated.size() < CloneNotificationRulePolicy.MAX_HISTORY_ITEMS; i++) {
                        updated.add(items.get(i));
                    }
                    writeHistory(filesDir, updated);
                    return null;
                }
            }
        });
    }

    public static List<CloneNotificationRulePolicy.HistoryItem> listHistory(
            final File filesDir,
            String pkgFilter,
            final int userIdFilter,
            int limit) {
        if (filesDir == null) return Collections.emptyList();
        final String pkg = pkgFilter == null ? "" : pkgFilter.trim();
        final int cap = limit <= 0 ? CloneNotificationRulePolicy.MAX_HISTORY_ITEMS
                : Math.min(limit, CloneNotificationRulePolicy.MAX_HISTORY_ITEMS);
        return FileIoCompat.withFileLock(historyLockFile(filesDir), new FileIoCompat.LockAction<List<CloneNotificationRulePolicy.HistoryItem>>() {
            @Override
            public List<CloneNotificationRulePolicy.HistoryItem> run() {
                synchronized (HISTORY_LOCK) {
                    List<CloneNotificationRulePolicy.HistoryItem> items = loadHistory(filesDir);
                    List<CloneNotificationRulePolicy.HistoryItem> out = new ArrayList<CloneNotificationRulePolicy.HistoryItem>();
                    for (CloneNotificationRulePolicy.HistoryItem h : items) {
                        if (!pkg.isEmpty() && !pkg.equals(h.pkg)) continue;
                        if (userIdFilter >= 0 && h.userId != userIdFilter) continue;
                        out.add(h);
                        if (out.size() >= cap) break;
                    }
                    return out;
                }
            }
        });
    }

    public static void clearHistory(final File filesDir, String pkgFilter, final int userIdFilter) {
        if (filesDir == null) return;
        final String pkg = pkgFilter == null ? "" : pkgFilter.trim();
        FileIoCompat.withFileLock(historyLockFile(filesDir), new FileIoCompat.LockAction<Void>() {
            @Override
            public Void run() {
                synchronized (HISTORY_LOCK) {
                    if (pkg.isEmpty() && userIdFilter < 0) {
                        writeHistory(filesDir, Collections.<CloneNotificationRulePolicy.HistoryItem>emptyList());
                        return null;
                    }
                    List<CloneNotificationRulePolicy.HistoryItem> items = loadHistory(filesDir);
                    List<CloneNotificationRulePolicy.HistoryItem> kept = new ArrayList<CloneNotificationRulePolicy.HistoryItem>();
                    for (CloneNotificationRulePolicy.HistoryItem h : items) {
                        boolean matchPkg = pkg.isEmpty() || pkg.equals(h.pkg);
                        boolean matchUser = userIdFilter < 0 || h.userId == userIdFilter;
                        if (matchPkg && matchUser) continue;
                        kept.add(h);
                    }
                    writeHistory(filesDir, kept);
                    return null;
                }
            }
        });
    }

    private static Map<String, CloneNotificationRulePolicy.Rule> readCachedRules(File filesDir) {
        File file = rulesFile(filesDir);
        synchronized (RULE_LOCK) {
            String path = file.getAbsolutePath();
            if (!file.isFile()) {
                RULE_CACHE.remove(path);
                return Collections.emptyMap();
            }
            String stamp = FileIoCompat.fileStamp(file);
            RuleCacheEntry cached = RULE_CACHE.get(path);
            if (cached != null && stamp.equals(cached.stamp)) {
                return cached.rules;
            }
            LoadedRules loaded = loadRules(filesDir);
            if (!loaded.ok) return Collections.emptyMap();
            RULE_CACHE.put(path, new RuleCacheEntry(FileIoCompat.fileStamp(file), loaded.rules));
            return loaded.rules;
        }
    }

    private static void updateRuleCacheLocked(File file, Map<String, CloneNotificationRulePolicy.Rule> map) {
        RULE_CACHE.put(
                file.getAbsolutePath(),
                new RuleCacheEntry(
                        FileIoCompat.fileStamp(file),
                        new LinkedHashMap<String, CloneNotificationRulePolicy.Rule>(map)));
    }

    private static final class LoadedRules {
        final boolean ok;
        final Map<String, CloneNotificationRulePolicy.Rule> rules;

        LoadedRules(boolean ok, Map<String, CloneNotificationRulePolicy.Rule> rules) {
            this.ok = ok;
            this.rules = rules;
        }
    }

    @SuppressWarnings("unchecked")
    private static LoadedRules loadRules(File filesDir) {
        File f = rulesFile(filesDir);
        if (!f.isFile()) {
            return new LoadedRules(true, new LinkedHashMap<String, CloneNotificationRulePolicy.Rule>());
        }
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) {
                return new LoadedRules(true, new LinkedHashMap<String, CloneNotificationRulePolicy.Rule>());
            }
            Object parsed = CloneSandboxMcpPolicy.parseJson(text);
            if (!(parsed instanceof Map)) {
                return new LoadedRules(false, new LinkedHashMap<String, CloneNotificationRulePolicy.Rule>());
            }
            Map<String, Object> root = (Map<String, Object>) parsed;
            Object clonesObj = root.get("clones");
            Map<String, CloneNotificationRulePolicy.Rule> out =
                    new LinkedHashMap<String, CloneNotificationRulePolicy.Rule>();
            if (clonesObj instanceof Map) {
                Map<String, Object> map = (Map<String, Object>) clonesObj;
                for (Map.Entry<String, Object> e : map.entrySet()) {
                    if (!(e.getValue() instanceof Map)) continue;
                    Map<String, Object> item = (Map<String, Object>) e.getValue();
                    boolean mute = item.get("mute") == Boolean.TRUE;
                    boolean redact = item.get("redact") == Boolean.TRUE;
                    boolean rec = item.get("recordHistory") == Boolean.TRUE;
                    long cnt = item.get("mutedCount") instanceof Number
                            ? ((Number) item.get("mutedCount")).longValue()
                            : 0L;
                    long upd = item.get("updatedAt") instanceof Number
                            ? ((Number) item.get("updatedAt")).longValue()
                            : 0L;
                    CloneNotificationRulePolicy.Rule r =
                            new CloneNotificationRulePolicy.Rule(mute, redact, rec, cnt, upd);
                    if (CloneNotificationRulePolicy.isActive(r)) {
                        out.put(e.getKey(), r);
                    }
                }
            }
            return new LoadedRules(true, out);
        } catch (Throwable t) {
            return new LoadedRules(false, new LinkedHashMap<String, CloneNotificationRulePolicy.Rule>());
        }
    }

    private static void writeRules(File filesDir, Map<String, CloneNotificationRulePolicy.Rule> rules) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":1,\"clones\":{");
        boolean first = true;
        for (Map.Entry<String, CloneNotificationRulePolicy.Rule> e : rules.entrySet()) {
            CloneNotificationRulePolicy.Rule r = e.getValue();
            if (e.getKey() == null || e.getKey().isEmpty() || r == null) continue;
            if (!first) sb.append(',');
            first = false;
            sb.append(CloneSandboxMcpPolicy.quote(e.getKey())).append(":{")
                    .append("\"mute\":").append(r.mute ? "true" : "false")
                    .append(",\"redact\":").append(r.redact ? "true" : "false")
                    .append(",\"recordHistory\":").append(r.recordHistory ? "true" : "false")
                    .append(",\"mutedCount\":").append(r.mutedCount)
                    .append(",\"updatedAt\":").append(r.updatedAtMs)
                    .append('}');
        }
        sb.append("}}");
        atomicWrite(filesDir, rulesFile(filesDir), sb.toString());
    }

    @SuppressWarnings("unchecked")
    private static List<CloneNotificationRulePolicy.HistoryItem> loadHistory(File filesDir) {
        File f = historyFile(filesDir);
        if (!f.isFile()) return Collections.emptyList();
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return Collections.emptyList();
            Object parsed = CloneSandboxMcpPolicy.parseJson(text);
            if (!(parsed instanceof Map)) return Collections.emptyList();
            Object rawItems = ((Map<String, Object>) parsed).get("items");
            if (!(rawItems instanceof List)) return Collections.emptyList();
            List<CloneNotificationRulePolicy.HistoryItem> out =
                    new ArrayList<CloneNotificationRulePolicy.HistoryItem>();
            for (Object entry : (List<Object>) rawItems) {
                if (!(entry instanceof Map)) continue;
                Map<String, Object> m = (Map<String, Object>) entry;
                long ts = m.get("ts") instanceof Number ? ((Number) m.get("ts")).longValue() : 0L;
                String pkg = m.get("pkg") instanceof String ? (String) m.get("pkg") : "";
                int uid = m.get("userId") instanceof Number ? ((Number) m.get("userId")).intValue() : 0;
                String cname = m.get("cloneName") instanceof String ? (String) m.get("cloneName") : "";
                String title = m.get("title") instanceof String ? (String) m.get("title") : "";
                String txt = m.get("text") instanceof String ? (String) m.get("text") : "";
                boolean muted = m.get("muted") == Boolean.TRUE;
                boolean redacted = m.get("redacted") == Boolean.TRUE;
                if (!pkg.isEmpty()) {
                    out.add(new CloneNotificationRulePolicy.HistoryItem(
                            ts, pkg, uid, cname, title, txt, muted, redacted));
                }
            }
            return out;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    private static void writeHistory(File filesDir, List<CloneNotificationRulePolicy.HistoryItem> items) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":1,\"items\":[");
        for (int i = 0; i < items.size(); i++) {
            CloneNotificationRulePolicy.HistoryItem h = items.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"ts\":").append(h.tsMs)
                    .append(",\"pkg\":").append(CloneSandboxMcpPolicy.quote(h.pkg))
                    .append(",\"userId\":").append(h.userId)
                    .append(",\"cloneName\":").append(CloneSandboxMcpPolicy.quote(h.cloneName))
                    .append(",\"title\":").append(CloneSandboxMcpPolicy.quote(h.title))
                    .append(",\"text\":").append(CloneSandboxMcpPolicy.quote(h.text))
                    .append(",\"muted\":").append(h.muted ? "true" : "false")
                    .append(",\"redacted\":").append(h.redacted ? "true" : "false")
                    .append('}');
        }
        sb.append("]}");
        atomicWrite(filesDir, historyFile(filesDir), sb.toString());
    }

    private static void atomicWrite(File filesDir, File dest, String content) {
        if (filesDir == null) throw new IllegalArgumentException("dir");
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try {
            FileIoCompat.writeAtomic(dest, bytes);
        } catch (IOException e) {
            throw new IllegalStateException("写入失败", e);
        }
    }
}
