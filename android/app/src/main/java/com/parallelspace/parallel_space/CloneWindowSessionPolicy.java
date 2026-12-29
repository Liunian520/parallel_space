package com.parallelspace.parallel_space;

/**
 * 分身进程内 {@code IWindowSession} 窗口参数兼容决策（纯 Java，不依赖 Android SDK，便于单测）。
 *
 * <p>Bcore 的 {@code IWindowSessionProxy} 仅代理了 {@code addToDisplay} /
 * {@code addToDisplayAsUser} / {@code relayout}，未覆盖 Android 11+ 的
 * {@code addToDisplayWithoutInputChannel} / {@code relayoutAsync}，也未处理：
 * <ul>
 *   <li>分身应用在应用内弹出悬浮/Toast/旧式告警窗口时未携带宿主悬浮窗权限；
 *   <li>Android 8.0+ 仍使用 {@code TYPE_PHONE}/{@code TYPE_SYSTEM_ALERT}/{@code TYPE_TOAST} 等旧类型；
 *   <li>子窗口（Dialog/PopupWindow）偶发缺少有效 token 或需要安全降级为应用内 Panel（{@code TYPE_APPLICATION_PANEL}）。
 * </ul>
 */
public final class CloneWindowSessionPolicy {
    public static final int FIRST_APPLICATION_WINDOW = 1;
    public static final int LAST_APPLICATION_WINDOW = 99;
    public static final int TYPE_APPLICATION_PANEL = 1000;
    public static final int FIRST_SUB_WINDOW = 1000;
    public static final int LAST_SUB_WINDOW = 1999;

    public static final int TYPE_PHONE = 2002;
    public static final int TYPE_SYSTEM_ALERT = 2003;
    public static final int TYPE_TOAST = 2005;
    public static final int TYPE_SYSTEM_OVERLAY = 2006;
    public static final int TYPE_PRIORITY_PHONE = 2007;
    public static final int TYPE_SYSTEM_ERROR = 2010;
    public static final int TYPE_APPLICATION_OVERLAY = 2038;

    private CloneWindowSessionPolicy() {}

    public static final class WindowFixPlan {
        public final int targetType;
        public final boolean attachActivityToken;
        public final boolean changed;

        public WindowFixPlan(int targetType, boolean attachActivityToken, boolean changed) {
            this.targetType = targetType;
            this.attachActivityToken = attachActivityToken;
            this.changed = changed;
        }
    }

    public static boolean isLegacyOverlayType(int type) {
        return type == TYPE_PHONE
                || type == TYPE_SYSTEM_ALERT
                || type == TYPE_TOAST
                || type == TYPE_SYSTEM_OVERLAY
                || type == TYPE_PRIORITY_PHONE
                || type == TYPE_SYSTEM_ERROR;
    }

    public static boolean isOverlayOrToastType(int type) {
        return type == TYPE_APPLICATION_OVERLAY || isLegacyOverlayType(type);
    }

    public static boolean isWindowAddMethod(String methodName) {
        if (methodName == null) return false;
        return methodName.startsWith("addToDisplay")
                || "add".equals(methodName)
                || "addWithoutInputChannel".equals(methodName);
    }

    public static boolean isWindowLayoutMethod(String methodName) {
        return isWindowAddMethod(methodName)
                || (methodName != null && methodName.startsWith("relayout"));
    }

    public static WindowFixPlan planWindowParams(
            int type,
            int sdkInt,
            boolean canDrawOverlays,
            boolean hasExplicitToken,
            boolean hasActiveActivityToken) {
        if (type >= FIRST_APPLICATION_WINDOW && type <= LAST_APPLICATION_WINDOW) {
            return new WindowFixPlan(type, false, false);
        }
        if (type >= FIRST_SUB_WINDOW && type <= LAST_SUB_WINDOW) {
            if (!hasExplicitToken && hasActiveActivityToken) {
                return new WindowFixPlan(type, true, true);
            }
            return new WindowFixPlan(type, false, false);
        }
        if (type == TYPE_TOAST && hasExplicitToken) {
            return new WindowFixPlan(type, false, false);
        }
        if (isLegacyOverlayType(type) && sdkInt >= 26) {
            if (canDrawOverlays) {
                return new WindowFixPlan(TYPE_APPLICATION_OVERLAY, false, true);
            }
            if (hasActiveActivityToken) {
                return new WindowFixPlan(TYPE_APPLICATION_PANEL, true, true);
            }
            return new WindowFixPlan(TYPE_APPLICATION_OVERLAY, false, true);
        }
        if (type == TYPE_APPLICATION_OVERLAY) {
            if (!canDrawOverlays && hasActiveActivityToken) {
                return new WindowFixPlan(TYPE_APPLICATION_PANEL, true, true);
            }
            return new WindowFixPlan(type, false, false);
        }
        return new WindowFixPlan(type, false, false);
    }

    public static final int ADD_OKAY = 0;
    public static final int ADD_BAD_APP_TOKEN = -1;
    public static final int ADD_BAD_SUBWINDOW_TOKEN = -2;
    public static final int ADD_NOT_APP_TOKEN = -3;
    public static final int ADD_PERMISSION_DENIED = -8;
    public static final int ADD_INVALID_DISPLAY = -9;
    public static final int ADD_INVALID_TYPE = -10;

    public static boolean isAddTokenOrPermissionFailure(int addResult) {
        return addResult == ADD_BAD_APP_TOKEN
                || addResult == ADD_BAD_SUBWINDOW_TOKEN
                || addResult == ADD_NOT_APP_TOKEN
                || addResult == ADD_PERMISSION_DENIED
                || addResult == ADD_INVALID_TYPE;
    }

    public static boolean shouldRetryAddResultAsAppPanel(
            int origType,
            int addResult,
            boolean hasActiveActivityToken,
            boolean alreadySameTypeAndToken) {
        if (!hasActiveActivityToken || alreadySameTypeAndToken) {
            return false;
        }
        if (origType >= FIRST_APPLICATION_WINDOW && origType <= LAST_APPLICATION_WINDOW) {
            return false;
        }
        return isAddTokenOrPermissionFailure(addResult);
    }

    public static boolean shouldRetryAsAppPanel(
            int type,
            boolean hasActiveActivityToken,
            String errorName,
            String errorMessage) {
        if (!hasActiveActivityToken) return false;
        boolean eligibleType = isOverlayOrToastType(type) || (type >= FIRST_SUB_WINDOW && type <= LAST_SUB_WINDOW);
        if (!eligibleType) return false;
        String err = errorName == null ? "" : errorName;
        if (err.contains("BadTokenException")
                || err.contains("SecurityException")
                || err.contains("InvalidDisplayException")) {
            return true;
        }
        String msg = errorMessage == null ? "" : errorMessage.toLowerCase(java.util.Locale.ROOT);
        return msg.contains("unable to add window") || msg.contains("permission denied for window type");
    }
}
