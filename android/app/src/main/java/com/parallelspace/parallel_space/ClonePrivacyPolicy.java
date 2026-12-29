package com.parallelspace.parallel_space;

import java.util.Locale;

/**
 * 分身「隐私围栏」（剪贴板护盾、单分身独立断网隔离与独立代理出口）的纯策略规则。
 * 不依赖 Android SDK，供容器 Hook、宿主持久化与单元测试共用。
 */
public final class ClonePrivacyPolicy {
    public static final String PROXY_NONE = "none";
    public static final String PROXY_HTTP = "http";
    public static final String PROXY_SOCKS5 = "socks5";

    public enum ClipCallKind {
        READ_CLIP,
        HAS_CLIP,
        PASSTHROUGH
    }

    public enum NetCallKind {
        CONN_NULL,
        CONN_EMPTY_ARRAY,
        CONN_FALSE,
        CONN_NOOP,
        WIFI_BOOL_FALSE,
        WIFI_STATE_DISABLED,
        WIFI_NULL,
        WIFI_EMPTY_LIST,
        PASSTHROUGH
    }

    public static final class Record {
        public final boolean clipboardShield;
        public final boolean networkBlocked;
        public final long allowClipboardUntilMs;
        public final long blockedClipCount;
        public final long updatedAtMs;
        public final String proxyMode;
        public final String proxyHost;
        public final int proxyPort;
        public final String proxyUser;
        public final String proxyPass;
        public final boolean proxyBypassLan;
        public final boolean albumIsolation;
        public final long blockedMediaCount;

        public Record(
                boolean clipboardShield,
                boolean networkBlocked,
                long allowClipboardUntilMs,
                long blockedClipCount,
                long updatedAtMs) {
            this(clipboardShield, networkBlocked, allowClipboardUntilMs, blockedClipCount, updatedAtMs,
                    PROXY_NONE, "", 0, "", "", true, false, 0L);
        }

        public Record(
                boolean clipboardShield,
                boolean networkBlocked,
                long allowClipboardUntilMs,
                long blockedClipCount,
                long updatedAtMs,
                String proxyMode,
                String proxyHost,
                int proxyPort,
                String proxyUser,
                String proxyPass,
                boolean proxyBypassLan) {
            this(clipboardShield, networkBlocked, allowClipboardUntilMs, blockedClipCount, updatedAtMs,
                    proxyMode, proxyHost, proxyPort, proxyUser, proxyPass, proxyBypassLan, false, 0L);
        }

        public Record(
                boolean clipboardShield,
                boolean networkBlocked,
                long allowClipboardUntilMs,
                long blockedClipCount,
                long updatedAtMs,
                String proxyMode,
                String proxyHost,
                int proxyPort,
                String proxyUser,
                String proxyPass,
                boolean proxyBypassLan,
                boolean albumIsolation,
                long blockedMediaCount) {
            this.clipboardShield = clipboardShield;
            this.networkBlocked = networkBlocked;
            this.allowClipboardUntilMs = Math.max(0L, allowClipboardUntilMs);
            this.blockedClipCount = Math.max(0L, blockedClipCount);
            this.updatedAtMs = Math.max(0L, updatedAtMs);
            String mode = normalizeProxyMode(proxyMode);
            this.proxyMode = mode;
            if (PROXY_NONE.equals(mode)) {
                this.proxyHost = "";
                this.proxyPort = 0;
                this.proxyUser = "";
                this.proxyPass = "";
            } else {
                this.proxyHost = proxyHost == null ? "" : proxyHost.trim();
                this.proxyPort = (proxyPort >= 1 && proxyPort <= 65535) ? proxyPort : 0;
                this.proxyUser = proxyUser == null ? "" : proxyUser.trim();
                this.proxyPass = proxyPass == null ? "" : proxyPass;
            }
            this.proxyBypassLan = proxyBypassLan;
            this.albumIsolation = albumIsolation;
            this.blockedMediaCount = Math.max(0L, blockedMediaCount);
        }

        public static Record defaults() {
            return new Record(false, false, 0L, 0L, 0L);
        }
    }

    private ClonePrivacyPolicy() {}

    public static String normalizeKey(String pkg, int userId) {
        if (pkg == null) return "";
        String p = pkg.trim();
        if (p.isEmpty()) return "";
        return p + "#" + Math.max(0, userId);
    }

    public static String normalizeProxyMode(String raw) {
        if (raw == null) return PROXY_NONE;
        String m = raw.trim().toLowerCase(Locale.US);
        if (PROXY_HTTP.equals(m)) return PROXY_HTTP;
        if (PROXY_SOCKS5.equals(m) || "socks".equals(m)) return PROXY_SOCKS5;
        return PROXY_NONE;
    }

    public static boolean isValidProxyHost(String host) {
        if (host == null) return false;
        String h = host.trim();
        if (h.isEmpty() || h.length() > 253) return false;
        if (h.startsWith(".") || h.endsWith(".") || h.contains("..")) return false;
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '_'
                    || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    public static boolean isValidProxyPort(int port) {
        return port >= 1 && port <= 65535;
    }

    public static boolean isProxyActive(Record rec) {
        return rec != null
                && !rec.networkBlocked
                && !PROXY_NONE.equals(rec.proxyMode)
                && isValidProxyHost(rec.proxyHost)
                && isValidProxyPort(rec.proxyPort);
    }

    public static boolean shouldBypassProxy(String host, boolean bypassLan) {
        if (!bypassLan || host == null) return false;
        String h = host.trim().toLowerCase(Locale.US);
        if (h.isEmpty()) return false;
        if ("localhost".equals(h) || "::1".equals(h) || "[::1]".equals(h) || h.endsWith(".local")) {
            return true;
        }
        int[] oct = parseIpv4Octets(h);
        if (oct == null) return false;
        int a = oct[0];
        int b = oct[1];
        if (a == 127 || a == 10) return true;
        if (a == 192 && b == 168) return true;
        if (a == 169 && b == 254) return true;
        return a == 172 && b >= 16 && b <= 31;
    }

    private static int[] parseIpv4Octets(String host) {
        if (host == null || host.isEmpty()) return null;
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            int v = 0;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') return null;
                v = v * 10 + (c - '0');
            }
            if (v < 0 || v > 255) return null;
            out[i] = v;
        }
        return out;
    }

    public static boolean isClipboardReadAllowed(Record rec, long nowMs) {
        if (rec == null || !rec.clipboardShield) return true;
        return rec.allowClipboardUntilMs > 0L && nowMs <= rec.allowClipboardUntilMs;
    }

    public static boolean isActive(Record rec) {
        return rec != null
                && (rec.clipboardShield
                || rec.networkBlocked
                || rec.albumIsolation
                || rec.blockedClipCount > 0L
                || rec.blockedMediaCount > 0L
                || !PROXY_NONE.equals(rec.proxyMode)
                || !rec.proxyBypassLan);
    }

    public static boolean isAlbumPermissionBlocked(Record rec, String permission) {
        if (rec == null || !rec.albumIsolation || permission == null) return false;
        String p = permission.trim();
        return "android.permission.READ_MEDIA_IMAGES".equals(p)
                || "android.permission.READ_MEDIA_VIDEO".equals(p)
                || "android.permission.READ_MEDIA_VISUAL_USER_SELECTED".equals(p)
                || "android.permission.ACCESS_MEDIA_LOCATION".equals(p)
                || "android.permission.READ_EXTERNAL_STORAGE".equals(p);
    }

    public static boolean isAlbumOpBlocked(Record rec, String opName) {
        if (rec == null || !rec.albumIsolation || opName == null) return false;
        String op = opName.trim().toUpperCase(Locale.US);
        return op.contains("READ_MEDIA_IMAGES")
                || op.contains("READ_MEDIA_VIDEO")
                || op.contains("READ_EXTERNAL_STORAGE")
                || op.contains("ACCESS_MEDIA_LOCATION")
                || op.contains("READ_MEDIA_VISUAL");
    }

    public static ClipCallKind classifyClipboard(String methodName) {
        if (methodName == null) return ClipCallKind.PASSTHROUGH;
        String m = methodName.trim();
        if ("getPrimaryClip".equals(m)
                || "getPrimaryClipDescription".equals(m)
                || "getPrimaryClipSource".equals(m)) {
            return ClipCallKind.READ_CLIP;
        }
        if ("hasPrimaryClip".equals(m) || "hasClipboardText".equals(m)) {
            return ClipCallKind.HAS_CLIP;
        }
        return ClipCallKind.PASSTHROUGH;
    }

    public static NetCallKind classifyConnectivity(String methodName) {
        if (methodName == null) return NetCallKind.PASSTHROUGH;
        String m = methodName.trim();
        if ("getActiveNetworkInfo".equals(m)
                || "getActiveNetworkInfoForUid".equals(m)
                || "getNetworkInfo".equals(m)
                || "getNetworkInfoForUid".equals(m)
                || "getNetworkInfoForNetwork".equals(m)
                || "getNetworkForType".equals(m)
                || "getActiveNetwork".equals(m)
                || "getActiveLinkProperties".equals(m)
                || "getLinkProperties".equals(m)
                || "getLinkPropertiesForType".equals(m)
                || "getRedactedLinkPropertiesForPackage".equals(m)
                || "getNetworkCapabilities".equals(m)
                || "getRedactedNetworkCapabilitiesForPackage".equals(m)
                || "getActiveNetworkQuotaInfo".equals(m)
                || "getDefaultProxy".equals(m)) {
            return NetCallKind.CONN_NULL;
        }
        if ("getAllNetworkInfo".equals(m) || "getAllNetworks".equals(m)) {
            return NetCallKind.CONN_EMPTY_ARRAY;
        }
        if ("isActiveNetworkMetered".equals(m)
                || "isNetworkSupported".equals(m)
                || "isDefaultNetworkActive".equals(m)
                || "isNetworkValidated".equals(m)) {
            return NetCallKind.CONN_FALSE;
        }
        if ("reportInetCondition".equals(m)
                || "reportNetworkConnectivity".equals(m)) {
            return NetCallKind.CONN_NOOP;
        }
        return NetCallKind.PASSTHROUGH;
    }

    public static NetCallKind classifyWifi(String methodName) {
        if (methodName == null) return NetCallKind.PASSTHROUGH;
        String m = methodName.trim();
        if ("getConnectionInfo".equals(m) || "getDhcpInfo".equals(m)) {
            return NetCallKind.WIFI_NULL;
        }
        if ("getScanResults".equals(m)
                || "getConfiguredNetworks".equals(m)
                || "getPrivilegedConfiguredNetworks".equals(m)) {
            return NetCallKind.WIFI_EMPTY_LIST;
        }
        if ("getWifiEnabledState".equals(m)) {
            return NetCallKind.WIFI_STATE_DISABLED;
        }
        if ("isWifiEnabled".equals(m) || "startScan".equals(m) || "is5GHzBandSupported".equals(m)) {
            return NetCallKind.WIFI_BOOL_FALSE;
        }
        return NetCallKind.PASSTHROUGH;
    }
}
