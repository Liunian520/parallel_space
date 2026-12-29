package com.parallelspace.parallel_space;

/**
 * CloneUniversalBinderPolicy 纯 Java 单元测试。
 */
public final class CloneUniversalBinderPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        serviceEligibilityChecks();
        descriptorEligibilityChecks();
        methodClassificationChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneUniversalBinderPolicyTest ok");
    }

    private static void serviceEligibilityChecks() {
        String[] denied = {
                null,
                "",
                "   ",
                "activity",
                "activity_task",
                "package",
                "window",
                "SurfaceFlinger",
                "display",
                "input",
                "media.camera",
                "media.audio_flinger",
                "connectivity",
                "wifi",
                "input_method",
                "autofill",
                "clipboard",
                "appops",
                "location",
                "locale",
                "notification",
                "keystore",
                "android.security.keystore2",
                "credstore",
                "device_policy",
                "permissionmgr",
                "appwidget",
                "storagestats",
                "vpn_management",
                "wifiscanner",
                "vendor.qti.hardware.perf",
                "android.hardware.power.IPower/default",
                "vivo_permission_service",
                "vivo_pem",
                "vivo.display",
                "vgc_service",
                "bbk_log",
                "iqoo_perf",
        };
        for (String s : denied) {
            check(!CloneUniversalBinderPolicy.isServiceEligible(s), "denies " + s);
        }

        String[] allowed = {
                "credential",
                "adservices_manager",
                "game",
                "bluetooth_manager",
                "nfc",
                "biometric",
                "role",
                "telecom",
                "usagestats",
                "appsearch",
        };
        for (String s : allowed) {
            check(CloneUniversalBinderPolicy.isServiceEligible(s), "allows " + s);
        }
    }

    private static void descriptorEligibilityChecks() {
        check(CloneUniversalBinderPolicy.isDescriptorEligible("android.credentials.ICredentialManager"),
                "allows standard system AIDL descriptor");
        check(CloneUniversalBinderPolicy.isDescriptorEligible("android.app.locale.ILocaleManager"),
                "allows locale descriptor");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible(null), "rejects null descriptor");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible("nodots"), "rejects unqualified descriptor");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible("android.os.IServiceManager"),
                "rejects IServiceManager itself");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible("com.parallelspace.parallel_space.ICloneViewBridge"),
                "rejects own bridge descriptor");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible("top.niunaijun.blackbox.IBActivityManager"),
                "rejects Bcore descriptor");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible("android.hardware.camera.provider.ICameraProvider"),
                "rejects HAL descriptor");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible("vendor.oplus.hardware.IFoo"),
                "rejects vendor descriptor");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible("vivo.app.vgc.IVivoVgcService"),
                "rejects vivo. descriptor");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible("com.vivo.services.rms.IRMS"),
                "rejects com.vivo. descriptor");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible("com.bbk.foo.IBar"),
                "rejects com.bbk. descriptor");
        check(!CloneUniversalBinderPolicy.isDescriptorEligible("com.iqoo.foo.IBar"),
                "rejects com.iqoo. descriptor");
    }

    private static void methodClassificationChecks() {
        check(CloneUniversalBinderPolicy.shouldRewriteUidMethod("getAppDataByUid"), "rewrites ByUid");
        check(CloneUniversalBinderPolicy.shouldRewriteUidMethod("checkAttribution"), "rewrites Attribution");
        check(CloneUniversalBinderPolicy.shouldRewriteUidMethod("getPackageUid"), "rewrites PackageUid");
        check(!CloneUniversalBinderPolicy.shouldRewriteUidMethod("isSupported"), "plain query does not rewrite uid");

        check(CloneUniversalBinderPolicy.shouldRewriteUserIdMethod("getLocaleForUser"), "rewrites ForUser");
        check(CloneUniversalBinderPolicy.shouldRewriteUserIdMethod("startAsUser"), "rewrites AsUser");
        check(CloneUniversalBinderPolicy.shouldRewriteUserIdMethod("queryUserId"), "rewrites UserId");
        check(CloneUniversalBinderPolicy.shouldRewriteUserIdMethod("openWithUser"), "rewrites WithUser");

        check(CloneUniversalBinderPolicy.shouldFallbackOnSecurityException("credential", "executeGetCredential"),
                "allows SecurityException fallback on AIDL methods");
        check(!CloneUniversalBinderPolicy.shouldFallbackOnSecurityException("credential", "asBinder"),
                "never swallows asBinder");
        check(!CloneUniversalBinderPolicy.shouldFallbackOnSecurityException("credential", "toString"),
                "never swallows Object methods");

        check(CloneUniversalBinderPolicy.isServiceManagerLookupMethod("getService"), "recognizes getService");
        check(CloneUniversalBinderPolicy.isServiceManagerLookupMethod("checkService"), "recognizes checkService");
        check(CloneUniversalBinderPolicy.isServiceManagerLookupMethod("getService2"), "recognizes getService2");
        check(CloneUniversalBinderPolicy.isServiceManagerLookupMethod("checkService2"), "recognizes checkService2");
        check(!CloneUniversalBinderPolicy.isServiceManagerLookupMethod("addService"), "ignores addService");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
