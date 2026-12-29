package com.parallelspace.parallel_space;

/**
 * 分身连续闪退 / 卡死自救（Crash-Loop Auto-Rescue）纯策略（不依赖 Android SDK）。
 */
public final class CloneCrashGuardPolicy {
    public static final long CRASH_WINDOW_MS = 180_000L;
    public static final long STARTUP_CRASH_THRESHOLD_MS = 20_000L;
    public static final int AUTO_RESCUE_THRESHOLD = 2;
    private static final int MAX_REASON_LEN = 120;

    public static final class Record {
        public final int consecutiveCrashes;
        public final long lastCrashAtMs;
        public final String lastReason;
        public final boolean autoRescued;
        public final boolean recommendShizuku;

        public Record(
                int consecutiveCrashes,
                long lastCrashAtMs,
                String lastReason,
                boolean autoRescued,
                boolean recommendShizuku) {
            this.consecutiveCrashes = Math.max(0, consecutiveCrashes);
            this.lastCrashAtMs = Math.max(0L, lastCrashAtMs);
            this.lastReason = sanitizeReason(lastReason);
            this.autoRescued = autoRescued;
            this.recommendShizuku = recommendShizuku;
        }

        public static Record empty() {
            return new Record(0, 0L, "", false, false);
        }
    }

    private CloneCrashGuardPolicy() {}

    private static String sanitizeReason(String reason) {
        if (reason == null) return "";
        String t = reason.trim().replace('\r', ' ').replace('\n', ' ');
        return t.length() > MAX_REASON_LEN ? t.substring(0, MAX_REASON_LEN) : t;
    }

    public static boolean isStartupCrash(long elapsedSinceAppCreateMs, boolean everResumed) {
        return !everResumed || elapsedSinceAppCreateMs <= STARTUP_CRASH_THRESHOLD_MS;
    }

    public static Record nextOnCrash(
            Record prev,
            String reason,
            boolean alreadyInCompatMode,
            long nowMs) {
        Record base = prev == null ? Record.empty() : prev;
        long safeNow = Math.max(0L, nowMs);
        int nextCount = (base.lastCrashAtMs > 0L
                && safeNow >= base.lastCrashAtMs
                && (safeNow - base.lastCrashAtMs) <= CRASH_WINDOW_MS)
                ? base.consecutiveCrashes + 1
                : 1;
        boolean nextAutoRescued =
                base.autoRescued || (!alreadyInCompatMode && nextCount >= AUTO_RESCUE_THRESHOLD);
        boolean nextRecommendShizuku =
                base.recommendShizuku || (alreadyInCompatMode && nextCount >= AUTO_RESCUE_THRESHOLD);
        return new Record(
                nextCount,
                safeNow,
                sanitizeReason(reason),
                nextAutoRescued,
                nextRecommendShizuku);
    }

    public static boolean shouldAutoEnableCompat(
            Record prev,
            Record next,
            boolean alreadyInCompatMode) {
        if (alreadyInCompatMode || next == null) return false;
        return next.autoRescued && (prev == null || !prev.autoRescued);
    }

    public static Record nextOnHealthy(Record prev) {
        if (prev == null || (!prev.autoRescued && !prev.recommendShizuku)) {
            return Record.empty();
        }
        return new Record(0, 0L, prev.lastReason, prev.autoRescued, prev.recommendShizuku);
    }

    public static boolean isActive(Record r) {
        return r != null && (r.consecutiveCrashes > 0 || r.autoRescued || r.recommendShizuku);
    }
}
