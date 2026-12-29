package com.parallelspace.parallel_space;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

/**
 * ClonePrivacyPolicy 与 ClonePrivacyFile 纯 Java 单元测试。
 */
public final class ClonePrivacyPolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        policyChecks();
        fileRoundtripAndCorruptGuard();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("ClonePrivacyPolicyTest ok");
    }

    private static void policyChecks() {
        check("com.tencent.mm#0".equals(ClonePrivacyPolicy.normalizeKey(" com.tencent.mm ", 0)), "normalizeKey trims");
        check("com.tencent.mm#0".equals(ClonePrivacyPolicy.normalizeKey("com.tencent.mm", -2)), "negative userId clamps");
        check("".equals(ClonePrivacyPolicy.normalizeKey("", 0)), "empty pkg returns empty");
        check("".equals(ClonePrivacyPolicy.normalizeKey(null, 0)), "null pkg returns empty");

        check(ClonePrivacyPolicy.isClipboardReadAllowed(null, 1000L), "null record allows clipboard");
        check(ClonePrivacyPolicy.isClipboardReadAllowed(ClonePrivacyPolicy.Record.defaults(), 1000L),
                "disabled shield allows clipboard");
        ClonePrivacyPolicy.Record shielded = new ClonePrivacyPolicy.Record(true, false, 5000L, 2L, 1000L);
        check(ClonePrivacyPolicy.isClipboardReadAllowed(shielded, 4999L), "within pass window allowed");
        check(ClonePrivacyPolicy.isClipboardReadAllowed(shielded, 5000L), "window boundary inclusive");
        check(!ClonePrivacyPolicy.isClipboardReadAllowed(shielded, 5001L), "expired window blocked");

        check(ClonePrivacyPolicy.classifyClipboard("getPrimaryClip") == ClonePrivacyPolicy.ClipCallKind.READ_CLIP,
                "getPrimaryClip classified as READ_CLIP");
        check(ClonePrivacyPolicy.classifyClipboard("getPrimaryClipDescription")
                        == ClonePrivacyPolicy.ClipCallKind.READ_CLIP,
                "getPrimaryClipDescription classified as READ_CLIP");
        check(ClonePrivacyPolicy.classifyClipboard("getPrimaryClipSource") == ClonePrivacyPolicy.ClipCallKind.READ_CLIP,
                "getPrimaryClipSource classified as READ_CLIP");
        check(ClonePrivacyPolicy.classifyClipboard("hasPrimaryClip") == ClonePrivacyPolicy.ClipCallKind.HAS_CLIP,
                "hasPrimaryClip classified as HAS_CLIP");
        check(ClonePrivacyPolicy.classifyClipboard("hasClipboardText") == ClonePrivacyPolicy.ClipCallKind.HAS_CLIP,
                "hasClipboardText classified as HAS_CLIP");
        check(ClonePrivacyPolicy.classifyClipboard("setPrimaryClip") == ClonePrivacyPolicy.ClipCallKind.PASSTHROUGH,
                "setPrimaryClip passes through");

        check(ClonePrivacyPolicy.classifyConnectivity("getActiveNetwork") == ClonePrivacyPolicy.NetCallKind.CONN_NULL,
                "getActiveNetwork -> CONN_NULL");
        check(ClonePrivacyPolicy.classifyConnectivity("getActiveNetworkInfo")
                        == ClonePrivacyPolicy.NetCallKind.CONN_NULL,
                "getActiveNetworkInfo -> CONN_NULL");
        check(ClonePrivacyPolicy.classifyConnectivity("getAllNetworks")
                        == ClonePrivacyPolicy.NetCallKind.CONN_EMPTY_ARRAY,
                "getAllNetworks -> CONN_EMPTY_ARRAY");
        check(ClonePrivacyPolicy.classifyConnectivity("isNetworkValidated")
                        == ClonePrivacyPolicy.NetCallKind.CONN_FALSE,
                "isNetworkValidated -> CONN_FALSE");
        check(ClonePrivacyPolicy.classifyConnectivity("reportInetCondition")
                        == ClonePrivacyPolicy.NetCallKind.CONN_NOOP,
                "reportInetCondition -> CONN_NOOP");
        check(ClonePrivacyPolicy.classifyConnectivity("someOtherCall") == ClonePrivacyPolicy.NetCallKind.PASSTHROUGH,
                "unknown connectivity -> PASSTHROUGH");

        check(ClonePrivacyPolicy.classifyWifi("getConnectionInfo") == ClonePrivacyPolicy.NetCallKind.WIFI_NULL,
                "getConnectionInfo -> WIFI_NULL");
        check(ClonePrivacyPolicy.classifyWifi("getScanResults") == ClonePrivacyPolicy.NetCallKind.WIFI_EMPTY_LIST,
                "getScanResults -> WIFI_EMPTY_LIST");
        check(ClonePrivacyPolicy.classifyWifi("getWifiEnabledState")
                        == ClonePrivacyPolicy.NetCallKind.WIFI_STATE_DISABLED,
                "getWifiEnabledState -> WIFI_STATE_DISABLED");
        check(ClonePrivacyPolicy.classifyWifi("isWifiEnabled") == ClonePrivacyPolicy.NetCallKind.WIFI_BOOL_FALSE,
                "isWifiEnabled -> WIFI_BOOL_FALSE");
        check(ClonePrivacyPolicy.classifyWifi("otherWifi") == ClonePrivacyPolicy.NetCallKind.PASSTHROUGH,
                "unknown wifi -> PASSTHROUGH");

        check(ClonePrivacyPolicy.PROXY_HTTP.equals(ClonePrivacyPolicy.normalizeProxyMode(" HTTP ")), "normalize http");
        check(ClonePrivacyPolicy.PROXY_SOCKS5.equals(ClonePrivacyPolicy.normalizeProxyMode("socks5")), "normalize socks5");
        check(ClonePrivacyPolicy.PROXY_NONE.equals(ClonePrivacyPolicy.normalizeProxyMode("ftp")), "unknown -> none");

        check(ClonePrivacyPolicy.isValidProxyHost("192.168.1.5"), "valid IPv4 host");
        check(ClonePrivacyPolicy.isValidProxyHost("proxy.local"), "valid hostname");
        check(!ClonePrivacyPolicy.isValidProxyHost("127.0.0.1:7890"), "host with port rejected");
        check(!ClonePrivacyPolicy.isValidProxyHost("user@host"), "host with @ rejected");
        check(!ClonePrivacyPolicy.isValidProxyHost(""), "empty host rejected");

        check(ClonePrivacyPolicy.isValidProxyPort(1) && ClonePrivacyPolicy.isValidProxyPort(65535), "valid port range");
        check(!ClonePrivacyPolicy.isValidProxyPort(0) && !ClonePrivacyPolicy.isValidProxyPort(65536), "invalid ports");

        ClonePrivacyPolicy.Record activeProxy = new ClonePrivacyPolicy.Record(
                false, false, 0L, 0L, 1000L, "socks5", "192.168.1.5", 7890, "u", "p", true);
        check(ClonePrivacyPolicy.isProxyActive(activeProxy), "active proxy detected");
        ClonePrivacyPolicy.Record offlineOverridesProxy = new ClonePrivacyPolicy.Record(
                false, true, 0L, 0L, 1000L, "socks5", "192.168.1.5", 7890, "u", "p", true);
        check(!ClonePrivacyPolicy.isProxyActive(offlineOverridesProxy), "networkBlocked overrides proxy");

        check(ClonePrivacyPolicy.shouldBypassProxy("localhost", true), "bypass localhost");
        check(ClonePrivacyPolicy.shouldBypassProxy("127.0.0.1", true), "bypass 127.x");
        check(ClonePrivacyPolicy.shouldBypassProxy("192.168.10.2", true), "bypass 192.168.x");
        check(ClonePrivacyPolicy.shouldBypassProxy("10.0.0.1", true), "bypass 10.x");
        check(ClonePrivacyPolicy.shouldBypassProxy("172.16.0.5", true), "bypass 172.16.x");
        check(ClonePrivacyPolicy.shouldBypassProxy("172.31.255.1", true), "bypass 172.31.x");
        check(!ClonePrivacyPolicy.shouldBypassProxy("172.32.0.1", true), "172.32 not RFC1918 LAN");
        check(!ClonePrivacyPolicy.shouldBypassProxy("1.1.1.1", true), "public IP uses proxy");
        check(!ClonePrivacyPolicy.shouldBypassProxy("localhost", false), "respects bypassLan=false");

        ClonePrivacyPolicy.Record albumIso = new ClonePrivacyPolicy.Record(
                false, false, 0L, 0L, 1000L, "none", "", 0, "", "", true, true, 0L);
        check(ClonePrivacyPolicy.isAlbumPermissionBlocked(albumIso, "android.permission.READ_MEDIA_IMAGES"),
                "album isolation blocks READ_MEDIA_IMAGES");
        check(!ClonePrivacyPolicy.isAlbumPermissionBlocked(albumIso, "android.permission.CAMERA"),
                "album isolation leaves CAMERA allowed");
        check(ClonePrivacyPolicy.isAlbumOpBlocked(albumIso, "android:read_media_video"),
                "album isolation blocks READ_MEDIA_VIDEO op");
    }

    private static void fileRoundtripAndCorruptGuard() throws Exception {
        File dir = Files.createTempDirectory("cloneprivacy_test").toFile();
        try {
            ClonePrivacyPolicy.Record def = ClonePrivacyFile.get(dir, "com.example.a", 0);
            check(!def.clipboardShield && !def.networkBlocked && def.blockedClipCount == 0L,
                    "missing store defaults disabled");
            check(ClonePrivacyFile.listAll(dir).isEmpty(), "missing store lists empty");

            ClonePrivacyPolicy.Record saved0 = ClonePrivacyFile.set(dir, "com.example.a", 0, true, false, 1000L);
            ClonePrivacyPolicy.Record saved1 = ClonePrivacyFile.set(dir, "com.example.a", 1, false, true, 1000L);
            check(saved0.clipboardShield && !saved0.networkBlocked, "user 0 shield on");
            check(!saved1.clipboardShield && saved1.networkBlocked, "user 1 net blocked");
            check(!ClonePrivacyFile.get(dir, "com.example.b", 0).clipboardShield, "other pkg isolated");

            long count1 = ClonePrivacyFile.incrementBlockedClip(dir, "com.example.a", 0, 2000L);
            long count2 = ClonePrivacyFile.incrementBlockedClip(dir, "com.example.a", 0, 2100L);
            check(count1 == 1L && count2 == 2L, "blocked clip count increments");

            ClonePrivacyPolicy.Record win = ClonePrivacyFile.grantClipboardWindow(
                    dir, "com.example.a", 0, 15000L, 3000L);
            check(win.allowClipboardUntilMs == 18000L, "per-clone allow window set");
            check(ClonePrivacyPolicy.isClipboardReadAllowed(win, 10000L), "within clone window allowed");

            ClonePrivacyFile.grantGlobalClipboardWindow(dir, 15000L, 10000L);
            ClonePrivacyPolicy.Record afterGlobal = ClonePrivacyFile.get(dir, "com.example.a", 0);
            check(afterGlobal.allowClipboardUntilMs == 25000L, "global window extends effective allow");

            Map<String, ClonePrivacyPolicy.Record> all = ClonePrivacyFile.listAll(dir);
            check(all.size() == 2, "listAll holds 2 clone configs");

            ClonePrivacyFile.remove(dir, "com.example.a", 1);
            check(!ClonePrivacyFile.get(dir, "com.example.a", 1).networkBlocked, "remove clears user 1");
            check(ClonePrivacyFile.incrementBlockedClip(dir, "com.example.a", 1, 3500L) == 0L,
                    "incrementBlockedClip does not resurrect cleared clone");
            check(!ClonePrivacyFile.listAll(dir).containsKey("com.example.a#1"),
                    "cleared clone stays absent after incrementBlockedClip");
            check(ClonePrivacyFile.incrementBlockedMedia(dir, "com.unused.pkg", 0, 3600L) == 0L,
                    "incrementBlockedMedia ignores absent clone");
            check(!ClonePrivacyFile.listAll(dir).containsKey("com.unused.pkg#0"),
                    "absent clone not created by incrementBlockedMedia");

            ClonePrivacyPolicy.Record px = ClonePrivacyFile.setProxy(
                    dir, "com.example.a", 0, "http", "127.0.0.1", 8888, "alice", "sec\"ret", false, 4000L);
            check("http".equals(px.proxyMode) && "127.0.0.1".equals(px.proxyHost) && px.proxyPort == 8888
                    && "alice".equals(px.proxyUser) && "sec\"ret".equals(px.proxyPass) && !px.proxyBypassLan
                    && px.clipboardShield,
                    "setProxy preserves shield and persists proxy fields");
            ClonePrivacyPolicy.Record reRead = ClonePrivacyFile.set(dir, "com.example.a", 0, false, false, 4500L);
            check("http".equals(reRead.proxyMode) && reRead.proxyPort == 8888,
                    "set(shield/net) preserves existing proxy config");

            boolean invalidPortThrew = false;
            try {
                ClonePrivacyFile.setProxy(dir, "com.example.a", 0, "socks5", "127.0.0.1", 70000, "", "", true, 4600L);
            } catch (IllegalArgumentException e) {
                invalidPortThrew = true;
            }
            check(invalidPortThrew, "setProxy rejects out-of-range port");

            ClonePrivacyPolicy.Record cleared = ClonePrivacyFile.setProxy(
                    dir, "com.example.a", 0, "none", "", 0, "", "", true, 4700L);
            check(ClonePrivacyPolicy.PROXY_NONE.equals(cleared.proxyMode) && cleared.proxyPort == 0,
                    "setProxy none clears proxy config");

            ClonePrivacyPolicy.Record albumRec = ClonePrivacyFile.set(
                    dir, "com.example.a", 0, false, false, true, 4800L);
            long m1 = ClonePrivacyFile.incrementBlockedMedia(dir, "com.example.a", 0, 4850L);
            ClonePrivacyPolicy.Record albumAfter = ClonePrivacyFile.get(dir, "com.example.a", 0);
            check(albumRec.albumIsolation && m1 == 1L && albumAfter.blockedMediaCount == 1L,
                    "album isolation and media block count persist");

            File f = ClonePrivacyFile.storeFile(dir);
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write("broken-json".getBytes(StandardCharsets.UTF_8));
            }
            boolean threw = false;
            try {
                ClonePrivacyFile.set(dir, "com.example.a", 0, false, false, 5000L);
            } catch (IllegalStateException e) {
                threw = true;
            }
            check(threw, "corrupt file refuses overwrite");
        } finally {
            deleteRec(dir);
        }
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
