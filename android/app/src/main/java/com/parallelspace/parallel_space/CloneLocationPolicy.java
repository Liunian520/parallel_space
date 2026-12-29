package com.parallelspace.parallel_space;

import java.util.Locale;

/**
 * 分身独立虚拟定位的纯策略规则（不依赖 Android SDK）。
 * 负责坐标校验、分身键归一化与 ILocationManager 方法分类。
 */
public final class CloneLocationPolicy {
    public enum CallKind {
        GET_LAST,
        GET_CURRENT,
        REGISTER_LISTENER,
        UNREGISTER_LISTENER,
        REGISTER_PENDING_INTENT,
        UNREGISTER_PENDING_INTENT,
        PROVIDER_ENABLED,
        LOCATION_ENABLED,
        HAS_PROVIDER,
        GET_PROVIDERS,
        GET_BEST_PROVIDER,
        FLUSH,
        GNSS_NOOP,
        PASSTHROUGH
    }

    public enum WifiSideChannelKind {
        EMPTY_LIST,
        FALSE,
        MASK_WIFI_INFO,
        PASSTHROUGH
    }

    public enum TelephonySideChannelKind {
        EMPTY_LIST,
        NULL_RESULT,
        CELL_CALLBACK_EMPTY,
        PASSTHROUGH
    }

    public static final class Record {
        public final boolean enabled;
        public final double lat;
        public final double lng;
        public final float bearing;
        public final float speed;
        public final float accuracy;
        public final double altitude;
        public final long updatedAtMs;
        public final float jitterMeters;
        public final boolean isolateSideChannels;

        public Record(
                boolean enabled,
                double lat,
                double lng,
                float bearing,
                float speed,
                float accuracy,
                double altitude,
                long updatedAtMs) {
            this(enabled, lat, lng, bearing, speed, accuracy, altitude, updatedAtMs, 0f, true);
        }

        public Record(
                boolean enabled,
                double lat,
                double lng,
                float bearing,
                float speed,
                float accuracy,
                double altitude,
                long updatedAtMs,
                float jitterMeters,
                boolean isolateSideChannels) {
            this.enabled = enabled;
            this.lat = lat;
            this.lng = lng;
            this.bearing = bearing;
            this.speed = speed;
            this.accuracy = accuracy;
            this.altitude = altitude;
            this.updatedAtMs = updatedAtMs;
            this.jitterMeters = Float.isFinite(jitterMeters) ? Math.max(0f, Math.min(50f, jitterMeters)) : 0f;
            this.isolateSideChannels = isolateSideChannels;
        }

        public static Record disabled() {
            return new Record(false, 0.0, 0.0, 0f, 0f, 8f, 35.0, 0L, 0f, true);
        }

        public boolean isActive() {
            return enabled && isValidCoords(lat, lng);
        }
    }

    private CloneLocationPolicy() {}

    public static boolean isValidCoords(double lat, double lng) {
        return !Double.isNaN(lat)
                && !Double.isInfinite(lat)
                && !Double.isNaN(lng)
                && !Double.isInfinite(lng)
                && Math.abs(lat) <= 90.0
                && Math.abs(lng) <= 180.0;
    }

    public static String normalizeKey(String pkg, int userId) {
        if (pkg == null) return "";
        String p = pkg.trim();
        if (p.isEmpty()) return "";
        return p + "#" + Math.max(0, userId);
    }

    public static boolean isManagedProvider(String provider) {
        if (provider == null) return false;
        String p = provider.trim().toLowerCase(Locale.US);
        return "gps".equals(p) || "network".equals(p) || "fused".equals(p) || "passive".equals(p);
    }

    public static CallKind classify(String methodName) {
        if (methodName == null) return CallKind.PASSTHROUGH;
        if ("getLastLocation".equals(methodName) || "getLastKnownLocation".equals(methodName)) {
            return CallKind.GET_LAST;
        }
        if ("getCurrentLocation".equals(methodName)) {
            return CallKind.GET_CURRENT;
        }
        if ("requestLocationUpdates".equals(methodName) || "registerLocationListener".equals(methodName)) {
            return CallKind.REGISTER_LISTENER;
        }
        if ("removeUpdates".equals(methodName) || "unregisterLocationListener".equals(methodName)) {
            return CallKind.UNREGISTER_LISTENER;
        }
        if ("registerLocationPendingIntent".equals(methodName)) {
            return CallKind.REGISTER_PENDING_INTENT;
        }
        if ("unregisterLocationPendingIntent".equals(methodName)) {
            return CallKind.UNREGISTER_PENDING_INTENT;
        }
        if ("isProviderEnabledForUser".equals(methodName) || "isProviderEnabled".equals(methodName)) {
            return CallKind.PROVIDER_ENABLED;
        }
        if ("isLocationEnabledForUser".equals(methodName)) {
            return CallKind.LOCATION_ENABLED;
        }
        if ("hasProvider".equals(methodName)) {
            return CallKind.HAS_PROVIDER;
        }
        if ("getAllProviders".equals(methodName) || "getProviders".equals(methodName)) {
            return CallKind.GET_PROVIDERS;
        }
        if ("getBestProvider".equals(methodName)) {
            return CallKind.GET_BEST_PROVIDER;
        }
        if ("flush".equals(methodName)) {
            return CallKind.FLUSH;
        }
        if ("registerGnssStatusCallback".equals(methodName)
                || "addGpsStatusListener".equals(methodName)
                || "registerGnssMeasurementsCallback".equals(methodName)
                || "startGnssBatch".equals(methodName)
                || "addGnssNavigationMessageListener".equals(methodName)
                || "registerGnssNmeaCallback".equals(methodName)
                || "unregisterGnssNmeaCallback".equals(methodName)
                || "addNmeaListener".equals(methodName)) {
            return CallKind.GNSS_NOOP;
        }
        return CallKind.PASSTHROUGH;
    }

    /**
     * 对经纬度叠加圆形均匀随机微漂移，避免静态坐标检测。
     * 仅在开启微漂移且半径大于 0.05m 时偏移；纬度限制在 [-85, 85]，经度折叠至 [-180, 180]。
     */
    public static double[] applyJitter(
            double lat,
            double lng,
            float jitterMeters,
            double uRadius,
            double uAngle) {
        if (!isValidCoords(lat, lng) || !Float.isFinite(jitterMeters) || jitterMeters <= 0.05f) {
            return new double[] { lat, lng };
        }
        double cr = Math.max(0.0, Math.min(1.0, Double.isFinite(uRadius) ? uRadius : 0.0));
        double ca = Math.max(0.0, Math.min(1.0, Double.isFinite(uAngle) ? uAngle : 0.0));
        double r = Math.sqrt(cr) * Math.min(50f, jitterMeters);
        double theta = ca * 2.0 * Math.PI;
        double dLat = (r * Math.cos(theta)) / 111319.9;
        double cosLat = Math.max(0.01, Math.cos(Math.toRadians(lat)));
        double dLng = (r * Math.sin(theta)) / (111319.9 * cosLat);
        double outLat = Math.max(-85.0, Math.min(85.0, lat + dLat));
        double outLng = lng + dLng;
        while (outLng > 180.0) outLng -= 360.0;
        while (outLng < -180.0) outLng += 360.0;
        return new double[] { outLat, outLng };
    }

    private static final long DRIFT_EPOCH_MS = 1_700_000_000_000L;

    /**
     * 平滑物理连续微漂移（基于多谐波无理频率合成）。
     * 相较离散均匀随机抖动，坐标随时间连续缓变、无帧间超速跳变，且同一时间戳下 GPS/Network/Fused 漂移同源一致。
     * 基于固定基准纪元连续计时，避免按日取余导致北京时间每日 08:00 相位跳变。
     */
    public static double[] computeSmoothDrift(
            double lat,
            double lng,
            float jitterMeters,
            long epochMs,
            long seed) {
        if (!isValidCoords(lat, lng) || !Float.isFinite(jitterMeters) || jitterMeters <= 0.05f) {
            return new double[] { lat, lng };
        }
        double rMax = Math.min(50.0, jitterMeters);
        double t = (epochMs - DRIFT_EPOCH_MS) / 1000.0;
        double p1 = ((seed & 0xFFFFL) / 65536.0) * 2.0 * Math.PI;
        double p2 = (((seed >>> 16) & 0xFFFFL) / 65536.0) * 2.0 * Math.PI;
        double rawN = 0.52 * Math.sin(t * 0.17 + p1)
                + 0.31 * Math.sin(t * 0.41 + p2 * 1.3)
                + 0.17 * Math.cos(t * 0.89 + p1 * 0.7);
        double rawE = 0.52 * Math.cos(t * 0.19 + p2)
                + 0.31 * Math.sin(t * 0.37 + p1 * 1.7)
                + 0.17 * Math.sin(t * 0.83 + p2 * 0.9);
        double mag = Math.hypot(rawN, rawE);
        double scale = mag > 1.0 ? (1.0 / mag) : 1.0;
        double northM = rawN * scale * rMax;
        double eastM = rawE * scale * rMax;
        double dLat = northM / 111319.9;
        double cosLat = Math.max(0.01, Math.cos(Math.toRadians(lat)));
        double dLng = eastM / (111319.9 * cosLat);
        double outLat = Math.max(-85.0, Math.min(85.0, lat + dLat));
        double outLng = lng + dLng;
        while (outLng > 180.0) outLng -= 360.0;
        while (outLng < -180.0) outLng += 360.0;
        return new double[] { outLat, outLng };
    }

    /**
     * 平滑海拔微扰动（±0.6m），避免连续帧间海拔高频跳变与跨日断点。
     */
    public static double computeSmoothAltitudeOffset(float jitterMeters, long epochMs, long seed) {
        if (!Float.isFinite(jitterMeters) || jitterMeters <= 0.05f) {
            return 0.0;
        }
        double t = (epochMs - DRIFT_EPOCH_MS) / 1000.0;
        double phase = ((seed & 0xFFFFL) / 65536.0) * 2.0 * Math.PI;
        return 0.6 * Math.sin(t * 0.13 + phase);
    }

    /**
     * 根据时间秒数生成平滑波动的 GNSS 卫星数（11..16 颗），避免静态死值或每帧随机跳变。
     */
    public static int computeSatelliteCount(long epochSeconds) {
        double wave = Math.sin(epochSeconds * 0.13) + 0.5 * Math.cos(epochSeconds * 0.05);
        int count = (int) Math.round(13.5 + 1.6 * wave);
        return Math.max(11, Math.min(16, count));
    }

    /**
     * 按定位源分化水平精度，模拟真实双源行为：GPS 最准、Fused 次之、Network 偏宽。
     */
    public static float accuracyForProvider(String provider, float baseAccuracy) {
        float safe = Float.isFinite(baseAccuracy) ? Math.max(1f, Math.min(200f, baseAccuracy)) : 8f;
        String p = provider == null ? "" : provider.trim().toLowerCase(Locale.US);
        if ("network".equals(p)) {
            return Math.max(15f, Math.min(200f, safe * 2.2f));
        }
        if ("fused".equals(p) || "passive".equals(p)) {
            return Math.max(3f, Math.min(200f, safe * 1.15f));
        }
        return safe;
    }

    public static WifiSideChannelKind classifyWifiSideChannel(String methodName) {
        if (methodName == null) return WifiSideChannelKind.PASSTHROUGH;
        if ("getScanResults".equals(methodName) || "getSingleScanResults".equals(methodName)) {
            return WifiSideChannelKind.EMPTY_LIST;
        }
        if ("startScan".equals(methodName)) {
            return WifiSideChannelKind.FALSE;
        }
        if ("getConnectionInfo".equals(methodName)) {
            return WifiSideChannelKind.MASK_WIFI_INFO;
        }
        return WifiSideChannelKind.PASSTHROUGH;
    }

    public static TelephonySideChannelKind classifyTelephonySideChannel(String methodName) {
        if (methodName == null) return TelephonySideChannelKind.PASSTHROUGH;
        if ("getAllCellInfo".equals(methodName)
                || "getAllCellInfoUsingRateLimiting".equals(methodName)
                || "getNeighboringCellInfo".equals(methodName)) {
            return TelephonySideChannelKind.EMPTY_LIST;
        }
        if ("getCellLocation".equals(methodName) || "getCellLocationForSubscriber".equals(methodName)) {
            return TelephonySideChannelKind.NULL_RESULT;
        }
        if ("requestCellInfoUpdate".equals(methodName)
                || "requestCellInfoUpdateWithWorkSource".equals(methodName)) {
            return TelephonySideChannelKind.CELL_CALLBACK_EMPTY;
        }
        return TelephonySideChannelKind.PASSTHROUGH;
    }
}
