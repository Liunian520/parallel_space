package com.parallelspace.parallel_space;

import java.lang.reflect.Array;
import java.util.Locale;

/**
 * 分身登录后兼容性修复与分格验证码填入的纯 Java 决策策略（不依赖 Android SDK）。
 *
 * 覆盖：
 * 1. Connectivity / Wi-Fi / InputMethod / Autofill / Clipboard Binder 参数里的
 *    guest 包名 -> host 包名 改写判定；
 * 2. AMS bindService / bindServiceInstance / bindIsolatedService 外部服务识别与
 *    callingPackage / instanceName 参数保护（不清空 isolated instanceName）；
 * 3. Uid / UserId / AttributionTag 重试判定与按返回类型安全兜底（避免返回 Integer(0) 给引用类型）；
 * 4. 分格验证码（splitPerBox）已空时不发多余空串清空指令的判定。
 */
public final class CloneLoginCompatPolicy {
    private CloneLoginCompatPolicy() {}

    public static boolean isGuestPackage(String value, String guestPkg, String hostPkg) {
        if (value == null || guestPkg == null || guestPkg.isEmpty()) return false;
        if (hostPkg != null && hostPkg.equals(guestPkg)) return false;
        return guestPkg.equals(value);
    }

    public static String sanitizePackageArg(String arg, String guestPkg, String hostPkg) {
        if (hostPkg == null || hostPkg.isEmpty()) return arg;
        return isGuestPackage(arg, guestPkg, hostPkg) ? hostPkg : arg;
    }

    public static int findCallingPackageArgIndex(Object[] args, int minIndex, String guestPkg, String hostPkg) {
        if (args == null || guestPkg == null || guestPkg.isEmpty()) return -1;
        if (hostPkg != null && hostPkg.equals(guestPkg)) return -1;
        int start = Math.max(0, minIndex);
        for (int i = start; i < args.length; i++) {
            Object a = args[i];
            if (a instanceof String && guestPkg.equals(a)) {
                return i;
            }
        }
        return -1;
    }

    public static boolean isWebViewPackage(String pkg) {
        if (pkg == null) return false;
        String p = pkg.trim().toLowerCase(Locale.ROOT);
        if (p.isEmpty()) return false;
        return p.equals("com.google.android.webview")
                || p.startsWith("com.google.android.webview.")
                || p.equals("com.android.webview")
                || p.equals("com.android.chrome")
                || p.startsWith("com.android.chrome.")
                || p.equals("com.miui.webview")
                || p.equals("com.xiaomi.webview")
                || p.equals("com.huawei.webview")
                || p.equals("com.heytap.webview")
                || p.equals("com.sec.android.app.sbrowser")
                || p.startsWith("com.sec.android.app.sbrowser.")
                || p.equals("org.chromium.webview_shell");
    }

    public static boolean isExternalBindService(boolean resolvedInClone, String targetPkg, String guestPkg) {
        if (resolvedInClone) return false;
        if (targetPkg != null && !targetPkg.isEmpty() && targetPkg.equals(guestPkg)) {
            return true;
        }
        return true;
    }

    public static boolean shouldRewriteUidMethod(String methodName) {
        if (methodName == null || methodName.isEmpty()) return false;
        String lower = methodName.toLowerCase(Locale.ROOT);
        return lower.contains("uid") || lower.contains("forpackage") || lower.contains("package");
    }

    public static boolean shouldRewriteUserIdMethod(String methodName) {
        if (methodName == null || methodName.isEmpty()) return false;
        String lower = methodName.toLowerCase(Locale.ROOT);
        return lower.contains("bind")
                || lower.contains("clip")
                || lower.contains("session")
                || lower.contains("client")
                || lower.contains("autofill")
                || lower.contains("service")
                || lower.contains("user")
                || lower.contains("window")
                || lower.contains("input");
    }

    public static boolean shouldRetryWithoutAttributionTag(Throwable err) {
        Throwable cur = err;
        for (int depth = 0; cur != null && depth < 4; depth++) {
            if (cur instanceof SecurityException) return true;
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("attribution")
                        || lower.contains("does not belong to")
                        || (lower.contains("package") && lower.contains("uid"))) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    public static Object safeFallbackReturn(Class<?> returnType) {
        if (returnType == null || returnType == Void.TYPE) return null;
        if (returnType == Boolean.TYPE || returnType == Boolean.class) return Boolean.FALSE;
        if (returnType == Integer.TYPE || returnType == Integer.class) return Integer.valueOf(0);
        if (returnType == Long.TYPE || returnType == Long.class) return Long.valueOf(0L);
        if (returnType == Float.TYPE || returnType == Float.class) return Float.valueOf(0f);
        if (returnType == Double.TYPE || returnType == Double.class) return Double.valueOf(0d);
        if (returnType == Short.TYPE || returnType == Short.class) return Short.valueOf((short) 0);
        if (returnType == Byte.TYPE || returnType == Byte.class) return Byte.valueOf((byte) 0);
        if (returnType == Character.TYPE || returnType == Character.class) return Character.valueOf('\0');
        if (returnType.isArray()) {
            Class<?> comp = returnType.getComponentType();
            return comp == null ? null : Array.newInstance(comp, 0);
        }
        return null;
    }

    public static boolean shouldSkipClearForSplitBox(boolean splitPerBox, String currentText) {
        return splitPerBox && (currentText == null || currentText.isEmpty());
    }
}
