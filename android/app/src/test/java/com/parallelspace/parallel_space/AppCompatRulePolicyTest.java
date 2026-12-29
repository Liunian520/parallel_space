package com.parallelspace.parallel_space;

import java.io.File;
import java.nio.file.Files;

/**
 * AppCompatRulePolicy、AppCompatRuleFile 与 CloneCompatModeFile.getEffective 优先级单元测试。
 */
public final class AppCompatRulePolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        parseChecks();
        fileAndPrecedenceChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("AppCompatRulePolicyTest ok");
    }

    private static void parseChecks() {
        check(AppCompatRulePolicy.parseRulesJson("").version == 0, "empty json returns empty rules");
        check(AppCompatRulePolicy.parseRulesJson("{bad json").version == 0, "invalid json returns empty rules");

        String raw = "{"
                + "\"version\":4,"
                + "\"apps\":{"
                + "\"com.phoenix.read\":{\"compatMode\":true,\"universalBinderGuard\":true,\"skipWindowInsets\":true,\"recommendShizuku\":false,\"note\":\"优化播放页沉浸式与开屏\"},"
                + "\"../unsafe\":{\"compatMode\":true},"
                + "\"com.bank.secure\":{\"compatMode\":true,\"universalBinderGuard\":false,\"recommendShizuku\":true,\"note\":\"强风控金融建议走原生引擎\"}"
                + "}"
                + "}";
        AppCompatRulePolicy.ParsedRules parsed = AppCompatRulePolicy.parseRulesJson(raw);
        check(parsed.version == 4, "parses version");
        check(parsed.apps.size() == 2, "filters out unsafe package names");
        AppCompatRulePolicy.AppRule r1 = parsed.apps.get("com.phoenix.read");
        check(r1 != null && r1.compatMode && r1.universalBinderGuard && r1.skipWindowInsets && !r1.recommendShizuku,
                "parses fields accurately");
        AppCompatRulePolicy.AppRule r2 = parsed.apps.get("com.bank.secure");
        check(r2 != null && !r2.universalBinderGuard && r2.recommendShizuku,
                "respects universalBinderGuard=false and recommendShizuku=true");
    }

    private static void fileAndPrecedenceChecks() throws Exception {
        File dir = Files.createTempDirectory("app_compat_rule_test").toFile();
        try {
            String raw = "{\"version\":3,\"apps\":{\"com.demo.cloud\":{\"compatMode\":true,\"universalBinderGuard\":true,\"skipWindowInsets\":true,\"recommendShizuku\":false,\"note\":\"云端预设\"}}}";
            AppCompatRulePolicy.ParsedRules saved = AppCompatRuleFile.save(dir, raw);
            check(saved.version == 3 && AppCompatRuleFile.version(dir) == 3, "saves and caches version");

            // 1. No local override -> cloud rule takes effect
            CloneCompatModePolicy.Record eff1 = CloneCompatModeFile.getEffective(dir, "com.demo.cloud", 0);
            check(eff1.compatMode && eff1.skipWindowInsets && !eff1.userExplicit,
                    "cloud rule applies when no local override exists");
            check(!CloneCompatModeFile.hasLocalOverride(dir, "com.demo.cloud", 0),
                    "hasLocalOverride is false for cloud-only rule");

            // 2. User explicitly resets back to defaults -> user override wins over cloud rule!
            CloneCompatModeFile.set(dir, "com.demo.cloud", 0, false, true, false, 5000L);
            check(CloneCompatModeFile.hasLocalOverride(dir, "com.demo.cloud", 0),
                    "explicit user reset persisted when cloud rule exists");
            CloneCompatModePolicy.Record eff2 = CloneCompatModeFile.getEffective(dir, "com.demo.cloud", 0);
            check(!eff2.compatMode && eff2.universalBinderGuard && !eff2.skipWindowInsets && eff2.userExplicit,
                    "explicit user override takes precedence over cloud rule");

            // 3. Another userId without local override still inherits cloud rule
            CloneCompatModePolicy.Record effOther = CloneCompatModeFile.getEffective(dir, "com.demo.cloud", 1);
            check(effOther.compatMode && effOther.skipWindowInsets,
                    "other userId still inherits cloud rule");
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
