package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * {@code files/app_compat_rules.json} 的原子读写与跨进程缓存（纯 Java，不依赖 Android SDK）。
 */
public final class AppCompatRuleFile {
    public static final String FILE_NAME = "app_compat_rules.json";
    private static final String LOCK_NAME = "app_compat_rules.lock";
    private static final Object LOCK = new Object();
    private static String cachedPath = "";
    private static String cachedStamp = "";
    private static AppCompatRulePolicy.ParsedRules cachedRules = AppCompatRulePolicy.ParsedRules.empty();

    private AppCompatRuleFile() {}

    public static File storeFile(File filesDir) {
        return new File(filesDir, FILE_NAME);
    }

    private static File lockFile(File filesDir) {
        return filesDir == null ? null : new File(filesDir, LOCK_NAME);
    }

    public static int version(File filesDir) {
        return loadCached(filesDir).version;
    }

    public static AppCompatRulePolicy.AppRule getRule(File filesDir, String pkg) {
        if (filesDir == null || pkg == null) return null;
        String cleanPkg = pkg.trim();
        if (cleanPkg.isEmpty()) return null;
        return loadCached(filesDir).apps.get(cleanPkg);
    }

    public static AppCompatRulePolicy.ParsedRules save(final File filesDir, String rawJson) {
        if (filesDir == null) throw new IllegalArgumentException("dir");
        final AppCompatRulePolicy.ParsedRules parsed = AppCompatRulePolicy.parseRulesJson(rawJson);
        if (parsed.version <= 0) {
            return loadCached(filesDir);
        }
        return FileIoCompat.withFileLock(
                lockFile(filesDir),
                new FileIoCompat.LockAction<AppCompatRulePolicy.ParsedRules>() {
                    @Override
                    public AppCompatRulePolicy.ParsedRules run() {
                        synchronized (LOCK) {
                            write(filesDir, AppCompatRulePolicy.toCanonicalJson(parsed));
                            File f = storeFile(filesDir);
                            cachedPath = f.getAbsolutePath();
                            cachedStamp = FileIoCompat.fileStamp(f);
                            cachedRules = parsed;
                            return parsed;
                        }
                    }
                });
    }

    private static AppCompatRulePolicy.ParsedRules loadCached(File filesDir) {
        if (filesDir == null) return AppCompatRulePolicy.ParsedRules.empty();
        synchronized (LOCK) {
            File f = storeFile(filesDir);
            String path = f.getAbsolutePath();
            if (!f.isFile()) {
                if (path.equals(cachedPath)) {
                    cachedPath = "";
                    cachedStamp = "";
                    cachedRules = AppCompatRulePolicy.ParsedRules.empty();
                }
                return AppCompatRulePolicy.ParsedRules.empty();
            }
            String stamp = FileIoCompat.fileStamp(f);
            if (path.equals(cachedPath) && stamp.equals(cachedStamp)) {
                return cachedRules;
            }
            try {
                String raw = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
                AppCompatRulePolicy.ParsedRules parsed = AppCompatRulePolicy.parseRulesJson(raw);
                cachedPath = path;
                cachedStamp = FileIoCompat.fileStamp(f);
                cachedRules = parsed;
                return parsed;
            } catch (Throwable ignored) {
                return AppCompatRulePolicy.ParsedRules.empty();
            }
        }
    }

    private static void write(File filesDir, String json) {
        File dest = storeFile(filesDir);
        try {
            FileIoCompat.writeAtomic(dest, json.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("写入应用兼容规则失败", e);
        }
    }
}
