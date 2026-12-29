package com.parallelspace.parallel_space;

public class CloneActivityClientPolicyTest {
    private static int failed = 0;

    public static void main(String[] args) {
        classifiesMethods();
        evaluatesErrorSwallowing();
        providesDefaultFallbackValues();
        if (failed > 0) {
            System.exit(1);
        }
        System.out.println("CloneActivityClientPolicyTest PASSED");
    }

    private static void classifiesMethods() {
        check(CloneActivityClientPolicy.classifyMethod("activityResumed")
                == CloneActivityClientPolicy.MethodKind.ACTIVITY_RESUMED, "activityResumed");
        check(CloneActivityClientPolicy.classifyMethod("activityDestroyed")
                == CloneActivityClientPolicy.MethodKind.ACTIVITY_DESTROYED, "activityDestroyed");
        check(CloneActivityClientPolicy.classifyMethod("finishActivity")
                == CloneActivityClientPolicy.MethodKind.FINISH_ACTIVITY, "finishActivity");
        check(CloneActivityClientPolicy.classifyMethod("setTaskDescription")
                == CloneActivityClientPolicy.MethodKind.SET_TASK_DESCRIPTION, "setTaskDescription");
        check(CloneActivityClientPolicy.classifyMethod("setRequestedOrientation")
                == CloneActivityClientPolicy.MethodKind.SET_REQUESTED_ORIENTATION, "setRequestedOrientation");
        check(CloneActivityClientPolicy.classifyMethod("convertToTranslucent")
                == CloneActivityClientPolicy.MethodKind.CONVERT_TRANSLUCENT, "convertToTranslucent");
        check(CloneActivityClientPolicy.classifyMethod("convertFromTranslucent")
                == CloneActivityClientPolicy.MethodKind.CONVERT_TRANSLUCENT, "convertFromTranslucent");
        check(CloneActivityClientPolicy.classifyMethod("getTaskForActivity")
                == CloneActivityClientPolicy.MethodKind.OTHER, "other method");
    }

    private static void evaluatesErrorSwallowing() {
        check(CloneActivityClientPolicy.shouldSwallowError(
                        CloneActivityClientPolicy.MethodKind.SET_REQUESTED_ORIENTATION,
                        "java.lang.IllegalStateException",
                        "Only fullscreen opaque activities can request orientation"),
                "swallows non-fullscreen orientation IllegalStateException");
        check(CloneActivityClientPolicy.shouldSwallowError(
                        CloneActivityClientPolicy.MethodKind.CONVERT_TRANSLUCENT,
                        "java.lang.IllegalArgumentException",
                        "bad token"),
                "swallows convertToTranslucent error");
        check(CloneActivityClientPolicy.shouldSwallowError(
                        CloneActivityClientPolicy.MethodKind.ACTIVITY_RESUMED,
                        "java.lang.SecurityException",
                        "uid mismatch"),
                "swallows activityResumed validation error");
        check(!CloneActivityClientPolicy.shouldSwallowError(
                        CloneActivityClientPolicy.MethodKind.OTHER,
                        "java.lang.IllegalStateException",
                        "Only fullscreen opaque activities can request orientation"),
                "never swallows OTHER method errors");
    }

    private static void providesDefaultFallbackValues() {
        check(Boolean.FALSE.equals(CloneActivityClientPolicy.defaultFallbackReturn("boolean")),
                "boolean fallback is false");
        check(Integer.valueOf(0).equals(CloneActivityClientPolicy.defaultFallbackReturn("int")),
                "int fallback is 0");
        check(CloneActivityClientPolicy.defaultFallbackReturn("void") == null,
                "void fallback is null");
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + message);
        }
    }
}
