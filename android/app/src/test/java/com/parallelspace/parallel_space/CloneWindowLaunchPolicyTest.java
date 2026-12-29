package com.parallelspace.parallel_space;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * CloneWindowLaunchPolicy 纯 Java 单元测试。
 */
public final class CloneWindowLaunchPolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        boundsAndModeChecks();
        pendingConsumeAndExpiryChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneWindowLaunchPolicyTest ok");
    }

    private static void boundsAndModeChecks() {
        check(CloneWindowLaunchPolicy.MODE_FREEFORM.equals(CloneWindowLaunchPolicy.normalizeMode(null)), "null -> freeform");
        check(CloneWindowLaunchPolicy.MODE_ADJACENT.equals(CloneWindowLaunchPolicy.normalizeMode(" Adjacent ")), "adjacent normalized");

        CloneWindowLaunchPolicy.Bounds b = CloneWindowLaunchPolicy.computeFreeformBounds(1080, 2400);
        check(b.isValid(), "bounds valid");
        check(b.left >= 0 && b.top >= 0 && b.right <= 1080 && b.bottom <= 2400, "bounds fit inside screen");
        check(b.width() >= 320 && b.height() >= 420, "bounds meet minimum size");

        CloneWindowLaunchPolicy.Bounds def = CloneWindowLaunchPolicy.computeFreeformBounds(0, -100);
        check(def.isValid() && def.right <= 1080 && def.bottom <= 2400, "non-positive screen falls back safely");
    }

    private static void pendingConsumeAndExpiryChecks() throws Exception {
        File dir = Files.createTempDirectory("freeform_test").toFile();
        try {
            check(CloneWindowLaunchPolicy.consumePending(dir, 1000L) == null, "missing pending returns null");

            CloneWindowLaunchPolicy.Bounds b = CloneWindowLaunchPolicy.computeFreeformBounds(1080, 2400);
            CloneWindowLaunchPolicy.PendingRequest req = new CloneWindowLaunchPolicy.PendingRequest(
                    "com.tencent.mm", 2, CloneWindowLaunchPolicy.MODE_FREEFORM,
                    b.left, b.top, b.right, b.bottom, 5000L);
            CloneWindowLaunchPolicy.writePending(dir, req);

            CloneWindowLaunchPolicy.PendingRequest got = CloneWindowLaunchPolicy.consumePending(dir, 4000L);
            check(got != null && "com.tencent.mm".equals(got.pkg) && got.userId == 2 && got.left == b.left,
                    "consumes valid pending request");
            check(CloneWindowLaunchPolicy.consumePending(dir, 4001L) == null, "one-shot delete after consume");

            CloneWindowLaunchPolicy.writePending(dir, req);
            check(CloneWindowLaunchPolicy.consumePending(dir, 5001L) == null, "expired pending rejected & deleted");

            File p = new File(dir, CloneWindowLaunchPolicy.PENDING_FILE);
            try (FileOutputStream out = new FileOutputStream(p)) {
                out.write("broken".getBytes(StandardCharsets.UTF_8));
            }
            check(CloneWindowLaunchPolicy.consumePending(dir, 1000L) == null && !p.exists(),
                    "corrupt pending deleted and returns null");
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
