package com.parallelspace.parallel_space;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 跨机型、Android 8–17 适配与关键防崩契约检查。不需要 Android SDK。
 *
 * <p>在仓库根目录：
 * javac -encoding UTF-8 --release 17 -d /tmp/ps-oem android/app/src/test/java/com/parallelspace/parallel_space/OemCompatAuditTest.java
 * java -cp /tmp/ps-oem com.parallelspace.parallel_space.OemCompatAuditTest
 */
public final class OemCompatAuditTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        manifestQueriesAndTrampolineTheme();
        oemAdapterFallbackTypoAndAndroid17Note();
        mockLocationIsolatesProviders();
        shortcutsLaunchOffMainThread();
        virtualEngineNullableInstallResult();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("OemCompatAuditTest OK");
    }

    private static void manifestQueriesAndTrampolineTheme() throws Exception {
        String manifest = Files.readString(Path.of("android/app/src/main/AndroidManifest.xml"));
        String[] requiredQueries = {
            "com.samsung.android.sm_cn",
            "com.coloros.oppoguardelf",
            "com.oneplus.security",
            "com.vivo.abe",
            "com.oplus.accessibility",
            "com.coloros.accessibility",
            "com.samsung.accessibility",
            "moe.shizuku.privileged.api",
        };
        for (String pkg : requiredQueries) {
            check(manifest.contains("<package android:name=\"" + pkg + "\"/>"),
                "AndroidManifest <queries> missing " + pkg);
        }
        int start = manifest.indexOf("android:name=\".ShortcutTrampolineActivity\"");
        check(start > 0, "ShortcutTrampolineActivity declared");
        int end = manifest.indexOf("/>", start);
        String block = manifest.substring(start, end);
        check(block.contains("Theme.Translucent.NoTitleBar"),
            "ShortcutTrampolineActivity must use Translucent.NoTitleBar");
        check(!block.contains("Theme.NoDisplay"),
            "ShortcutTrampolineActivity must not use Theme.NoDisplay with async finish");
    }

    private static void oemAdapterFallbackTypoAndAndroid17Note() throws Exception {
        String oem = Files.readString(
            Path.of("android/app/src/main/kotlin/com/parallelspace/parallel_space/OemAdapter.kt"));
        check(!oem.contains("应用电量管理管理"), "OemAdapter typo fixed");
        check(oem.contains("maker(\"xiaomi\", \"redmi\", \"poco\")"),
            "OemAdapter has Xiaomi/Redmi/POCO fallback");
        check(oem.contains("sdk >= 37"), "OemAdapter documents Android 17 support");
    }

    private static void mockLocationIsolatesProviders() throws Exception {
        String mock = Files.readString(
            Path.of("android/app/src/main/kotlin/com/parallelspace/parallel_space/MockLocationService.kt"));
        check(mock.contains("ProviderProperties"), "MockLocationService uses ProviderProperties on API 31+");
        check(mock.contains("activeProviders"), "MockLocationService tracks working providers per device");
    }

    private static void shortcutsLaunchOffMainThread() throws Exception {
        String sc = Files.readString(
            Path.of("android/app/src/main/kotlin/com/parallelspace/parallel_space/Shortcuts.kt"));
        int start = sc.indexOf("class ShortcutTrampolineActivity");
        check(start > 0, "ShortcutTrampolineActivity exists");
        String cls = sc.substring(start);
        check(cls.contains("Thread(") && cls.contains("runOnUiThread"),
            "ShortcutTrampolineActivity runs launch off UI thread");
        check(cls.contains("!isFinishing && !isDestroyed"),
            "ShortcutTrampolineActivity guards finish on UI thread");
    }

    private static void virtualEngineNullableInstallResult() throws Exception {
        String ve = Files.readString(
            Path.of("android/app/src/main/kotlin/com/parallelspace/parallel_space/VirtualEngine.kt"));
        int start = ve.indexOf("fun installFromFile");
        check(start > 0, "installFromFile exists");
        String body = ve.substring(start, Math.min(ve.length(), start + 700));
        check(body.contains("InstallResult?") && body.contains("if (result == null)"),
            "installFromFile handles nullable InstallResult");
    }

    private static void check(boolean ok, String msg) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + msg);
        }
    }
}
