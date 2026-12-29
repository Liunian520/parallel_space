package com.parallelspace.parallel_space;

/**
 * Pure-Java decision policy controlling when the floating toolbox overlay should
 * show, keep its current visibility, hide, or stop its foreground service.
 */
public final class ToolboxVisibilityPolicy {
    public static final long OUTSIDE_HIDE_DELAY_MS = 900L;
    public static final long LAUNCH_GRACE_MS = 6_000L;
    public static final long STICKY_MS = 15L * 60_000L;
    public static final long GRACE_MS = 30_000L;
    public static final long HIDE_AFTER_MS = 20L * 60_000L;
    public static final long STOP_AFTER_MS = 30L * 60_000L;
    public static final long ONLY_IN_CLONE_STOP_AFTER_MS = 10L * 60_000L;

    public enum Action {
        SHOW,
        KEEP_CURRENT,
        HIDE,
        STOP_SERVICE
    }

    public static final class Inputs {
        public boolean enabled;
        public boolean overlayAllowed;
        public boolean onlyInClone;
        public boolean expanded;
        public boolean vaultAuthActive;
        public boolean hostUiForeground;
        public boolean cloneResumed;
        public boolean cloneProcessForeground;
        public boolean anyCloneAppProcess;
        public boolean anyLegacyClient;
        public boolean sawResumedSinceLaunch;
        public boolean hasTargetPkg;
        public long nowMs;
        public long launchedAtMs;
        public long lastCloneForegroundAtMs;
        public long lastAnyClientAtMs;
    }

    private ToolboxVisibilityPolicy() {}

    /**
     * Evaluates the target visibility state for the toolbox overlay.
     */
    public static Action evaluate(Inputs in) {
        if (in == null || !in.enabled || !in.overlayAllowed) {
            return Action.HIDE;
        }
        if (in.onlyInClone) {
            return evaluateOnlyInClone(in);
        }
        return evaluateLegacy(in);
    }

    private static Action evaluateOnlyInClone(Inputs in) {
        // Multi-window / freeform compatibility: clone foreground wins over hostUiForeground.
        if (in.cloneResumed || in.cloneProcessForeground) {
            return Action.SHOW;
        }
        if (in.vaultAuthActive) {
            return Action.KEEP_CURRENT;
        }
        if (in.hostUiForeground) {
            return Action.HIDE;
        }
        if (!in.sawResumedSinceLaunch
                && in.hasTargetPkg
                && in.launchedAtMs > 0L
                && (in.nowMs - in.launchedAtMs) < LAUNCH_GRACE_MS) {
            return Action.KEEP_CURRENT;
        }
        if (in.lastCloneForegroundAtMs > 0L
                && (in.nowMs - in.lastCloneForegroundAtMs) < OUTSIDE_HIDE_DELAY_MS) {
            return Action.KEEP_CURRENT;
        }
        if (!in.anyCloneAppProcess) {
            long quietAnchor = Math.max(in.lastCloneForegroundAtMs, in.launchedAtMs);
            if (quietAnchor > 0L && (in.nowMs - quietAnchor) > ONLY_IN_CLONE_STOP_AFTER_MS) {
                return Action.STOP_SERVICE;
            }
        }
        return Action.HIDE;
    }

    private static Action evaluateLegacy(Inputs in) {
        if (in.cloneResumed || in.cloneProcessForeground || in.anyLegacyClient) {
            return Action.SHOW;
        }
        if (in.hasTargetPkg) {
            long sinceLaunch = in.nowMs - in.launchedAtMs;
            long sinceSeen = in.nowMs - Math.max(in.lastAnyClientAtMs, in.launchedAtMs);
            if (sinceLaunch < STICKY_MS || sinceSeen < STICKY_MS || sinceLaunch < GRACE_MS) {
                return Action.SHOW;
            }
        }
        if (in.expanded) {
            return Action.SHOW;
        }
        long quietFor = in.nowMs - Math.max(in.lastAnyClientAtMs, in.launchedAtMs);
        if (quietFor > STOP_AFTER_MS && !in.anyLegacyClient) {
            return Action.STOP_SERVICE;
        }
        if (quietFor > HIDE_AFTER_MS) {
            return Action.HIDE;
        }
        return Action.KEEP_CURRENT;
    }

    /**
     * Returns remaining milliseconds before the outside-clone debounce expires,
     * or 0 when no delayed re-evaluation needs to be scheduled for it.
     */
    public static long remainingOutsideDebounceMs(Inputs in) {
        if (in == null
                || !in.enabled
                || !in.overlayAllowed
                || !in.onlyInClone
                || in.cloneResumed
                || in.cloneProcessForeground
                || in.hostUiForeground
                || in.vaultAuthActive
                || in.lastCloneForegroundAtMs <= 0L) {
            return 0L;
        }
        long elapsed = in.nowMs - in.lastCloneForegroundAtMs;
        if (elapsed < 0L || elapsed >= OUTSIDE_HIDE_DELAY_MS) {
            return 0L;
        }
        return OUTSIDE_HIDE_DELAY_MS - elapsed;
    }
}
