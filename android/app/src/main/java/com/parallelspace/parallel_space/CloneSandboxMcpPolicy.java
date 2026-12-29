package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * 本机闭环沙盒 MCP 服务（JSON-RPC 2.0）纯策略与协议路由实现（不依赖 Android SDK）。
 */
public final class CloneSandboxMcpPolicy {
    public static final String PROTOCOL_VERSION = "2024-11-05";
    public static final int DEFAULT_PORT = 18765;
    public static final String SERVER_NAME = "alter-ego-sandbox";
    public static final String SERVER_VERSION = "1.3.54";
    private static final String HEX = "0123456789abcdef";

    public static final class ToolSpec {
        public final String name;
        public final String description;
        public final String inputSchemaJson;

        public ToolSpec(String name, String description, String inputSchemaJson) {
            this.name = name;
            this.description = description;
            this.inputSchemaJson = inputSchemaJson;
        }
    }

    public interface ToolExecutor {
        String execute(String toolName, Map<String, Object> args) throws Exception;
    }

    private static final List<ToolSpec> TOOLS = Collections.unmodifiableList(buildTools());

    private CloneSandboxMcpPolicy() {}

    private static List<ToolSpec> buildTools() {
        List<ToolSpec> list = new ArrayList<ToolSpec>(12);
        String pkgUserSchema = "{\"type\":\"object\",\"properties\":{\"pkg\":{\"type\":\"string\"},\"userId\":{\"type\":\"integer\",\"default\":0}},\"required\":[\"pkg\"]}";
        list.add(new ToolSpec(
                "list_clones",
                "列出虚拟引擎内全部已创建分身实例（包名、userId、运行状态）",
                "{\"type\":\"object\",\"properties\":{}}"));
        list.add(new ToolSpec(
                "launch_clone",
                "启动指定分身，支持 default 或 freeform 自由小窗模式",
                "{\"type\":\"object\",\"properties\":{\"pkg\":{\"type\":\"string\"},\"userId\":{\"type\":\"integer\",\"default\":0},\"mode\":{\"type\":\"string\",\"enum\":[\"default\",\"freeform\"]}},\"required\":[\"pkg\"]}"));
        list.add(new ToolSpec("stop_clone", "强制停止指定分身进程", pkgUserSchema));
        list.add(new ToolSpec(
                "snapshot_create",
                "为指定分身创建时间机器轻量快照",
                "{\"type\":\"object\",\"properties\":{\"pkg\":{\"type\":\"string\"},\"userId\":{\"type\":\"integer\",\"default\":0},\"name\":{\"type\":\"string\"}},\"required\":[\"pkg\"]}"));
        list.add(new ToolSpec("snapshot_list", "列出指定分身的时间机器快照列表", pkgUserSchema));
        list.add(new ToolSpec(
                "snapshot_restore",
                "将指定分身原地回滚至历史快照",
                "{\"type\":\"object\",\"properties\":{\"pkg\":{\"type\":\"string\"},\"userId\":{\"type\":\"integer\",\"default\":0},\"snapId\":{\"type\":\"string\"}},\"required\":[\"pkg\",\"snapId\"]}"));
        list.add(new ToolSpec(
                "set_location",
                "设置或关闭单分身独立虚拟定位",
                "{\"type\":\"object\",\"properties\":{\"pkg\":{\"type\":\"string\"},\"userId\":{\"type\":\"integer\",\"default\":0},\"enabled\":{\"type\":\"boolean\"},\"lat\":{\"type\":\"number\"},\"lng\":{\"type\":\"number\"}},\"required\":[\"pkg\",\"enabled\"]}"));
        list.add(new ToolSpec(
                "set_privacy",
                "配置单分身剪贴板护盾、相册隔离、独立断网与独立代理开关",
                "{\"type\":\"object\",\"properties\":{\"pkg\":{\"type\":\"string\"},\"userId\":{\"type\":\"integer\",\"default\":0},\"clipboardShield\":{\"type\":\"boolean\"},\"networkBlocked\":{\"type\":\"boolean\"},\"albumIsolation\":{\"type\":\"boolean\"},\"proxyMode\":{\"type\":\"string\"},\"proxyHost\":{\"type\":\"string\"},\"proxyPort\":{\"type\":\"integer\"}},\"required\":[\"pkg\"]}"));
        list.add(new ToolSpec(
                "ui_dump",
                "通过容器内直连通道采集当前前台分身的可见 UI 节点树（免无障碍）",
                "{\"type\":\"object\",\"properties\":{}}"));
        list.add(new ToolSpec(
                "ui_click",
                "点击前台分身内匹配文本或 viewId 的控件",
                "{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"},\"viewId\":{\"type\":\"string\"}}}"));
        list.add(new ToolSpec(
                "ui_type",
                "向前台分身输入框写入文本",
                "{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"},\"target\":{\"type\":\"string\"}},\"required\":[\"text\"]}"));
        list.add(new ToolSpec(
                "ui_back",
                "向当前前台分身 Activity 发送返回键操作",
                "{\"type\":\"object\",\"properties\":{}}"));
        list.add(new ToolSpec(
                "get_clone_env",
                "读取指定分身的环境伪装（防截屏/语言/时区）与通知隐私规则",
                pkgUserSchema));
        list.add(new ToolSpec(
                "set_clone_env",
                "设置单分身防截屏、独立语言/时区及通知静默/防偷窥/防撤回记录开关",
                "{\"type\":\"object\",\"properties\":{\"pkg\":{\"type\":\"string\"},\"userId\":{\"type\":\"integer\",\"default\":0},\"secureScreen\":{\"type\":\"boolean\"},\"localeTag\":{\"type\":\"string\"},\"timeZoneId\":{\"type\":\"string\"},\"muteNotifications\":{\"type\":\"boolean\"},\"redactNotifications\":{\"type\":\"boolean\"},\"recordHistory\":{\"type\":\"boolean\"}},\"required\":[\"pkg\"]}"));
        list.add(new ToolSpec(
                "list_clone_notifications",
                "查询本机记录的分身通知防撤回历史（支持按 pkg/userId 与 limit 过滤）",
                "{\"type\":\"object\",\"properties\":{\"pkg\":{\"type\":\"string\"},\"userId\":{\"type\":\"integer\",\"default\":-1},\"limit\":{\"type\":\"integer\",\"default\":30}}}"));
        return list;
    }

    public static List<ToolSpec> listTools() {
        return TOOLS;
    }

    public static boolean isValidLoopbackPort(int port) {
        return port >= 1024 && port <= 65535;
    }

    public static String generateToken(Random rng) {
        if (rng == null) throw new IllegalArgumentException("rng");
        byte[] bytes = new byte[16];
        rng.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) {
            int v = b & 0xFF;
            sb.append(HEX.charAt(v >>> 4));
            sb.append(HEX.charAt(v & 0x0F));
        }
        return sb.toString();
    }

    public static boolean verifyBearerHeader(String authHeader, String expectedToken) {
        if (authHeader == null || expectedToken == null || expectedToken.isEmpty()) return false;
        if (!authHeader.startsWith("Bearer ")) return false;
        String presented = authHeader.substring(7).trim();
        return CloneLanTransferPolicy.constantTimeEquals(presented, expectedToken);
    }

    @SuppressWarnings("unchecked")
    public static String handleJsonRpc(String rawBody, ToolExecutor executor) {
        Object id = null;
        try {
            if (rawBody == null || rawBody.trim().isEmpty()) {
                return errorJson(null, -32700, "Parse error");
            }
            Object parsed = new JsonParser(rawBody.trim()).parseValue();
            if (!(parsed instanceof Map)) {
                return errorJson(null, -32600, "Invalid Request");
            }
            Map<String, Object> req = (Map<String, Object>) parsed;
            id = req.get("id");
            Object methodObj = req.get("method");
            if (!(methodObj instanceof String) || ((String) methodObj).isEmpty()) {
                return errorJson(id, -32600, "Invalid Request");
            }
            String method = (String) methodObj;
            Map<String, Object> params = req.get("params") instanceof Map
                    ? (Map<String, Object>) req.get("params")
                    : Collections.<String, Object>emptyMap();

            if ("initialize".equals(method)) {
                String res = "{\"protocolVersion\":" + quote(PROTOCOL_VERSION)
                        + ",\"capabilities\":{\"tools\":{}}"
                        + ",\"serverInfo\":{\"name\":" + quote(SERVER_NAME)
                        + ",\"version\":" + quote(SERVER_VERSION) + "}}";
                return resultJson(id, res);
            }
            if ("notifications/initialized".equals(method)) {
                return id == null ? "" : resultJson(id, "{}");
            }
            if ("ping".equals(method)) {
                return resultJson(id, "{}");
            }
            if ("tools/list".equals(method)) {
                StringBuilder arr = new StringBuilder("[");
                for (int i = 0; i < TOOLS.size(); i++) {
                    ToolSpec t = TOOLS.get(i);
                    if (i > 0) arr.append(',');
                    arr.append("{\"name\":").append(quote(t.name))
                            .append(",\"description\":").append(quote(t.description))
                            .append(",\"inputSchema\":").append(t.inputSchemaJson)
                            .append('}');
                }
                arr.append(']');
                return resultJson(id, "{\"tools\":" + arr + "}");
            }
            if ("tools/call".equals(method)) {
                Object toolNameObj = params.get("name");
                if (!(toolNameObj instanceof String) || ((String) toolNameObj).trim().isEmpty()) {
                    return errorJson(id, -32602, "Missing tool name");
                }
                String toolName = ((String) toolNameObj).trim();
                if (!hasTool(toolName)) {
                    return errorJson(id, -32602, "Unknown tool: " + toolName);
                }
                Map<String, Object> toolArgs = params.get("arguments") instanceof Map
                        ? (Map<String, Object>) params.get("arguments")
                        : Collections.<String, Object>emptyMap();
                if (executor == null) {
                    return errorJson(id, -32603, "Tool executor unavailable");
                }
                try {
                    String text = executor.execute(toolName, toolArgs);
                    String res = "{\"content\":[{\"type\":\"text\",\"text\":"
                            + quote(text == null ? "" : text)
                            + "}],\"isError\":false}";
                    return resultJson(id, res);
                } catch (Throwable ex) {
                    String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                    String res = "{\"content\":[{\"type\":\"text\",\"text\":"
                            + quote(msg)
                            + "}],\"isError\":true}";
                    return resultJson(id, res);
                }
            }
            return errorJson(id, -32601, "Method not found: " + method);
        } catch (IllegalArgumentException parseErr) {
            return errorJson(id, -32700, "Parse error");
        }
    }

    private static boolean hasTool(String name) {
        for (ToolSpec t : TOOLS) {
            if (t.name.equals(name)) return true;
        }
        return false;
    }

    private static String resultJson(Object id, String resultObjJson) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + encodeId(id) + ",\"result\":" + resultObjJson + "}";
    }

    private static String errorJson(Object id, int code, String message) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + encodeId(id)
                + ",\"error\":{\"code\":" + code + ",\"message\":" + quote(message == null ? "" : message) + "}}";
    }

    private static String encodeId(Object id) {
        if (id == null) return "null";
        if (id instanceof Number || id instanceof Boolean) return id.toString();
        return quote(id.toString());
    }

    public static String quote(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '"') sb.append('\\').append(c);
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
            else sb.append(c);
        }
        sb.append('"');
        return sb.toString();
    }

    public static Object parseJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new IllegalArgumentException("empty");
        }
        return new JsonParser(raw.trim()).parseValue();
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 64;
        private final String s;
        private int i;

        JsonParser(String s) {
            this.s = s;
        }

        private void skipWs() {
            while (i < s.length() && s.charAt(i) <= ' ') i++;
        }

        Object parseValue() {
            return parseValue(0);
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON 嵌套过深");
            }
            skipWs();
            if (i >= s.length()) throw new IllegalArgumentException("eof");
            char c = s.charAt(i);
            if (c == '{') return parseObject(depth);
            if (c == '[') return parseArray(depth);
            if (c == '"') return parseString();
            if (c == 't' && s.startsWith("true", i)) {
                i += 4;
                return Boolean.TRUE;
            }
            if (c == 'f' && s.startsWith("false", i)) {
                i += 5;
                return Boolean.FALSE;
            }
            if (c == 'n' && s.startsWith("null", i)) {
                i += 4;
                return null;
            }
            return parseNumber();
        }

        private Map<String, Object> parseObject(int depth) {
            if (depth + 1 > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON 嵌套过深");
            }
            i++; // '{'
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            skipWs();
            if (i < s.length() && s.charAt(i) == '}') {
                i++;
                return out;
            }
            while (true) {
                skipWs();
                if (i >= s.length() || s.charAt(i) != '"') throw new IllegalArgumentException("key");
                String k = parseString();
                skipWs();
                if (i >= s.length() || s.charAt(i) != ':') throw new IllegalArgumentException(":");
                i++;
                Object v = parseValue(depth + 1);
                out.put(k, v);
                skipWs();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == '}') {
                    i++;
                    return out;
                }
                throw new IllegalArgumentException("obj");
            }
        }

        private List<Object> parseArray(int depth) {
            if (depth + 1 > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON 嵌套过深");
            }
            i++; // '['
            List<Object> out = new ArrayList<Object>();
            skipWs();
            if (i < s.length() && s.charAt(i) == ']') {
                i++;
                return out;
            }
            while (true) {
                out.add(parseValue(depth + 1));
                skipWs();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == ']') {
                    i++;
                    return out;
                }
                throw new IllegalArgumentException("arr");
            }
        }

        private static boolean isHexDigit(char c) {
            return (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
        }

        private String parseString() {
            if (i >= s.length() || s.charAt(i) != '"') throw new IllegalArgumentException("str");
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) throw new IllegalArgumentException("esc");
                    char n = s.charAt(i++);
                    if (n == 'n') sb.append('\n');
                    else if (n == 'r') sb.append('\r');
                    else if (n == 't') sb.append('\t');
                    else if (n == 'b') sb.append('\b');
                    else if (n == 'f') sb.append('\f');
                    else if (n == 'u') {
                        if (i + 4 > s.length()) throw new IllegalArgumentException("u");
                        for (int k = 0; k < 4; k++) {
                            if (!isHexDigit(s.charAt(i + k))) {
                                throw new IllegalArgumentException("u");
                            }
                        }
                        sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                    } else {
                        sb.append(n);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unclosed");
        }

        private Number parseNumber() {
            int start = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            boolean isFloat = false;
            while (i < s.length()) {
                char c = s.charAt(i);
                if (Character.isDigit(c)) {
                    i++;
                } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    if (i == start) break;
                    isFloat = true;
                    i++;
                } else {
                    break;
                }
            }
            if (i == start) throw new IllegalArgumentException("num");
            String raw = s.substring(start, i);
            try {
                if (isFloat) return Double.parseDouble(raw);
                long v = Long.parseLong(raw);
                if (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE) return (int) v;
                return v;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("num", e);
            }
        }
    }
}
