package com.parallelspace.parallel_space;

/**
 * RoutePhysicsEngine 纯 Java 单元测试（无需 Android SDK）。
 */
public final class RoutePhysicsEngineTest {
    private static int failed;

    public static void main(String[] args) {
        straightMultiSegmentProgress();
        cornerSlowdownAndWaveBounds();
        altitudeInterpolationAndLoopWrap();
        distanceForProgressAndSinglePassParity();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("RoutePhysicsEngineTest ok");
    }

    private static void straightMultiSegmentProgress() {
        // 11 点构成 10 段等长直道（总长约 1112m），检查 25% / 50% / 75% 进度无归零 Bug
        double[] lats = new double[11];
        double[] lngs = new double[11];
        for (int i = 0; i < 11; i++) {
            lats[i] = 30.0;
            lngs[i] = 120.0 + i * 0.001;
        }
        double total = RoutePhysicsEngine.totalLength(lats, lngs, false);
        check(total > 900.0 && total < 1200.0, "totalLength sane for 10 segments");

        RoutePhysicsEngine.Sample s25 = RoutePhysicsEngine.sample(lats, lngs, null, false, 10.0, true, total * 0.25, 4.0);
        RoutePhysicsEngine.Sample s50 = RoutePhysicsEngine.sample(lats, lngs, null, false, 10.0, true, total * 0.50, 8.0);
        RoutePhysicsEngine.Sample s75 = RoutePhysicsEngine.sample(lats, lngs, null, false, 10.0, true, total * 0.75, 12.0);
        RoutePhysicsEngine.Sample sEnd = RoutePhysicsEngine.sample(lats, lngs, null, false, 10.0, true, total + 10.0, 16.0);

        check(Math.abs(s25.progress - 0.25) < 0.01, "25% multi-segment progress exact");
        check(Math.abs(s50.progress - 0.50) < 0.01, "50% multi-segment progress exact");
        check(Math.abs(s75.progress - 0.75) < 0.01, "75% multi-segment progress exact");
        check(!s25.finished && !s75.finished, "intermediate not finished");
        check(sEnd.finished && Math.abs(sEnd.progress - 1.0) < 1e-6, "end finished progress 1.0");
        check(Math.abs(s25.turnAngleDeg) < 1e-3, "straight route turn angle is 0");
    }

    private static void cornerSlowdownAndWaveBounds() {
        // 东行 ~33m 后 90 度北折 ~50m
        double[] lats = new double[] { 30.0, 30.0, 30.00045 };
        double[] lngs = new double[] { 120.0, 120.00034, 120.00034 };
        RoutePhysicsEngine.Sample preCorner = RoutePhysicsEngine.sample(lats, lngs, null, false, 13.9, true, 15.0, 5.0);
        check(preCorner.turnAngleDeg > 80.0, "90-deg corner detected ahead");
        check(preCorner.effectiveSpeedMps < 13.9 * 0.65, "corner slows speed below 65%");

        RoutePhysicsEngine.Sample fixed = RoutePhysicsEngine.sample(lats, lngs, null, false, 13.9, false, 15.0, 5.0);
        check(Math.abs(fixed.effectiveSpeedMps - 13.9) < 1e-6, "realisticPhysics=false keeps constant speed");

        for (double t = 0.0; t <= 300.0; t += 2.5) {
            double f = RoutePhysicsEngine.naturalSpeedFactor(t);
            check(f >= 0.88 && f <= 1.12, "naturalSpeedFactor within [0.88, 1.12]");
        }
    }

    private static void altitudeInterpolationAndLoopWrap() {
        double[] lats = new double[] { 30.0, 30.0, 30.001 };
        double[] lngs = new double[] { 120.0, 120.001, 120.001 };
        double[] alts = new double[] { 100.0, 200.0, 400.0 };
        double seg1 = RoutePhysicsEngine.distanceMeters(lats[0], lngs[0], lats[1], lngs[1]);
        RoutePhysicsEngine.Sample mid1 = RoutePhysicsEngine.sample(lats, lngs, alts, true, 5.0, true, seg1 * 0.5, 2.0);
        check(mid1.hasAltitude && Math.abs(mid1.altitude - 150.0) < 0.5, "altitude interpolates linearly");

        double total = RoutePhysicsEngine.totalLength(lats, lngs, true);
        RoutePhysicsEngine.Sample wrapped = RoutePhysicsEngine.sample(lats, lngs, alts, true, 5.0, true, total * 1.25, 50.0);
        check(!wrapped.finished && Math.abs(wrapped.progress - 0.25) < 0.02, "loop wraps progress smoothly");
    }

    private static void distanceForProgressAndSinglePassParity() {
        check(Math.abs(RoutePhysicsEngine.distanceForProgress(1000.0, 0.35) - 350.0) < 1e-6, "distanceForProgress fraction");
        check(Math.abs(RoutePhysicsEngine.distanceForProgress(1000.0, -0.5)) < 1e-6, "distanceForProgress clamps negative to 0");
        check(Math.abs(RoutePhysicsEngine.distanceForProgress(1000.0, 2.0) - 1000.0) < 1e-6, "distanceForProgress clamps >1 to total");
        check(Math.abs(RoutePhysicsEngine.distanceForProgress(-10.0, 0.5)) < 1e-6, "distanceForProgress handles non-positive total");
        check(Math.abs(RoutePhysicsEngine.distanceForProgress(Double.NaN, 0.5)) < 1e-6, "distanceForProgress handles NaN");
        check(Math.abs(RoutePhysicsEngine.distanceForProgress(500.0, Double.POSITIVE_INFINITY)) < 1e-6, "distanceForProgress handles Inf");

        double[] lats = new double[] { 30.0, 30.001, 30.001, 30.002 };
        double[] lngs = new double[] { 120.0, 120.0, 120.002, 120.002 };
        double[] alts = new double[] { 10.0, 30.0, 50.0, 90.0 };
        double total = RoutePhysicsEngine.totalLength(lats, lngs, true);
        double d = total * 0.42;
        RoutePhysicsEngine.Sample s = RoutePhysicsEngine.sample(lats, lngs, alts, true, 6.0, true, d, 9.5);
        double turnDirect = RoutePhysicsEngine.turnAngleAt(lats, lngs, true, d, 35.0);
        double altDirect = RoutePhysicsEngine.altitudeAt(lats, lngs, alts, true, d, 35.0);
        check(Math.abs(s.turnAngleDeg - turnDirect) < 1e-6, "single-pass turn matches direct turnAngleAt");
        check(Math.abs(s.altitude - altDirect) < 1e-6, "single-pass altitude matches direct altitudeAt");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            failed++;
            System.err.println("FAIL: " + msg);
        }
    }
}
