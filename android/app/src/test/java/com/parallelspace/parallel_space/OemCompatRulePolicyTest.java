package com.parallelspace.parallel_space;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/**
 * OemCompatRulePolicy 与 OemCompatRuleFile 纯 Java 单元测试。
 */
public final class OemCompatRulePolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        String sample = "{\"version\":4,\"families\":{"
                + "\"XIAOMI\":{"
                + "\"autostart\":["
                + "{\"pkg\":\"com.miui.securitycenter\",\"cls\":\"com.miui.permcenter.autostart.AutoStartManagementActivity\"},"
                + "{\"action\":\"javascript:alert(1)\"},"
                + "{\"pkg\":\"bad;rm\",\"cls\":\"com.evil.Act\"}"
                + "],"
                + "\"overlay\":[{\"action\":\"android.settings.action.MANAGE_OVERLAY_PERMISSION\"}]"
                + "},"
                + "\"UNKNOWN_BRAND\":{\"autostart\":[{\"pkg\":\"a.b\",\"cls\":\"a.b.C\"}]}"
                + "}}";
        OemCompatRulePolicy.ParsedRules parsed = OemCompatRulePolicy.parseRulesJson(sample);
        check(parsed.version == 4, "parses version");
        check(parsed.families.size() == 1 && parsed.families.containsKey("XIAOMI"), "ignores unknown family");
        List<OemCompatRulePolicy.IntentRule> autoRules = parsed.families.get("XIAOMI").get("autostart");
        check(autoRules != null && autoRules.size() == 1 && "component".equals(autoRules.get(0).type),
                "filters out unsafe javascript/shell rules and keeps valid component");
        List<OemCompatRulePolicy.IntentRule> ovRules = parsed.families.get("XIAOMI").get("overlay");
        check(ovRules != null && ovRules.size() == 1 && "action".equals(ovRules.get(0).type),
                "keeps valid android.settings action rule");

        File dir = Files.createTempDirectory("oem_rules_test").toFile();
        try {
            check(OemCompatRuleFile.getVersion(dir) == 0, "missing store returns version 0");
            OemCompatRuleFile.save(dir, sample);
            check(OemCompatRuleFile.getVersion(dir) == 4, "saves and reloads version 4");
            List<OemCompatRulePolicy.IntentRule> loaded = OemCompatRuleFile.getRules(dir, "xiaomi", "AUTOSTART");
            check(loaded.size() == 1 && "com.miui.securitycenter".equals(loaded.get(0).pkg),
                    "lookup normalizes family/check case");
        } finally {
            deleteRec(dir);
        }

        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("OemCompatRulePolicyTest ok");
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
