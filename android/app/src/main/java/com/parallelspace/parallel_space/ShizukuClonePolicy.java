package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shizuku 原生系统引擎命令构造与输出解析纯策略（严格使用 argv 数组，禁止 shell 字符串拼接）。
 */
public final class ShizukuClonePolicy {
    public static final int MAX_PKG_LEN = 160;
    public static final int MAX_COMPONENT_LEN = 240;
    public static final int MAX_USER_ID = 9999;

    private static final Pattern PKG_PATTERN =
            Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+$");
    private static final Pattern COMPONENT_PATTERN =
            Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+/(?:\\.)?[a-zA-Z0-9_$.]+$");
    private static final Pattern USER_LINE_PATTERN =
            Pattern.compile("UserInfo\\{(\\d+):([^:]*):([0-9a-fA-F]+)\\}");

    public static final class SystemUser {
        public final int id;
        public final String name;
        public final String flagsHex;
        public final String kind;

        public SystemUser(int id, String name, String flagsHex, String kind) {
            this.id = id;
            this.name = name == null ? "" : name.trim();
            this.flagsHex = flagsHex == null ? "0" : flagsHex.trim().toLowerCase(Locale.US);
            this.kind = kind == null ? "secondary" : kind;
        }
    }

    private ShizukuClonePolicy() {}

    public static boolean isValidPackageName(String pkg) {
        if (pkg == null) return false;
        String p = pkg.trim();
        return !p.isEmpty() && p.length() <= MAX_PKG_LEN && PKG_PATTERN.matcher(p).matches();
    }

    public static boolean isValidComponentName(String component) {
        if (component == null) return false;
        String c = component.trim();
        return !c.isEmpty() && c.length() <= MAX_COMPONENT_LEN && COMPONENT_PATTERN.matcher(c).matches();
    }

    public static boolean isValidCloneUserId(int userId) {
        return userId > 0 && userId <= MAX_USER_ID;
    }

    public static String classifyUser(int id, String name, String flagsHex) {
        if (id == 0) return "system";
        String lowerName = name == null ? "" : name.trim().toLowerCase(Locale.US);
        if (lowerName.contains("clone") || lowerName.contains("dual") || lowerName.contains("分身")) {
            return "clone";
        }
        if (lowerName.contains("private") || lowerName.contains("priv")) {
            return "private";
        }
        try {
            long flags = Long.parseLong(flagsHex == null ? "0" : flagsHex.trim(), 16);
            if ((flags & 0x20L) != 0L) return "managed";
        } catch (NumberFormatException ignored) {
        }
        return "secondary";
    }

    public static List<SystemUser> parsePmUsers(String stdout) {
        if (stdout == null || stdout.trim().isEmpty()) return Collections.emptyList();
        List<SystemUser> out = new ArrayList<SystemUser>();
        String[] lines = stdout.split("[\\r\\n]+");
        for (String line : lines) {
            if (line == null) continue;
            Matcher m = USER_LINE_PATTERN.matcher(line);
            if (!m.find()) continue;
            try {
                int id = Integer.parseInt(m.group(1));
                String name = m.group(2);
                String flags = m.group(3);
                out.add(new SystemUser(id, name, flags, classifyUser(id, name, flags)));
            } catch (NumberFormatException ignored) {
            }
        }
        return Collections.unmodifiableList(out);
    }

    public static List<String> parsePmPackages(String stdout) {
        if (stdout == null || stdout.trim().isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<String>();
        String[] lines = stdout.split("[\\r\\n]+");
        for (String line : lines) {
            if (line == null) continue;
            String s = line.trim();
            if (s.startsWith("package:")) s = s.substring(8).trim();
            if (isValidPackageName(s) && !out.contains(s)) {
                out.add(s);
            }
        }
        Collections.sort(out);
        return Collections.unmodifiableList(out);
    }

    public static String[] buildListUsersCmd() {
        return new String[] {"pm", "list", "users"};
    }

    public static String[] buildCreateCloneUserCmd(String label, boolean cloneProfile) {
        String safeName = sanitizeUserLabel(label);
        if (cloneProfile) {
            return new String[] {"pm", "create-user", "--profileOf", "0", "--user-type", "android.os.usertype.profile.CLONE", safeName};
        }
        return new String[] {"pm", "create-user", "--profileOf", "0", "--managed", safeName};
    }

    public static String[] buildStartUserCmd(int userId) {
        if (!isValidCloneUserId(userId)) throw new IllegalArgumentException("invalid userId");
        return new String[] {"am", "start-user", String.valueOf(userId)};
    }

    public static String[] buildInstallExistingCmd(String pkg, int userId) {
        if (!isValidPackageName(pkg)) throw new IllegalArgumentException("invalid package");
        if (!isValidCloneUserId(userId)) throw new IllegalArgumentException("invalid userId");
        return new String[] {"pm", "install-existing", "--user", String.valueOf(userId), pkg.trim()};
    }

    public static String[] buildListUserPackagesCmd(int userId) {
        if (!isValidCloneUserId(userId)) throw new IllegalArgumentException("invalid userId");
        return new String[] {"pm", "list", "packages", "-3", "--user", String.valueOf(userId)};
    }

    public static String[] buildLaunchCmd(String component, int userId) {
        if (!isValidComponentName(component)) throw new IllegalArgumentException("invalid component");
        if (!isValidCloneUserId(userId)) throw new IllegalArgumentException("invalid userId");
        return new String[] {"am", "start", "--user", String.valueOf(userId), "-n", component.trim()};
    }

    public static String[] buildUninstallCmd(String pkg, int userId) {
        if (!isValidPackageName(pkg)) throw new IllegalArgumentException("invalid package");
        if (!isValidCloneUserId(userId)) throw new IllegalArgumentException("invalid userId");
        return new String[] {"pm", "uninstall", "--user", String.valueOf(userId), pkg.trim()};
    }

    private static String sanitizeUserLabel(String raw) {
        if (raw == null) return "AlterEgoClone";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length() && sb.length() < 24; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? "AlterEgoClone" : sb.toString();
    }
}
