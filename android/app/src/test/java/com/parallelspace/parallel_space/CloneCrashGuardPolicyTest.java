package com.parallelspace.parallel_space;

import java.io.File;
import java.nio.file.Files;

/**
 * CloneCrashGuardPolicy 与 CloneCrashGuardFile 纯 Java 单元测试。
 */
public final class CloneCrashGuardPolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        policyChecks();
        autoRescueAndShizukuFlowChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneCrashGuardPolicyTest ok");
    }

    private static void policyChecks() {
        check(CloneCrashGuardPolicy.isStartupCrash(1000L, false), "never resumed is startup crash");
        check(CloneCrashGuardPolicy.isStartupCrash(19_000L, true), "within 20s is startup crash");
        check(!CloneCrashGuardPolicy.isStartupCrash(30_000L, true), "after 20s and resumed is not startup crash");

        CloneCrashGuardPolicy.Record r1 =
                CloneCrashGuardPolicy.nextOnCrash(null, "uncaught:NPE", false, 100_000L);
        check(r1.consecutiveCrashes == 1 && !r1.autoRescued && !r1.recommendShizuku,
                "first crash does not immediately trigger auto-rescue");

        CloneCrashGuardPolicy.Record r2 =
                CloneCrashGuardPolicy.nextOnCrash(r1, "GUEST_STALL_9.5S", false, 200_000L);
        check(r2.consecutiveCrashes == 2 && r2.autoRescued && !r2.recommendShizuku,
                "second crash inside 3-min window triggers autoRescued");
        check(CloneCrashGuardPolicy.shouldAutoEnableCompat(r1, r2, false),
                "shouldAutoEnableCompat returns true on transition");

        CloneCrashGuardPolicy.Record outsideWindow =
                CloneCrashGuardPolicy.nextOnCrash(r1, "uncaught:ISE", false, 100_000L + 200_000L);
        check(outsideWindow.consecutiveCrashes == 1 && !outsideWindow.autoRescued,
                "crash outside 3-min window resets consecutive count to 1");

        CloneCrashGuardPolicy.Record healthy = CloneCrashGuardPolicy.nextOnHealthy(r2);
        check(healthy.consecutiveCrashes == 0 && healthy.autoRescued,
                "healthy launch resets count while preserving autoRescued banner");
        check(!CloneCrashGuardPolicy.isActive(CloneCrashGuardPolicy.nextOnHealthy(r1)),
                "healthy launch clears single transient crash");
    }

    private static void autoRescueAndShizukuFlowChecks() throws Exception {
        File dir = Files.createTempDirectory("crash_guard_test").toFile();
        try {
            String pkg = "com.example.stubborn";
            CloneCrashGuardPolicy.Record first = CloneCrashGuardFile.recordCrash(
                    dir, pkg, 0, "uncaught:RuntimeException", false, 1_000_000L);
            check(first.consecutiveCrashes == 1 && !first.autoRescued, "first persisted crash count is 1");
            check(!CloneCompatModeFile.getEffective(dir, pkg, 0).compatMode,
                    "compatMode remains false after single crash");

            CloneCrashGuardPolicy.Record second = CloneCrashGuardFile.recordCrash(
                    dir, pkg, 0, "GUEST_NO_NEXT_ACT", false, 1_050_000L);
            check(second.consecutiveCrashes == 2 && second.autoRescued && !second.recommendShizuku,
                    "second persisted crash enables autoRescued");
            check(CloneCompatModeFile.getEffective(dir, pkg, 0).compatMode,
                    "effective compatMode automatically becomes true after 2 startup crashes");

            // Healthy run in compatMode clears consecutive counter while keeping banner
            CloneCrashGuardFile.recordHealthy(dir, pkg, 0);
            CloneCrashGuardPolicy.Record afterHealthy = CloneCrashGuardFile.get(dir, pkg, 0);
            check(afterHealthy.consecutiveCrashes == 0 && afterHealthy.autoRescued,
                    "recordHealthy resets count and retains autoRescued banner");

            // If it still crashes twice even while already in compatMode -> recommendShizuku
            CloneCrashGuardFile.recordCrash(dir, pkg, 0, "uncaught:UnsatisfiedLinkError", true, 2_000_000L);
            CloneCrashGuardPolicy.Record fourth = CloneCrashGuardFile.recordCrash(
                    dir, pkg, 0, "GUEST_STALL_9.5S", true, 2_030_000L);
            check(fourth.recommendShizuku, "repeated crashes in compatMode recommend Shizuku");

            CloneCrashGuardFile.clear(dir, pkg, 0);
            CloneCrashGuardPolicy.Record cleared = CloneCrashGuardFile.get(dir, pkg, 0);
            check(!CloneCrashGuardPolicy.isActive(cleared), "clear removes crash guard record");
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
