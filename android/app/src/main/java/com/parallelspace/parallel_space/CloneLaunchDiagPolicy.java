package com.parallelspace.parallel_space;

/**
 * Pure-Java helper policy for guest-process launch/stall diagnostics.
 */
public final class CloneLaunchDiagPolicy {

    private CloneLaunchDiagPolicy() {
    }

    public static boolean isBareApplicationClass(String actualClassName, String declaredClassName) {
        if (declaredClassName == null) {
            return false;
        }
        String declared = declaredClassName.trim();
        if (declared.isEmpty() || "android.app.Application".equals(declared)) {
            return false;
        }
        return "android.app.Application".equals(actualClassName);
    }

    public static String formatStackSummary(StackTraceElement[] frames, int maxFrames) {
        if (frames == null || frames.length == 0 || maxFrames <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (StackTraceElement el : frames) {
            if (el == null) {
                continue;
            }
            if (count >= maxFrames) {
                break;
            }
            String fullCls = el.getClassName();
            String simpleCls = fullCls == null ? "?" : fullCls.substring(fullCls.lastIndexOf('.') + 1);
            String method = el.getMethodName() == null ? "?" : el.getMethodName();
            String loc;
            int line = el.getLineNumber();
            if (el.isNativeMethod() || line == -2) {
                loc = "native";
            } else {
                String file = el.getFileName();
                if (file != null && line >= 0) {
                    loc = file + ":" + line;
                } else if (file != null) {
                    loc = file;
                } else if (line >= 0) {
                    loc = ":" + line;
                } else {
                    loc = "?";
                }
            }
            if (count > 0) {
                sb.append(" | ");
            }
            sb.append(simpleCls).append('.').append(method).append('(').append(loc).append(')');
            count++;
        }
        return sb.toString();
    }

    public static boolean shouldEmitLifecycleLog(int emittedCount, int maxCount) {
        return emittedCount >= 0 && maxCount > 0 && emittedCount < maxCount;
    }
}
