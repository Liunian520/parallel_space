package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java decision policy for real-device (non-clone / host environment) auto macros
 * executed via AccessibilityService.
 */
public final class HostAutoMacroPolicy {
    public static final String SCOPE_SELECTED = "selected";
    public static final String SCOPE_ALL = "all";
    public static final int MAX_PACKAGES = 64;

    private static final Set<String> BUILTIN_PROTECTED_EXACT = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "android",
                    "com.android.systemui",
                    "com.android.settings",
                    "com.android.packageinstaller",
                    "com.google.android.packageinstaller",
                    "com.android.permissioncontroller",
                    "com.google.android.permissioncontroller",
                    "com.miui.securitycenter",
                    "com.miui.home",
                    "com.miui.packageinstaller",
                    "com.huawei.android.launcher",
                    "com.hihonor.android.launcher",
                    "com.oppo.launcher",
                    "com.bbk.launcher2",
                    "com.sec.android.app.launcher",
                    "com.google.android.apps.nexuslauncher",
                    "com.android.launcher3",
                    "com.android.phone",
                    "com.android.incallui",
                    "com.android.dialer",
                    "com.android.mms",
                    "com.android.contacts",
                    "com.android.vending",
                    "com.xiaomi.market",
                    "com.eg.android.AlipayGphone",
                    "com.unionpay",
                    "com.icbc",
                    "com.chinamworld.main",
                    "com.chinamworld.bocmbci",
                    "com.android.bankabc",
                    "cmb.pb",
                    "com.bankcomm.Bankcomm",
                    "com.pingan.paces.ccms",
                    "com.cib.cibmb",
                    "com.ecitic.bank.mobile",
                    "com.spdbccc.app",
                    "com.cebbank.mobile.cemb",
                    "com.psbc.mbank",
                    "com.huawei.wallet",
                    "com.mipay.wallet",
                    "com.google.android.apps.walletnfcrel"
            )));

    private static final List<String> BUILTIN_PROTECTED_SUBSTRINGS = Collections.unmodifiableList(
            Arrays.asList(
                    "inputmethod",
                    "gboard",
                    "baidu.input",
                    "qqpinyin",
                    ".ime",
                    ".bank.",
                    "mobilebank",
                    "alipay",
                    "unionpay",
                    "wallet",
                    "authenticator",
                    "keepass",
                    "bitwarden",
                    "1password"
            ));

    public static final class HostConfig {
        public final boolean enabled;
        public final String scope;
        public final boolean allowAutoLogin;
        public final List<String> selectedPackages;
        public final List<String> excludedPackages;

        public HostConfig(
                boolean enabled,
                String scope,
                boolean allowAutoLogin,
                List<String> selectedPackages,
                List<String> excludedPackages) {
            this.enabled = enabled;
            this.scope = normalizeScope(scope);
            this.allowAutoLogin = allowAutoLogin;
            this.selectedPackages = normalizePackageList(selectedPackages);
            this.excludedPackages = normalizePackageList(excludedPackages);
        }

        public static HostConfig defaults() {
            return new HostConfig(
                    false,
                    SCOPE_SELECTED,
                    false,
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList());
        }
    }

    private HostAutoMacroPolicy() {}

    public static String normalizeScope(String raw) {
        if (raw == null) return SCOPE_SELECTED;
        return SCOPE_ALL.equalsIgnoreCase(raw.trim()) ? SCOPE_ALL : SCOPE_SELECTED;
    }

    public static List<String> normalizePackageList(List<String> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        for (String item : raw) {
            if (item == null) continue;
            String clean = item.trim();
            if (clean.isEmpty() || clean.length() > 180) continue;
            if (!clean.contains(".") || containsWhitespace(clean)) continue;
            out.add(clean);
            if (out.size() >= MAX_PACKAGES) break;
        }
        return out.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(out));
    }

    private static boolean containsWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return true;
        }
        return false;
    }

    public static boolean isBuiltInProtectedPackage(String pkg, String hostPkg) {
        if (pkg == null) return true;
        String clean = pkg.trim();
        if (clean.isEmpty()) return true;
        if (hostPkg != null && clean.equals(hostPkg.trim())) return true;
        if (BUILTIN_PROTECTED_EXACT.contains(clean)) return true;
        String lower = clean.toLowerCase(Locale.US);
        for (String sub : BUILTIN_PROTECTED_SUBSTRINGS) {
            if (lower.contains(sub)) return true;
        }
        return false;
    }

    public static boolean shouldRunOnHostPackage(HostConfig cfg, String pkg, String hostPkg) {
        if (cfg == null || !cfg.enabled) return false;
        if (isBuiltInProtectedPackage(pkg, hostPkg)) return false;
        String clean = pkg.trim();
        if (SCOPE_SELECTED.equals(cfg.scope)) {
            return cfg.selectedPackages.contains(clean);
        }
        return !cfg.excludedPackages.contains(clean);
    }

    private static final List<String> NON_ACTIVITY_PREFIXES = Collections.unmodifiableList(
            Arrays.asList(
                    "android.widget.",
                    "android.view.",
                    "android.webkit.",
                    "android.inputmethodservice.",
                    "androidx.recyclerview.",
                    "androidx.viewpager",
                    "androidx.drawerlayout.",
                    "androidx.coordinatorlayout.",
                    "androidx.constraintlayout.",
                    "androidx.core.",
                    "androidx.appcompat.widget.",
                    "com.google.android.material."
            ));

    private static final Set<String> NON_ACTIVITY_EXACT = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "android.app.Dialog",
                    "android.app.AlertDialog",
                    "android.widget.Toast",
                    "android.widget.Toast$TN"
            )));

    private static final List<String> NON_ACTIVITY_SIMPLE_SUFFIXES = Collections.unmodifiableList(
            Arrays.asList(
                    "dialog",
                    "popupwindow",
                    "popup",
                    "toast",
                    "toast$tn",
                    "layout",
                    "view",
                    "viewgroup",
                    "bottomsheet",
                    "sheetdialog",
                    "framelayout",
                    "linearlayout",
                    "relativelayout",
                    "recyclerview",
                    "viewpager",
                    "viewpager2"
            ));

    /**
     * Returns true only when {@code className} looks like an Android Activity class rather than a
     * Dialog, PopupWindow, Toast, or widget/layout container.
     */
    public static boolean isLikelyActivityClass(String className) {
        if (className == null) return false;
        String cls = className.trim();
        if (cls.isEmpty()) return false;
        int dot = cls.lastIndexOf('.');
        if (dot <= 0 || dot >= cls.length() - 1) return false;
        if (NON_ACTIVITY_EXACT.contains(cls)) return false;
        for (String prefix : NON_ACTIVITY_PREFIXES) {
            if (cls.startsWith(prefix)) return false;
        }
        String simpleLower = cls.substring(dot + 1).toLowerCase(Locale.US);
        for (String suffix : NON_ACTIVITY_SIMPLE_SUFFIXES) {
            if (simpleLower.endsWith(suffix)) return false;
        }
        return true;
    }

    /**
     * Returns true for system bars, IME windows, volume dialogs, toasts, and popup overlays that
     * should neither drive macro evaluation nor tear down the active foreground session.
     */
    public static boolean isTransientOverlayEvent(String pkg, String className) {
        if (pkg != null) {
            String cleanPkg = pkg.trim();
            if ("com.android.systemui".equals(cleanPkg) || "android".equals(cleanPkg)) {
                return true;
            }
        }
        if (className != null) {
            String lower = className.trim().toLowerCase(Locale.US);
            if (!lower.isEmpty()) {
                if (lower.startsWith("android.inputmethodservice.")
                        || lower.startsWith("com.android.systemui.")
                        || lower.contains("toast")
                        || lower.contains("inputmethod")
                        || lower.contains("softinputwindow")
                        || lower.contains("volumedialog")
                        || lower.contains("statusbar")
                        || lower.contains("navigationbar")
                        || lower.endsWith("popupwindow")) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean isEventWindowAllowed(String pkg, String className) {
        if (pkg == null || pkg.trim().isEmpty()) return false;
        return !isTransientOverlayEvent(pkg, className);
    }

    public static boolean shouldThrottle(long nowMs, long lastMs, long minIntervalMs) {
        if (minIntervalMs <= 0L || lastMs <= 0L) return false;
        return nowMs >= lastMs && (nowMs - lastMs) < minIntervalMs;
    }

    public static boolean isDuplicateAction(
            String sig,
            String lastSig,
            long nowMs,
            long lastMs,
            long windowMs) {
        if (sig == null || sig.trim().isEmpty() || lastSig == null) return false;
        if (!sig.equals(lastSig)) return false;
        return shouldThrottle(nowMs, lastMs, windowMs);
    }

    /**
     * Returns true when enough of the node bounds overlap the visible screen area,
     * filtering out off-screen ViewPager2 neighbor cards or thin edge peeks.
     */
    public static boolean isSubstantiallyOnScreen(
            int left,
            int top,
            int right,
            int bottom,
            int screenW,
            int screenH) {
        if (screenW <= 0 || screenH <= 0 || right <= left || bottom <= top) {
            return false;
        }
        int interW = Math.min(right, screenW) - Math.max(left, 0);
        int interH = Math.min(bottom, screenH) - Math.max(top, 0);
        if (interW <= 0 || interH <= 0) {
            return false;
        }
        int width = right - left;
        int height = bottom - top;
        boolean wOk = (interW * 2L >= width) || (interW >= screenW / 3);
        boolean hOk = (interH * 2L >= height) || (interH >= screenH / 3);
        return wOk && hOk;
    }

    /**
     * Returns true when a top window covers almost the entire screen, so lower occluded windows do
     * not need to be traversed.
     */
    public static boolean isWindowFullScreen(
            int left,
            int top,
            int right,
            int bottom,
            int screenW,
            int screenH) {
        if (screenW <= 0 || screenH <= 0 || right <= left || bottom <= top) {
            return false;
        }
        int interW = Math.min(right, screenW) - Math.max(left, 0);
        int interH = Math.min(bottom, screenH) - Math.max(top, 0);
        if (interW <= 0 || interH <= 0) {
            return false;
        }
        return (interW * 100L >= screenW * 88L) && (interH * 100L >= screenH * 85L);
    }

    /**
     * Distinguishes user-initiated scroll events from inertial fling events caused by our own swipe.
     */
    public static boolean isUserScrollEvent(
            boolean ourGestureActive,
            long nowUptimeMs,
            long ourSwipeIgnoreUntilMs) {
        return !ourGestureActive && (ourSwipeIgnoreUntilMs <= 0L || nowUptimeMs >= ourSwipeIgnoreUntilMs);
    }

    /**
     * Enforces user-yield pause, post-swipe page-settle lock, and same-card backoff to prevent
     * double-swiping or fighting user gestures.
     */
    public static boolean canExecuteHongguoSwipe(
            long nowUptimeMs,
            long userPauseUntilMs,
            long postSwipeLockUntilMs,
            String cardFp,
            String lastCardFp,
            int sameCardCount,
            long nowWallMs,
            long lastActionWallMs) {
        if (userPauseUntilMs > 0L && nowUptimeMs < userPauseUntilMs) {
            return false;
        }
        if (postSwipeLockUntilMs > 0L && nowUptimeMs < postSwipeLockUntilMs) {
            return false;
        }
        if (cardFp != null && !cardFp.isEmpty() && cardFp.equals(lastCardFp)) {
            if (sameCardCount >= 2 && shouldThrottle(nowWallMs, lastActionWallMs, 6000L)) {
                return false;
            }
            if (sameCardCount >= 1 && shouldThrottle(nowWallMs, lastActionWallMs, 2400L)) {
                return false;
            }
        }
        if (shouldThrottle(nowWallMs, lastActionWallMs, 1150L)) {
            return false;
        }
        return true;
    }

    /**
     * Builds an order-independent opaque 64-bit FNV-1a fingerprint from visible non-editable ad
     * labels while stripping volatile digits/countdown ticks. Never exposes raw screen text.
     */
    public static String buildHongguoAdFingerprint(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return "";
        }
        Set<String> tokens = new HashSet<String>();
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || n.editable) {
                continue;
            }
            String candidate = normalizeFingerprintPart(n.text);
            if (candidate.isEmpty()) {
                candidate = normalizeFingerprintPart(n.contentDesc);
            }
            if (!candidate.isEmpty()) {
                tokens.add(candidate);
                if (tokens.size() >= 64) {
                    break;
                }
            }
        }
        if (tokens.isEmpty()) {
            return "";
        }
        List<String> sorted = new ArrayList<String>(tokens);
        Collections.sort(sorted);
        int limit = Math.min(12, sorted.size());
        long hash = 0xcbf29ce484222325L;
        final long prime = 0x100000001b3L;
        for (int i = 0; i < limit; i++) {
            String tok = sorted.get(i);
            for (int j = 0; j < tok.length(); j++) {
                char ch = tok.charAt(j);
                hash ^= (ch & 0xff);
                hash *= prime;
                hash ^= ((ch >>> 8) & 0xff);
                hash *= prime;
            }
            hash ^= '\n';
            hash *= prime;
        }
        return String.format(Locale.US, "%016x", hash);
    }

    private static String normalizeFingerprintPart(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || isPureCountdownToken(trimmed)) {
            return "";
        }
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c)) {
                continue;
            }
            if ((c >= '0' && c <= '9') || (c >= '\uFF10' && c <= '\uFF19')) {
                continue;
            }
            sb.append(Character.toLowerCase(c));
        }
        String clean = sb.toString();
        if (clean.isEmpty() || isOnlyTimeUnit(clean)) {
            return "";
        }
        return clean.length() > 64 ? clean.substring(0, 64) : clean;
    }

    private static boolean isPureCountdownToken(String trimmed) {
        String lower = trimmed.toLowerCase(Locale.US);
        boolean sawDigit = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= '\uFF10' && c <= '\uFF19')) {
                sawDigit = true;
            } else if (!Character.isWhitespace(c)
                    && c != 's'
                    && c != 'e'
                    && c != 'c'
                    && c != '\u79d2'
                    && c != ':'
                    && c != '.'
                    && c != '/') {
                return false;
            }
        }
        return sawDigit;
    }

    private static boolean isOnlyTimeUnit(String clean) {
        return "s".equals(clean)
                || "sec".equals(clean)
                || "\u79d2".equals(clean)
                || ":".equals(clean)
                || "/".equals(clean);
    }

    /**
     * Returns true when automated actions should yield because the user is actively touching the
     * screen or recently touched/scrolled within quiet windows.
     */
    public static boolean shouldYieldToRecentUserTouch(
            boolean touching,
            long msSinceTouch,
            long msSinceMove,
            long touchQuietMs,
            long moveQuietMs) {
        if (touching) {
            return true;
        }
        if (msSinceTouch >= 0L && msSinceTouch < touchQuietMs) {
            return true;
        }
        if (msSinceMove >= 0L && msSinceMove < moveQuietMs) {
            return true;
        }
        return false;
    }
}
