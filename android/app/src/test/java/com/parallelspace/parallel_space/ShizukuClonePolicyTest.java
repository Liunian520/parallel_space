package com.parallelspace.parallel_space;

import java.util.List;

/**
 * ShizukuClonePolicy 纯 Java 单元测试。
 */
public final class ShizukuClonePolicyTest {
    private static int failed;

    public static void main(String[] args) {
        parseUsersAndPackages();
        commandBuilderValidation();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("ShizukuClonePolicyTest ok");
    }

    private static void parseUsersAndPackages() {
        String rawUsers = "Users:\n"
                + "\tUserInfo{0:Owner:4c13} running\n"
                + "\tUserInfo{999:CloneApp:1000010} running\n"
                + "\tUserInfo{11:WorkProfile:1000030}\n";
        List<ShizukuClonePolicy.SystemUser> users = ShizukuClonePolicy.parsePmUsers(rawUsers);
        check(users.size() == 3, "parses all 3 users");
        check("system".equals(users.get(0).kind), "user 0 classified as system");
        check(users.get(1).id == 999 && "clone".equals(users.get(1).kind), "user 999 classified as clone");
        check(users.get(2).id == 11 && "managed".equals(users.get(2).kind), "flag 0x20 classified as managed");

        String rawPkgs = "package:com.tencent.mm\npackage:bad;rm -rf /\npackage:com.eg.android.AlipayGphone\n";
        List<String> pkgs = ShizukuClonePolicy.parsePmPackages(rawPkgs);
        check(pkgs.size() == 2 && "com.eg.android.AlipayGphone".equals(pkgs.get(0)) && "com.tencent.mm".equals(pkgs.get(1)),
                "parses and validates package list without unsafe entries");
    }

    private static void commandBuilderValidation() {
        String[] inst = ShizukuClonePolicy.buildInstallExistingCmd("com.tencent.mm", 999);
        check(inst.length == 5 && "install-existing".equals(inst[1]) && "999".equals(inst[3]) && "com.tencent.mm".equals(inst[4]),
                "builds install-existing argv array");

        String[] launch = ShizukuClonePolicy.buildLaunchCmd("com.tencent.mm/.ui.LauncherUI", 10);
        check(launch.length == 6 && "am".equals(launch[0]) && "com.tencent.mm/.ui.LauncherUI".equals(launch[5]),
                "builds launch argv array");

        checkThrows(new Runnable() {
            @Override
            public void run() {
                ShizukuClonePolicy.buildInstallExistingCmd("com.tencent.mm;id", 999);
            }
        }, "rejects shell metacharacters in pkg");
        checkThrows(new Runnable() {
            @Override
            public void run() {
                ShizukuClonePolicy.buildInstallExistingCmd("com.tencent.mm", 0);
            }
        }, "rejects user 0 for clone ops");
        checkThrows(new Runnable() {
            @Override
            public void run() {
                ShizukuClonePolicy.buildLaunchCmd("com.tencent.mm/bad$act;ls", 10);
            }
        }, "rejects shell metacharacters in component");
    }

    private static void checkThrows(Runnable r, String msg) {
        boolean threw = false;
        try {
            r.run();
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check(threw, msg);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
