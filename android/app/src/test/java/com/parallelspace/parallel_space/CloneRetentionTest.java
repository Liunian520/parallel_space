package com.parallelspace.parallel_space;

/**
 * 空列举不能当成「分身已经没了」。磁盘上还有目录时，完整标记也必须拿掉。
 */
public final class CloneRetentionTest {
    public static void main(String[] args) {
        check(!CloneRetention.mayRemoveAbsent(true, 0), "authoritative empty list does not delete");
        check(!CloneRetention.mayRemoveAbsent(false, 0), "failed empty list does not delete");
        check(!CloneRetention.mayRemoveAbsent(false, 3), "partial list does not delete");
        check(CloneRetention.mayRemoveAbsent(true, 2), "authoritative non-empty list may drop the absent one");

        check(CloneRetention.reportComplete(true, 2, false), "non-empty success stays complete");
        check(CloneRetention.reportComplete(true, 0, false), "empty and no disk can still be complete");
        check(!CloneRetention.reportComplete(true, 0, true), "empty while disk remains is not complete");
        check(!CloneRetention.reportComplete(false, 0, true), "enumeration failure stays incomplete");
        check(!CloneRetention.reportComplete(false, 4, false), "failed enumeration stays incomplete");

        check(CloneRetention.shouldReconcileDiskClone(true, false, true, true), "reconcile orphaned disk clone");
        check(!CloneRetention.shouldReconcileDiskClone(false, false, true, true), "skip reconcile when engine not ready");
        check(!CloneRetention.shouldReconcileDiskClone(true, true, true, true), "skip reconcile when already installed");
        check(!CloneRetention.shouldReconcileDiskClone(true, false, false, true), "skip reconcile when host missing");
        check(!CloneRetention.shouldReconcileDiskClone(true, false, true, false), "skip reconcile without disk data");

        check(CloneRetention.shouldAdoptListedRecovery(false, true, true), "adopt listed recovery clone");
        check(!CloneRetention.shouldAdoptListedRecovery(true, true, true), "skip already in store");
        check(!CloneRetention.shouldAdoptListedRecovery(false, false, true), "skip unlisted stale evidence");
        check(!CloneRetention.shouldAdoptListedRecovery(false, true, false), "skip listed without recovery evidence");

        check(CloneRetention.shouldReconcileEvidenceClone(true, false, true, true, 0, false), "reconcile disk clone when listed 0");
        check(CloneRetention.shouldReconcileEvidenceClone(true, false, true, true, 2, false), "reconcile disk clone when others listed");
        check(CloneRetention.shouldReconcileEvidenceClone(true, false, true, false, 0, true), "reconcile evidence clone when engine empty");
        check(!CloneRetention.shouldReconcileEvidenceClone(true, false, true, false, 1, true), "do not resurrect evidence-only when engine non-empty");
        check(!CloneRetention.shouldReconcileEvidenceClone(false, false, true, false, 0, true), "skip evidence reconcile when engine not ready");
        check(!CloneRetention.shouldReconcileEvidenceClone(true, true, true, false, 0, true), "skip evidence reconcile when already installed");
        check(!CloneRetention.shouldReconcileEvidenceClone(true, false, false, false, 0, true), "skip evidence reconcile when host absent");
        check(!CloneRetention.shouldReconcileEvidenceClone(true, false, true, false, 0, false), "skip reconcile without any evidence");

        check(CloneRetention.shouldAutoRecloneOnLaunch(true, false, true), "auto reclone on launch when absent in engine");
        check(!CloneRetention.shouldAutoRecloneOnLaunch(false, false, true), "skip launch reclone when engine not ready");
        check(!CloneRetention.shouldAutoRecloneOnLaunch(true, true, true), "skip launch reclone when already installed");
        check(!CloneRetention.shouldAutoRecloneOnLaunch(true, false, false), "skip launch reclone when host absent");
        System.out.println("CloneRetentionTest ok");
    }

    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
    }
}
