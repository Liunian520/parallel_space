package com.parallelspace.parallel_space;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 分身自由小窗 / 旁路并排启动的纯策略规则与临时请求票据（不依赖 Android SDK）。
 */
public final class CloneWindowLaunchPolicy {
    public static final String MODE_FREEFORM = "freeform";
    public static final String MODE_ADJACENT = "adjacent";
    public static final String PENDING_FILE = "clone_freeform_pending.json";
    public static final long TTL_MS = 5000L;
    public static final int WINDOWING_MODE_FREEFORM = 5;

    public static final class Bounds {
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;

        public Bounds(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public int width() {
            return right - left;
        }

        public int height() {
            return bottom - top;
        }

        public boolean isValid() {
            return left >= 0 && top >= 0 && right > left && bottom > top;
        }
    }

    public static final class PendingRequest {
        public final String pkg;
        public final int userId;
        public final String mode;
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;
        public final long expiresAtMs;

        public PendingRequest(
                String pkg,
                int userId,
                String mode,
                int left,
                int top,
                int right,
                int bottom,
                long expiresAtMs) {
            this.pkg = pkg == null ? "" : pkg.trim();
            this.userId = Math.max(0, userId);
            this.mode = normalizeMode(mode);
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.expiresAtMs = Math.max(0L, expiresAtMs);
        }
    }

    private CloneWindowLaunchPolicy() {}

    public static String normalizeMode(String raw) {
        if (raw == null) return MODE_FREEFORM;
        String m = raw.trim().toLowerCase(java.util.Locale.US);
        return MODE_ADJACENT.equals(m) ? MODE_ADJACENT : MODE_FREEFORM;
    }

    public static Bounds computeFreeformBounds(int screenW, int screenH) {
        int sw = screenW <= 0 ? 1080 : screenW;
        int sh = screenH <= 0 ? 2400 : screenH;
        int w = clamp((int) (sw * 0.78f), Math.min(320, sw), sw);
        int h = clamp((int) (sh * 0.64f), Math.min(420, sh), sh);
        int left = Math.max(0, (sw - w) / 2);
        int top = Math.max(0, (int) ((sh - h) * 0.35f));
        return new Bounds(left, top, left + w, top + h);
    }

    public static void writePending(File filesDir, PendingRequest req) {
        if (filesDir == null || req == null || req.pkg.isEmpty()) {
            throw new IllegalArgumentException("pending");
        }
        Bounds b = new Bounds(req.left, req.top, req.right, req.bottom);
        if (!b.isValid()) {
            throw new IllegalArgumentException("bounds");
        }
        if (!filesDir.exists() && !filesDir.mkdirs() && !filesDir.isDirectory()) {
            throw new IllegalStateException("mkdir");
        }
        String json = new StringBuilder()
                .append("{\"pkg\":").append(quote(req.pkg))
                .append(",\"userId\":").append(req.userId)
                .append(",\"mode\":").append(quote(req.mode))
                .append(",\"left\":").append(req.left)
                .append(",\"top\":").append(req.top)
                .append(",\"right\":").append(req.right)
                .append(",\"bottom\":").append(req.bottom)
                .append(",\"expiresAt\":").append(req.expiresAtMs)
                .append('}')
                .toString();
        File dest = new File(filesDir, PENDING_FILE);
        try {
            FileIoCompat.writeAtomic(dest, json.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("writePending", e);
        }
    }

    public static PendingRequest consumePending(File filesDir, long nowMs) {
        if (filesDir == null) return null;
        File f = new File(filesDir, PENDING_FILE);
        if (!f.isFile()) return null;
        String text;
        try {
            text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
        } catch (IOException e) {
            f.delete();
            return null;
        } finally {
            f.delete();
        }
        try {
            PendingRequest req = parsePending(text);
            if (req == null || req.pkg.isEmpty() || nowMs > req.expiresAtMs) {
                return null;
            }
            Bounds b = new Bounds(req.left, req.top, req.right, req.bottom);
            return b.isValid() ? req : null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static void clearIfMatches(File filesDir, PendingRequest expected) {
        if (filesDir == null || expected == null) return;
        File f = new File(filesDir, PENDING_FILE);
        if (!f.isFile()) return;
        try {
            String text = new String(FileIoCompat.readAllBytes(f), StandardCharsets.UTF_8);
            PendingRequest cur = parsePending(text);
            if (cur != null
                    && cur.pkg.equals(expected.pkg)
                    && cur.userId == expected.userId
                    && cur.mode.equals(expected.mode)
                    && cur.expiresAtMs == expected.expiresAtMs) {
                f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static PendingRequest parsePending(String json) {
        String s = json == null ? "" : json.trim();
        if (!s.startsWith("{") || !s.endsWith("}")) return null;
        String pkg = "";
        int userId = 0;
        String mode = MODE_FREEFORM;
        int left = 0;
        int top = 0;
        int right = 0;
        int bottom = 0;
        long expires = 0L;
        int i = 1;
        while (i < s.length()) {
            while (i < s.length() && (s.charAt(i) <= ' ' || s.charAt(i) == ',')) i++;
            if (i >= s.length() || s.charAt(i) == '}') break;
            if (s.charAt(i) != '"') return null;
            int kStart = ++i;
            while (i < s.length() && s.charAt(i) != '"') {
                if (s.charAt(i) == '\\') i++;
                i++;
            }
            String k = unescape(s.substring(kStart, Math.min(i, s.length())));
            if (i < s.length() && s.charAt(i) == '"') i++;
            while (i < s.length() && s.charAt(i) <= ' ') i++;
            if (i >= s.length() || s.charAt(i) != ':') return null;
            i++;
            while (i < s.length() && s.charAt(i) <= ' ') i++;
            if (i < s.length() && s.charAt(i) == '"') {
                int vStart = ++i;
                while (i < s.length() && s.charAt(i) != '"') {
                    if (s.charAt(i) == '\\') i++;
                    i++;
                }
                String val = unescape(s.substring(vStart, Math.min(i, s.length())));
                if (i < s.length() && s.charAt(i) == '"') i++;
                if ("pkg".equals(k)) pkg = val;
                else if ("mode".equals(k)) mode = val;
            } else {
                int vStart = i;
                while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '-')) i++;
                long num = Long.parseLong(s.substring(vStart, i));
                if ("userId".equals(k)) userId = (int) num;
                else if ("left".equals(k)) left = (int) num;
                else if ("top".equals(k)) top = (int) num;
                else if ("right".equals(k)) right = (int) num;
                else if ("bottom".equals(k)) bottom = (int) num;
                else if ("expiresAt".equals(k)) expires = num;
            }
        }
        return new PendingRequest(pkg, userId, mode, left, top, right, bottom, expires);
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                sb.append(s.charAt(++i));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 4);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '"') sb.append('\\').append(c);
            else sb.append(c);
        }
        sb.append('"');
        return sb.toString();
    }

    private static int clamp(int v, int min, int max) {
        if (min > max) return max;
        return Math.max(min, Math.min(max, v));
    }
}
