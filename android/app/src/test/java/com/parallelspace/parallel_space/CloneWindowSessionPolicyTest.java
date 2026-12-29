package com.parallelspace.parallel_space;

/**
 * {@link CloneWindowSessionPolicy} 的纯 Java 单元测试。
 */
public final class CloneWindowSessionPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        classifiesLegacyAndModernOverlayTypes();
        identifiesWindowAddAndLayoutMethods();
        leavesBaseApplicationWindowsUntouched();
        attachesTokenToSubWindowsOnlyWhenMissing();
        plansLegacyAndModernOverlaysOnApi26Plus();
        evaluatesAppPanelRetryConditions();
        preservesExplicitTokenToastAndRetriesNegativeAddCodes();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneWindowSessionPolicyTest OK");
    }

    private static void classifiesLegacyAndModernOverlayTypes() {
        check(CloneWindowSessionPolicy.isLegacyOverlayType(CloneWindowSessionPolicy.TYPE_PHONE), "TYPE_PHONE is legacy");
        check(CloneWindowSessionPolicy.isLegacyOverlayType(CloneWindowSessionPolicy.TYPE_SYSTEM_ALERT), "TYPE_SYSTEM_ALERT is legacy");
        check(CloneWindowSessionPolicy.isLegacyOverlayType(CloneWindowSessionPolicy.TYPE_TOAST), "TYPE_TOAST is legacy");
        check(CloneWindowSessionPolicy.isLegacyOverlayType(CloneWindowSessionPolicy.TYPE_SYSTEM_OVERLAY), "TYPE_SYSTEM_OVERLAY is legacy");
        check(CloneWindowSessionPolicy.isLegacyOverlayType(CloneWindowSessionPolicy.TYPE_PRIORITY_PHONE), "TYPE_PRIORITY_PHONE is legacy");
        check(CloneWindowSessionPolicy.isLegacyOverlayType(CloneWindowSessionPolicy.TYPE_SYSTEM_ERROR), "TYPE_SYSTEM_ERROR is legacy");
        check(!CloneWindowSessionPolicy.isLegacyOverlayType(CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY), "2038 is not legacy");
        check(!CloneWindowSessionPolicy.isLegacyOverlayType(1), "TYPE_BASE_APPLICATION is not legacy");

        check(CloneWindowSessionPolicy.isOverlayOrToastType(CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY), "2038 is overlay");
        check(CloneWindowSessionPolicy.isOverlayOrToastType(CloneWindowSessionPolicy.TYPE_TOAST), "TYPE_TOAST is overlay/toast");
        check(!CloneWindowSessionPolicy.isOverlayOrToastType(CloneWindowSessionPolicy.TYPE_APPLICATION_PANEL), "panel is not overlay");
    }

    private static void identifiesWindowAddAndLayoutMethods() {
        check(CloneWindowSessionPolicy.isWindowAddMethod("addToDisplay"), "addToDisplay");
        check(CloneWindowSessionPolicy.isWindowAddMethod("addToDisplayAsUser"), "addToDisplayAsUser");
        check(CloneWindowSessionPolicy.isWindowAddMethod("addToDisplayWithoutInputChannel"), "addToDisplayWithoutInputChannel");
        check(CloneWindowSessionPolicy.isWindowAddMethod("add"), "add");
        check(CloneWindowSessionPolicy.isWindowAddMethod("addWithoutInputChannel"), "addWithoutInputChannel");
        check(!CloneWindowSessionPolicy.isWindowAddMethod("relayout"), "relayout is not add");
        check(!CloneWindowSessionPolicy.isWindowAddMethod(null), "null method");

        check(CloneWindowSessionPolicy.isWindowLayoutMethod("addToDisplayWithoutInputChannel"), "layout covers add");
        check(CloneWindowSessionPolicy.isWindowLayoutMethod("relayout"), "layout covers relayout");
        check(CloneWindowSessionPolicy.isWindowLayoutMethod("relayoutAsync"), "layout covers relayoutAsync");
        check(!CloneWindowSessionPolicy.isWindowLayoutMethod("remove"), "remove is not layout");
    }

    private static void leavesBaseApplicationWindowsUntouched() {
        for (int t : new int[]{1, 2, 99}) {
            CloneWindowSessionPolicy.WindowFixPlan p = CloneWindowSessionPolicy.planWindowParams(t, 35, false, false, true);
            check(!p.changed && !p.attachActivityToken && p.targetType == t, "app window unchanged for " + t);
        }
    }

    private static void attachesTokenToSubWindowsOnlyWhenMissing() {
        CloneWindowSessionPolicy.WindowFixPlan missing =
                CloneWindowSessionPolicy.planWindowParams(1002, 35, false, false, true);
        check(missing.changed && missing.attachActivityToken && missing.targetType == 1002, "missing subwindow token gets activity token");

        CloneWindowSessionPolicy.WindowFixPlan present =
                CloneWindowSessionPolicy.planWindowParams(1002, 35, false, true, true);
        check(!present.changed && !present.attachActivityToken && present.targetType == 1002, "explicit subwindow token kept");

        CloneWindowSessionPolicy.WindowFixPlan noAct =
                CloneWindowSessionPolicy.planWindowParams(1002, 35, false, false, false);
        check(!noAct.changed && !noAct.attachActivityToken, "no active activity leaves unchanged");
    }

    private static void plansLegacyAndModernOverlaysOnApi26Plus() {
        CloneWindowSessionPolicy.WindowFixPlan legacyWithPerm =
                CloneWindowSessionPolicy.planWindowParams(CloneWindowSessionPolicy.TYPE_SYSTEM_ALERT, 34, true, false, true);
        check(legacyWithPerm.changed && !legacyWithPerm.attachActivityToken
                        && legacyWithPerm.targetType == CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY,
                "legacy overlay upgrades to 2038 when overlay granted");

        CloneWindowSessionPolicy.WindowFixPlan legacyNoPermWithAct =
                CloneWindowSessionPolicy.planWindowParams(CloneWindowSessionPolicy.TYPE_TOAST, 35, false, false, true);
        check(legacyNoPermWithAct.changed && legacyNoPermWithAct.attachActivityToken
                        && legacyNoPermWithAct.targetType == CloneWindowSessionPolicy.TYPE_APPLICATION_PANEL,
                "legacy overlay/toast downgrades to panel when overlay denied and activity active");

        CloneWindowSessionPolicy.WindowFixPlan legacyNoPermNoAct =
                CloneWindowSessionPolicy.planWindowParams(CloneWindowSessionPolicy.TYPE_PHONE, 35, false, false, false);
        check(legacyNoPermNoAct.changed && !legacyNoPermNoAct.attachActivityToken
                        && legacyNoPermNoAct.targetType == CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY,
                "legacy overlay without activity moves to 2038");

        CloneWindowSessionPolicy.WindowFixPlan modernNoPermWithAct =
                CloneWindowSessionPolicy.planWindowParams(CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY, 36, false, false, true);
        check(modernNoPermWithAct.changed && modernNoPermWithAct.attachActivityToken
                        && modernNoPermWithAct.targetType == CloneWindowSessionPolicy.TYPE_APPLICATION_PANEL,
                "2038 without perm downgrades to panel when activity active");

        CloneWindowSessionPolicy.WindowFixPlan modernWithPerm =
                CloneWindowSessionPolicy.planWindowParams(CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY, 36, true, false, true);
        check(!modernWithPerm.changed && modernWithPerm.targetType == CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY,
                "2038 with overlay perm stays 2038");

        CloneWindowSessionPolicy.WindowFixPlan legacyApi24 =
                CloneWindowSessionPolicy.planWindowParams(CloneWindowSessionPolicy.TYPE_SYSTEM_ALERT, 24, false, false, true);
        check(!legacyApi24.changed && legacyApi24.targetType == CloneWindowSessionPolicy.TYPE_SYSTEM_ALERT,
                "API 24 leaves legacy type unchanged");
    }

    private static void evaluatesAppPanelRetryConditions() {
        check(CloneWindowSessionPolicy.shouldRetryAsAppPanel(
                        CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY,
                        true,
                        "android.view.WindowManager$BadTokenException",
                        "Unable to add window -- permission denied for window type 2038"),
                "overlay BadToken retries as app panel");
        check(CloneWindowSessionPolicy.shouldRetryAsAppPanel(
                        CloneWindowSessionPolicy.TYPE_APPLICATION_PANEL,
                        true,
                        "java.lang.SecurityException",
                        "Permission denied for window type"),
                "subwindow SecurityException retries with fresh activity token");
        check(!CloneWindowSessionPolicy.shouldRetryAsAppPanel(
                        CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY,
                        false,
                        "android.view.WindowManager$BadTokenException",
                        "Unable to add window"),
                "no active activity token blocks retry");
        check(!CloneWindowSessionPolicy.shouldRetryAsAppPanel(
                        1,
                        true,
                        "android.view.WindowManager$BadTokenException",
                        "Unable to add window"),
                "base app window never retries as panel");
        check(!CloneWindowSessionPolicy.shouldRetryAsAppPanel(
                        CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY,
                        true,
                        "java.lang.IllegalStateException",
                        "something unrelated"),
                "unrelated exception does not trigger retry");
    }

    private static void preservesExplicitTokenToastAndRetriesNegativeAddCodes() {
        CloneWindowSessionPolicy.WindowFixPlan explicitToast = CloneWindowSessionPolicy.planWindowParams(
                CloneWindowSessionPolicy.TYPE_TOAST,
                34,
                false,
                true,
                true);
        check(!explicitToast.changed && explicitToast.targetType == CloneWindowSessionPolicy.TYPE_TOAST,
                "explicit-token TYPE_TOAST stays unchanged");

        check(CloneWindowSessionPolicy.shouldRetryAddResultAsAppPanel(
                        CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY,
                        CloneWindowSessionPolicy.ADD_PERMISSION_DENIED,
                        true,
                        false),
                "ADD_PERMISSION_DENIED retries as app panel");
        check(CloneWindowSessionPolicy.shouldRetryAddResultAsAppPanel(
                        CloneWindowSessionPolicy.TYPE_APPLICATION_PANEL,
                        CloneWindowSessionPolicy.ADD_BAD_SUBWINDOW_TOKEN,
                        true,
                        false),
                "stale TYPE_APPLICATION_PANEL token retries when fresh activity token differs");
        check(!CloneWindowSessionPolicy.shouldRetryAddResultAsAppPanel(
                        CloneWindowSessionPolicy.TYPE_APPLICATION_PANEL,
                        CloneWindowSessionPolicy.ADD_BAD_SUBWINDOW_TOKEN,
                        true,
                        true),
                "already matching TYPE_APPLICATION_PANEL token does not loop retry");
        check(!CloneWindowSessionPolicy.shouldRetryAddResultAsAppPanel(
                        CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY,
                        0,
                        true,
                        false),
                "ADD_OKAY never triggers retry");
        check(!CloneWindowSessionPolicy.shouldRetryAddResultAsAppPanel(
                        CloneWindowSessionPolicy.TYPE_APPLICATION_OVERLAY,
                        -5,
                        true,
                        false),
                "ADD_DUPLICATE_ADD never triggers retry");
        check(!CloneWindowSessionPolicy.shouldRetryAddResultAsAppPanel(
                        1,
                        CloneWindowSessionPolicy.ADD_BAD_APP_TOKEN,
                        true,
                        false),
                "TYPE_APPLICATION never retries as panel");
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + message);
        }
    }
}
