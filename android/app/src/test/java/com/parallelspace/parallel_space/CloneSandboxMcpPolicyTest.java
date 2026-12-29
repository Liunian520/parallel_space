package com.parallelspace.parallel_space;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * CloneViewActionPolicy 与 CloneSandboxMcpPolicy 纯 Java 单元测试。
 */
public final class CloneSandboxMcpPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        viewActionChecks();
        mcpPolicyChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneSandboxMcpPolicyTest ok");
    }

    private static void viewActionChecks() {
        check("abc".equals(CloneViewActionPolicy.truncate("  abc\n", 10)), "truncate trims & normalizes");
        check("12345".equals(CloneViewActionPolicy.truncate("123456789", 5)), "truncate caps maxLen");

        List<CloneViewActionPolicy.UiNode> nodes = Arrays.asList(
                new CloneViewActionPolicy.UiNode(0, "TextView", "登录提示", "", "", "com.a:id/title", false, false, 0, 0, 100, 40),
                new CloneViewActionPolicy.UiNode(1, "Button", "登录", "立即登录", "", "com.a:id/btn_login", true, false, 0, 50, 200, 100),
                new CloneViewActionPolicy.UiNode(2, "TextView", "其他登录方式", "", "", "", true, false, 0, 110, 200, 160));
        check(CloneViewActionPolicy.findBestClickTarget(nodes, "登录", "") == 1,
                "prefers exact clickable text match over earlier non-clickable contains");
        check(CloneViewActionPolicy.findBestClickTarget(nodes, "", "btn_login") == 1,
                "matches short resource id suffix");
        check(CloneViewActionPolicy.findBestClickTarget(nodes, "com.a:id/title", "com.a:id/title") == 0,
                "matches exact full viewId");
        check(CloneViewActionPolicy.findBestClickTarget(nodes, "不存在", "") == -1,
                "unmatched target returns -1");

        List<CloneViewActionPolicy.UiNode> jointNodes = Arrays.asList(
                new CloneViewActionPolicy.UiNode(0, "Button", "取消", "", "", "com.a:id/submit", true, false, 0, 0, 100, 40),
                new CloneViewActionPolicy.UiNode(1, "Button", "确定", "", "", "com.a:id/submit", true, false, 0, 50, 150, 90));
        check(CloneViewActionPolicy.findBestClickTarget(jointNodes, "确定", "submit") == 1,
                "prefers node matching both queryText and queryId over earlier id-only match");

        List<CloneViewActionPolicy.MacroStep> valid = CloneViewActionPolicy.validateMacroSteps(Arrays.asList(
                new CloneViewActionPolicy.MacroStep("WAIT", "", "", 50000),
                new CloneViewActionPolicy.MacroStep("click_text", "跳过", "", -100)));
        check(valid.size() == 2 && "wait".equals(valid.get(0).action) && valid.get(0).delayMs == 15000
                && valid.get(1).delayMs == 0,
                "clamps step delay and normalizes action");

        boolean badAction = false;
        try {
            CloneViewActionPolicy.validateMacroSteps(Arrays.asList(
                    new CloneViewActionPolicy.MacroStep("shell_exec", "rm", "", 0)));
        } catch (IllegalArgumentException e) {
            badAction = true;
        }
        check(badAction, "rejects unsupported macro action");
    }

    private static void mcpPolicyChecks() {
        String tok = CloneSandboxMcpPolicy.generateToken(new Random(7L));
        check(tok.length() == 32 && tok.matches("[0-9a-f]{32}"), "generates 32-char lowercase hex token");
        check(CloneSandboxMcpPolicy.verifyBearerHeader("Bearer " + tok, tok), "accepts matching Bearer header");
        check(!CloneSandboxMcpPolicy.verifyBearerHeader("Bearer wrong", tok), "rejects wrong token");
        check(!CloneSandboxMcpPolicy.verifyBearerHeader(tok, tok), "requires Bearer prefix");

        check(CloneSandboxMcpPolicy.isValidLoopbackPort(18765), "18765 valid loopback port");
        check(!CloneSandboxMcpPolicy.isValidLoopbackPort(80), "privileged port rejected");

        check(CloneSandboxMcpPolicy.listTools().size() == 15, "15 MCP tools registered");

        CloneSandboxMcpPolicy.ToolExecutor exec = new CloneSandboxMcpPolicy.ToolExecutor() {
            @Override
            public String execute(String toolName, Map<String, Object> args) {
                if ("stop_clone".equals(toolName)) {
                    throw new IllegalStateException("stop failed");
                }
                return "ran:" + toolName + ":" + args.get("pkg");
            }
        };

        String initResp = CloneSandboxMcpPolicy.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}", exec);
        check(initResp.contains("\"protocolVersion\":\"2024-11-05\"") && initResp.contains("\"alter-ego-sandbox\""),
                "initialize returns server info");

        String listResp = CloneSandboxMcpPolicy.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"id\":\"list1\",\"method\":\"tools/list\"}", exec);
        check(listResp.contains("\"list_clones\"")
                && listResp.contains("\"ui_dump\"")
                && listResp.contains("\"get_clone_env\"")
                && listResp.contains("\"set_clone_env\"")
                && listResp.contains("\"list_clone_notifications\""),
                "tools/list exposes sandbox tools");

        String callResp = CloneSandboxMcpPolicy.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"launch_clone\",\"arguments\":{\"pkg\":\"com.tencent.mm\",\"userId\":1}}}",
                exec);
        check(callResp.contains("ran:launch_clone:com.tencent.mm") && callResp.contains("\"isError\":false"),
                "tools/call delegates and wraps text result");

        String errTool = CloneSandboxMcpPolicy.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"stop_clone\",\"arguments\":{\"pkg\":\"com.a\"}}}",
                exec);
        check(errTool.contains("\"isError\":true") && errTool.contains("stop failed"),
                "tool exception yields isError=true");

        String unknownMethod = CloneSandboxMcpPolicy.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"unknown/op\"}", exec);
        check(unknownMethod.contains("-32601"), "unknown method returns -32601");

        String badJson = CloneSandboxMcpPolicy.handleJsonRpc("{bad", exec);
        check(badJson.contains("-32700"), "malformed json returns -32700");

        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 80; i++) deep.append("{\"a\":");
        deep.append('1');
        for (int i = 0; i < 80; i++) deep.append('}');
        String deepResp = CloneSandboxMcpPolicy.handleJsonRpc(deep.toString(), exec);
        check(deepResp.contains("-32700"), "excessive nesting depth (>64) returns -32700");

        String badUni = CloneSandboxMcpPolicy.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"\\uZZZZ\"}", exec);
        check(badUni.contains("-32700"), "invalid \\uXXXX escape returns -32700");

        String escCall = CloneSandboxMcpPolicy.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"launch_clone\",\"arguments\":{\"pkg\":\"a\\bb\\fc\"}}}",
                exec);
        check(escCall.contains("\"isError\":false") && escCall.contains("ran:launch_clone:"),
                "supports \\b and \\f string escapes cleanly");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
