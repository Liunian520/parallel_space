package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 分身「时间机器」快照的纯策略规则（不依赖 Android SDK，供原生与单测共用）。
 * 负责分身键与目录清洗、文件名安全校验、名称规范化与超限裁剪决策。
 */
public final class CloneSnapshotPolicy {
    public static final int MAX_SNAPSHOTS_PER_CLONE = 10;
    public static final int MAX_NAME_LEN = 40;

    public static final class Record {
        public final String id;
        public final String pkg;
        public final int userId;
        public final String name;
        public final String fileName;
        public final long createdAtMs;
        public final long sizeBytes;
        public final String appVersion;
        public final boolean hasIdentity;
        public final boolean hasLocation;

        public Record(
                String id,
                String pkg,
                int userId,
                String name,
                String fileName,
                long createdAtMs,
                long sizeBytes,
                String appVersion,
                boolean hasIdentity,
                boolean hasLocation) {
            this.id = id == null ? "" : id.trim();
            this.pkg = pkg == null ? "" : pkg.trim();
            this.userId = Math.max(0, userId);
            this.name = name == null ? "" : name.trim();
            this.fileName = fileName == null ? "" : fileName.trim();
            this.createdAtMs = Math.max(0L, createdAtMs);
            this.sizeBytes = Math.max(0L, sizeBytes);
            this.appVersion = appVersion == null ? "" : appVersion.trim();
            this.hasIdentity = hasIdentity;
            this.hasLocation = hasLocation;
        }
    }

    private CloneSnapshotPolicy() {}

    public static String normalizeKey(String pkg, int userId) {
        if (pkg == null) return "";
        String p = pkg.trim();
        if (p.isEmpty()) return "";
        return p + "#" + Math.max(0, userId);
    }

    public static String safeCloneDir(String pkg, int userId) {
        if (pkg == null) return "";
        String trimmed = pkg.trim();
        if (trimmed.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(trimmed.length() + 8);
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if ((c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '_'
                    || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String base = sb.toString();
        if (base.equals(".") || base.equals("..") || base.contains("..")) {
            base = base.replace("..", "_");
            if (base.isEmpty() || base.equals(".")) base = "pkg";
        }
        return base + "_u" + Math.max(0, userId);
    }

    public static boolean isSafeSnapshotFileName(String fileName) {
        if (fileName == null) return false;
        String f = fileName.trim();
        if (!f.endsWith(".aebak") || f.length() <= ".aebak".length()) return false;
        if (f.contains("/") || f.contains("\\") || f.contains("..")) return false;
        for (int i = 0; i < f.length(); i++) {
            char c = f.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '_'
                    || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    public static String newSnapshotId(long epochMs, int seq) {
        long ts = Math.max(0L, epochMs);
        int s = Math.max(0, seq);
        return "snap_" + ts + "_" + s;
    }

    public static String normalizeName(String raw, String fallback) {
        String fb = fallback == null ? "快照" : fallback.replace('\r', ' ').replace('\n', ' ').trim();
        if (fb.isEmpty()) fb = "快照";
        if (fb.length() > MAX_NAME_LEN) fb = fb.substring(0, MAX_NAME_LEN);
        if (raw == null) return fb;
        String cleaned = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (cleaned.isEmpty()) return fb;
        if (cleaned.length() > MAX_NAME_LEN) cleaned = cleaned.substring(0, MAX_NAME_LEN);
        return cleaned;
    }

    /**
     * 若分身快照总数超过 {@code maxKeep}，按时间从旧到新返回需要裁剪删除的记录。
     */
    public static List<Record> planPrune(List<Record> forClone, int maxKeep) {
        if (forClone == null || maxKeep < 0 || forClone.size() <= maxKeep) {
            return Collections.emptyList();
        }
        List<Record> sorted = new ArrayList<Record>(forClone.size());
        for (Record r : forClone) {
            if (r != null) sorted.add(r);
        }
        Collections.sort(sorted, new Comparator<Record>() {
            @Override
            public int compare(Record a, Record b) {
                int c = Long.compare(a.createdAtMs, b.createdAtMs);
                if (c != 0) return c;
                return a.id.compareTo(b.id);
            }
        });
        int excess = sorted.size() - maxKeep;
        if (excess <= 0) return Collections.emptyList();
        return new ArrayList<Record>(sorted.subList(0, excess));
    }
}
