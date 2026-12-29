package com.parallelspace.parallel_space;

public class CloneAppOpsPolicyTest {
    private static int failed = 0;

    public static void main(String[] args) {
        classifiesReturnTypes();
        classifiesCallKinds();
        evaluatesSafeErrorFallback();
        if (failed > 0) {
            System.exit(1);
        }
        System.out.println("CloneAppOpsPolicyTest PASSED");
    }

    private static void classifiesReturnTypes() {
        check(CloneAppOpsPolicy.classifyReturnType("android.app.SyncNotedAppOp")
                == CloneAppOpsPolicy.ReturnKind.SYNC_NOTED_OP, "SyncNotedAppOp return");
        check(CloneAppOpsPolicy.classifyReturnType("int")
                == CloneAppOpsPolicy.ReturnKind.INT_MODE, "int return");
        check(CloneAppOpsPolicy.classifyReturnType("java.lang.Integer")
                == CloneAppOpsPolicy.ReturnKind.INT_MODE, "Integer return");
        check(CloneAppOpsPolicy.classifyReturnType("boolean")
                == CloneAppOpsPolicy.ReturnKind.BOOLEAN, "boolean return");
        check(CloneAppOpsPolicy.classifyReturnType("void")
                == CloneAppOpsPolicy.ReturnKind.OTHER, "void return");
    }

    private static void classifiesCallKinds() {
        check(CloneAppOpsPolicy.classifyCall("noteOperation")
                == CloneAppOpsPolicy.CallKind.CHECK_OR_NOTE, "noteOperation");
        check(CloneAppOpsPolicy.classifyCall("noteProxyOperation")
                == CloneAppOpsPolicy.CallKind.CHECK_OR_NOTE, "noteProxyOperation");
        check(CloneAppOpsPolicy.classifyCall("checkOperation")
                == CloneAppOpsPolicy.CallKind.CHECK_OR_NOTE, "checkOperation");
        check(CloneAppOpsPolicy.classifyCall("startOperation")
                == CloneAppOpsPolicy.CallKind.START, "startOperation");
        check(CloneAppOpsPolicy.classifyCall("startProxyOperation")
                == CloneAppOpsPolicy.CallKind.START, "startProxyOperation");
        check(CloneAppOpsPolicy.classifyCall("startWatchingMode")
                == CloneAppOpsPolicy.CallKind.OTHER, "startWatchingMode stays OTHER");
        check(CloneAppOpsPolicy.classifyCall("finishOperation")
                == CloneAppOpsPolicy.CallKind.FINISH, "finishOperation");
    }

    private static void evaluatesSafeErrorFallback() {
        check(CloneAppOpsPolicy.shouldFallbackAllowOnError("noteOperation", "android.app.SyncNotedAppOp"),
                "noteOperation SyncNotedAppOp falls back to allow on error");
        check(CloneAppOpsPolicy.shouldFallbackAllowOnError("noteProxyOperation", "android.app.SyncNotedAppOp"),
                "noteProxyOperation SyncNotedAppOp falls back");
        check(CloneAppOpsPolicy.shouldFallbackAllowOnError("startOperation", "android.app.SyncNotedAppOp"),
                "startOperation SyncNotedAppOp falls back");
        check(CloneAppOpsPolicy.shouldFallbackAllowOnError("checkOperation", "int"),
                "checkOperation int falls back");
        check(!CloneAppOpsPolicy.shouldFallbackAllowOnError("finishOperation", "void"),
                "finishOperation does not fallback allow");
        check(!CloneAppOpsPolicy.shouldFallbackAllowOnError("startWatchingMode", "void"),
                "startWatchingMode does not fallback allow");
        check(CloneAppOpsPolicy.shouldSwallowOnError("finishOperation"),
                "finishOperation swallows error");
        check(!CloneAppOpsPolicy.shouldSwallowOnError("noteOperation"),
                "noteOperation does not simply swallow to null");
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + message);
        }
    }
}
