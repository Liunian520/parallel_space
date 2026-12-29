package com.parallelspace.parallel_space;

public class CloneLaunchDiagPolicyTest {
    private static int failed = 0;

    public static void main(String[] args) {
        detectsBareApplicationFallback();
        formatsStackSummarySafely();
        boundsLifecycleLogging();
        if (failed > 0) {
            System.exit(1);
        }
        System.out.println("CloneLaunchDiagPolicyTest PASSED");
    }

    private static void detectsBareApplicationFallback() {
        check(CloneLaunchDiagPolicy.isBareApplicationClass(
                "android.app.Application", "com.dragon.read.App"),
                "detects fallback to bare Application");
        check(!CloneLaunchDiagPolicy.isBareApplicationClass(
                "com.dragon.read.App", "com.dragon.read.App"),
                "matching real Application is not fallback");
        check(!CloneLaunchDiagPolicy.isBareApplicationClass(
                "android.app.Application", "android.app.Application"),
                "app declared as base Application is not fallback");
        check(!CloneLaunchDiagPolicy.isBareApplicationClass(
                "android.app.Application", null),
                "null declared class not fallback");
    }

    private static void formatsStackSummarySafely() {
        StackTraceElement[] frames = new StackTraceElement[]{
                new StackTraceElement("com.foo.SplashActivity", "onCreate", "SplashActivity.java", 42),
                new StackTraceElement("android.os.BinderProxy", "transactNative", null, -2),
                new StackTraceElement("com.bar.Worker", "waitInit", "Worker.kt", 108)
        };
        String summary = CloneLaunchDiagPolicy.formatStackSummary(frames, 2);
        check("SplashActivity.onCreate(SplashActivity.java:42) | BinderProxy.transactNative(native)".equals(summary),
                "unexpected stack summary: " + summary);
        check("".equals(CloneLaunchDiagPolicy.formatStackSummary(null, 5)), "null stack empty");
        check("".equals(CloneLaunchDiagPolicy.formatStackSummary(frames, 0)), "zero maxFrames empty");
    }

    private static void boundsLifecycleLogging() {
        check(CloneLaunchDiagPolicy.shouldEmitLifecycleLog(0, 30), "0 < 30");
        check(CloneLaunchDiagPolicy.shouldEmitLifecycleLog(29, 30), "29 < 30");
        check(!CloneLaunchDiagPolicy.shouldEmitLifecycleLog(30, 30), "30 >= 30");
        check(!CloneLaunchDiagPolicy.shouldEmitLifecycleLog(-1, 30), "negative rejected");
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + message);
        }
    }
}
