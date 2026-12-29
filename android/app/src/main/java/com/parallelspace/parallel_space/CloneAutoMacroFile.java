package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code files/clone_auto_macro.json} 的原子读写存储（纯 Java，不依赖 Android SDK，兼容 v1/v2/v3 格式）。
 */
public final class CloneAutoMacroFile {
    public static final String FILE_NAME = "clone_auto_macro.json";
    private static final Object LOCK = new Object();

    private CloneAutoMacroFile() {}

    public static File storeFile(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    @SuppressWarnings("unchecked")
    public static CloneAutoMacroPolicy.Config get(File filesDir) {
        if (filesDir == null) return CloneAutoMacroPolicy.Config.defaults();
        synchronized (LOCK) {
            File f = storeFile(filesDir);
            if (!f.isFile()) return CloneAutoMacroPolicy.Config.defaults();
            try {
                String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
                if (text.trim().isEmpty()) return CloneAutoMacroPolicy.Config.defaults();
                Object parsed = CloneSandboxMcpPolicy.parseJson(text);
                if (!(parsed instanceof Map)) return CloneAutoMacroPolicy.Config.defaults();
                Map<String, Object> root = (Map<String, Object>) parsed;
                CloneAutoMacroPolicy.Config def = CloneAutoMacroPolicy.Config.defaults();
                boolean skip = boolOr(root, "autoSkipSplash", def.autoSkipSplash);
                boolean login = boolOr(root, "autoLogin", def.autoLogin);
                boolean custom = boolOr(root, "autoClickCustom", def.autoClickCustom);
                String customText = root.get("customClickText") instanceof String
                        ? (String) root.get("customClickText")
                        : def.customClickText;
                boolean dismissUpdate = boolOr(root, "autoDismissUpdate", def.autoDismissUpdate);
                boolean dismissTeen = boolOr(root, "autoDismissTeenMode", def.autoDismissTeenMode);
                boolean dismissReview = boolOr(root, "autoDismissReview", def.autoDismissReview);
                boolean agreeLogin = boolOr(root, "autoAgreeLogin", def.autoAgreeLogin);
                boolean switchPwd = boolOr(root, "autoSwitchPasswordLogin", def.autoSwitchPasswordLogin);
                boolean fillTotp = boolOr(root, "autoFillTotp", def.autoFillTotp);
                boolean oncePerDay = boolOr(root, "customClickOncePerDay", def.customClickOncePerDay);
                boolean skipHongguoAds = boolOr(root, "autoSkipHongguoAds", def.autoSkipHongguoAds);
                List<String> excluded = parseStringList(root.get("excludedCloneUids"));
                HostAutoMacroPolicy.HostConfig hostDef = HostAutoMacroPolicy.HostConfig.defaults();
                boolean hostEnabled = boolOr(root, "hostMacroEnabled", hostDef.enabled);
                String hostScope = root.get("hostMacroScope") instanceof String
                        ? (String) root.get("hostMacroScope")
                        : hostDef.scope;
                boolean hostAutoLogin = boolOr(root, "hostMacroAutoLogin", hostDef.allowAutoLogin);
                List<String> hostPackages = parseStringList(root.get("hostMacroPackages"));
                List<String> hostExcluded = parseStringList(root.get("hostMacroExcludedPackages"));
                HostAutoMacroPolicy.HostConfig hostCfg = new HostAutoMacroPolicy.HostConfig(
                        hostEnabled,
                        hostScope,
                        hostAutoLogin,
                        hostPackages,
                        hostExcluded);
                long upd = root.get("updatedAt") instanceof Number
                        ? ((Number) root.get("updatedAt")).longValue()
                        : 0L;
                return new CloneAutoMacroPolicy.Config(
                        skip,
                        login,
                        custom,
                        customText,
                        dismissUpdate,
                        dismissTeen,
                        dismissReview,
                        agreeLogin,
                        switchPwd,
                        fillTotp,
                        oncePerDay,
                        excluded,
                        skipHongguoAds,
                        upd,
                        hostCfg);
            } catch (Throwable ignored) {
                return CloneAutoMacroPolicy.Config.defaults();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> parseStringList(Object raw) {
        List<String> out = new ArrayList<String>();
        if (raw instanceof List) {
            for (Object item : (List<Object>) raw) {
                if (item instanceof String) out.add((String) item);
            }
        }
        return out;
    }

    private static boolean boolOr(Map<String, Object> root, String key, boolean fallback) {
        Object v = root.get(key);
        return v instanceof Boolean ? (Boolean) v : fallback;
    }

    public static CloneAutoMacroPolicy.Config save(
            File filesDir,
            boolean autoSkipSplash,
            boolean autoLogin,
            boolean autoClickCustom,
            String customClickText,
            long nowMs) {
        CloneAutoMacroPolicy.Config def = CloneAutoMacroPolicy.Config.defaults();
        return save(
                filesDir,
                new CloneAutoMacroPolicy.Config(
                        autoSkipSplash,
                        autoLogin,
                        autoClickCustom,
                        customClickText,
                        def.autoDismissUpdate,
                        def.autoDismissTeenMode,
                        def.autoDismissReview,
                        def.autoAgreeLogin,
                        def.autoSwitchPasswordLogin,
                        def.autoFillTotp,
                        def.customClickOncePerDay,
                        def.excludedCloneUids,
                        def.autoSkipHongguoAds,
                        nowMs,
                        def.hostConfig));
    }

    public static CloneAutoMacroPolicy.Config save(File filesDir, CloneAutoMacroPolicy.Config cfg) {
        if (filesDir == null) throw new IllegalArgumentException("dir");
        if (cfg == null) throw new IllegalArgumentException("cfg");
        CloneAutoMacroPolicy.Config normalized = new CloneAutoMacroPolicy.Config(
                cfg.autoSkipSplash,
                cfg.autoLogin,
                cfg.autoClickCustom,
                cfg.customClickText,
                cfg.autoDismissUpdate,
                cfg.autoDismissTeenMode,
                cfg.autoDismissReview,
                cfg.autoAgreeLogin,
                cfg.autoSwitchPasswordLogin,
                cfg.autoFillTotp,
                cfg.customClickOncePerDay,
                cfg.excludedCloneUids,
                cfg.autoSkipHongguoAds,
                cfg.updatedAtMs,
                cfg.hostConfig);
        synchronized (LOCK) {
            write(filesDir, normalized);
            return normalized;
        }
    }

    private static String encodeStringArray(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(CloneSandboxMcpPolicy.quote(items.get(i)));
        }
        sb.append(']');
        return sb.toString();
    }

    private static void write(File filesDir, CloneAutoMacroPolicy.Config cfg) {
        File dest = storeFile(filesDir);
        HostAutoMacroPolicy.HostConfig hc = cfg.hostConfig;

        String json = "{\"v\":4"
                + ",\"autoSkipSplash\":" + cfg.autoSkipSplash
                + ",\"autoLogin\":" + cfg.autoLogin
                + ",\"autoClickCustom\":" + cfg.autoClickCustom
                + ",\"customClickText\":" + CloneSandboxMcpPolicy.quote(cfg.customClickText)
                + ",\"autoDismissUpdate\":" + cfg.autoDismissUpdate
                + ",\"autoDismissTeenMode\":" + cfg.autoDismissTeenMode
                + ",\"autoDismissReview\":" + cfg.autoDismissReview
                + ",\"autoAgreeLogin\":" + cfg.autoAgreeLogin
                + ",\"autoSwitchPasswordLogin\":" + cfg.autoSwitchPasswordLogin
                + ",\"autoFillTotp\":" + cfg.autoFillTotp
                + ",\"customClickOncePerDay\":" + cfg.customClickOncePerDay
                + ",\"autoSkipHongguoAds\":" + cfg.autoSkipHongguoAds
                + ",\"excludedCloneUids\":" + encodeStringArray(cfg.excludedCloneUids)
                + ",\"hostMacroEnabled\":" + hc.enabled
                + ",\"hostMacroScope\":" + CloneSandboxMcpPolicy.quote(hc.scope)
                + ",\"hostMacroAutoLogin\":" + hc.allowAutoLogin
                + ",\"hostMacroPackages\":" + encodeStringArray(hc.selectedPackages)
                + ",\"hostMacroExcludedPackages\":" + encodeStringArray(hc.excludedPackages)
                + ",\"updatedAt\":" + cfg.updatedAtMs
                + "}";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        try {
            FileIoCompat.writeAtomic(dest, bytes);
        } catch (IOException e) {
            throw new IllegalStateException("写入自动宏配置失败", e);
        }
    }
}
