package com.parallelspace.parallel_space;

/**
 * 单分身稳定性与兼容模式纯策略（不依赖 Android SDK）。
 *
 * <p>控制两层防护：
 * 1. 极简兼容模式（{@code compatMode}）：启动前跳过自动宏、视图桥、窗口 Insets 干预、
 *    独立环境伪装及附加定位/隐私钩子，只保留最核心的进程隔离与身份兜底；
 * 2. 通用系统服务守卫（{@code universalBinderGuard}，默认开启）：对 Bcore 未专门代理的
 *    Android 系统服务透明包装，自动修正 guest 包名 / AttributionSource / UID 并对安全异常做安全兜底；
 * 3. 单独关闭窗口边距干预（{@code skipWindowInsets}）：仅跳过 Activity 内容区 Insets 注入，
 *    不影响其它增强功能。
 */
public final class CloneCompatModePolicy {

    public static final class Record {
        public final boolean compatMode;
        public final boolean universalBinderGuard;
        public final boolean skipWindowInsets;
        public final long updatedAtMs;
        public final boolean userExplicit;

        public Record(
                boolean compatMode,
                boolean universalBinderGuard,
                boolean skipWindowInsets,
                long updatedAtMs) {
            this(compatMode, universalBinderGuard, skipWindowInsets, updatedAtMs, false);
        }

        public Record(
                boolean compatMode,
                boolean universalBinderGuard,
                boolean skipWindowInsets,
                long updatedAtMs,
                boolean userExplicit) {
            this.compatMode = compatMode;
            this.universalBinderGuard = universalBinderGuard;
            this.skipWindowInsets = skipWindowInsets;
            this.updatedAtMs = Math.max(0L, updatedAtMs);
            this.userExplicit = userExplicit;
        }

        public static Record defaults() {
            return new Record(false, true, false, 0L, false);
        }
    }

    private CloneCompatModePolicy() {}

    public static String normalizeKey(String pkg, int userId) {
        if (userId < 0 || !CloneDataPolicy.isSafePackageName(pkg)) return "";
        return pkg.trim() + "#" + userId;
    }

    public static boolean isCustom(Record r) {
        return r != null && (r.compatMode || !r.universalBinderGuard || r.skipWindowInsets);
    }

    public static boolean isStored(Record r) {
        return r != null && (r.userExplicit || isCustom(r));
    }

    public static boolean shouldSkipOptionalHooks(Record r) {
        return r != null && r.compatMode;
    }

    public static boolean shouldSkipWindowInsets(Record r) {
        return r != null && (r.compatMode || r.skipWindowInsets);
    }

    public static boolean shouldUseUniversalBinderGuard(Record r) {
        return r == null || r.universalBinderGuard;
    }
}
