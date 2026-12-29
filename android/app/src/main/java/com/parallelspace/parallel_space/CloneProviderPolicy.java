package com.parallelspace.parallel_space;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java decision policy for BlackBox same-process ContentProvider resolution.
 *
 * Bcore's IActivityManagerProxy$GetContentProvider skips acquireContentProviderClient
 * and returns null whenever appConfig.bpid == BActivityThread.getAppPid().
 * For legitimate guest same-process providers (excluding system/GMS and known anti-detect
 * probes), returning a local ContentProviderHolder allows ActivityThread to install/bind
 * the provider directly in-process instead of stalling or failing on null.
 */
public final class CloneProviderPolicy {

    private static final String[] ANTI_DETECT_KEYWORDS = {
            "hades",
            "ztuni",
            "securityguard",
            "avdetector",
            "virtualdetect",
            "sandboxdetect",
            "emulatordetect",
            "fridadetect",
            "hookdetect",
    };

    private static final Set<String> SYSTEM_AUTHORITIES = new HashSet<>(Arrays.asList(
            "settings",
            "media",
            "telephony",
            "downloads",
            "contacts",
            "com.android.contacts",
            "call_log",
            "com.huawei.android.launcher.settings",
            "com.hihonor.android.launcher.settings"
    ));

    private CloneProviderPolicy() {
    }

    public static boolean isAntiDetectProviderName(String className) {
        if (className == null || className.trim().isEmpty()) {
            return false;
        }
        String lower = className.toLowerCase(Locale.ROOT);
        for (String kw : ANTI_DETECT_KEYWORDS) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    public static boolean shouldAttemptSameProcessFallback(
            String authority,
            String hostPkg,
            String resolvedPkg,
            String currentGuestPkg,
            String providerClassName) {
        if (isBlank(authority) || isBlank(resolvedPkg) || isBlank(currentGuestPkg) || isBlank(providerClassName)) {
            return false;
        }
        String auth = authority.trim();
        String rPkg = resolvedPkg.trim();
        String gPkg = currentGuestPkg.trim();
        if (auth.contains("proxy_content_provider_")) {
            return false;
        }
        if (SYSTEM_AUTHORITIES.contains(auth)
                || auth.startsWith("com.google.android.gms")
                || auth.startsWith("com.android.vending")
                || auth.startsWith("com.google.android.gsf")) {
            return false;
        }
        if (!rPkg.equals(gPkg)) {
            return false;
        }
        if (hostPkg != null && rPkg.equals(hostPkg.trim())) {
            return false;
        }
        return !isAntiDetectProviderName(providerClassName);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
