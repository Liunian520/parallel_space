package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * CloneViewEndpointPolicy 纯 Java 单元测试。
 */
public final class CloneViewEndpointPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        upsertMergesSamePidPrunesStaleAndCaps();
        rankPrioritizesPreferredResumedAndMergesDuplicates();
        jsonRoundTripAndMalformedResilience();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneViewEndpointPolicyTest ok");
    }

    private static CloneViewEndpointPolicy.Endpoint ep(
            int pid,
            int port,
            String token,
            String pkg,
            int userId,
            String activity,
            boolean resumed,
            long ts,
            boolean hasBinder) {
        return new CloneViewEndpointPolicy.Endpoint(
                pid, port, token, pkg, userId, activity, resumed, ts, hasBinder);
    }

    private static void upsertMergesSamePidPrunesStaleAndCaps() {
        long now = 1_000_000L;
        long maxAge = 60_000L;
        List<CloneViewEndpointPolicy.Endpoint> existing = Arrays.asList(
                ep(0, 1000, "bad", "com.bad", 0, "A", true, now, false),
                ep(10, 41000, "old", "com.stale", 0, "OldAct", true, now - maxAge - 1, false),
                ep(11, 41011, "tok11", "com.a", 0, "ActA", false, now - 1000, false),
                ep(12, 41012, "tok12", "com.b", 0, "ActB", true, now - 500, false)
        );
        // Same pid 11 arrives without port/token -> must preserve existing port/token and hasBinder
        CloneViewEndpointPolicy.Endpoint incoming = ep(11, 0, "", "com.a", 0, "ActA2", true, now, true);
        List<CloneViewEndpointPolicy.Endpoint> updated =
                CloneViewEndpointPolicy.upsert(existing, incoming, now, maxAge, 2);

        check(updated.size() == 2, "capped at maxEntries=2 and pruned stale/invalid");
        check(updated.get(0).pid == 11, "newest ts first");
        check(updated.get(0).port == 41011, "preserved existing port when incoming port=0");
        check("tok11".equals(updated.get(0).token), "preserved existing token when incoming empty");
        check("ActA2".equals(updated.get(0).activity) && updated.get(0).resumed && updated.get(0).hasBinder,
                "updated metadata and binder flag");
        check(updated.get(1).pid == 12, "second freshest retained");

        // Merging an older multi-user endpoint (pid=200, pkg="com.edu.whut", userId=2) with a newer
        // early-lifecycle endpoint (pid=200, pkg="", userId=0) preserves BOTH pkg and userId=2.
        List<CloneViewEndpointPolicy.Endpoint> multiUser = Arrays.asList(
                ep(200, 42000, "t200", "com.edu.whut", 2, "MainActivity", false, now - 100, false),
                ep(200, 42000, "t200", "", 0, "", true, now, true)
        );
        List<CloneViewEndpointPolicy.Endpoint> mergedMulti =
                CloneViewEndpointPolicy.rank(multiUser, "com.edu.whut", 2);
        check(mergedMulti.size() == 1
                && "com.edu.whut".equals(mergedMulti.get(0).pkg)
                && mergedMulti.get(0).userId == 2
                && mergedMulti.get(0).resumed
                && mergedMulti.get(0).hasBinder,
                "preserves older pkg AND paired userId when newer entry lacks pkg");
    }

    private static void rankPrioritizesPreferredResumedAndMergesDuplicates() {
        List<CloneViewEndpointPolicy.Endpoint> inputs = Arrays.asList(
                // 1. Old background binder-only for other app
                ep(101, 0, "", "com.other", 0, "OtherBg", false, 5000L, true),
                // 2. Resumed other app (no binder)
                ep(102, 50102, "t102", "com.other", 0, "OtherFg", true, 3000L, false),
                // 3. Preferred package userId=0 paused (both disk + live binder duplicate)
                ep(103, 50103, "t103", "com.target", 0, "TargetPaused", false, 6000L, false),
                ep(103, 0, "", "com.target", 0, "TargetPaused", false, 6100L, true),
                // 4. Preferred package userId=1 resumed (wrong userId relative to pref=0)
                ep(104, 50104, "t104", "com.target", 1, "TargetU1", true, 4000L, true),
                // 5. Preferred package userId=0 resumed (winner!)
                ep(105, 50105, "t105", "com.target", 0, "TargetLogin", true, 2000L, false),
                // 6. Background other app with binder vs without binder
                ep(106, 50106, "t106", "com.z", 0, "ZBg", false, 7000L, false)
        );

        List<CloneViewEndpointPolicy.Endpoint> ranked =
                CloneViewEndpointPolicy.rank(inputs, "com.target", 0);

        check(ranked.size() == 6, "deduped pid 103 to single merged entry, size=" + ranked.size());
        check(ranked.get(0).pid == 105, "preferred+resumed wins first");
        check(ranked.get(1).pid == 104, "other resumed user comes before paused preferred");
        check(ranked.get(2).pid == 102, "other resumed beats paused");
        check(ranked.get(3).pid == 103, "paused preferred beats other paused");
        check(ranked.get(3).hasBinder && ranked.get(3).port == 50103 && "t103".equals(ranked.get(3).token),
                "merged disk port/token with live binder for pid 103");
        check(ranked.get(4).pid == 101, "paused binder beats paused non-binder even with older ts");
        check(ranked.get(5).pid == 106, "paused non-binder last");
    }

    private static void jsonRoundTripAndMalformedResilience() {
        List<CloneViewEndpointPolicy.Endpoint> list = new ArrayList<CloneViewEndpointPolicy.Endpoint>();
        list.add(ep(2345, 45678, "abc\"123\\def", "com.edu.whut", 2, "com.edu.Login$Main", true, 1795617962640L, true));
        list.add(ep(2346, 0, "", "com.tencent.mm", 0, "LauncherUI", false, 1795617900000L, false));

        String json = CloneViewEndpointPolicy.encodeJson(list);
        List<CloneViewEndpointPolicy.Endpoint> decoded = CloneViewEndpointPolicy.decodeJson(json);

        check(decoded.size() == 2, "round-trip count");
        CloneViewEndpointPolicy.Endpoint d0 = decoded.get(0);
        check(d0.pid == 2345 && d0.port == 45678 && "abc\"123\\def".equals(d0.token), "token escaping preserved");
        check("com.edu.whut".equals(d0.pkg) && d0.userId == 2 && "com.edu.Login$Main".equals(d0.activity),
                "pkg/user/activity preserved");
        check(d0.resumed && d0.ts == 1795617962640L && d0.hasBinder, "booleans/ts preserved");

        CloneViewEndpointPolicy.Endpoint d1 = decoded.get(1);
        check(d1.pid == 2346 && d1.port == 0 && !d1.resumed && !d1.hasBinder, "second endpoint preserved");

        check(CloneViewEndpointPolicy.decodeJson(null).isEmpty(), "null json empty");
        check(CloneViewEndpointPolicy.decodeJson("not json").isEmpty(), "garbage json empty");
        List<CloneViewEndpointPolicy.Endpoint> partial = CloneViewEndpointPolicy.decodeJson(
                "[{\"pid\":0,\"pkg\":\"bad\"},\"junk\",{\"pid\":777,\"port\":8888,\"token\":\"ok\",\"pkg\":\"com.good\",\"userId\":1,\"activity\":\"Main\",\"resumed\":true,\"ts\":123}]");
        check(partial.size() == 1 && partial.get(0).pid == 777 && "com.good".equals(partial.get(0).pkg),
                "skips malformed elements and recovers valid objects");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            failed++;
            System.err.println("FAIL: " + msg);
        }
    }
}
