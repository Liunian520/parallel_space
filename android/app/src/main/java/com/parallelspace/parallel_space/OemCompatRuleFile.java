package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code files/oem_compat_rules.json} 的原子读写与跨进程缓存（纯 Java，不依赖 Android SDK）。
 */
public final class OemCompatRuleFile {
    public static final String FILE_NAME = "oem_compat_rules.json";
    private static final Object LOCK = new Object();
    private static String cachedPath = "";
    private static String cachedStamp = "";
    private static OemCompatRulePolicy.ParsedRules cachedRules = OemCompatRulePolicy.ParsedRules.empty();

    private OemCompatRuleFile() {}

    public static File storeFile(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    public static int getVersion(File filesDir) {
        return loadCached(filesDir).version;
    }

    public static List<OemCompatRulePolicy.IntentRule> getRules(File filesDir, String family, String checkId) {
        if (filesDir == null || family == null || checkId == null) return Collections.emptyList();
        String fam = family.trim().toUpperCase(Locale.US);
        String chk = checkId.trim().toLowerCase(Locale.US);
        OemCompatRulePolicy.ParsedRules all = loadCached(filesDir);
        Map<String, List<OemCompatRulePolicy.IntentRule>> byFam = all.families.get(fam);
        if (byFam == null) return Collections.emptyList();
        List<OemCompatRulePolicy.IntentRule> list = byFam.get(chk);
        return list == null ? Collections.<OemCompatRulePolicy.IntentRule>emptyList() : list;
    }

    public static OemCompatRulePolicy.ParsedRules save(File filesDir, String rawJson) {
        if (filesDir == null) throw new IllegalArgumentException("dir");
        OemCompatRulePolicy.ParsedRules parsed = OemCompatRulePolicy.parseRulesJson(rawJson);
        if (parsed.version <= 0 || parsed.families.isEmpty()) {
            return loadCached(filesDir);
        }
        synchronized (LOCK) {
            write(filesDir, OemCompatRulePolicy.toCanonicalJson(parsed));
            File f = storeFile(filesDir);
            cachedPath = f.getAbsolutePath();
            cachedStamp = FileIoCompat.fileStamp(f);
            cachedRules = parsed;
            return parsed;
        }
    }

    private static OemCompatRulePolicy.ParsedRules loadCached(File filesDir) {
        if (filesDir == null) return OemCompatRulePolicy.ParsedRules.empty();
        synchronized (LOCK) {
            File f = storeFile(filesDir);
            String path = f.getAbsolutePath();
            if (!f.isFile()) {
                return OemCompatRulePolicy.ParsedRules.empty();
            }
            String stamp = FileIoCompat.fileStamp(f);
            if (path.equals(cachedPath) && stamp.equals(cachedStamp)) {
                return cachedRules;
            }
            try {
                String raw = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
                OemCompatRulePolicy.ParsedRules parsed = OemCompatRulePolicy.parseRulesJson(raw);
                cachedPath = path;
                cachedStamp = FileIoCompat.fileStamp(f);
                cachedRules = parsed;
                return parsed;
            } catch (Throwable ignored) {
                return OemCompatRulePolicy.ParsedRules.empty();
            }
        }
    }

    private static void write(File filesDir, String json) {
        File dest = storeFile(filesDir);
        try {
            FileIoCompat.writeAtomic(dest, json.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("写入厂商适配规则失败", e);
        }
    }
}
