package com.parallelspace.parallel_space;

import com.parallelspace.parallel_space.ToolboxVisibilityPolicy.Action;
import com.parallelspace.parallel_space.ToolboxVisibilityPolicy.Inputs;

/**
 * Pure-Java tests for {@link ToolboxVisibilityPolicy}.
 *
 * <p>Run from repo root:
 * javac -encoding UTF-8 -d %TEMP%\ps-vis android\app\src\main\java\com\parallelspace\parallel_space\ToolboxVisibilityPolicy.java android\app\src\test\java\com\parallelspace\parallel_space\ToolboxVisibilityPolicyTest.java
 * java -cp %TEMP%\ps-vis com.parallelspace.parallel_space.ToolboxVisibilityPolicyTest
 */
public final class ToolboxVisibilityPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        disabledOrDeniedAlwaysHides();
        onlyInCloneShowsWhenResumedOrForegroundProcess();
        onlyInCloneShowsInMultiWindowEvenWhenHostForeground();
        onlyInCloneKeepsCurrentDuringVaultAuth();
        onlyInCloneHidesImmediatelyWhenHostUiForeground();
        onlyInCloneLaunchGraceWaitsBeforeHiding();
        onlyInCloneDebounceBetweenActivitiesThenHides();
        onlyInCloneDoesNotLeakOnBlackDaemonOnly();
        onlyInCloneStopsAfterLongQuietWhenNoCloneProcess();
        onlyInCloneKeepsServiceAliveWhenCloneProcessExistsInBackground();
        legacyModeKeepsOverlayOutsideCloneWithinStickyWindow();
        legacyModePreservesExpandedAndQuietStopBehavior();
        remainingDebounceCalculation();

        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("ToolboxVisibilityPolicyTest OK");
    }

    private static void disabledOrDeniedAlwaysHides() {
        Inputs in = baseOnlyInClone();
        in.cloneResumed = true;
        in.enabled = false;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.HIDE, "disabled hides even if clone resumed");

        in = baseOnlyInClone();
        in.cloneResumed = true;
        in.overlayAllowed = false;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.HIDE, "overlay denied hides even if clone resumed");

        check(ToolboxVisibilityPolicy.evaluate(null) == Action.HIDE, "null inputs hides");
    }

    private static void onlyInCloneShowsWhenResumedOrForegroundProcess() {
        Inputs in = baseOnlyInClone();
        in.cloneResumed = true;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.SHOW, "cloneResumed shows overlay");

        in = baseOnlyInClone();
        in.cloneProcessForeground = true;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.SHOW, "cloneProcessForeground shows overlay");
    }

    private static void onlyInCloneShowsInMultiWindowEvenWhenHostForeground() {
        Inputs in = baseOnlyInClone();
        in.hostUiForeground = true;
        in.cloneResumed = true;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.SHOW, "split/freeform with resumed clone keeps SHOW");

        in = baseOnlyInClone();
        in.hostUiForeground = true;
        in.cloneProcessForeground = true;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.SHOW, "split/freeform with fg process keeps SHOW");
    }

    private static void onlyInCloneKeepsCurrentDuringVaultAuth() {
        Inputs in = baseOnlyInClone();
        in.vaultAuthActive = true;
        in.hostUiForeground = true;
        in.cloneResumed = false;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.KEEP_CURRENT, "vaultAuthActive keeps current state");
    }

    private static void onlyInCloneHidesImmediatelyWhenHostUiForeground() {
        Inputs in = baseOnlyInClone();
        in.hostUiForeground = true;
        in.expanded = true;
        in.lastCloneForegroundAtMs = in.nowMs - 100L; // even inside debounce window
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.HIDE, "returning to Alter Ego hides immediately");
    }

    private static void onlyInCloneLaunchGraceWaitsBeforeHiding() {
        Inputs in = baseOnlyInClone();
        in.hasTargetPkg = true;
        in.sawResumedSinceLaunch = false;
        in.launchedAtMs = 10_000L;
        in.nowMs = 12_000L;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.KEEP_CURRENT, "waits for initial resume within launch grace");

        in.nowMs = 10_000L + ToolboxVisibilityPolicy.LAUNCH_GRACE_MS;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.HIDE, "hides once launch grace expires without resume");
    }

    private static void onlyInCloneDebounceBetweenActivitiesThenHides() {
        Inputs in = baseOnlyInClone();
        in.sawResumedSinceLaunch = true;
        in.lastCloneForegroundAtMs = 20_000L;
        in.nowMs = 20_500L;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.KEEP_CURRENT, "keeps current inside 900ms debounce");

        in.nowMs = 20_000L + ToolboxVisibilityPolicy.OUTSIDE_HIDE_DELAY_MS;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.HIDE, "hides once 900ms outside debounce elapses");
    }

    private static void onlyInCloneDoesNotLeakOnBlackDaemonOnly() {
        Inputs in = baseOnlyInClone();
        in.anyLegacyClient = true; // :black daemon alive
        in.anyCloneAppProcess = false;
        in.cloneResumed = false;
        in.cloneProcessForeground = false;
        in.sawResumedSinceLaunch = true;
        in.lastCloneForegroundAtMs = in.nowMs - 5_000L;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.HIDE, ":black alone never shows overlay in onlyInClone");
    }

    private static void onlyInCloneStopsAfterLongQuietWhenNoCloneProcess() {
        Inputs in = baseOnlyInClone();
        in.sawResumedSinceLaunch = true;
        in.anyCloneAppProcess = false;
        in.lastCloneForegroundAtMs = 1_000L;
        in.launchedAtMs = 500L;
        in.nowMs = 1_000L + ToolboxVisibilityPolicy.ONLY_IN_CLONE_STOP_AFTER_MS + 1L;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.STOP_SERVICE, "stops service after 10m with no :pN process");
    }

    private static void onlyInCloneKeepsServiceAliveWhenCloneProcessExistsInBackground() {
        Inputs in = baseOnlyInClone();
        in.sawResumedSinceLaunch = true;
        in.anyCloneAppProcess = true;
        in.lastCloneForegroundAtMs = 1_000L;
        in.launchedAtMs = 500L;
        in.nowMs = 1_000L + ToolboxVisibilityPolicy.ONLY_IN_CLONE_STOP_AFTER_MS + 60_000L;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.HIDE, "keeps service ready while :pN process still exists");
    }

    private static void legacyModeKeepsOverlayOutsideCloneWithinStickyWindow() {
        Inputs in = baseLegacy();
        in.hasTargetPkg = true;
        in.launchedAtMs = 10_000L;
        in.lastAnyClientAtMs = 10_000L;
        in.nowMs = 10_000L + 5L * 60_000L;
        in.hostUiForeground = true;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.SHOW, "legacy mode keeps showing within sticky window");

        in.anyLegacyClient = true;
        in.nowMs = 10_000L + ToolboxVisibilityPolicy.STOP_AFTER_MS + 1_000L;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.SHOW, "legacy mode shows while anyLegacyClient is true");
    }

    private static void legacyModePreservesExpandedAndQuietStopBehavior() {
        Inputs in = baseLegacy();
        in.hasTargetPkg = true;
        in.launchedAtMs = 1_000L;
        in.lastAnyClientAtMs = 1_000L;
        in.expanded = true;
        in.nowMs = 1_000L + ToolboxVisibilityPolicy.STOP_AFTER_MS + 1_000L;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.SHOW, "legacy mode never closes expanded panel");

        in.expanded = false;
        in.nowMs = 1_000L + ToolboxVisibilityPolicy.HIDE_AFTER_MS + 1_000L;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.HIDE, "legacy mode hides after HIDE_AFTER_MS");

        in.nowMs = 1_000L + ToolboxVisibilityPolicy.STOP_AFTER_MS + 1_000L;
        check(ToolboxVisibilityPolicy.evaluate(in) == Action.STOP_SERVICE, "legacy mode stops after STOP_AFTER_MS");
    }

    private static void remainingDebounceCalculation() {
        Inputs in = baseOnlyInClone();
        in.lastCloneForegroundAtMs = 10_000L;
        in.nowMs = 10_250L;
        check(ToolboxVisibilityPolicy.remainingOutsideDebounceMs(in) == 650L, "returns exact remaining debounce");

        in.nowMs = 10_900L;
        check(ToolboxVisibilityPolicy.remainingOutsideDebounceMs(in) == 0L, "returns 0 when debounce elapsed");

        in.nowMs = 10_250L;
        in.hostUiForeground = true;
        check(ToolboxVisibilityPolicy.remainingOutsideDebounceMs(in) == 0L, "returns 0 when hostUiForeground is true");

        in.hostUiForeground = false;
        in.vaultAuthActive = true;
        check(ToolboxVisibilityPolicy.remainingOutsideDebounceMs(in) == 0L, "returns 0 when vaultAuthActive is true");

        in.vaultAuthActive = false;
        in.onlyInClone = false;
        check(ToolboxVisibilityPolicy.remainingOutsideDebounceMs(in) == 0L, "returns 0 in legacy mode");
    }

    private static Inputs baseOnlyInClone() {
        Inputs in = new Inputs();
        in.enabled = true;
        in.overlayAllowed = true;
        in.onlyInClone = true;
        in.nowMs = 50_000L;
        return in;
    }

    private static Inputs baseLegacy() {
        Inputs in = new Inputs();
        in.enabled = true;
        in.overlayAllowed = true;
        in.onlyInClone = false;
        in.nowMs = 50_000L;
        return in;
    }

    private static void check(boolean cond, String label) {
        if (!cond) {
            failed++;
            System.err.println("FAIL: " + label);
        }
    }
}
