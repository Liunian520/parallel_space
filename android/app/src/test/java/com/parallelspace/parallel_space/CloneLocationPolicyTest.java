package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

/**
 * CloneLocationPolicy 与 CloneLocationFile 纯 Java 单元测试。
 */
public final class CloneLocationPolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        policyChecks();
        fileRoundtripIsolationAndCorruptGuard();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneLocationPolicyTest ok");
    }

    private static void policyChecks() {
        check(CloneLocationPolicy.isValidCoords(39.9042, 116.4074), "Beijing coords valid");
        check(CloneLocationPolicy.isValidCoords(-90.0, 180.0), "boundary valid");
        check(!CloneLocationPolicy.isValidCoords(90.001, 0.0), "lat > 90 invalid");
        check(!CloneLocationPolicy.isValidCoords(0.0, -180.1), "lng < -180 invalid");
        check(!CloneLocationPolicy.isValidCoords(Double.NaN, 0.0), "NaN invalid");
        check(!CloneLocationPolicy.isValidCoords(0.0, Double.POSITIVE_INFINITY), "Inf invalid");

        check("com.tencent.mm#0".equals(CloneLocationPolicy.normalizeKey(" com.tencent.mm ", 0)), "normalizeKey trims");
        check("com.tencent.mm#0".equals(CloneLocationPolicy.normalizeKey("com.tencent.mm", -3)), "negative userId clamps to 0");
        check("".equals(CloneLocationPolicy.normalizeKey("", 0)), "empty pkg returns empty");
        check("".equals(CloneLocationPolicy.normalizeKey(null, 0)), "null pkg returns empty");

        check(CloneLocationPolicy.isManagedProvider("gps"), "gps managed");
        check(CloneLocationPolicy.isManagedProvider(" Network "), "network managed");
        check(CloneLocationPolicy.isManagedProvider("FUSED"), "fused managed");
        check(CloneLocationPolicy.isManagedProvider("passive"), "passive managed");
        check(!CloneLocationPolicy.isManagedProvider("bluetooth"), "unknown provider unmanaged");
        check(!CloneLocationPolicy.isManagedProvider(null), "null provider unmanaged");

        check(CloneLocationPolicy.classify("getLastLocation") == CloneLocationPolicy.CallKind.GET_LAST, "GET_LAST");
        check(CloneLocationPolicy.classify("getLastKnownLocation") == CloneLocationPolicy.CallKind.GET_LAST, "GET_LAST known");
        check(CloneLocationPolicy.classify("getCurrentLocation") == CloneLocationPolicy.CallKind.GET_CURRENT, "GET_CURRENT");
        check(CloneLocationPolicy.classify("requestLocationUpdates") == CloneLocationPolicy.CallKind.REGISTER_LISTENER, "REGISTER");
        check(CloneLocationPolicy.classify("registerLocationListener") == CloneLocationPolicy.CallKind.REGISTER_LISTENER, "REGISTER API31+");
        check(CloneLocationPolicy.classify("removeUpdates") == CloneLocationPolicy.CallKind.UNREGISTER_LISTENER, "UNREGISTER");
        check(CloneLocationPolicy.classify("unregisterLocationListener") == CloneLocationPolicy.CallKind.UNREGISTER_LISTENER, "UNREGISTER API31+");
        check(CloneLocationPolicy.classify("registerLocationPendingIntent") == CloneLocationPolicy.CallKind.REGISTER_PENDING_INTENT, "REGISTER PendingIntent");
        check(CloneLocationPolicy.classify("unregisterLocationPendingIntent") == CloneLocationPolicy.CallKind.UNREGISTER_PENDING_INTENT, "UNREGISTER PendingIntent");
        check(CloneLocationPolicy.classify("isProviderEnabledForUser") == CloneLocationPolicy.CallKind.PROVIDER_ENABLED, "PROVIDER_ENABLED");
        check(CloneLocationPolicy.classify("isLocationEnabledForUser") == CloneLocationPolicy.CallKind.LOCATION_ENABLED, "LOCATION_ENABLED");
        check(CloneLocationPolicy.classify("hasProvider") == CloneLocationPolicy.CallKind.HAS_PROVIDER, "HAS_PROVIDER");
        check(CloneLocationPolicy.classify("getAllProviders") == CloneLocationPolicy.CallKind.GET_PROVIDERS, "GET_PROVIDERS");
        check(CloneLocationPolicy.classify("getBestProvider") == CloneLocationPolicy.CallKind.GET_BEST_PROVIDER, "GET_BEST_PROVIDER");
        check(CloneLocationPolicy.classify("flush") == CloneLocationPolicy.CallKind.FLUSH, "FLUSH");
        check(CloneLocationPolicy.classify("registerGnssStatusCallback") == CloneLocationPolicy.CallKind.GNSS_NOOP, "GNSS_NOOP");
        check(CloneLocationPolicy.classify("registerGnssNmeaCallback") == CloneLocationPolicy.CallKind.GNSS_NOOP, "NMEA register GNSS_NOOP");
        check(CloneLocationPolicy.classify("unregisterGnssNmeaCallback") == CloneLocationPolicy.CallKind.GNSS_NOOP, "NMEA unregister GNSS_NOOP");
        check(CloneLocationPolicy.classify("addNmeaListener") == CloneLocationPolicy.CallKind.GNSS_NOOP, "NMEA legacy GNSS_NOOP");
        check(CloneLocationPolicy.classify("unknownMethod") == CloneLocationPolicy.CallKind.PASSTHROUGH, "PASSTHROUGH");

        check(CloneLocationPolicy.classifyWifiSideChannel("getScanResults") == CloneLocationPolicy.WifiSideChannelKind.EMPTY_LIST, "wifi scan empty");
        check(CloneLocationPolicy.classifyWifiSideChannel("getSingleScanResults") == CloneLocationPolicy.WifiSideChannelKind.EMPTY_LIST, "wifi single scan empty");
        check(CloneLocationPolicy.classifyWifiSideChannel("startScan") == CloneLocationPolicy.WifiSideChannelKind.FALSE, "wifi startScan false");
        check(CloneLocationPolicy.classifyWifiSideChannel("getConnectionInfo") == CloneLocationPolicy.WifiSideChannelKind.MASK_WIFI_INFO, "wifi mask info");
        check(CloneLocationPolicy.classifyWifiSideChannel("isWifiEnabled") == CloneLocationPolicy.WifiSideChannelKind.PASSTHROUGH, "wifi passthrough");

        check(CloneLocationPolicy.classifyTelephonySideChannel("getAllCellInfo") == CloneLocationPolicy.TelephonySideChannelKind.EMPTY_LIST, "cell list empty");
        check(CloneLocationPolicy.classifyTelephonySideChannel("getAllCellInfoUsingRateLimiting") == CloneLocationPolicy.TelephonySideChannelKind.EMPTY_LIST, "cell rate limit empty");
        check(CloneLocationPolicy.classifyTelephonySideChannel("getNeighboringCellInfo") == CloneLocationPolicy.TelephonySideChannelKind.EMPTY_LIST, "neighbor cell empty");
        check(CloneLocationPolicy.classifyTelephonySideChannel("getCellLocation") == CloneLocationPolicy.TelephonySideChannelKind.NULL_RESULT, "cell loc null");
        check(CloneLocationPolicy.classifyTelephonySideChannel("getCellLocationForSubscriber") == CloneLocationPolicy.TelephonySideChannelKind.NULL_RESULT, "cell sub loc null");
        check(CloneLocationPolicy.classifyTelephonySideChannel("requestCellInfoUpdate") == CloneLocationPolicy.TelephonySideChannelKind.CELL_CALLBACK_EMPTY, "cell cb empty");
        check(CloneLocationPolicy.classifyTelephonySideChannel("requestCellInfoUpdateWithWorkSource") == CloneLocationPolicy.TelephonySideChannelKind.CELL_CALLBACK_EMPTY, "cell ws cb empty");
        check(CloneLocationPolicy.classifyTelephonySideChannel("getDeviceId") == CloneLocationPolicy.TelephonySideChannelKind.PASSTHROUGH, "cell passthrough");

        double[] noJit = CloneLocationPolicy.applyJitter(39.9087, 116.3975, 0f, 1.0, 0.25);
        check(Math.abs(noJit[0] - 39.9087) < 1e-9 && Math.abs(noJit[1] - 116.3975) < 1e-9, "zero jitter keeps coords");
        double[] northJit = CloneLocationPolicy.applyJitter(39.9087, 116.3975, 10f, 1.0, 0.0);
        check(northJit[0] > 39.9087 && Math.abs(northJit[1] - 116.3975) < 1e-6, "uAngle=0 shifts north");
        double[] clampedLat = CloneLocationPolicy.applyJitter(85.0, 179.9999, 50f, 1.0, 0.25);
        check(clampedLat[0] <= 85.0 && clampedLat[1] >= -180.0 && clampedLat[1] <= 180.0, "jitter clamps lat and wraps lng");

        // 平滑物理连续漂移：零漂移保持原坐标，多时刻有界且相邻 500ms 步长连续无瞬移，同源坐标一致
        double[] zeroSmooth = CloneLocationPolicy.computeSmoothDrift(39.9087, 116.3975, 0f, 1_700_000_000_000L, 42L);
        check(Math.abs(zeroSmooth[0] - 39.9087) < 1e-9 && Math.abs(zeroSmooth[1] - 116.3975) < 1e-9, "smooth drift zero keeps coords");
        double[] prevSmooth = null;
        double jitR = 5.0f;
        long seed = 0x12345678L;
        for (int step = 0; step < 200; step++) {
            long ts = 1_700_000_000_000L + step * 500L;
            double[] cur = CloneLocationPolicy.computeSmoothDrift(39.9087, 116.3975, (float) jitR, ts, seed);
            double distOrigin = RoutePhysicsEngine.distanceMeters(39.9087, 116.3975, cur[0], cur[1]);
            check(distOrigin <= jitR + 0.15, "smooth drift bounded within radius");
            if (prevSmooth != null) {
                double stepDist = RoutePhysicsEngine.distanceMeters(prevSmooth[0], prevSmooth[1], cur[0], cur[1]);
                check(stepDist < jitR * 0.55, "smooth drift has no teleport spikes across 500ms ticks");
            }
            prevSmooth = cur;
            double altOff = CloneLocationPolicy.computeSmoothAltitudeOffset((float) jitR, ts, seed);
            check(Math.abs(altOff) <= 0.65, "smooth altitude offset bounded");
        }
        double[] coA = CloneLocationPolicy.computeSmoothDrift(39.9087, 116.3975, 5f, 1_700_000_012_345L, seed);
        double[] coB = CloneLocationPolicy.computeSmoothDrift(39.9087, 116.3975, 5f, 1_700_000_012_345L, seed);
        check(Math.abs(coA[0] - coB[0]) < 1e-9 && Math.abs(coA[1] - coB[1]) < 1e-9, "smooth drift coherent for same timestamp & seed");
        check(Math.abs(CloneLocationPolicy.computeSmoothAltitudeOffset(0f, 1_700_000_000_000L, seed)) < 1e-9,
                "zero jitter gives zero altitude offset");

        // 跨越 UTC 零点（北京时间 08:00:00）时微漂移与海拔偏移必须连续，无突变跳变
        long utcMidnight = 86_400_000L * 20_000L;
        double[] preMid = CloneLocationPolicy.computeSmoothDrift(39.9087, 116.3975, (float) jitR, utcMidnight - 500L, seed);
        double[] atMid = CloneLocationPolicy.computeSmoothDrift(39.9087, 116.3975, (float) jitR, utcMidnight, seed);
        double[] postMid = CloneLocationPolicy.computeSmoothDrift(39.9087, 116.3975, (float) jitR, utcMidnight + 500L, seed);
        check(RoutePhysicsEngine.distanceMeters(preMid[0], preMid[1], atMid[0], atMid[1]) < jitR * 0.55,
                "smooth drift continuous before UTC midnight");
        check(RoutePhysicsEngine.distanceMeters(atMid[0], atMid[1], postMid[0], postMid[1]) < jitR * 0.55,
                "smooth drift continuous after UTC midnight");
        double altPre = CloneLocationPolicy.computeSmoothAltitudeOffset((float) jitR, utcMidnight - 500L, seed);
        double altPost = CloneLocationPolicy.computeSmoothAltitudeOffset((float) jitR, utcMidnight + 500L, seed);
        check(Math.abs(altPost - altPre) < 0.2, "smooth altitude offset continuous across UTC midnight");

        // GNSS 卫星数平滑范围 [11, 16] 与多源精度分化
        for (long sec = 0; sec < 300; sec += 7) {
            int sats = CloneLocationPolicy.computeSatelliteCount(sec);
            check(sats >= 11 && sats <= 16, "satellite count bounded in [11, 16]");
        }
        float gpsAcc = CloneLocationPolicy.accuracyForProvider("gps", 5f);
        float fusedAcc = CloneLocationPolicy.accuracyForProvider("fused", 5f);
        float netAcc = CloneLocationPolicy.accuracyForProvider("network", 5f);
        check(Math.abs(gpsAcc - 5f) < 1e-4f, "gps keeps base accuracy");
        check(fusedAcc > gpsAcc && netAcc >= 15f && netAcc > fusedAcc, "provider accuracy hierarchy gps < fused < network");
    }

    private static void fileRoundtripIsolationAndCorruptGuard() throws IOException {
        File dir = Files.createTempDirectory("cloneloc_test").toFile();
        try {
            check(!CloneLocationFile.get(dir, "com.example.a", 0).isActive(), "missing store defaults disabled");
            check(CloneLocationFile.listAll(dir).isEmpty(), "missing store lists empty");

            CloneLocationPolicy.Record rec0 = new CloneLocationPolicy.Record(
                    true, 35.6762, 139.6503, 90f, 1.5f, 5f, 40.0, 1700000001000L, 4.5f, false);
            CloneLocationPolicy.Record rec1 = new CloneLocationPolicy.Record(
                    true, 37.7749, -122.4194, 0f, 0f, 10f, 15.0, 1700000002000L);

            CloneLocationFile.set(dir, "com.example.a", 0, rec0);
            CloneLocationFile.set(dir, "com.example.a", 1, rec1);

            CloneLocationPolicy.Record got0 = CloneLocationFile.get(dir, "com.example.a", 0);
            CloneLocationPolicy.Record got1 = CloneLocationFile.get(dir, "com.example.a", 1);
            CloneLocationPolicy.Record gotOther = CloneLocationFile.get(dir, "com.example.b", 0);

            check(got0.isActive() && Math.abs(got0.lat - 35.6762) < 1e-6 && Math.abs(got0.lng - 139.6503) < 1e-6,
                    "user 0 coords match");
            check(Math.abs(got0.jitterMeters - 4.5f) < 1e-3 && !got0.isolateSideChannels,
                    "user 0 jitterMeters & isolateSideChannels roundtrip");
            check(got1.isActive() && Math.abs(got1.lat - 37.7749) < 1e-6 && Math.abs(got1.lng - (-122.4194)) < 1e-6,
                    "user 1 isolated independently");

            // Rapid consecutive same-length updates must always observe newest coords
            for (int i = 1; i <= 5; i++) {
                CloneLocationPolicy.Record nextRec = new CloneLocationPolicy.Record(
                        true, 31.2300000 + i * 0.001, 121.4700000 + i * 0.001,
                        0f, 0f, 5f, 35.0, 1700000002000L + i, 2.5f, true);
                CloneLocationFile.set(dir, "com.example.a", 0, nextRec);
            }
            CloneLocationPolicy.Record latest = CloneLocationFile.get(dir, "com.example.a", 0);
            check(Math.abs(latest.lat - 31.235) < 1e-6 && Math.abs(latest.lng - 121.475) < 1e-6,
                    "rapid consecutive updates preserve newest coords");
            check(Math.abs(got1.jitterMeters) < 1e-6 && got1.isolateSideChannels,
                    "8-arg constructor defaults jitter=0 & isolateSideChannels=true");
            check(!gotOther.enabled && !gotOther.isActive(), "unenabled package remains disabled");

            // Legacy JSON backward-compatibility
            String legacyJson = "{\"v\":1,\"clones\":{\"com.legacy.app#0\":{\"enabled\":true,\"lat\":31.23,\"lng\":121.47,\"bearing\":0,\"speed\":0,\"accuracy\":5,\"altitude\":10,\"updatedAt\":1}}}";
            Map<String, CloneLocationPolicy.Record> legacyMap = CloneLocationFile.parse(legacyJson);
            CloneLocationPolicy.Record legacyRec = legacyMap.get("com.legacy.app#0");
            check(legacyRec != null && legacyRec.isActive() && legacyRec.jitterMeters == 0f && legacyRec.isolateSideChannels,
                    "legacy JSON defaults jitter=0 & isolateSideChannels=true");

            Map<String, CloneLocationPolicy.Record> all = CloneLocationFile.listAll(dir);
            check(all.size() == 2, "listAll contains 2 clones");

            // Remove user 0 leaves user 1 intact
            CloneLocationFile.remove(dir, "com.example.a", 0);
            check(!CloneLocationFile.get(dir, "com.example.a", 0).isActive(), "removed user 0 disabled");
            check(CloneLocationFile.get(dir, "com.example.a", 1).isActive(), "user 1 preserved after remove");

            // Corrupt JSON protection: must reject overwriting
            File store = CloneLocationFile.storeFile(dir);
            String corrupt = "{bad json";
            Files.write(store.toPath(), corrupt.getBytes(StandardCharsets.UTF_8));
            boolean threw = false;
            try {
                CloneLocationFile.set(dir, "com.example.c", 0, rec0);
            } catch (IllegalStateException expected) {
                threw = true;
            }
            check(threw, "set refuses to overwrite corrupt file");
            String after = new String(Files.readAllBytes(store.toPath()), StandardCharsets.UTF_8);
            check(corrupt.equals(after), "corrupt file contents untouched");
        } finally {
            deleteRecursive(dir);
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            failed++;
            System.err.println("FAIL: " + msg);
        }
    }
}
