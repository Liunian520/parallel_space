package com.parallelspace.parallel_space;

/**
 * CloneLoginCompatPolicy 纯 Java 单元测试（不依赖 Android SDK）。
 */
public final class CloneLoginCompatPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        packageAndArgChecks();
        bindServiceAndWebViewChecks();
        uidUserIdAndRetryChecks();
        safeFallbackReturnChecks();
        splitOtpClearChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneLoginCompatPolicyTest ok");
    }

    private static void packageAndArgChecks() {
        check(CloneLoginCompatPolicy.isGuestPackage(
                        "com.phoenix.read", "com.phoenix.read", "com.parallelspace.parallel_space"),
                "guest matches");
        check(!CloneLoginCompatPolicy.isGuestPackage(
                        "com.parallelspace.parallel_space", "com.phoenix.read", "com.parallelspace.parallel_space"),
                "host not treated as guest");
        check(!CloneLoginCompatPolicy.isGuestPackage(null, "com.phoenix.read", "com.parallelspace.parallel_space"),
                "null not treated as guest");
        check(!CloneLoginCompatPolicy.isGuestPackage(
                        "com.parallelspace.parallel_space",
                        "com.parallelspace.parallel_space",
                        "com.parallelspace.parallel_space"),
                "same pkg as host skipped");

        check("com.parallelspace.parallel_space".equals(
                        CloneLoginCompatPolicy.sanitizePackageArg(
                                "com.phoenix.read", "com.phoenix.read", "com.parallelspace.parallel_space")),
                "guest rewritten to host");
        check("com.google.android.webview".equals(
                        CloneLoginCompatPolicy.sanitizePackageArg(
                                "com.google.android.webview", "com.phoenix.read", "com.parallelspace.parallel_space")),
                "unrelated third-party pkg untouched");

        Object[] bindServiceArgs = new Object[]{
                "caller", "token", "intent", null, "conn", 1, "com.phoenix.read", 0
        };
        check(CloneLoginCompatPolicy.findCallingPackageArgIndex(
                        bindServiceArgs, 5, "com.phoenix.read", "com.parallelspace.parallel_space") == 6,
                "bindService finds callingPackage at index 6");

        Object[] bindIsolatedArgs = new Object[]{
                "caller", "token", "intent", null, "conn", 0x80000001, "sandboxed_process0", "com.phoenix.read", 0
        };
        check(CloneLoginCompatPolicy.findCallingPackageArgIndex(
                        bindIsolatedArgs, 5, "com.phoenix.read", "com.parallelspace.parallel_space") == 7,
                "bindIsolatedService skips instanceName at 6 and finds callingPackage at 7");
    }

    private static void bindServiceAndWebViewChecks() {
        check(CloneLoginCompatPolicy.isWebViewPackage("com.google.android.webview"), "google webview");
        check(CloneLoginCompatPolicy.isWebViewPackage("com.google.android.webview.beta"), "google webview beta");
        check(CloneLoginCompatPolicy.isWebViewPackage("com.android.webview"), "aosp webview");
        check(CloneLoginCompatPolicy.isWebViewPackage("com.android.chrome"), "chrome webview");
        check(CloneLoginCompatPolicy.isWebViewPackage("com.miui.webview"), "miui webview");
        check(CloneLoginCompatPolicy.isWebViewPackage("com.huawei.webview"), "huawei webview");
        check(!CloneLoginCompatPolicy.isWebViewPackage("com.phoenix.read"), "guest app is not webview");

        check(!CloneLoginCompatPolicy.isExternalBindService(true, "com.phoenix.read", "com.phoenix.read"),
                "resolved in clone is internal");
        check(CloneLoginCompatPolicy.isExternalBindService(false, "com.google.android.webview", "com.phoenix.read"),
                "unresolved webview service is external");
        check(CloneLoginCompatPolicy.isExternalBindService(false, "", "com.phoenix.read"),
                "unresolved implicit service treated as external");
    }

    private static void uidUserIdAndRetryChecks() {
        check(CloneLoginCompatPolicy.shouldRewriteUidMethod("getActiveNetworkInfoForUid"), "ForUid rewrites uid");
        check(CloneLoginCompatPolicy.shouldRewriteUidMethod("getRedactedNetworkCapabilitiesForPackage"),
                "ForPackage rewrites uid");
        check(!CloneLoginCompatPolicy.shouldRewriteUidMethod("registerNetworkCallback"),
                "registerNetworkCallback does not rewrite int flags as uid");
        check(!CloneLoginCompatPolicy.shouldRewriteUidMethod("getNetworkInfo"),
                "getNetworkInfo does not rewrite networkType int as uid");

        check(CloneLoginCompatPolicy.shouldRewriteUserIdMethod("bindIsolatedService"), "bind rewrites userId");
        check(CloneLoginCompatPolicy.shouldRewriteUserIdMethod("getPrimaryClip"), "clip rewrites userId");
        check(CloneLoginCompatPolicy.shouldRewriteUserIdMethod("startSession"), "session rewrites userId");
        check(!CloneLoginCompatPolicy.shouldRewriteUserIdMethod("getAllNetworks"), "getAllNetworks not userId");

        check(CloneLoginCompatPolicy.shouldRetryWithoutAttributionTag(
                        new SecurityException("Package mismatch")),
                "direct SecurityException retries");
        check(CloneLoginCompatPolicy.shouldRetryWithoutAttributionTag(
                        new RuntimeException(new SecurityException("bad tag"))),
                "wrapped SecurityException retries");
        check(CloneLoginCompatPolicy.shouldRetryWithoutAttributionTag(
                        new IllegalArgumentException("AttributionTag foo does not belong to package")),
                "attribution mismatch message retries");
        check(!CloneLoginCompatPolicy.shouldRetryWithoutAttributionTag(
                        new IllegalStateException("remote process died")),
                "unrelated IllegalStateException does not retry");
    }

    private static void safeFallbackReturnChecks() {
        check(Boolean.FALSE.equals(CloneLoginCompatPolicy.safeFallbackReturn(boolean.class)), "boolean -> false");
        check(Boolean.FALSE.equals(CloneLoginCompatPolicy.safeFallbackReturn(Boolean.class)), "Boolean -> false");
        check(Integer.valueOf(0).equals(CloneLoginCompatPolicy.safeFallbackReturn(int.class)), "int -> 0");
        check(Integer.valueOf(0).equals(CloneLoginCompatPolicy.safeFallbackReturn(Integer.class)), "Integer -> 0");
        check(Long.valueOf(0L).equals(CloneLoginCompatPolicy.safeFallbackReturn(long.class)), "long -> 0L");
        check(Float.valueOf(0f).equals(CloneLoginCompatPolicy.safeFallbackReturn(float.class)), "float -> 0f");
        check(Double.valueOf(0d).equals(CloneLoginCompatPolicy.safeFallbackReturn(double.class)), "double -> 0d");

        Object arr = CloneLoginCompatPolicy.safeFallbackReturn(String[].class);
        check(arr instanceof String[] && ((String[]) arr).length == 0, "array -> empty typed array");

        check(CloneLoginCompatPolicy.safeFallbackReturn(Object.class) == null,
                "reference return type returns null, never Integer(0)");
        check(CloneLoginCompatPolicy.safeFallbackReturn(String.class) == null,
                "String return type returns null");
        check(CloneLoginCompatPolicy.safeFallbackReturn(void.class) == null,
                "void return type returns null");
    }

    private static void splitOtpClearChecks() {
        check(CloneLoginCompatPolicy.shouldSkipClearForSplitBox(true, ""), "split + empty skips clear");
        check(CloneLoginCompatPolicy.shouldSkipClearForSplitBox(true, null), "split + null skips clear");
        check(!CloneLoginCompatPolicy.shouldSkipClearForSplitBox(true, "9"), "split + existing digit clears first");
        check(!CloneLoginCompatPolicy.shouldSkipClearForSplitBox(false, ""), "single box always clears first");
    }

    private static void check(boolean cond, String label) {
        if (!cond) {
            failed++;
            System.err.println("FAIL: " + label);
        }
    }
}
