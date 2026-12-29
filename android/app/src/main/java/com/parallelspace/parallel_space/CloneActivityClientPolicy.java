package com.parallelspace.parallel_space;

/**
 * Pure-Java decision policy for android.app.IActivityClientController proxy calls.
 * Protects cloned apps from uncaught orientation/translucent exceptions on floating popups
 * and safely ignores system IPC validation errors after virtual state has already synced.
 */
public final class CloneActivityClientPolicy {

    public enum MethodKind {
        ACTIVITY_RESUMED,
        ACTIVITY_DESTROYED,
        FINISH_ACTIVITY,
        SET_TASK_DESCRIPTION,
        SET_REQUESTED_ORIENTATION,
        CONVERT_TRANSLUCENT,
        OTHER
    }

    private CloneActivityClientPolicy() {
    }

    public static MethodKind classifyMethod(String methodName) {
        if (methodName == null || methodName.isEmpty()) {
            return MethodKind.OTHER;
        }
        if ("activityResumed".equals(methodName)) {
            return MethodKind.ACTIVITY_RESUMED;
        }
        if ("activityDestroyed".equals(methodName)) {
            return MethodKind.ACTIVITY_DESTROYED;
        }
        if ("finishActivity".equals(methodName)) {
            return MethodKind.FINISH_ACTIVITY;
        }
        if ("setTaskDescription".equals(methodName)) {
            return MethodKind.SET_TASK_DESCRIPTION;
        }
        if ("setRequestedOrientation".equals(methodName)) {
            return MethodKind.SET_REQUESTED_ORIENTATION;
        }
        if (methodName.startsWith("convertToTranslucent")
                || methodName.startsWith("convertFromTranslucent")) {
            return MethodKind.CONVERT_TRANSLUCENT;
        }
        return MethodKind.OTHER;
    }

    public static boolean shouldSwallowError(MethodKind kind, String errorClassName, String message) {
        if (kind == null || kind == MethodKind.OTHER) {
            return false;
        }
        String err = errorClassName == null ? "" : errorClassName;
        String msg = message == null ? "" : message;

        if (kind == MethodKind.SET_REQUESTED_ORIENTATION) {
            return err.endsWith("IllegalStateException")
                    || err.endsWith("SecurityException")
                    || err.endsWith("IllegalArgumentException")
                    || msg.contains("Only fullscreen opaque");
        }
        if (kind == MethodKind.CONVERT_TRANSLUCENT) {
            return err.endsWith("IllegalStateException")
                    || err.endsWith("SecurityException")
                    || err.endsWith("IllegalArgumentException")
                    || err.endsWith("NullPointerException");
        }
        if (kind == MethodKind.ACTIVITY_RESUMED
                || kind == MethodKind.ACTIVITY_DESTROYED
                || kind == MethodKind.FINISH_ACTIVITY
                || kind == MethodKind.SET_TASK_DESCRIPTION) {
            return err.endsWith("IllegalArgumentException")
                    || err.endsWith("IllegalStateException")
                    || err.endsWith("SecurityException")
                    || err.endsWith("NullPointerException");
        }
        return false;
    }

    public static Object defaultFallbackReturn(String returnTypeName) {
        if ("boolean".equals(returnTypeName) || "java.lang.Boolean".equals(returnTypeName)) {
            return Boolean.FALSE;
        }
        if ("int".equals(returnTypeName) || "java.lang.Integer".equals(returnTypeName)) {
            return Integer.valueOf(0);
        }
        return null;
    }
}
