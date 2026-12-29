package com.parallelspace.parallel_space;

/**
 * Pure-Java decision policy for IAppOpsService proxy calls across Android 10-17.
 * Determines expected return value shapes (e.g. SyncNotedAppOp vs int mode) and
 * whether an IPC failure may safely fall back to MODE_ALLOWED without crashing
 * the cloned app via ClassCastException.
 */
public final class CloneAppOpsPolicy {

    public enum ReturnKind {
        SYNC_NOTED_OP,
        INT_MODE,
        BOOLEAN,
        OTHER
    }

    public enum CallKind {
        CHECK_OR_NOTE,
        START,
        FINISH,
        OTHER
    }

    private CloneAppOpsPolicy() {
    }

    public static ReturnKind classifyReturnType(String returnTypeName) {
        if (returnTypeName == null || returnTypeName.isEmpty()) {
            return ReturnKind.OTHER;
        }
        if ("android.app.SyncNotedAppOp".equals(returnTypeName)) {
            return ReturnKind.SYNC_NOTED_OP;
        }
        if ("int".equals(returnTypeName) || "java.lang.Integer".equals(returnTypeName)) {
            return ReturnKind.INT_MODE;
        }
        if ("boolean".equals(returnTypeName) || "java.lang.Boolean".equals(returnTypeName)) {
            return ReturnKind.BOOLEAN;
        }
        return ReturnKind.OTHER;
    }

    public static CallKind classifyCall(String methodName) {
        if (methodName == null || methodName.isEmpty()) {
            return CallKind.OTHER;
        }
        if (methodName.startsWith("finish")) {
            return CallKind.FINISH;
        }
        if (methodName.startsWith("startWatching")) {
            return CallKind.OTHER;
        }
        if (methodName.startsWith("check") || methodName.startsWith("note")) {
            return CallKind.CHECK_OR_NOTE;
        }
        if (methodName.startsWith("start")) {
            return CallKind.START;
        }
        return CallKind.OTHER;
    }

    public static boolean shouldFallbackAllowOnError(String methodName, String returnTypeName) {
        CallKind call = classifyCall(methodName);
        if (call != CallKind.CHECK_OR_NOTE && call != CallKind.START) {
            return false;
        }
        ReturnKind ret = classifyReturnType(returnTypeName);
        return ret == ReturnKind.SYNC_NOTED_OP
                || ret == ReturnKind.INT_MODE
                || ret == ReturnKind.BOOLEAN;
    }

    public static boolean shouldSwallowOnError(String methodName) {
        return classifyCall(methodName) == CallKind.FINISH;
    }
}
