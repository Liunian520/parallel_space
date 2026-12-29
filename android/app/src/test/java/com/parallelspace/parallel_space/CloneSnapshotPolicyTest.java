package com.parallelspace.parallel_space;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * CloneSnapshotPolicy 与 CloneSnapshotIndex 纯 Java 单元测试。
 */
public final class CloneSnapshotPolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        policyChecks();
        indexRoundtripAndCorruptGuard();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneSnapshotPolicyTest ok");
    }

    private static void policyChecks() {
        check(CloneSnapshotPolicy.MAX_SNAPSHOTS_PER_CLONE == 10, "max snapshots is 10");
        check("com.tencent.mm#0".equals(CloneSnapshotPolicy.normalizeKey(" com.tencent.mm ", 0)), "normalizeKey trims");
        check("com.tencent.mm#0".equals(CloneSnapshotPolicy.normalizeKey("com.tencent.mm", -5)), "negative uid clamps");
        check("".equals(CloneSnapshotPolicy.normalizeKey("", 0)), "empty pkg returns empty");
        check("".equals(CloneSnapshotPolicy.normalizeKey(null, 1)), "null pkg returns empty");

        String dir = CloneSnapshotPolicy.safeCloneDir("com.tencent.mm", 2);
        check("com.tencent.mm_u2".equals(dir), "safeCloneDir normal");
        String traversed = CloneSnapshotPolicy.safeCloneDir("../etc/passwd", -1);
        check(!traversed.contains("..") && !traversed.contains("/") && traversed.endsWith("_u0"),
                "safeCloneDir blocks traversal");
        check("".equals(CloneSnapshotPolicy.safeCloneDir(" ", 0)), "blank pkg returns empty dir");

        check(CloneSnapshotPolicy.isSafeSnapshotFileName("snap_1700000_0.aebak"), "valid snapshot filename");
        check(!CloneSnapshotPolicy.isSafeSnapshotFileName(".aebak"), "empty basename rejected");
        check(!CloneSnapshotPolicy.isSafeSnapshotFileName("snap.zip"), "wrong extension rejected");
        check(!CloneSnapshotPolicy.isSafeSnapshotFileName("../snap.aebak"), "path separator rejected");
        check(!CloneSnapshotPolicy.isSafeSnapshotFileName("a\\snap.aebak"), "backslash rejected");
        check(!CloneSnapshotPolicy.isSafeSnapshotFileName("my snap.aebak"), "space rejected");
        check(!CloneSnapshotPolicy.isSafeSnapshotFileName(null), "null filename rejected");

        check("snap_170000_3".equals(CloneSnapshotPolicy.newSnapshotId(170000L, 3)), "snapshot id format");
        check("snap_0_0".equals(CloneSnapshotPolicy.newSnapshotId(-10L, -2)), "snapshot id clamps negatives");

        check("主号 存档".equals(CloneSnapshotPolicy.normalizeName(" 主号\n存档 ", "默认")), "normalizeName strips newlines");
        check("默认".equals(CloneSnapshotPolicy.normalizeName("   ", "默认")), "blank name falls back");
        check("快照".equals(CloneSnapshotPolicy.normalizeName(null, "")), "empty fallback defaults");
        StringBuilder longRaw = new StringBuilder();
        for (int i = 0; i < 60; i++) longRaw.append('a');
        check(CloneSnapshotPolicy.normalizeName(longRaw.toString(), "x").length() == CloneSnapshotPolicy.MAX_NAME_LEN,
                "normalizeName caps at 40 chars");

        CloneSnapshotPolicy.Record r1 = new CloneSnapshotPolicy.Record(
                "s1", "com.a", 0, "1", "s1.aebak", 100L, 10L, "1.3.48", false, false);
        CloneSnapshotPolicy.Record r2 = new CloneSnapshotPolicy.Record(
                "s2", "com.a", 0, "2", "s2.aebak", 50L, 10L, "1.3.48", false, false);
        CloneSnapshotPolicy.Record r3 = new CloneSnapshotPolicy.Record(
                "s3", "com.a", 0, "3", "s3.aebak", 200L, 10L, "1.3.48", false, false);
        CloneSnapshotPolicy.Record r4 = new CloneSnapshotPolicy.Record(
                "s4", "com.a", 0, "4", "s4.aebak", 50L, 10L, "1.3.48", false, false);

        check(CloneSnapshotPolicy.planPrune(Arrays.asList(r1, r2), 2).isEmpty(), "at limit prunes nothing");
        List<CloneSnapshotPolicy.Record> prune = CloneSnapshotPolicy.planPrune(Arrays.asList(r1, r2, r3, r4), 2);
        check(prune.size() == 2, "excess 2 pruned");
        check("s2".equals(prune.get(0).id) && "s4".equals(prune.get(1).id), "oldest with id tie-breaker pruned first");
    }

    private static void indexRoundtripAndCorruptGuard() throws Exception {
        File dir = Files.createTempDirectory("clonesnap_test").toFile();
        try {
            check(CloneSnapshotIndex.listAll(dir).isEmpty(), "empty dir lists empty");
            check(CloneSnapshotIndex.list(dir, "com.tencent.mm", 0).isEmpty(), "missing clone lists empty");

            CloneSnapshotPolicy.Record a0 = new CloneSnapshotPolicy.Record(
                    "snap_100_0", "com.tencent.mm", 0, "旧存档", "snap_100_0.aebak", 1000L, 512L, "1.3.48", true, false);
            CloneSnapshotPolicy.Record a1 = new CloneSnapshotPolicy.Record(
                    "snap_200_0", "com.tencent.mm", 0, "新存档\"引号\"", "snap_200_0.aebak", 2000L, 1024L, "1.3.48", false, true);
            CloneSnapshotPolicy.Record b0 = new CloneSnapshotPolicy.Record(
                    "snap_150_1", "com.tencent.mm", 1, "小号存档", "snap_150_1.aebak", 1500L, 256L, "1.3.48", false, false);

            CloneSnapshotIndex.add(dir, a0);
            CloneSnapshotIndex.add(dir, a1);
            CloneSnapshotIndex.add(dir, b0);

            List<CloneSnapshotPolicy.Record> u0 = CloneSnapshotIndex.list(dir, "com.tencent.mm", 0);
            check(u0.size() == 2, "user 0 has 2 snapshots");
            check("snap_200_0".equals(u0.get(0).id), "newest snapshot first");
            check("新存档\"引号\"".equals(u0.get(0).name), "quotes preserved across json roundtrip");
            check(u0.get(0).hasLocation && !u0.get(0).hasIdentity, "flags preserved");

            List<CloneSnapshotPolicy.Record> u1 = CloneSnapshotIndex.list(dir, "com.tencent.mm", 1);
            check(u1.size() == 1 && "snap_150_1".equals(u1.get(0).id), "user 1 isolated");

            CloneSnapshotPolicy.Record found = CloneSnapshotIndex.find(dir, "com.tencent.mm", 0, "snap_100_0");
            check(found != null && found.sizeBytes == 512L, "find succeeds");
            check(CloneSnapshotIndex.find(dir, "com.tencent.mm", 1, "snap_100_0") == null, "cross-user find blocked");

            CloneSnapshotPolicy.Record renamed = CloneSnapshotIndex.rename(dir, "com.tencent.mm", 0, "snap_100_0", "主号登录态");
            check(renamed != null && "主号登录态".equals(renamed.name), "rename updates name");

            CloneSnapshotPolicy.Record removedOne = CloneSnapshotIndex.remove(dir, "com.tencent.mm", 0, "snap_100_0");
            check(removedOne != null && "snap_100_0".equals(removedOne.id), "remove returns deleted record");
            check(CloneSnapshotIndex.list(dir, "com.tencent.mm", 0).size() == 1, "user 0 shrunk to 1");
            check(CloneSnapshotIndex.remove(dir, "com.tencent.mm", 0, "missing") == null, "remove missing returns null");

            List<CloneSnapshotPolicy.Record> removedAll = CloneSnapshotIndex.removeAllForClone(dir, "com.tencent.mm", 0);
            check(removedAll.size() == 1 && CloneSnapshotIndex.list(dir, "com.tencent.mm", 0).isEmpty(),
                    "removeAllForClone clears target clone");
            check(CloneSnapshotIndex.list(dir, "com.tencent.mm", 1).size() == 1,
                    "removeAllForClone leaves other clone untouched");

            File idxFile = CloneSnapshotIndex.indexFile(dir);
            try (FileOutputStream out = new FileOutputStream(idxFile)) {
                out.write("{not-valid".getBytes(StandardCharsets.UTF_8));
            }
            check(CloneSnapshotIndex.listAll(dir).isEmpty(), "corrupt index returns empty");
            boolean threw = false;
            try {
                CloneSnapshotIndex.add(dir, a0);
            } catch (IllegalStateException e) {
                threw = true;
            }
            check(threw, "corrupt index refuses overwrite");
        } finally {
            deleteRec(dir);
        }
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
