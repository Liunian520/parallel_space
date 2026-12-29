package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code files/clone_auto_macro_stats.json} 的原子读写统计与每日一次去重存储（纯 Java，不依赖 Android SDK）。
 */
public final class CloneAutoMacroStatsFile {
    public static final String FILE_NAME = "clone_auto_macro_stats.json";
    public static final int MAX_DAY_ENTRIES = 128;
    private static final Object LOCK = new Object();

    public static final class Stats {
        public final long splashSkipped;
        public final long popupsDismissed;
        public final long autoLogins;
        public final long totpFilled;
        public final long customClicked;
        public final long hongguoAdsSkipped;
        public final long lastHitAtMs;
        public final Map<String, String> customDoneDayByUid;

        public Stats(
                long splashSkipped,
                long popupsDismissed,
                long autoLogins,
                long totpFilled,
                long customClicked,
                long lastHitAtMs,
                Map<String, String> customDoneDayByUid) {
            this(splashSkipped, popupsDismissed, autoLogins, totpFilled, customClicked, 0L, lastHitAtMs, customDoneDayByUid);
        }

        public Stats(
                long splashSkipped,
                long popupsDismissed,
                long autoLogins,
                long totpFilled,
                long customClicked,
                long hongguoAdsSkipped,
                long lastHitAtMs,
                Map<String, String> customDoneDayByUid) {
            this.splashSkipped = Math.max(0L, splashSkipped);
            this.popupsDismissed = Math.max(0L, popupsDismissed);
            this.autoLogins = Math.max(0L, autoLogins);
            this.totpFilled = Math.max(0L, totpFilled);
            this.customClicked = Math.max(0L, customClicked);
            this.hongguoAdsSkipped = Math.max(0L, hongguoAdsSkipped);
            this.lastHitAtMs = Math.max(0L, lastHitAtMs);
            if (customDoneDayByUid == null || customDoneDayByUid.isEmpty()) {
                this.customDoneDayByUid = Collections.emptyMap();
            } else {
                this.customDoneDayByUid = Collections.unmodifiableMap(
                        new LinkedHashMap<String, String>(customDoneDayByUid));
            }
        }

        public static Stats empty() {
            return new Stats(0L, 0L, 0L, 0L, 0L, 0L, 0L, Collections.<String, String>emptyMap());
        }

        public long totalHits() {
            return splashSkipped + popupsDismissed + autoLogins + totpFilled + customClicked + hongguoAdsSkipped;
        }
    }

    private CloneAutoMacroStatsFile() {}

    public static File storeFile(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    public static Stats get(File filesDir) {
        if (filesDir == null) return Stats.empty();
        synchronized (LOCK) {
            return readUnlocked(filesDir);
        }
    }

    public static Stats recordHit(File filesDir, String kind, long nowMs) {
        if (filesDir == null) return Stats.empty();
        synchronized (LOCK) {
            Stats cur = readUnlocked(filesDir);
            long ts = Math.max(cur.lastHitAtMs, Math.max(0L, nowMs));
            long splash = cur.splashSkipped;
            long popups = cur.popupsDismissed;
            long logins = cur.autoLogins;
            long totp = cur.totpFilled;
            long custom = cur.customClicked;
            long hongguo = cur.hongguoAdsSkipped;
            if ("splash".equals(kind)) splash++;
            else if ("popup".equals(kind)) popups++;
            else if ("login".equals(kind)) logins++;
            else if ("totp".equals(kind)) totp++;
            else if ("custom".equals(kind)) custom++;
            else if ("hongguo_ad".equals(kind)) hongguo++;
            Stats next = new Stats(splash, popups, logins, totp, custom, hongguo, ts, cur.customDoneDayByUid);
            writeUnlocked(filesDir, next);
            return next;
        }
    }

    public static boolean hasCustomClickedOnDay(File filesDir, String cloneUid, String dayKey) {
        if (filesDir == null || cloneUid == null || cloneUid.trim().isEmpty()
                || dayKey == null || dayKey.trim().isEmpty()) {
            return false;
        }
        Stats cur = get(filesDir);
        return dayKey.trim().equals(cur.customDoneDayByUid.get(cloneUid.trim()));
    }

    public static Stats markCustomClickedOnDay(File filesDir, String cloneUid, String dayKey, long nowMs) {
        if (filesDir == null) return Stats.empty();
        synchronized (LOCK) {
            Stats cur = readUnlocked(filesDir);
            LinkedHashMap<String, String> days = new LinkedHashMap<String, String>(cur.customDoneDayByUid);
            String cleanUid = cloneUid == null ? "" : cloneUid.trim();
            String cleanDay = dayKey == null ? "" : dayKey.trim();
            if (!cleanUid.isEmpty() && !cleanDay.isEmpty()) {
                days.remove(cleanUid);
                days.put(cleanUid, cleanDay);
                while (days.size() > MAX_DAY_ENTRIES) {
                    Iterator<String> it = days.keySet().iterator();
                    if (!it.hasNext()) break;
                    it.next();
                    it.remove();
                }
            }
            long ts = Math.max(cur.lastHitAtMs, Math.max(0L, nowMs));
            Stats next = new Stats(
                    cur.splashSkipped,
                    cur.popupsDismissed,
                    cur.autoLogins,
                    cur.totpFilled,
                    cur.customClicked + 1L,
                    cur.hongguoAdsSkipped,
                    ts,
                    days);
            writeUnlocked(filesDir, next);
            return next;
        }
    }

    public static Stats reset(File filesDir) {
        if (filesDir == null) return Stats.empty();
        synchronized (LOCK) {
            Stats empty = Stats.empty();
            writeUnlocked(filesDir, empty);
            return empty;
        }
    }

    @SuppressWarnings("unchecked")
    private static Stats readUnlocked(File filesDir) {
        File f = storeFile(filesDir);
        if (!f.isFile()) return Stats.empty();
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return Stats.empty();
            Object parsed = CloneSandboxMcpPolicy.parseJson(text);
            if (!(parsed instanceof Map)) return Stats.empty();
            Map<String, Object> root = (Map<String, Object>) parsed;
            LinkedHashMap<String, String> days = new LinkedHashMap<String, String>();
            Object rawDays = root.get("customDoneDayByUid");
            if (rawDays instanceof Map) {
                Map<String, Object> map = (Map<String, Object>) rawDays;
                for (Map.Entry<String, Object> entry : map.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() instanceof String) {
                        String k = entry.getKey().trim();
                        String v = ((String) entry.getValue()).trim();
                        if (!k.isEmpty() && !v.isEmpty()) {
                            days.put(k, v);
                            if (days.size() >= MAX_DAY_ENTRIES) break;
                        }
                    }
                }
            }
            return new Stats(
                    longOr(root, "splashSkipped"),
                    longOr(root, "popupsDismissed"),
                    longOr(root, "autoLogins"),
                    longOr(root, "totpFilled"),
                    longOr(root, "customClicked"),
                    longOr(root, "hongguoAdsSkipped"),
                    longOr(root, "lastHitAtMs"),
                    days);
        } catch (Throwable ignored) {
            return Stats.empty();
        }
    }

    private static long longOr(Map<String, Object> root, String key) {
        Object v = root.get(key);
        return v instanceof Number ? Math.max(0L, ((Number) v).longValue()) : 0L;
    }

    private static void writeUnlocked(File filesDir, Stats st) {
        File dest = storeFile(filesDir);
        StringBuilder daysJson = new StringBuilder("{");
        int i = 0;
        for (Map.Entry<String, String> entry : st.customDoneDayByUid.entrySet()) {
            if (i++ > 0) daysJson.append(',');
            daysJson.append(CloneSandboxMcpPolicy.quote(entry.getKey()))
                    .append(':')
                    .append(CloneSandboxMcpPolicy.quote(entry.getValue()));
        }
        daysJson.append('}');

        String json = "{\"v\":2"
                + ",\"splashSkipped\":" + st.splashSkipped
                + ",\"popupsDismissed\":" + st.popupsDismissed
                + ",\"autoLogins\":" + st.autoLogins
                + ",\"totpFilled\":" + st.totpFilled
                + ",\"customClicked\":" + st.customClicked
                + ",\"hongguoAdsSkipped\":" + st.hongguoAdsSkipped
                + ",\"lastHitAtMs\":" + st.lastHitAtMs
                + ",\"customDoneDayByUid\":" + daysJson
                + "}";
        try {
            FileIoCompat.writeAtomic(dest, json.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("写入自动宏统计失败", e);
        }
    }
}
