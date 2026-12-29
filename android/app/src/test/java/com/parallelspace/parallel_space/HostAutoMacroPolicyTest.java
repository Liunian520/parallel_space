package com.parallelspace.parallel_space;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class HostAutoMacroPolicyTest {
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        blocksBuiltInProtectedPackages();
        evaluatesSelectedAndAllScopes();
        normalizesPackagesAndThrottling();
        classifiesActivityAndTransientOverlayEvents();
        persistsHostConfigRoundTripV4();
        validatesScreenGeometryAndScrollYield();
        validatesAntiDoubleSwipeAndFingerprint();
        validatesUserTouchYield();
        if (failed > 0) {
            System.exit(1);
        }
        System.out.println("HostAutoMacroPolicyTest PASSED");
    }

    private static void blocksBuiltInProtectedPackages() {
        String hostPkg = "com.parallelspace.parallel_space";
        check(HostAutoMacroPolicy.isBuiltInProtectedPackage(hostPkg, hostPkg), "host pkg protected");
        check(HostAutoMacroPolicy.isBuiltInProtectedPackage("com.miui.home", hostPkg), "miui launcher protected");
        check(HostAutoMacroPolicy.isBuiltInProtectedPackage("com.android.settings", hostPkg), "settings protected");
        check(HostAutoMacroPolicy.isBuiltInProtectedPackage("com.google.android.inputmethod.latin", hostPkg), "ime protected");
        check(HostAutoMacroPolicy.isBuiltInProtectedPackage("com.eg.android.AlipayGphone", hostPkg), "alipay protected");
        check(HostAutoMacroPolicy.isBuiltInProtectedPackage("cmb.pb", hostPkg), "cmb bank protected");
        check(HostAutoMacroPolicy.isBuiltInProtectedPackage("com.example.mobilebank.app", hostPkg), "bank substring protected");
        check(!HostAutoMacroPolicy.isBuiltInProtectedPackage("com.phoenix.read", hostPkg), "hongguo allowed");

        check(!HostAutoMacroPolicy.isEventWindowAllowed("com.android.systemui", "FrameLayout"), "systemui blocked");
        check(!HostAutoMacroPolicy.isEventWindowAllowed("com.example.app", "android.inputmethodservice.SoftInputWindow"),
                "ime window blocked");
        check(HostAutoMacroPolicy.isEventWindowAllowed("com.phoenix.read", "com.ss.android.MainActivity"),
                "normal app window allowed");
    }

    private static void evaluatesSelectedAndAllScopes() {
        String hostPkg = "com.parallelspace.parallel_space";
        HostAutoMacroPolicy.HostConfig disabled = new HostAutoMacroPolicy.HostConfig(
                false, HostAutoMacroPolicy.SCOPE_ALL, false, Collections.<String>emptyList(), Collections.<String>emptyList());
        check(!HostAutoMacroPolicy.shouldRunOnHostPackage(disabled, "com.phoenix.read", hostPkg), "disabled blocks all");

        HostAutoMacroPolicy.HostConfig selected = new HostAutoMacroPolicy.HostConfig(
                true, HostAutoMacroPolicy.SCOPE_SELECTED, false, Arrays.asList("com.phoenix.read"), Collections.<String>emptyList());
        check(HostAutoMacroPolicy.shouldRunOnHostPackage(selected, "com.phoenix.read", hostPkg), "selected runs on hongguo");
        check(!HostAutoMacroPolicy.shouldRunOnHostPackage(selected, "com.other.app", hostPkg), "selected skips unselected");
        check(!HostAutoMacroPolicy.shouldRunOnHostPackage(selected, "com.eg.android.AlipayGphone", hostPkg), "protected overrides selected");

        HostAutoMacroPolicy.HostConfig allScope = new HostAutoMacroPolicy.HostConfig(
                true, HostAutoMacroPolicy.SCOPE_ALL, true, Collections.<String>emptyList(), Arrays.asList("com.other.excluded"));
        check(HostAutoMacroPolicy.shouldRunOnHostPackage(allScope, "com.phoenix.read", hostPkg), "all runs on non-excluded");
        check(!HostAutoMacroPolicy.shouldRunOnHostPackage(allScope, "com.other.excluded", hostPkg), "all respects excluded");
        check(!HostAutoMacroPolicy.shouldRunOnHostPackage(allScope, hostPkg, hostPkg), "all still protects hostPkg");
    }

    private static void normalizesPackagesAndThrottling() {
        check(HostAutoMacroPolicy.SCOPE_ALL.equals(HostAutoMacroPolicy.normalizeScope(" ALL ")), "normalizes all scope");
        check(HostAutoMacroPolicy.SCOPE_SELECTED.equals(HostAutoMacroPolicy.normalizeScope("unknown")), "fallback to selected");

        List<String> norm = HostAutoMacroPolicy.normalizePackageList(Arrays.asList(
                null, "", "com.phoenix.read", "badpkg", "com.bad pkg", "com.phoenix.read", "com.kylin.read"));
        check(norm.size() == 2 && "com.phoenix.read".equals(norm.get(0)) && "com.kylin.read".equals(norm.get(1)),
                "package list normalized & deduplicated: " + norm);

        check(HostAutoMacroPolicy.shouldThrottle(1200L, 1000L, 300L), "1200-1000 < 300 throttled");
        check(!HostAutoMacroPolicy.shouldThrottle(1300L, 1000L, 300L), "1300-1000 == 300 allowed");
        check(HostAutoMacroPolicy.isDuplicateAction("CLICK:skip", "CLICK:skip", 2000L, 1000L, 2200L), "duplicate within window");
        check(!HostAutoMacroPolicy.isDuplicateAction("CLICK:skip", "CLICK:skip", 3500L, 1000L, 2200L), "duplicate expired");
    }

    private static void classifiesActivityAndTransientOverlayEvents() {
        check(HostAutoMacroPolicy.isLikelyActivityClass("com.phoenix.read.MainActivity"), "MainActivity recognized");
        check(HostAutoMacroPolicy.isLikelyActivityClass("com.dragon.read.component.shortvideo.impl.ShortSeriesActivity"),
                "ShortSeriesActivity recognized");
        check(HostAutoMacroPolicy.isLikelyActivityClass("com.bytedance.sdk.openadsdk.stub.activity.Stub_Standard_Portrait_Activity"),
                "Pangle stub activity recognized");

        check(!HostAutoMacroPolicy.isLikelyActivityClass(null), "null is not activity");
        check(!HostAutoMacroPolicy.isLikelyActivityClass(""), "empty is not activity");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("FrameLayout"), "simple name without package rejected");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("android.app.Dialog"), "Dialog rejected");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("android.app.AlertDialog"), "AlertDialog rejected");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("android.widget.Toast"), "Toast rejected");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("android.widget.Toast$TN"), "Toast$TN rejected");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("android.widget.FrameLayout"), "FrameLayout rejected");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("androidx.viewpager2.widget.ViewPager2"), "ViewPager2 rejected");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("androidx.recyclerview.widget.RecyclerView"), "RecyclerView rejected");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("com.example.CustomBottomSheet"), "BottomSheet rejected");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("com.example.AdAlertDialog"), "Custom dialog rejected");
        check(!HostAutoMacroPolicy.isLikelyActivityClass("com.example.MyPopupWindow"), "PopupWindow rejected");

        check(HostAutoMacroPolicy.isTransientOverlayEvent("com.android.systemui", "FrameLayout"), "systemui transient");
        check(HostAutoMacroPolicy.isTransientOverlayEvent("android", "com.android.internal.app.ResolverActivity"),
                "android system window transient");
        check(HostAutoMacroPolicy.isTransientOverlayEvent("com.phoenix.read", "android.widget.Toast$TN"),
                "app toast transient");
        check(HostAutoMacroPolicy.isTransientOverlayEvent("com.example.app", "android.inputmethodservice.SoftInputWindow"),
                "ime transient");
        check(HostAutoMacroPolicy.isTransientOverlayEvent("com.example.app", "com.example.CustomPopupWindow"),
                "popupwindow transient");
        check(!HostAutoMacroPolicy.isTransientOverlayEvent("com.phoenix.read", "com.dragon.read.MainActivity"),
                "normal app activity is not transient");
    }

    private static void persistsHostConfigRoundTripV4() throws Exception {
        File dir = Files.createTempDirectory("host_macro_test").toFile();
        try {
            HostAutoMacroPolicy.HostConfig hc = new HostAutoMacroPolicy.HostConfig(
                    true,
                    HostAutoMacroPolicy.SCOPE_ALL,
                    true,
                    Arrays.asList("com.phoenix.read"),
                    Arrays.asList("com.example.ignore"));
            CloneAutoMacroPolicy.Config cfg = new CloneAutoMacroPolicy.Config(
                    true, true, true, "签到",
                    true, false, true,
                    true, false, true, true,
                    Arrays.asList("w:com.tencent.mm"),
                    true,
                    123456L,
                    hc);
            CloneAutoMacroFile.save(dir, cfg);
            CloneAutoMacroPolicy.Config loaded = CloneAutoMacroFile.get(dir);
            check(loaded.hostConfig.enabled, "loaded hostConfig.enabled");
            check(HostAutoMacroPolicy.SCOPE_ALL.equals(loaded.hostConfig.scope), "loaded hostConfig.scope");
            check(loaded.hostConfig.allowAutoLogin, "loaded hostConfig.allowAutoLogin");
            check(loaded.hostConfig.selectedPackages.equals(Collections.singletonList("com.phoenix.read")),
                    "loaded selectedPackages");
            check(loaded.hostConfig.excludedPackages.equals(Collections.singletonList("com.example.ignore")),
                    "loaded excludedPackages");
            check(loaded.autoDismissReview && !loaded.autoDismissTeenMode && loaded.customClickOncePerDay,
                    "existing fields preserved");
        } finally {
            File f = CloneAutoMacroFile.storeFile(dir);
            if (f.exists()) f.delete();
            dir.delete();
        }
    }

    private static CloneViewActionPolicy.UiNode uiNode(int idx, String text, String desc) {
        return new CloneViewActionPolicy.UiNode(
                idx,
                "android.widget.TextView",
                text,
                desc,
                "",
                "",
                false,
                false,
                false,
                false,
                0,
                0,
                200,
                60);
    }

    private static void validatesScreenGeometryAndScrollYield() {
        check(!HostAutoMacroPolicy.isSubstantiallyOnScreen(0, 0, 0, 50, 1080, 2400),
                "rejects zero-width bounds");
        check(!HostAutoMacroPolicy.isSubstantiallyOnScreen(100, -200, 300, -1, 1080, 2400),
                "rejects fully off-screen top bounds");
        check(!HostAutoMacroPolicy.isSubstantiallyOnScreen(0, -190, 200, 10, 1080, 2400),
                "rejects thin 10px edge peek (height=200)");
        check(HostAutoMacroPolicy.isSubstantiallyOnScreen(0, -80, 200, 120, 1080, 2400),
                "accepts >= 50% visible on-screen node");
        check(HostAutoMacroPolicy.isSubstantiallyOnScreen(-100, -100, 1200, 1000, 1080, 2400),
                "accepts large container overlapping >= 1/3 screen");

        check(HostAutoMacroPolicy.isWindowFullScreen(0, 0, 1080, 2400, 1080, 2400),
                "detects exact fullscreen window");
        check(!HostAutoMacroPolicy.isWindowFullScreen(100, 1200, 980, 2300, 1080, 2400),
                "half-screen bottom sheet is not fullscreen");

        check(HostAutoMacroPolicy.isUserScrollEvent(false, 5000L, 4500L),
                "scroll after ignore window is user scroll");
        check(!HostAutoMacroPolicy.isUserScrollEvent(true, 5000L, 4500L),
                "scroll while ourGestureActive is not user scroll");
        check(!HostAutoMacroPolicy.isUserScrollEvent(false, 4000L, 4500L),
                "scroll within ignore window is inertia from our swipe");
    }

    private static void validatesAntiDoubleSwipeAndFingerprint() {
        String fpA = HostAutoMacroPolicy.buildHongguoAdFingerprint(Arrays.asList(
                uiNode(0, "5秒后可跳过", ""),
                uiNode(1, "妙妙玩具坊正在直播", ""),
                uiNode(2, "已售5.6万+件", "")));
        String fpA2 = HostAutoMacroPolicy.buildHongguoAdFingerprint(Arrays.asList(
                uiNode(2, "已售5.9万+件", ""),
                uiNode(1, "妙妙玩具坊正在直播", ""),
                uiNode(0, "4秒后可跳过", "")));
        String fpB = HostAutoMacroPolicy.buildHongguoAdFingerprint(Arrays.asList(
                uiNode(0, "广告", ""),
                uiNode(1, "XX小说免费读", ""),
                uiNode(2, "上滑继续看短剧", "")));
        check(!fpA.isEmpty() && fpA.length() == 16, "builds 16-hex fingerprint");
        check(fpA.equals(fpA2), "fingerprint ignores order and digit countdown churn");
        check(!fpA.equals(fpB), "different ads produce distinct fingerprints");

        // User pause blocks swipe
        check(!HostAutoMacroPolicy.canExecuteHongguoSwipe(1000L, 1500L, 0L, fpA, "", 0, 5000L, 0L),
                "blocks swipe while user pause is active");
        // Post-swipe settle lock blocks swipe
        check(!HostAutoMacroPolicy.canExecuteHongguoSwipe(1000L, 0L, 1200L, fpA, fpB, 1, 5000L, 3500L),
                "blocks swipe during post-swipe settle lock");
        // Same card within 2400ms blocked, different card after 1150ms allowed
        check(!HostAutoMacroPolicy.canExecuteHongguoSwipe(3000L, 0L, 2800L, fpA, fpA, 1, 5000L, 3200L),
                "blocks same-card double swipe within 2400ms");
        check(HostAutoMacroPolicy.canExecuteHongguoSwipe(3000L, 0L, 2800L, fpB, fpA, 1, 5000L, 3200L),
                "allows consecutive different ad card after 1150ms settle");
        // Retried same card backs off to 6000ms
        check(!HostAutoMacroPolicy.canExecuteHongguoSwipe(7000L, 0L, 2800L, fpA, fpA, 2, 9000L, 4000L),
                "backs off twice-attempted same card for 6000ms");
        check(HostAutoMacroPolicy.canExecuteHongguoSwipe(11000L, 0L, 2800L, fpA, fpA, 2, 10500L, 4000L),
                "allows retry after 6000ms backoff expires");
    }

    private static void validatesUserTouchYield() {
        check(HostAutoMacroPolicy.shouldYieldToRecentUserTouch(true, 10000L, 10000L, 550L, 650L),
                "yields immediately when finger is touching");
        check(HostAutoMacroPolicy.shouldYieldToRecentUserTouch(false, 200L, 10000L, 550L, 650L),
                "yields within 550ms after finger lift");
        check(HostAutoMacroPolicy.shouldYieldToRecentUserTouch(false, 800L, 400L, 550L, 650L),
                "yields within 650ms after move event");
        check(!HostAutoMacroPolicy.shouldYieldToRecentUserTouch(false, 550L, 650L, 550L, 650L),
                "allows action once touch and move quiet windows expire");
        check(!HostAutoMacroPolicy.shouldYieldToRecentUserTouch(false, -1L, -1L, 550L, 650L),
                "allows action when no touch history (-1) exists yet");
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + message);
        }
    }
}
