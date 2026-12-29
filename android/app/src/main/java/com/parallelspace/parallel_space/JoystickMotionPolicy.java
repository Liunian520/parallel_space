package com.parallelspace.parallel_space;

/**
 * 悬浮定位摇杆的纯数学运动学策略（不依赖 Android SDK）。
 * 负责死区过滤、非线性油门曲线、方位角计算与经纬度增量推进。
 */
public final class JoystickMotionPolicy {
    public static final double DEADZONE = 0.12;
    public static final double THROTTLE_EXPONENT = 1.4;

    private static final float[] PRESET_SPEEDS = { 1.4f, 3.2f, 5.5f, 13.9f };
    private static final String[] PRESET_LABELS = { "步行", "跑步", "骑行", "驾车" };

    public static final class StepResult {
        public final double lat;
        public final double lng;
        public final float bearing;
        public final float speed;
        public final boolean moving;

        public StepResult(double lat, double lng, float bearing, float speed, boolean moving) {
            this.lat = lat;
            this.lng = lng;
            this.bearing = bearing;
            this.speed = speed;
            this.moving = moving;
        }
    }

    private JoystickMotionPolicy() {}

    public static int normalizePreset(int preset) {
        if (preset < 0) return 0;
        if (preset >= PRESET_SPEEDS.length) return PRESET_SPEEDS.length - 1;
        return preset;
    }

    public static int presetCount() {
        return PRESET_SPEEDS.length;
    }

    public static float speedForPreset(int preset) {
        return PRESET_SPEEDS[normalizePreset(preset)];
    }

    public static String labelForPreset(int preset) {
        return PRESET_LABELS[normalizePreset(preset)];
    }

    /**
     * 根据归一化摇杆偏移（dxNorm 右为正, dyNorm 下为正）推进一步位置。
     */
    public static StepResult step(
            double lat,
            double lng,
            float currentBearing,
            double dxNorm,
            double dyNorm,
            float maxSpeedMps,
            double dtSeconds) {
        if (!CloneLocationPolicy.isValidCoords(lat, lng)
                || !Double.isFinite(dxNorm)
                || !Double.isFinite(dyNorm)
                || !Float.isFinite(maxSpeedMps)
                || maxSpeedMps <= 0f
                || !Double.isFinite(dtSeconds)
                || dtSeconds <= 0.0) {
            return new StepResult(lat, lng, normalizeBearing(currentBearing), 0f, false);
        }
        double rawMag = Math.hypot(dxNorm, dyNorm);
        if (rawMag < DEADZONE) {
            return new StepResult(lat, lng, normalizeBearing(currentBearing), 0f, false);
        }
        double ux = dxNorm / rawMag;
        double uy = dyNorm / rawMag;
        double north = -uy;
        double east = ux;

        double clampedMag = Math.min(1.0, rawMag);
        double throttle = Math.pow((clampedMag - DEADZONE) / (1.0 - DEADZONE), THROTTLE_EXPONENT);
        float speed = (float) (maxSpeedMps * throttle);
        float bearing = normalizeBearing((float) Math.toDegrees(Math.atan2(east, north)));

        double dist = speed * dtSeconds;
        double dLat = (dist * north) / 111319.9;
        double cosLat = Math.max(0.01, Math.cos(Math.toRadians(lat)));
        double dLng = (dist * east) / (111319.9 * cosLat);

        double outLat = Math.max(-85.0, Math.min(85.0, lat + dLat));
        double outLng = lng + dLng;
        while (outLng > 180.0) outLng -= 360.0;
        while (outLng < -180.0) outLng += 360.0;

        return new StepResult(outLat, outLng, bearing, speed, true);
    }

    private static float normalizeBearing(float bearing) {
        if (!Float.isFinite(bearing)) return 0f;
        float b = bearing % 360f;
        return b < 0f ? b + 360f : b;
    }
}
