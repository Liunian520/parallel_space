package com.parallelspace.parallel_space;

public class CloneProviderPolicyTest {
    private static int failed = 0;

    public static void main(String[] args) {
        detectsAntiDetectProviders();
        allowsValidSameProcessGuestProvider();
        rejectsSystemProxyAndMismatchedPackages();
        if (failed > 0) {
            System.exit(1);
        }
        System.out.println("CloneProviderPolicyTest PASSED");
    }

    private static void detectsAntiDetectProviders() {
        check(CloneProviderPolicy.isAntiDetectProviderName("com.foo.HadesProvider"), "hades detected");
        check(CloneProviderPolicy.isAntiDetectProviderName("com.bar.VirtualDetectInitProvider"), "virtualdetect detected");
        check(CloneProviderPolicy.isAntiDetectProviderName("com.x.SecurityGuardProvider"), "securityguard detected");
        check(!CloneProviderPolicy.isAntiDetectProviderName("com.bytedance.keva.KevaProvider"), "KevaProvider allowed");
        check(!CloneProviderPolicy.isAntiDetectProviderName(null), "null safe");
    }

    private static void allowsValidSameProcessGuestProvider() {
        check(CloneProviderPolicy.shouldAttemptSameProcessFallback(
                "com.phoenix.read.bytedance.tt_file_provider",
                "com.parallelspace.parallel_space",
                "com.phoenix.read",
                "com.phoenix.read",
                "androidx.core.content.FileProvider"
        ), "guest own provider allowed");
    }

    private static void rejectsSystemProxyAndMismatchedPackages() {
        check(!CloneProviderPolicy.shouldAttemptSameProcessFallback(
                "com.parallelspace.parallel_space.proxy_content_provider_bridge",
                "com.parallelspace.parallel_space",
                "com.phoenix.read",
                "com.phoenix.read",
                "com.parallelspace.parallel_space.CloneBridgeProvider"
        ), "proxy authority rejected");
        check(!CloneProviderPolicy.shouldAttemptSameProcessFallback(
                "settings",
                "com.parallelspace.parallel_space",
                "com.phoenix.read",
                "com.phoenix.read",
                "android.provider.Settings"
        ), "settings authority rejected");
        check(!CloneProviderPolicy.shouldAttemptSameProcessFallback(
                "com.google.android.gms.phenotype",
                "com.parallelspace.parallel_space",
                "com.phoenix.read",
                "com.phoenix.read",
                "com.google.Provider"
        ), "gms authority rejected");
        check(!CloneProviderPolicy.shouldAttemptSameProcessFallback(
                "com.other.app.provider",
                "com.parallelspace.parallel_space",
                "com.other.app",
                "com.phoenix.read",
                "com.other.Provider"
        ), "other package rejected");
        check(!CloneProviderPolicy.shouldAttemptSameProcessFallback(
                "com.phoenix.read.hades",
                "com.parallelspace.parallel_space",
                "com.phoenix.read",
                "com.phoenix.read",
                "com.sec.HadesProvider"
        ), "anti-detect class rejected");
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + message);
        }
    }
}
