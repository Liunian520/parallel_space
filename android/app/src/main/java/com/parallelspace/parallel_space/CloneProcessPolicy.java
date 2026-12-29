package com.parallelspace.parallel_space;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 分身进程与存储监控的纯逻辑辅助（不依赖 Android SDK，供监控组件与单测共用）。
 */
public final class CloneProcessPolicy {
    private static final Pattern VM_RSS_PATTERN = Pattern.compile("(?m)^VmRSS:\\s*(\\d+)\\s*kB\\b");

    private CloneProcessPolicy() {}

    public static long parseVmRssKb(String procStatusText) {
        if (procStatusText == null || procStatusText.isEmpty()) return 0L;
        Matcher m = VM_RSS_PATTERN.matcher(procStatusText);
        if (!m.find()) return 0L;
        try {
            long kb = Long.parseLong(m.group(1));
            return Math.max(0L, kb);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    public static boolean isCloneProcessName(String hostPkg, String procName) {
        if (hostPkg == null || procName == null) return false;
        String h = hostPkg.trim();
        String p = procName.trim();
        if (h.isEmpty() || p.isEmpty()) return false;
        String prefix = h + ":p";
        if (!p.startsWith(prefix) || p.length() <= prefix.length()) return false;
        for (int i = prefix.length(); i < p.length(); i++) {
            char c = p.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    public static long summarizeMemoryKb(long[] kbList) {
        if (kbList == null || kbList.length == 0) return 0L;
        long sum = 0L;
        for (long v : kbList) {
            if (v > 0L) sum += v;
        }
        return sum;
    }

    public static String formatMemoryKb(long kb) {
        long clean = Math.max(0L, kb);
        if (clean >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f GB", clean / (1024.0 * 1024.0));
        }
        if (clean >= 1024L) {
            return String.format(Locale.US, "%.1f MB", clean / 1024.0);
        }
        return clean + " KB";
    }

    public static String formatBytes(long bytes) {
        long clean = Math.max(0L, bytes);
        if (clean >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", clean / (1024.0 * 1024.0 * 1024.0));
        }
        if (clean >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", clean / (1024.0 * 1024.0));
        }
        if (clean >= 1024L) {
            return String.format(Locale.US, "%.0f KB", clean / 1024.0);
        }
        return clean + " B";
    }
}
