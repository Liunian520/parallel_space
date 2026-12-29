package com.parallelspace.parallel_space;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class CloneSplitApkPolicyTest {
    private static int failed = 0;

    public static void main(String[] args) {
        validatesSplitApkPaths();
        selectsPreferredAbiAndExtractsSoEntries();
        rejectsTraversalAndNestedPaths();
        if (failed > 0) {
            System.exit(1);
        }
        System.out.println("CloneSplitApkPolicyTest PASSED");
    }

    private static void validatesSplitApkPaths() {
        check(CloneSplitApkPolicy.isSplitApkPath("/data/app/split_config.arm64_v8a.apk"), "valid split apk");
        check(!CloneSplitApkPolicy.isSplitApkPath(null), "null not split apk");
        check(!CloneSplitApkPolicy.isSplitApkPath("/data/app/lib.so"), "non-apk rejected");
    }

    private static void selectsPreferredAbiAndExtractsSoEntries() {
        List<String> entries = Arrays.asList(
                "AndroidManifest.xml",
                "lib/armeabi-v7a/libkeva.so",
                "lib/arm64-v8a/libkeva.so",
                "lib/arm64-v8a/libmetasec_ml.so"
        );
        String abi = CloneSplitApkPolicy.selectBestAbiForZipEntries(
                new String[]{"arm64-v8a", "armeabi-v7a"}, entries);
        check("arm64-v8a".equals(abi), "selects arm64-v8a first");

        String v7 = CloneSplitApkPolicy.selectBestAbiForZipEntries(
                new String[]{"x86_64", "armeabi-v7a"}, entries);
        check("armeabi-v7a".equals(v7), "falls back to armeabi-v7a");

        check(CloneSplitApkPolicy.selectBestAbiForZipEntries(
                new String[]{"arm64-v8a"}, Collections.singletonList("AndroidManifest.xml")) == null,
                "returns null when no matching abi");

        check("libkeva.so".equals(CloneSplitApkPolicy.soFileName("lib/arm64-v8a/libkeva.so")),
                "extracts basename");
    }

    private static void rejectsTraversalAndNestedPaths() {
        check(!CloneSplitApkPolicy.shouldExtractSoEntry("lib/arm64-v8a/../libfoo.so", "arm64-v8a"),
                "rejects .. traversal");
        check(!CloneSplitApkPolicy.shouldExtractSoEntry("lib/arm64-v8a/sub/libfoo.so", "arm64-v8a"),
                "rejects nested subdir");
        check(!CloneSplitApkPolicy.shouldExtractSoEntry("lib/arm64-v8a/readme.txt", "arm64-v8a"),
                "rejects non-.so");
        check(CloneSplitApkPolicy.soFileName("lib/../bad.so") == null, "soFileName rejects ..");
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + message);
        }
    }
}
