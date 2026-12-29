package com.parallelspace.parallel_space;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 通用系统服务 Binder 守卫纯策略（不依赖 Android SDK）。
 *
 * <p>在分身进程（{@code :pN}）拦截 {@code ServiceManager.getService / getService2}：
 * <ul>
 *   <li>核心图形/媒体/生命周期与已有专门代理的服务一律排除（{@link #DENYLIST_SERVICES}），零干扰；</li>
 *   <li>其余未专门适配的系统服务自动套一层透明代理，统一修正 guest 包名、{@code AttributionSource}、
 *       UID/UserId 并在发生 {@code SecurityException} 时按返回类型做安全兜底，大幅降低高版本 Android
 *       上不同应用的未预期崩溃。</li>
 * </ul>
 */
public final class CloneUniversalBinderPolicy {

    private static final Set<String> DENYLIST_SERVICES = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    // Core & lifecycle
                    "activity",
                    "activity_task",
                    "package",
                    "window",
                    "content",
                    "mount",
                    "storaged",
                    "vold",
                    "netd",
                    "dnsresolver",
                    "processinfo",
                    "meminfo",
                    "cpuinfo",
                    "gfxinfo",
                    "dbinfo",
                    "binder_calls_stats",
                    "looper_stats",
                    "incident",
                    "stats",
                    "statsmanager",
                    "webviewupdate",
                    "accessibility",
                    // Graphics / input / hardware / media
                    "SurfaceFlinger",
                    "display",
                    "input",
                    "power",
                    "sensorservice",
                    "graphicsstats",
                    "gpu",
                    "thermalservice",
                    "vibrator",
                    "vibrator_manager",
                    "media.camera",
                    "media.audio_flinger",
                    "media.audio_policy",
                    "media.player",
                    "media.extractor",
                    "media.codec",
                    "media.metrics",
                    "audio",
                    "drm.drmManager",
                    "media.drm",
                    // Already explicitly proxied by Bcore or specialized fixes
                    "connectivity",
                    "wifi",
                    "input_method",
                    "autofill",
                    "clipboard",
                    "appops",
                    "location",
                    "locale",
                    "notification",
                    "user",
                    "account",
                    "alarm",
                    "jobscheduler",
                    "telephony.registry",
                    "phone",
                    "iphonesubinfo",
                    "isms",
                    "shortcut",
                    "launcherapps",
                    "media_session",
                    "media_router",
                    "appwidget",
                    "contexthub",
                    "device_identifiers",
                    "device_policy",
                    "fingerprint",
                    "network_management",
                    "permissionmgr",
                    "persistent_data_block",
                    "sensitive_content_protection_service",
                    "sensor_privacy",
                    "storagestats",
                    "system_update",
                    "vpn_management",
                    "wifiscanner",
                    "restrictions",
                    "security",
                    // Low-level security / native-only
                    "keystore",
                    "android.security.keystore",
                    "android.security.keystore2",
                    "gatekeeper",
                    "credstore"
            )));

    private CloneUniversalBinderPolicy() {}

    public static boolean isServiceEligible(String serviceName) {
        if (serviceName == null) return false;
        String trimmed = serviceName.trim();
        if (trimmed.isEmpty()) return false;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("media.")
                || lower.startsWith("android.hardware.")
                || lower.startsWith("vendor.")
                || lower.startsWith("vivo_")
                || lower.startsWith("vivo.")
                || lower.startsWith("bbk_")
                || lower.startsWith("bbk.")
                || lower.startsWith("iqoo_")
                || lower.startsWith("iqoo.")
                || lower.startsWith("vgc_")) {
            return false;
        }
        return !DENYLIST_SERVICES.contains(trimmed);
    }

    public static boolean isDescriptorEligible(String descriptor) {
        if (descriptor == null) return false;
        String d = descriptor.trim();
        if (d.isEmpty() || !d.contains(".")) return false;
        String lower = d.toLowerCase(Locale.ROOT);
        if (lower.startsWith("com.parallelspace.")
                || lower.startsWith("top.niunaijun.")
                || lower.startsWith("android.hardware.")
                || lower.startsWith("vendor.")
                || lower.startsWith("vivo.")
                || lower.startsWith("com.vivo.")
                || lower.startsWith("com.bbk.")
                || lower.startsWith("com.iqoo.")) {
            return false;
        }
        return !"android.os.IServiceManager".equals(d);
    }

    public static boolean shouldRewriteUidMethod(String methodName) {
        if (methodName == null || methodName.isEmpty()) return false;
        if (CloneLoginCompatPolicy.shouldRewriteUidMethod(methodName)) return true;
        String lower = methodName.toLowerCase(Locale.ROOT);
        return lower.contains("foruid")
                || lower.contains("byuid")
                || lower.endsWith("uid")
                || lower.contains("packageuid")
                || lower.contains("attribution");
    }

    public static boolean shouldRewriteUserIdMethod(String methodName) {
        if (methodName == null || methodName.isEmpty()) return false;
        if (CloneLoginCompatPolicy.shouldRewriteUserIdMethod(methodName)) return true;
        String lower = methodName.toLowerCase(Locale.ROOT);
        return lower.contains("foruser")
                || lower.contains("asuser")
                || lower.contains("userid")
                || lower.contains("withuser");
    }

    public static boolean shouldFallbackOnSecurityException(String serviceName, String methodName) {
        if (methodName == null || methodName.isEmpty()) return false;
        return !"asBinder".equals(methodName)
                && !"toString".equals(methodName)
                && !"hashCode".equals(methodName)
                && !"equals".equals(methodName);
    }

    public static boolean isServiceManagerLookupMethod(String methodName) {
        return "getService".equals(methodName)
                || "checkService".equals(methodName)
                || "getService2".equals(methodName)
                || "checkService2".equals(methodName);
    }
}
