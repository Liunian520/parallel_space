package com.parallelspace.parallel_space;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

/**
 * CloneNotificationRulePolicy 与 CloneNotificationRuleFile 纯 Java 单元测试。
 */
public final class CloneNotificationRulePolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        policyChecks();
        persistenceAndHistoryChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneNotificationRulePolicyTest ok");
    }

    private static void policyChecks() {
        check("微信 分身2 · 收到一条新消息".equals(CloneNotificationRulePolicy.redactedTitle("微信 分身2")), "redacted title");
        check(!CloneNotificationRulePolicy.redactedText().isEmpty(), "redacted text non-empty");
        check("a b c".equals(CloneNotificationRulePolicy.sanitizeText("  a\n  b\t c ", 50)), "normalizes whitespace");
        check("12345…".equals(CloneNotificationRulePolicy.sanitizeText("123456789", 5)), "truncates long text");

        CloneNotificationRulePolicy.HistoryItem h1 =
                new CloneNotificationRulePolicy.HistoryItem(1000L, "com.a", 0, "A", "hello", "world", false, true);
        CloneNotificationRulePolicy.HistoryItem h2 =
                new CloneNotificationRulePolicy.HistoryItem(2500L, "com.a", 0, "A", "hello", "world", false, true);
        CloneNotificationRulePolicy.HistoryItem h3 =
                new CloneNotificationRulePolicy.HistoryItem(6000L, "com.a", 0, "A", "hello", "world", false, true);
        check(CloneNotificationRulePolicy.isDuplicate(h1, h2), "dedups identical message within 3s");
        check(!CloneNotificationRulePolicy.isDuplicate(h1, h3), "keeps identical message after 3s window");
    }

    private static void persistenceAndHistoryChecks() throws Exception {
        File dir = Files.createTempDirectory("notif_rule_test").toFile();
        try {
            CloneNotificationRuleFile.setRule(dir, "com.tencent.mm", 0, true, false, true, 100L);
            long cnt = CloneNotificationRuleFile.incrementMutedCount(dir, "com.tencent.mm", 0, 200L);
            CloneNotificationRulePolicy.Rule loaded = CloneNotificationRuleFile.getRule(dir, "com.tencent.mm", 0);
            check(cnt == 1L && loaded.mute && loaded.recordHistory && loaded.mutedCount == 1L, "increments mutedCount");

            for (int i = 0; i < 210; i++) {
                CloneNotificationRuleFile.appendHistory(
                        dir,
                        new CloneNotificationRulePolicy.HistoryItem(
                                1000L + i * 5000L,
                                i % 2 == 0 ? "com.tencent.mm" : "com.eg.android.AlipayGphone",
                                i % 2,
                                "App",
                                "Title " + i,
                                "Body " + i,
                                true,
                                false));
            }
            List<CloneNotificationRulePolicy.HistoryItem> all = CloneNotificationRuleFile.listHistory(dir, "", -1, 300);
            check(all.size() == CloneNotificationRulePolicy.MAX_HISTORY_ITEMS, "caps history ring buffer at 200");
            check("Title 209".equals(all.get(0).title), "returns newest-first");

            // Dedup check
            CloneNotificationRuleFile.appendHistory(
                    dir,
                    new CloneNotificationRulePolicy.HistoryItem(
                            all.get(0).tsMs + 500L,
                            all.get(0).pkg,
                            all.get(0).userId,
                            "App",
                            "Title 209",
                            "Body 209",
                            true,
                            false));
            check(CloneNotificationRuleFile.listHistory(dir, "", -1, 300).size() == 200, "dedup skips duplicate append");

            CloneNotificationRuleFile.clearHistory(dir, "com.tencent.mm", 0);
            List<CloneNotificationRulePolicy.HistoryItem> remaining = CloneNotificationRuleFile.listHistory(dir, "", -1, 300);
            check(!remaining.isEmpty() && "com.eg.android.AlipayGphone".equals(remaining.get(0).pkg),
                    "selective clear leaves other clones intact");

            CloneNotificationRuleFile.removeRule(dir, "com.tencent.mm", 0);
            check(!CloneNotificationRulePolicy.isActive(CloneNotificationRuleFile.getRule(dir, "com.tencent.mm", 0)),
                    "removes rule cleanly");

            check(CloneNotificationRuleFile.incrementMutedCount(dir, "com.unmuted.app", 0, 100L) == 0L,
                    "incrementMutedCount returns 0 for absent rule");
            check(!CloneNotificationRuleFile.listAllRules(dir).containsKey("com.unmuted.app#0"),
                    "incrementMutedCount does not create absent rule");
            CloneNotificationRuleFile.setRule(dir, "com.unmuted.app", 0, false, true, false, 150L);
            check(CloneNotificationRuleFile.incrementMutedCount(dir, "com.unmuted.app", 0, 200L) == 0L,
                    "incrementMutedCount skips when mute=false");
            check(CloneNotificationRuleFile.getRule(dir, "com.unmuted.app", 0).mutedCount == 0L,
                    "mutedCount stays 0 when mute=false");

            String colonJson = "{\"v\":1,\"clones\":{\"com.pkg:sub#0\":[{\"tag\":\"t:1,2\",\"id\":7}]}}";
            Map<String, List<CloneNotificationIndex.Posted>> parsed = CloneNotificationIndex.parse(colonJson);
            List<CloneNotificationIndex.Posted> items = CloneNotificationIndex.list(parsed, "com.pkg:sub#0");
            check(items.size() == 1 && "t:1,2".equals(items.get(0).tag) && items.get(0).id == 7,
                    "CloneNotificationIndex parses quoted colons and commas");

            File idxFile = new File(dir, CloneNotificationIndex.FILE_NAME);
            byte[] corrupt = "broken-index".getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(idxFile)) {
                out.write(corrupt);
            }
            CloneNotificationIndex.remember(dir, "com.tencent.mm", 0, "tag1", 99);
            check(java.util.Arrays.equals(corrupt, FileIoCompat.readAllBytes(idxFile)),
                    "corrupt CloneNotificationIndex file is not overwritten on remember");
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
