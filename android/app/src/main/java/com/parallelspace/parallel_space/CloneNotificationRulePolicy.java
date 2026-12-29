package com.parallelspace.parallel_space;

/**
 * 单分身通知隐私规则（静默免打扰 / 锁屏与状态栏防偷窥脱敏 / 本地防撤回通知记录）纯策略。
 */
public final class CloneNotificationRulePolicy {
    public static final int MAX_HISTORY_ITEMS = 200;
    public static final long DEDUP_WINDOW_MS = 3000L;
    public static final int MAX_TITLE_LEN = 120;
    public static final int MAX_TEXT_LEN = 240;

    public static final class Rule {
        public final boolean mute;
        public final boolean redact;
        public final boolean recordHistory;
        public final long mutedCount;
        public final long updatedAtMs;

        public Rule(boolean mute, boolean redact, boolean recordHistory, long mutedCount, long updatedAtMs) {
            this.mute = mute;
            this.redact = redact;
            this.recordHistory = recordHistory;
            this.mutedCount = Math.max(0L, mutedCount);
            this.updatedAtMs = Math.max(0L, updatedAtMs);
        }

        public static Rule defaults() {
            return new Rule(false, false, false, 0L, 0L);
        }
    }

    public static final class HistoryItem {
        public final long tsMs;
        public final String pkg;
        public final int userId;
        public final String cloneName;
        public final String title;
        public final String text;
        public final boolean muted;
        public final boolean redacted;

        public HistoryItem(
                long tsMs,
                String pkg,
                int userId,
                String cloneName,
                String title,
                String text,
                boolean muted,
                boolean redacted) {
            this.tsMs = Math.max(0L, tsMs);
            this.pkg = pkg == null ? "" : pkg.trim();
            this.userId = Math.max(0, userId);
            this.cloneName = sanitizeText(cloneName, 80);
            this.title = sanitizeText(title, MAX_TITLE_LEN);
            this.text = sanitizeText(text, MAX_TEXT_LEN);
            this.muted = muted;
            this.redacted = redacted;
        }
    }

    private CloneNotificationRulePolicy() {}

    public static String normalizeKey(String pkg, int userId) {
        return ClonePrivacyPolicy.normalizeKey(pkg, userId);
    }

    public static boolean isActive(Rule r) {
        return r != null && (r.mute || r.redact || r.recordHistory || r.mutedCount > 0L);
    }

    public static String sanitizeText(String raw, int maxLen) {
        if (raw == null) return "";
        String clean = raw.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (maxLen > 0 && clean.length() > maxLen) {
            return clean.substring(0, maxLen) + "…";
        }
        return clean;
    }

    public static boolean shouldRecord(String title, String text) {
        return !sanitizeText(title, MAX_TITLE_LEN).isEmpty() || !sanitizeText(text, MAX_TEXT_LEN).isEmpty();
    }

    public static String redactedTitle(String cloneName) {
        String name = sanitizeText(cloneName, 40);
        if (name.isEmpty()) return "分身 · 收到一条新消息";
        return name + " · 收到一条新消息";
    }

    public static String redactedText() {
        return "内容已隐私保护，请打开分身查看";
    }

    public static boolean isDuplicate(HistoryItem prev, HistoryItem next) {
        if (prev == null || next == null) return false;
        if (!prev.pkg.equals(next.pkg) || prev.userId != next.userId) return false;
        if (!prev.title.equals(next.title) || !prev.text.equals(next.text)) return false;
        return Math.abs(next.tsMs - prev.tsMs) <= DEDUP_WINDOW_MS;
    }
}
