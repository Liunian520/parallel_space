package com.parallelspace.parallel_space;

/**
 * 纯 Java 路线拟真物理引擎（不依赖 Android SDK，便于 JDK 17 直接单测）。
 * 与 Dart 侧 RouteMath / RoutePhysics 保持完全一致的地理与速度数学逻辑：
 * - 弯道前瞻转向角计算与平滑减速
 * - 低频自然速度波动
 * - 按真实积分里程的经纬度与海拔线性插值
 */
public final class RoutePhysicsEngine {
    public static final double EARTH_R = 6371000.0;

    public static final class Sample {
        public final double lat;
        public final double lng;
        public final float bearing;
        public final double progress;
        public final boolean finished;
        public final double altitude;
        public final boolean hasAltitude;
        public final double turnAngleDeg;
        public final double effectiveSpeedMps;

        public Sample(
                double lat,
                double lng,
                float bearing,
                double progress,
                boolean finished,
                double altitude,
                boolean hasAltitude,
                double turnAngleDeg,
                double effectiveSpeedMps) {
            this.lat = lat;
            this.lng = lng;
            this.bearing = bearing;
            this.progress = progress;
            this.finished = finished;
            this.altitude = altitude;
            this.hasAltitude = hasAltitude;
            this.turnAngleDeg = turnAngleDeg;
            this.effectiveSpeedMps = effectiveSpeedMps;
        }
    }

    private static final class BaseSample {
        final double lat;
        final double lng;
        final float bearing;
        final double progress;
        final boolean finished;

        BaseSample(double lat, double lng, float bearing, double progress, boolean finished) {
            this.lat = lat;
            this.lng = lng;
            this.bearing = bearing;
            this.progress = progress;
            this.finished = finished;
        }
    }

    private RoutePhysicsEngine() {}

    public static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = p2 - p1;
        double dl = Math.toRadians(lng2 - lng1);
        double sinDp = Math.sin(dp / 2.0);
        double sinDl = Math.sin(dl / 2.0);
        double h = sinDp * sinDp + Math.cos(p1) * Math.cos(p2) * sinDl * sinDl;
        return 2.0 * EARTH_R * Math.atan2(Math.sqrt(h), Math.sqrt(Math.max(0.0, 1.0 - h)));
    }

    public static float bearingDeg(double lat1, double lng1, double lat2, double lng2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dl = Math.toRadians(lng2 - lng1);
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        double deg = (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0;
        return (float) deg;
    }

    public static double angleDeltaDeg(double a, double b) {
        double d = (b - a) % 360.0;
        if (d < 0.0) d += 360.0;
        if (d > 180.0) d = 360.0 - d;
        return Math.abs(d);
    }

    private static boolean shouldCloseLoop(double[] lats, double[] lngs, boolean loop) {
        int n = lats.length;
        return loop && n > 2 && (lats[0] != lats[n - 1] || lngs[0] != lngs[n - 1]);
    }

    public static double totalLength(double[] lats, double[] lngs, boolean loop) {
        if (lats == null || lngs == null || lats.length < 2 || lats.length != lngs.length) {
            return 0.0;
        }
        double total = 0.0;
        for (int i = 1; i < lats.length; i++) {
            total += distanceMeters(lats[i - 1], lngs[i - 1], lats[i], lngs[i]);
        }
        if (shouldCloseLoop(lats, lngs, loop)) {
            total += distanceMeters(lats[lats.length - 1], lngs[lngs.length - 1], lats[0], lngs[0]);
        }
        return total;
    }

    public static double turnSlowdownFactor(double turnDeg) {
        double t = Math.max(0.0, Math.min(180.0, Math.abs(turnDeg)));
        if (t <= 20.0) return 1.0;
        if (t <= 90.0) return 1.0 - ((t - 20.0) / 70.0) * 0.45;
        double f = 0.55 - ((t - 90.0) / 90.0) * 0.13;
        return Math.max(0.42, Math.min(0.55, f));
    }

    public static double naturalSpeedFactor(double elapsedSeconds) {
        double v = 1.0 + 0.07 * Math.sin(elapsedSeconds * 0.23) + 0.04 * Math.sin(elapsedSeconds * 0.61 + 1.1);
        return Math.max(0.88, Math.min(1.12, v));
    }

    public static double effectiveSpeedMps(
            double baseSpeedMps,
            double turnDeg,
            double elapsedSeconds,
            boolean realisticPhysics) {
        if (!Double.isFinite(baseSpeedMps) || baseSpeedMps <= 0.0) return 0.0;
        if (!realisticPhysics) return baseSpeedMps;
        double raw = baseSpeedMps * turnSlowdownFactor(turnDeg) * naturalSpeedFactor(elapsedSeconds);
        double minBound = Math.min(baseSpeedMps, 0.3);
        double maxBound = baseSpeedMps * 1.15;
        return Math.max(minBound, Math.min(maxBound, raw));
    }

    private static BaseSample sampleBase(double[] lats, double[] lngs, double total, boolean closeLoop, boolean loop, double traveled) {
        int n = lats.length;
        if (n == 0) return new BaseSample(0.0, 0.0, 0f, 1.0, true);
        if (n == 1) return new BaseSample(lats[0], lngs[0], 0f, 1.0, true);
        if (total <= 0.0) return new BaseSample(lats[0], lngs[0], 0f, 1.0, !loop);

        double d = Math.max(0.0, traveled);
        boolean finished = false;
        if (loop) {
            d = d % total;
        } else if (d >= total) {
            d = total;
            finished = true;
        }
        double normD = d;
        int pathCount = closeLoop ? n + 1 : n;
        for (int i = 1; i < pathCount; i++) {
            int i0 = i - 1;
            int i1 = (closeLoop && i == n) ? 0 : i;
            double seg = distanceMeters(lats[i0], lngs[i0], lats[i1], lngs[i1]);
            if (d <= seg || i == pathCount - 1) {
                double f = seg <= 0.0 ? 1.0 : Math.max(0.0, Math.min(1.0, d / seg));
                double dLng = lngs[i1] - lngs[i0];
                if (dLng > 180.0) dLng -= 360.0;
                if (dLng < -180.0) dLng += 360.0;
                double lng = lngs[i0] + dLng * f;
                if (lng > 180.0) lng -= 360.0;
                if (lng < -180.0) lng += 360.0;
                double lat = lats[i0] + (lats[i1] - lats[i0]) * f;
                float bearing = bearingDeg(lats[i0], lngs[i0], lats[i1], lngs[i1]);
                double prog = finished ? 1.0 : Math.max(0.0, Math.min(1.0, normD / total));
                return new BaseSample(lat, lng, bearing, prog, finished);
            }
            d -= seg;
        }
        int lastIdx = closeLoop ? 0 : (n - 1);
        return new BaseSample(lats[lastIdx], lngs[lastIdx], 0f, 1.0, !loop);
    }

    public static double turnAngleAt(
            double[] lats,
            double[] lngs,
            boolean loop,
            double traveled,
            double lookAheadMeters) {
        if (lats == null || lngs == null || lats.length < 2 || lats.length != lngs.length) return 0.0;
        if (lats.length == 2 && !loop) return 0.0;
        boolean closeLoop = shouldCloseLoop(lats, lngs, loop);
        double total = totalLength(lats, lngs, loop);
        return turnAngleAt(lats, lngs, total, closeLoop, loop, traveled, lookAheadMeters);
    }

    private static double turnAngleAt(
            double[] lats,
            double[] lngs,
            double total,
            boolean closeLoop,
            boolean loop,
            double traveled,
            double lookAheadMeters) {
        if (lats == null || lngs == null || lats.length < 2 || lats.length != lngs.length) return 0.0;
        if (lats.length == 2 && !loop) return 0.0;
        if (total <= 1.0) return 0.0;
        BaseSample now = sampleBase(lats, lngs, total, closeLoop, loop, traveled);
        if (!loop && now.finished) return 0.0;

        BaseSample mid = sampleBase(lats, lngs, total, closeLoop, loop, traveled + lookAheadMeters * 0.5);
        BaseSample far = sampleBase(lats, lngs, total, closeLoop, loop, traveled + lookAheadMeters);
        return Math.max(
                angleDeltaDeg(now.bearing, mid.bearing),
                angleDeltaDeg(now.bearing, far.bearing));
    }

    public static double altitudeAt(
            double[] lats,
            double[] lngs,
            double[] alts,
            boolean loop,
            double traveled,
            double fallbackAltitude) {
        if (lats == null || lngs == null || alts == null || lats.length == 0 || alts.length != lats.length) {
            return fallbackAltitude;
        }
        if (lats.length == 1) {
            return Double.isFinite(alts[0]) ? alts[0] : fallbackAltitude;
        }
        boolean closeLoop = shouldCloseLoop(lats, lngs, loop);
        double total = totalLength(lats, lngs, loop);
        return altitudeAt(lats, lngs, alts, total, closeLoop, loop, traveled, fallbackAltitude);
    }

    private static double altitudeAt(
            double[] lats,
            double[] lngs,
            double[] alts,
            double total,
            boolean closeLoop,
            boolean loop,
            double traveled,
            double fallbackAltitude) {
        if (lats == null || lngs == null || alts == null || lats.length == 0 || alts.length != lats.length) {
            return fallbackAltitude;
        }
        if (lats.length == 1) {
            return Double.isFinite(alts[0]) ? alts[0] : fallbackAltitude;
        }
        if (total <= 0.0) return Double.isFinite(alts[0]) ? alts[0] : fallbackAltitude;

        double d = Math.max(0.0, traveled);
        if (loop) {
            d = d % total;
        } else if (d >= total) {
            d = total;
        }
        int pathCount = closeLoop ? lats.length + 1 : lats.length;
        for (int i = 1; i < pathCount; i++) {
            int i0 = i - 1;
            int i1 = (closeLoop && i == lats.length) ? 0 : i;
            double seg = distanceMeters(lats[i0], lngs[i0], lats[i1], lngs[i1]);
            if (d <= seg || i == pathCount - 1) {
                double f = seg <= 0.0 ? 1.0 : Math.max(0.0, Math.min(1.0, d / seg));
                double a = alts[i0];
                double b = alts[i1];
                if (!Double.isFinite(a) || !Double.isFinite(b)) return fallbackAltitude;
                return a + (b - a) * f;
            }
            d -= seg;
        }
        int lastIdx = closeLoop ? 0 : (lats.length - 1);
        return Double.isFinite(alts[lastIdx]) ? alts[lastIdx] : fallbackAltitude;
    }

    /** 将 [0, 1] 进度百分比映射为总里程对应的累计米数。 */
    public static double distanceForProgress(double totalMeters, double progress) {
        if (!Double.isFinite(totalMeters) || totalMeters <= 0.0 || !Double.isFinite(progress)) {
            return 0.0;
        }
        double clamped = Math.max(0.0, Math.min(1.0, progress));
        return totalMeters * clamped;
    }

    public static Sample sample(
            double[] lats,
            double[] lngs,
            double[] alts,
            boolean loop,
            double baseSpeedMps,
            boolean realisticPhysics,
            double traveledMeters,
            double elapsedSeconds) {
        if (lats == null || lngs == null || lats.length < 2 || lats.length != lngs.length) {
            return new Sample(0.0, 0.0, 0f, 1.0, true, 0.0, false, 0.0, 0.0);
        }
        boolean closeLoop = shouldCloseLoop(lats, lngs, loop);
        double total = totalLength(lats, lngs, loop);
        BaseSample base = sampleBase(lats, lngs, total, closeLoop, loop, traveledMeters);
        double turnDeg = base.finished ? 0.0 : turnAngleAt(lats, lngs, total, closeLoop, loop, traveledMeters, 35.0);
        double effSpeed = base.finished
                ? 0.0
                : effectiveSpeedMps(baseSpeedMps, turnDeg, elapsedSeconds, realisticPhysics);
        boolean hasAlt = alts != null && alts.length == lats.length;
        double alt = hasAlt ? altitudeAt(lats, lngs, alts, total, closeLoop, loop, traveledMeters, 35.0) : 0.0;
        return new Sample(
                base.lat,
                base.lng,
                base.bearing,
                base.progress,
                base.finished,
                alt,
                hasAlt,
                turnDeg,
                effSpeed);
    }
}
