package com.parallelspace.parallel_space;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * CloneLocationStatsFile 纯 Java 单元测试（无需 Android SDK）。
 */
public final class CloneLocationStatsFileTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        accumulateAndIsolateKeys();
        negativeDeltasAndReset();
        corruptFileSafeRecovery();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneLocationStatsFileTest ok");
    }

    private static File freshDir(String name) throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "ae_stats_test_" + name + "_" + System.nanoTime());
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IllegalStateException("mkdir failed");
        dir.deleteOnExit();
        return dir;
    }

    private static void accumulateAndIsolateKeys() throws Exception {
        File dir = freshDir("accum");
        CloneLocationStatsFile.Stats s0 = CloneLocationStatsFile.get(dir, "com.tencent.mm", 0);
        check(s0.wifiBlocked == 0 && s0.cellBlocked == 0 && s0.locationServed == 0, "empty initially");

        CloneLocationStatsFile.addDelta(dir, "com.tencent.mm", 0, 2, 1, 5, 1000L);
        CloneLocationStatsFile.addDelta(dir, "com.tencent.mm", 0, 3, 4, 7, 2000L);
        CloneLocationStatsFile.addDelta(dir, "com.tencent.mm", 1, 10, 0, 1, 3000L);

        CloneLocationStatsFile.Stats mm0 = CloneLocationStatsFile.get(dir, "com.tencent.mm", 0);
        CloneLocationStatsFile.Stats mm1 = CloneLocationStatsFile.get(dir, "com.tencent.mm", 1);
        check(mm0.wifiBlocked == 5 && mm0.cellBlocked == 5 && mm0.locationServed == 12 && mm0.updatedAtMs == 2000L,
                "mm0 accumulated exact counts");
        check(mm1.wifiBlocked == 10 && mm1.cellBlocked == 0 && mm1.locationServed == 1,
                "mm1 userId isolated");
    }

    private static void negativeDeltasAndReset() throws Exception {
        File dir = freshDir("neg");
        CloneLocationStatsFile.addDelta(dir, "com.demo.app", 0, -5, 4, -1, 1500L);
        CloneLocationStatsFile.Stats s = CloneLocationStatsFile.get(dir, "com.demo.app", 0);
        check(s.wifiBlocked == 0 && s.cellBlocked == 4 && s.locationServed == 0, "negative deltas clamped to 0");

        CloneLocationStatsFile.reset(dir, "com.demo.app", 0);
        CloneLocationStatsFile.Stats after = CloneLocationStatsFile.get(dir, "com.demo.app", 0);
        check(after.wifiBlocked == 0 && after.cellBlocked == 0 && after.locationServed == 0, "reset clears stats");
    }

    private static void corruptFileSafeRecovery() throws Exception {
        File dir = freshDir("corrupt");
        File f = CloneLocationStatsFile.storeFile(dir);
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write("{broken json!!!".getBytes(StandardCharsets.UTF_8));
        } finally {
            out.close();
        }
        CloneLocationStatsFile.Stats s = CloneLocationStatsFile.get(dir, "com.demo.app", 0);
        check(s.wifiBlocked == 0 && s.cellBlocked == 0 && s.locationServed == 0, "corrupt file degrades safely");

        CloneLocationStatsFile.addDelta(dir, "com.demo.app", 0, 1, 2, 3, 5000L);
        CloneLocationStatsFile.Stats recovered = CloneLocationStatsFile.get(dir, "com.demo.app", 0);
        check(recovered.wifiBlocked == 1 && recovered.cellBlocked == 2 && recovered.locationServed == 3,
                "writes cleanly after corrupt recovery");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            failed++;
            System.err.println("FAIL: " + msg);
        }
    }
}
