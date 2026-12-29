package com.parallelspace.parallel_space;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Pattern;

/**
 * 单分身独立环境沙盒（防截屏、独立语言、独立时区）纯策略（不依赖 Android SDK）。
 */
public final class CloneEnvPolicy {
    private static final Pattern LOCALE_TAG_PATTERN =
            Pattern.compile("^[a-zA-Z]{2,3}(?:-[a-zA-Z0-9]{2,8}){0,2}$");

    private static final Map<String, String> TIMEZONE_CANONICAL = buildTimeZones();

    public static final class Record {
        public final boolean secureScreen;
        public final String localeTag;
        public final String timeZoneId;
        public final long updatedAtMs;

        public Record(boolean secureScreen, String localeTag, String timeZoneId, long updatedAtMs) {
            this.secureScreen = secureScreen;
            this.localeTag = normalizeLocaleTag(localeTag);
            this.timeZoneId = normalizeTimeZoneId(timeZoneId);
            this.updatedAtMs = Math.max(0L, updatedAtMs);
        }

        public static Record defaults() {
            return new Record(false, "", "", 0L);
        }
    }

    public static final class RegionPreset {
        public final String id;
        public final String label;
        public final String localeTag;
        public final String timeZoneId;

        public RegionPreset(String id, String label, String localeTag, String timeZoneId) {
            this.id = id;
            this.label = label;
            this.localeTag = localeTag;
            this.timeZoneId = timeZoneId;
        }
    }

    private static final List<RegionPreset> PRESETS = Collections.unmodifiableList(Arrays.asList(
            new RegionPreset("cn", "中国 · 简体中文", "zh-CN", "Asia/Shanghai"),
            new RegionPreset("jp", "日本 · 东京", "ja-JP", "Asia/Tokyo"),
            new RegionPreset("sg", "新加坡 · 英文", "en-SG", "Asia/Singapore"),
            new RegionPreset("us_east", "美国 · 纽约美东", "en-US", "America/New_York"),
            new RegionPreset("us_west", "美国 · 洛杉矶美西", "en-US", "America/Los_Angeles"),
            new RegionPreset("uk", "英国 · 伦敦", "en-GB", "Europe/London"),
            new RegionPreset("de", "德国 · 柏林", "de-DE", "Europe/Berlin"),
            new RegionPreset("kr", "韩国 · 首尔", "ko-KR", "Asia/Seoul")
    ));

    private CloneEnvPolicy() {}

    private static Map<String, String> buildTimeZones() {
        Map<String, String> map = new HashMap<String, String>();
        for (String id : TimeZone.getAvailableIDs()) {
            if (id != null && !id.isEmpty()) {
                map.put(id.toLowerCase(Locale.US), id);
            }
        }
        map.put("utc", "UTC");
        return Collections.unmodifiableMap(map);
    }

    public static List<RegionPreset> presets() {
        return PRESETS;
    }

    public static String normalizeKey(String pkg, int userId) {
        return ClonePrivacyPolicy.normalizeKey(pkg, userId);
    }

    public static String normalizeLocaleTag(String raw) {
        if (raw == null) return "";
        String t = raw.trim().replace('_', '-');
        if (t.isEmpty() || !LOCALE_TAG_PATTERN.matcher(t).matches()) return "";
        String[] parts = t.split("-");
        StringBuilder sb = new StringBuilder();
        sb.append(parts[0].toLowerCase(Locale.US));
        for (int i = 1; i < parts.length; i++) {
            String p = parts[i];
            sb.append('-');
            if (p.length() == 4) {
                sb.append(Character.toUpperCase(p.charAt(0)))
                        .append(p.substring(1).toLowerCase(Locale.US));
            } else if (p.length() == 2) {
                sb.append(p.toUpperCase(Locale.US));
            } else {
                sb.append(p);
            }
        }
        return sb.toString();
    }

    public static String normalizeTimeZoneId(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.isEmpty()) return "";
        String hit = TIMEZONE_CANONICAL.get(t.toLowerCase(Locale.US));
        return hit == null ? "" : hit;
    }

    public static boolean isActive(Record r) {
        return r != null && (r.secureScreen || !r.localeTag.isEmpty() || !r.timeZoneId.isEmpty());
    }
}
