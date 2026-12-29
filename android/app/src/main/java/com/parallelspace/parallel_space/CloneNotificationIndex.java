package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 每个分身已经投出去的系统通知 (tag, id)。取消和全部取消只看自己的记录。
 * 文件原子替换；解析失败时不覆盖。
 */
public final class CloneNotificationIndex {
    public static final String FILE_NAME = "clone_notification_index.json";
    private static final Object LOCK = new Object();

    private CloneNotificationIndex() {}

    public static final class Posted {
        public final String tag;
        public final int id;

        public Posted(String tag, int id) {
            this.tag = tag == null ? "" : tag;
            this.id = id;
        }
    }

    public static List<Posted> list(Map<String, List<Posted>> all, String key) {
        if (all == null || key == null) return Collections.emptyList();
        List<Posted> v = all.get(key);
        if (v == null) return Collections.emptyList();
        return Collections.unmodifiableList(new ArrayList<Posted>(v));
    }

    /** 同一 tag 只留一条，后写入的 id 覆盖旧的（通知更新）。 */
    public static void add(Map<String, List<Posted>> all, String key, String tag, int id) {
        if (all == null || key == null || key.isEmpty()) return;
        List<Posted> cur = all.get(key);
        if (cur == null) {
            cur = new ArrayList<Posted>();
            all.put(key, cur);
        }
        String t = tag == null ? "" : tag;
        for (int i = 0; i < cur.size(); i++) {
            if (t.equals(cur.get(i).tag)) {
                cur.set(i, new Posted(t, id));
                return;
            }
        }
        cur.add(new Posted(t, id));
    }

    public static void remove(Map<String, List<Posted>> all, String key, String tag) {
        if (all == null || key == null) return;
        List<Posted> cur = all.get(key);
        if (cur == null) return;
        String t = tag == null ? "" : tag;
        for (int i = cur.size() - 1; i >= 0; i--) {
            if (t.equals(cur.get(i).tag)) cur.remove(i);
        }
        if (cur.isEmpty()) all.remove(key);
    }

    public static List<Posted> clear(Map<String, List<Posted>> all, String key) {
        if (all == null || key == null) return Collections.emptyList();
        List<Posted> cur = all.remove(key);
        if (cur == null) return Collections.emptyList();
        return cur;
    }

    public static String toJson(Map<String, List<Posted>> all) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":1,\"clones\":{");
        boolean firstKey = true;
        if (all != null) {
            for (Map.Entry<String, List<Posted>> e : all.entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getValue().isEmpty()) continue;
                if (!firstKey) sb.append(',');
                firstKey = false;
                sb.append(quote(e.getKey())).append(":[");
                boolean first = true;
                for (Posted p : e.getValue()) {
                    if (!first) sb.append(',');
                    first = false;
                    sb.append("{\"tag\":").append(quote(p.tag)).append(",\"id\":").append(p.id).append('}');
                }
                sb.append(']');
            }
        }
        sb.append("}}");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, List<Posted>> parse(String json) {
        if (json == null) throw new IllegalArgumentException("empty");
        Object parsed = CloneSandboxMcpPolicy.parseJson(json);
        if (!(parsed instanceof Map)) throw new IllegalArgumentException("root");
        Map<String, Object> root = (Map<String, Object>) parsed;
        Object clonesObj = root.get("clones");
        Map<String, List<Posted>> out = new LinkedHashMap<String, List<Posted>>();
        if (clonesObj == null) return out;
        if (!(clonesObj instanceof Map)) throw new IllegalArgumentException("clones");
        Map<String, Object> clonesMap = (Map<String, Object>) clonesObj;
        for (Map.Entry<String, Object> e : clonesMap.entrySet()) {
            String key = e.getKey();
            if (key == null) continue;
            if (!(e.getValue() instanceof List)) throw new IllegalArgumentException("array");
            List<Object> arr = (List<Object>) e.getValue();
            List<Posted> list = new ArrayList<Posted>(arr.size());
            for (Object item : arr) {
                if (!(item instanceof Map)) throw new IllegalArgumentException("item");
                Map<String, Object> m = (Map<String, Object>) item;
                Object tagObj = m.get("tag");
                Object idObj = m.get("id");
                if (!(idObj instanceof Number)) throw new IllegalArgumentException("id");
                String tag = tagObj instanceof String ? (String) tagObj : "";
                int id = ((Number) idObj).intValue();
                list.add(new Posted(tag, id));
            }
            if (!list.isEmpty()) out.put(key, list);
        }
        return out;
    }

    public static void remember(File filesDir, String pkg, int userId, String systemTag, int systemId) {
        mutate(filesDir, CloneNotificationPolicy.key(pkg, userId), systemTag, systemId, true);
    }

    public static void forget(File filesDir, String pkg, int userId, String systemTag) {
        mutate(filesDir, CloneNotificationPolicy.key(pkg, userId), systemTag, 0, false);
    }

    public static List<Posted> peek(final File filesDir, final String pkg, final int userId) {
        if (filesDir == null) return Collections.emptyList();
        return FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<List<Posted>>() {
            @Override
            public List<Posted> run() {
                synchronized (LOCK) {
                    Loaded loaded = read(filesDir);
                    if (!loaded.ok) return Collections.emptyList();
                    return list(loaded.all, keyOf(pkg, userId));
                }
            }
        });
    }

    /** 取出并清空这个分身的记录。其他分身的记录还在。 */
    public static List<Posted> take(final File filesDir, final String pkg, final int userId) {
        if (filesDir == null) return Collections.emptyList();
        return FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<List<Posted>>() {
            @Override
            public List<Posted> run() {
                synchronized (LOCK) {
                    Loaded loaded = read(filesDir);
                    if (!loaded.ok) return Collections.emptyList();
                    String key = CloneNotificationPolicy.key(pkg, userId);
                    List<Posted> taken = clear(loaded.all, key);
                    write(filesDir, loaded.all);
                    return taken;
                }
            }
        });
    }

    private static String keyOf(String pkg, int userId) {
        return CloneNotificationPolicy.key(pkg, userId);
    }

    private static File lockFile(File filesDir) {
        return filesDir == null ? null : new File(filesDir, FILE_NAME + ".lock");
    }

    private static void mutate(final File filesDir, final String key, final String tag, final int id, final boolean add) {
        if (filesDir == null || key == null || key.startsWith("#")) return;
        FileIoCompat.withFileLock(lockFile(filesDir), new FileIoCompat.LockAction<Void>() {
            @Override
            public Void run() {
                synchronized (LOCK) {
                    Loaded loaded = read(filesDir);
                    if (!loaded.ok) return null;
                    if (add) add(loaded.all, key, tag, id);
                    else remove(loaded.all, key, tag);
                    write(filesDir, loaded.all);
                    return null;
                }
            }
        });
    }

    private static final class Loaded {
        final boolean ok;
        final Map<String, List<Posted>> all;

        Loaded(boolean ok, Map<String, List<Posted>> all) {
            this.ok = ok;
            this.all = all;
        }
    }

    private static Loaded read(File filesDir) {
        File f = new File(filesDir, FILE_NAME);
        if (!f.isFile()) return new Loaded(true, new LinkedHashMap<String, List<Posted>>());
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return new Loaded(true, new LinkedHashMap<String, List<Posted>>());
            return new Loaded(true, parse(text));
        } catch (Throwable ignored) {
            return new Loaded(false, new LinkedHashMap<String, List<Posted>>());
        }
    }

    private static void write(File filesDir, Map<String, List<Posted>> all) {
        File dest = new File(filesDir, FILE_NAME);
        try {
            FileIoCompat.writeAtomic(dest, toJson(all).getBytes(StandardCharsets.UTF_8));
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
}
