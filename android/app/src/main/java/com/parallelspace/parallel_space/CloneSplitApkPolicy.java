package com.parallelspace.parallel_space;

import java.util.Collection;

/**
 * Pure-Java decision policy for Split APK native library (.so) matching and path validation.
 */
public final class CloneSplitApkPolicy {

    private CloneSplitApkPolicy() {
    }

    public static boolean isSplitApkPath(String path) {
        if (path == null) {
            return false;
        }
        String trimmed = path.trim();
        return trimmed.length() > 4 && trimmed.endsWith(".apk");
    }

    public static boolean shouldExtractSoEntry(String entryName, String abi) {
        if (entryName == null || abi == null || abi.isEmpty()) {
            return false;
        }
        if (entryName.contains("..") || entryName.contains("\\") || abi.contains("/") || abi.contains("..")) {
            return false;
        }
        String prefix = "lib/" + abi + "/";
        if (!entryName.startsWith(prefix) || !entryName.endsWith(".so")) {
            return false;
        }
        String tail = entryName.substring(prefix.length());
        return tail.length() > 3 && !tail.contains("/");
    }

    public static String selectBestAbiForZipEntries(String[] supportedAbis, Collection<String> entryNames) {
        if (supportedAbis == null || supportedAbis.length == 0 || entryNames == null || entryNames.isEmpty()) {
            return null;
        }
        for (String abi : supportedAbis) {
            if (abi == null || abi.isEmpty()) {
                continue;
            }
            for (String entry : entryNames) {
                if (shouldExtractSoEntry(entry, abi)) {
                    return abi;
                }
            }
        }
        return null;
    }

    public static String soFileName(String entryName) {
        if (entryName == null || entryName.isEmpty() || entryName.contains("..") || entryName.contains("\\")) {
            return null;
        }
        int slash = entryName.lastIndexOf('/');
        String base = slash >= 0 ? entryName.substring(slash + 1) : entryName;
        if (base.length() <= 3 || !base.endsWith(".so")) {
            return null;
        }
        return base;
    }
}
