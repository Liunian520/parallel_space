package com.parallelspace.parallel_space;

import java.io.File;
import java.nio.file.Files;
import java.util.Map;

/**
 * CloneEnvPolicy 与 CloneEnvFile 纯 Java 单元测试。
 */
public final class CloneEnvPolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        localeAndTimeZoneChecks();
        presetAndFileRoundtripChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneEnvPolicyTest ok");
    }

    private static void localeAndTimeZoneChecks() {
        check("en-US".equals(CloneEnvPolicy.normalizeLocaleTag(" en_us ")), "normalizes en_us -> en-US");
        check("zh-Hans-CN".equals(CloneEnvPolicy.normalizeLocaleTag("zh_hans_cn")), "normalizes script+region");
        check("ja-JP".equals(CloneEnvPolicy.normalizeLocaleTag("JA-jp")), "normalizes ja-JP");
        check("".equals(CloneEnvPolicy.normalizeLocaleTag("invalid locale!")), "rejects invalid locale");

        check("Asia/Tokyo".equals(CloneEnvPolicy.normalizeTimeZoneId("asia/tokyo")), "canonicalizes Asia/Tokyo");
        check("America/New_York".equals(CloneEnvPolicy.normalizeTimeZoneId("America/New_York")), "accepts America/New_York");
        check("UTC".equals(CloneEnvPolicy.normalizeTimeZoneId("utc")), "accepts UTC");
        check("".equals(CloneEnvPolicy.normalizeTimeZoneId("Mars/Olympus")), "rejects invalid timezone");
    }

    private static void presetAndFileRoundtripChecks() throws Exception {
        check(CloneEnvPolicy.presets().size() >= 6, "includes global region presets");
        File dir = Files.createTempDirectory("env_test").toFile();
        try {
            CloneEnvPolicy.Record def = CloneEnvFile.get(dir, "com.tencent.mm", 0);
            check(!CloneEnvPolicy.isActive(def), "default is inactive");

            CloneEnvPolicy.Record saved = CloneEnvFile.set(dir, "com.tencent.mm", 1, true, "ja_jp", "asia/tokyo", 1234L);
            check(saved.secureScreen && "ja-JP".equals(saved.localeTag) && "Asia/Tokyo".equals(saved.timeZoneId),
                    "normalizes saved record");

            CloneEnvPolicy.Record loaded = CloneEnvFile.get(dir, "com.tencent.mm", 1);
            check(loaded.secureScreen && "ja-JP".equals(loaded.localeTag) && "Asia/Tokyo".equals(loaded.timeZoneId),
                    "reloads persisted record");
            check(!CloneEnvFile.get(dir, "com.tencent.mm", 0).secureScreen, "other userId isolated");

            Map<String, CloneEnvPolicy.Record> all = CloneEnvFile.listAll(dir);
            check(all.size() == 1 && all.containsKey("com.tencent.mm#1"), "lists active clones");

            CloneEnvFile.set(dir, "com.tencent.mm", 1, false, "", "", 2000L);
            check(CloneEnvFile.listAll(dir).isEmpty(), "cleans inactive entries on reset");

            CloneEnvFile.set(dir, "com.tencent.mm", 2, true, "", "", 3000L);
            CloneEnvFile.remove(dir, "com.tencent.mm", 2);
            check(CloneEnvFile.listAll(dir).isEmpty(), "remove deletes clone env entry");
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
