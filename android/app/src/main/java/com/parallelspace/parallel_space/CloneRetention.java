package com.parallelspace.parallel_space;

/**
 * 什么时候可以按引擎名单删掉界面上的分身。
 * 空名单不算「确认一台都没装」：Binder 失败时 BlackBox 会返回空列表而不抛错。
 */
public final class CloneRetention {
    private CloneRetention() {}

    /** 只有权威、并且至少列出一台时，缺席的分身才可以删。 */
    public static boolean mayRemoveAbsent(boolean authoritative, int listedCount) {
        return authoritative && listedCount > 0;
    }

    /**
     * 列举本身成功，但一台都没返回，而磁盘上还有分身目录时，不能再标成完整。
     * 没有磁盘证据的空名单仍可以标完整；界面层同样不会因此删掉已保存的分身。
     */
    public static boolean reportComplete(boolean enumeratedOk, int listedCount, boolean diskHasClones) {
        if (!enumeratedOk) return false;
        return !(listedCount == 0 && diskHasClones);
    }

    /** 磁盘仍有非空虚拟数据目录、但引擎登记表丢失且宿主已装该应用时，应原地补登记（不清空用户数据）。 */
    public static boolean shouldReconcileDiskClone(
            boolean engineReady,
            boolean alreadyInstalled,
            boolean hostInstalled,
            boolean diskHasData) {
        return engineReady && !alreadyInstalled && hostInstalled && diskHasData;
    }

    /** 引擎已列出的分身不在界面名单里、且磁盘/名称/快捷方式能证明曾是用户分身时，补回名单。 */
    public static boolean shouldAdoptListedRecovery(
            boolean alreadyInStore,
            boolean inListedApps,
            boolean hasRecoveryEvidence) {
        return !alreadyInStore && inListedApps && hasRecoveryEvidence;
    }

    /**
     * 启动原地补登记决策：
     * - 只要磁盘仍有非空用户目录，即补登记；
     * - 当引擎当前已登记数量为 0（例如系统升级或冷启动丢表）时，也允许按已保存名单 / 名称 / 快捷方式证据补登记，
     *   避免引擎丢表后卡死在「分身不存在」，同时在引擎已有其他正常分身（engineListedCount > 0）时不复活已删除残留。
     */
    public static boolean shouldReconcileEvidenceClone(
            boolean engineReady,
            boolean alreadyInstalled,
            boolean hostInstalled,
            boolean diskHasData,
            int engineListedCount,
            boolean hasSavedOrShortcutEvidence) {
        if (!engineReady || alreadyInstalled || !hostInstalled) {
            return false;
        }
        return diskHasData || (engineListedCount == 0 && hasSavedOrShortcutEvidence);
    }

    /** 点开活跃分身时若引擎登记缺失且宿主存在，尝试一次原地补登记再启动。 */
    public static boolean shouldAutoRecloneOnLaunch(
            boolean engineReady,
            boolean alreadyInstalled,
            boolean hostInstalled) {
        return engineReady && !alreadyInstalled && hostInstalled;
    }
}
