package com.parallelspace.parallel_space;

import java.util.Locale;

/**
 * 内置无线调试 ADB 引擎纯策略（纯 Java、零 Android 依赖，可独立单测）。
 *
 * <p>负责配对码 / 端口 / 主机地址校验、POSIX 安全参数引用、Shell 退出码哨兵构造与解析，以及双引擎优先级选择。
 */
public final class WirelessAdbPolicy {
    public static final String EXIT_MARKER = "__AE_EXIT_CODE__=";
    public static final int MIN_PORT = 1;
    public static final int MAX_PORT = 65535;
    public static final int PAIRING_CODE_LEN = 6;

    public static final class ShellOutput {
        public final int exitCode;
        public final String stdout;

        public ShellOutput(int exitCode, String stdout) {
            this.exitCode = exitCode;
            this.stdout = stdout == null ? "" : stdout;
        }
    }

    private WirelessAdbPolicy() {}

    /**
     * 规范化 6 位无线调试配对码：去除空白和连字符后必须恰好为 6 位 ASCII 数字。
     */
    public static String normalizePairingCode(String raw) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder(PAIRING_CODE_LEN);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isWhitespace(c) || c == '-') continue;
            if (c < '0' || c > '9') return null;
            sb.append(c);
        }
        return sb.length() == PAIRING_CODE_LEN ? sb.toString() : null;
    }

    public static boolean isValidPairingCode(String raw) {
        return normalizePairingCode(raw) != null;
    }

    public static boolean isValidPort(int port) {
        return port >= MIN_PORT && port <= MAX_PORT;
    }

    /**
     * 解析端口号字符串，合法范围 1..65535，非法返回 -1。
     */
    public static int parsePort(String raw) {
        if (raw == null) return -1;
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 5) return -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return -1;
        }
        try {
            int port = Integer.parseInt(s);
            return isValidPort(port) ? port : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * 规范化本机无线调试主机地址：空串或 localhost 归一化为 127.0.0.1，仅允许严格点分十进制 IPv4。
     */
    public static String normalizeHost(String raw) {
        if (raw == null) return "127.0.0.1";
        String s = raw.trim();
        if (s.isEmpty() || "localhost".equalsIgnoreCase(s)) return "127.0.0.1";
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return null;
        StringBuilder out = new StringBuilder(15);
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') return null;
            }
            int v;
            try {
                v = Integer.parseInt(p);
            } catch (NumberFormatException e) {
                return null;
            }
            if (v < 0 || v > 255) return null;
            if (i > 0) out.append('.');
            out.append(v);
        }
        return out.toString();
    }

    /**
     * POSIX 单引号严格转义：禁止 NUL 与换行符，其余任意元字符在单引号内完全字面化。
     */
    public static String quotePosixArg(String arg) {
        if (arg == null) throw new IllegalArgumentException("arg is null");
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c == '\0' || c == '\r' || c == '\n') {
                throw new IllegalArgumentException("control char in arg");
            }
        }
        return "'" + arg.replace("'", "'\\''") + "'";
    }

    /**
     * 将 argv 数组拼装为带退出码哨兵的单条安全 shell 命令。
     */
    public static String buildShellCommandWithExitMarker(String[] argv) {
        if (argv == null || argv.length == 0) {
            throw new IllegalArgumentException("argv is empty");
        }
        if (argv[0] == null || argv[0].trim().isEmpty()) {
            throw new IllegalArgumentException("executable is empty");
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < argv.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(quotePosixArg(argv[i]));
        }
        sb.append("; printf '\\n").append(EXIT_MARKER).append("%d\\n' $?");
        return sb.toString();
    }

    /**
     * 从 ADB shell 输出中提取哨兵行记录的退出码，并返回剥离哨兵后的纯净标准输出。
     */
    public static ShellOutput parseShellOutput(String raw) {
        if (raw == null) return new ShellOutput(-1, "");
        String normalized = raw.replace("\r\n", "\n");
        String[] lines = normalized.split("\n", -1);
        int markerIdx = -1;
        int exitCode = -1;
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i];
            if (line.startsWith(EXIT_MARKER)) {
                markerIdx = i;
                String codeStr = line.substring(EXIT_MARKER.length()).trim();
                try {
                    exitCode = Integer.parseInt(codeStr);
                } catch (NumberFormatException ignored) {
                    exitCode = -1;
                }
                break;
            }
        }
        if (markerIdx < 0) {
            return new ShellOutput(-1, normalized);
        }
        if (markerIdx == 0) {
            return new ShellOutput(exitCode, "");
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < markerIdx; i++) {
            if (i > 0) out.append('\n');
            out.append(lines[i]);
        }
        return new ShellOutput(exitCode, out.toString());
    }

    /**
     * 构造本机无线调试连接主机尝试顺序：始终优先本机回环地址 127.0.0.1（规避 VPN / Wi-Fi 隔离开关对局域网 IP 的拦截），
     * 若显式提供了合法且非回环的 IPv4 地址（如网卡地址），再作为次选兜底。
     */
    public static String[] buildConnectHostOrder(String preferredHost) {
        String normalized = normalizeHost(preferredHost);
        if (normalized == null || "127.0.0.1".equals(normalized)) {
            return new String[] {"127.0.0.1"};
        }
        return new String[] {"127.0.0.1", normalized};
    }

    /**
     * 判断底层 IO 异常是否来自 AdbStream 读取循环的正常关闭（Stream closed）。
     * libadb-android 的 AdbStream.read() 在远端发出 A_CLSE 时可能抛出 IOException("Stream closed.") 而非返回 -1，
     * 命令已打开并读取缓冲区后遇到该异常应视为正常流结束，避免误判失败并销毁现有 ADB 连接。
     */
    public static boolean isNormalStreamClosedError(String rawMessage) {
        if (rawMessage == null) return false;
        String lower = rawMessage.toLowerCase(Locale.ROOT);
        return lower.contains("stream closed") || lower.contains("stream already closed");
    }

    /**
     * 将底层 libadb / Conscrypt / Socket 异常文本归一为清晰分类，便于上层展示准确中文指引。
     */
    public static String classifyAdbFailureReason(String rawMessage, boolean isPairing) {
        String lower = rawMessage == null ? "" : rawMessage.toLowerCase(Locale.ROOT);
        if (lower.contains("adb pairing is required")
                || lower.contains("pairing is required")
                || lower.contains("pairing required")
                || lower.contains("protocol error")) {
            return "pairing_required";
        }
        if (lower.contains("authentication failed")
                || lower.contains("authorisation failed")
                || lower.contains("unauthorized")
                || lower.contains("unauthorised")) {
            return "auth_failed";
        }
        if (lower.contains("timed out") || lower.contains("timeout")) {
            return "timeout";
        }
        if (lower.contains("econnrefused") || lower.contains("connection refused")) {
            return "connection_refused";
        }
        if (isPairing && (lower.contains("spake")
                || lower.contains("bad pairing")
                || lower.contains("invalidciphertext")
                || lower.contains("invalid cipher")
                || lower.contains("unable to initialize pairing cipher")
                || lower.contains("verification failed")
                || lower.contains("exchanging message"))) {
            return "bad_pairing_code";
        }
        if (lower.contains("connection closed with errors")
                || lower.contains("closed by peer")
                || lower.contains("connection closed")
                || lower.contains("connection reset")
                || lower.contains("broken pipe")
                || lower.contains("socket closed")
                || lower.contains("socket is closed")
                || lower.contains("stream open actively rejected")
                || lower.contains("stream closed")
                || lower.contains("eofexception")
                || lower.contains("unexpected end of")) {
            return "connection_closed";
        }
        if (lower.contains("connection failed") || lower.contains("could not exchange peer info")) {
            return "connection_failed";
        }
        return "other";
    }

    /**
     * 双引擎当前激活后端决策：优先内置无线调试，其次外部已授权 Shizuku。
     */
    public static String chooseActiveBackend(boolean builtinConnected, boolean shizukuGranted) {
        if (builtinConnected) return "builtin_adb";
        if (shizukuGranted) return "shizuku";
        return "none";
    }
}
