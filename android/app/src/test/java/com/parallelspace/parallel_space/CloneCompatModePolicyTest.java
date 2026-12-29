package com.parallelspace.parallel_space;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

/**
 * CloneCompatModePolicy 与 CloneCompatModeFile 纯 Java 单元测试。
 */
public final class CloneCompatModePolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        policyChecks();
        fileRoundtripAndCacheChecks();
        corruptFileFailClosedChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneCompatModePolicyTest ok");
    }

    private static void policyChecks() {
        CloneCompatModePolicy.Record def = CloneCompatModePolicy.Record.defaults();
        check(!def.compatMode, "default compatMode is false");
        check(def.universalBinderGuard, "default universalBinderGuard is true");
        check(!def.skipWindowInsets, "default skipWindowInsets is false");
        check(!CloneCompatModePolicy.isCustom(def), "default is not custom");
        check(!CloneCompatModePolicy.shouldSkipOptionalHooks(def), "default does not skip optional hooks");
        check(!CloneCompatModePolicy.shouldSkipWindowInsets(def), "default does not skip window insets");
        check(CloneCompatModePolicy.shouldUseUniversalBinderGuard(def), "default enables universal binder guard");

        CloneCompatModePolicy.Record compatOn = new CloneCompatModePolicy.Record(true, true, false, 100L);
        check(CloneCompatModePolicy.isCustom(compatOn), "compatMode=true is custom");
        check(CloneCompatModePolicy.shouldSkipOptionalHooks(compatOn), "compatMode skips optional hooks");
        check(CloneCompatModePolicy.shouldSkipWindowInsets(compatOn), "compatMode also skips window insets");
        check(CloneCompatModePolicy.shouldUseUniversalBinderGuard(compatOn), "compatMode preserves universal guard");

        CloneCompatModePolicy.Record insetsOnly = new CloneCompatModePolicy.Record(false, true, true, 100L);
        check(CloneCompatModePolicy.isCustom(insetsOnly), "skipWindowInsets=true is custom");
        check(!CloneCompatModePolicy.shouldSkipOptionalHooks(insetsOnly), "skipWindowInsets keeps optional hooks");
        check(CloneCompatModePolicy.shouldSkipWindowInsets(insetsOnly), "skipWindowInsets skips insets");

        CloneCompatModePolicy.Record guardOff = new CloneCompatModePolicy.Record(false, false, false, 100L);
        check(CloneCompatModePolicy.isCustom(guardOff), "universalBinderGuard=false is custom");
        check(!CloneCompatModePolicy.shouldUseUniversalBinderGuard(guardOff), "guard off disables universal guard");

        check(CloneCompatModePolicy.shouldUseUniversalBinderGuard(null), "null defaults to using universal guard");
        check(!CloneCompatModePolicy.shouldSkipOptionalHooks(null), "null defaults to not skipping hooks");
        check(!CloneCompatModePolicy.shouldSkipWindowInsets(null), "null defaults to not skipping insets");
        check("com.tencent.mm#2".equals(CloneCompatModePolicy.normalizeKey("com.tencent.mm", 2)), "normalizes valid key");
        check("".equals(CloneCompatModePolicy.normalizeKey("../bad", 0)), "rejects unsafe package name");
        check("".equals(CloneCompatModePolicy.normalizeKey("com.tencent.mm", -1)), "rejects negative userId");
    }

    private static void fileRoundtripAndCacheChecks() throws Exception {
        File dir = Files.createTempDirectory("compat_test").toFile();
        try {
            CloneCompatModePolicy.Record def = CloneCompatModeFile.get(dir, "com.phoenix.read", 0);
            check(!CloneCompatModePolicy.isCustom(def), "missing file returns defaults");

            CloneCompatModePolicy.Record saved =
                    CloneCompatModeFile.set(dir, "com.phoenix.read", 1, true, false, true, 1234L);
            check(saved.compatMode && !saved.universalBinderGuard && saved.skipWindowInsets, "returns saved fields");

            CloneCompatModePolicy.Record reloaded = CloneCompatModeFile.get(dir, "com.phoenix.read", 1);
            check(reloaded.compatMode && !reloaded.universalBinderGuard && reloaded.skipWindowInsets,
                    "reloads saved record from file/cache");
            CloneCompatModePolicy.Record other = CloneCompatModeFile.get(dir, "com.phoenix.read", 0);
            check(!other.compatMode && other.universalBinderGuard && !other.skipWindowInsets, "userId isolation");

            Map<String, CloneCompatModePolicy.Record> all = CloneCompatModeFile.listAll(dir);
            check(all.size() == 1 && all.containsKey("com.phoenix.read#1"), "lists custom clones");

            CloneCompatModeFile.set(dir, "com.phoenix.read", 1, false, true, false, 2000L);
            check(CloneCompatModeFile.listAll(dir).isEmpty(), "reverts to default cleans up map entry");

            CloneCompatModeFile.set(dir, "com.phoenix.read", 2, true, true, false, 3000L);
            CloneCompatModeFile.remove(dir, "com.phoenix.read", 2);
            check(CloneCompatModeFile.listAll(dir).isEmpty(), "remove deletes custom entry");
        } finally {
            deleteRec(dir);
        }
    }

    private static void corruptFileFailClosedChecks() throws Exception {
        File dir = Files.createTempDirectory("compat_corrupt").toFile();
        try {
            FileIoCompat.writeAtomic(
                    CloneCompatModeFile.storeFile(dir),
                    "{not valid json".getBytes(StandardCharsets.UTF_8));
            boolean threw = false;
            try {
                CloneCompatModeFile.set(dir, "com.phoenix.read", 0, true, true, false, 1L);
            } catch (IllegalStateException expected) {
                threw = true;
            }
            check(threw, "corrupted config fails closed instead of overwriting");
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
