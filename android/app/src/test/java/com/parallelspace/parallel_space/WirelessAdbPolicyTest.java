package com.parallelspace.parallel_space;

/**
 * WirelessAdbPolicy 纯 Java 单元测试。
 */
public final class WirelessAdbPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        pairingCodeValidation();
        portAndHostValidation();
        shellQuotingAndSentinel();
        connectHostOrderAndErrorClassification();
        backendSelection();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("WirelessAdbPolicyTest ok");
    }

    private static void pairingCodeValidation() {
        check("123456".equals(WirelessAdbPolicy.normalizePairingCode("123456")), "accepts 6 digits");
        check("123456".equals(WirelessAdbPolicy.normalizePairingCode(" 123-456 ")), "normalizes spaces and dashes");
        check(WirelessAdbPolicy.isValidPairingCode("009988"), "accepts leading zeros");
        check(WirelessAdbPolicy.normalizePairingCode("12345") == null, "rejects 5 digits");
        check(WirelessAdbPolicy.normalizePairingCode("1234567") == null, "rejects 7 digits");
        check(WirelessAdbPolicy.normalizePairingCode("12ab56") == null, "rejects letters");
        check(WirelessAdbPolicy.normalizePairingCode(null) == null, "rejects null code");
    }

    private static void portAndHostValidation() {
        check(WirelessAdbPolicy.parsePort("1") == 1, "accepts min port 1");
        check(WirelessAdbPolicy.parsePort(" 37123 ") == 37123, "trims and parses valid port");
        check(WirelessAdbPolicy.parsePort("65535") == 65535, "accepts max port 65535");
        check(WirelessAdbPolicy.parsePort("0") == -1, "rejects port 0");
        check(WirelessAdbPolicy.parsePort("65536") == -1, "rejects port 65536");
        check(WirelessAdbPolicy.parsePort("37a23") == -1, "rejects non-numeric port");
        check(WirelessAdbPolicy.isValidPort(44445) && !WirelessAdbPolicy.isValidPort(-1), "isValidPort range");

        check("127.0.0.1".equals(WirelessAdbPolicy.normalizeHost(null)), "null host defaults to loopback");
        check("127.0.0.1".equals(WirelessAdbPolicy.normalizeHost("  ")), "blank host defaults to loopback");
        check("127.0.0.1".equals(WirelessAdbPolicy.normalizeHost("LOCALHOST")), "localhost normalizes to 127.0.0.1");
        check("192.168.1.25".equals(WirelessAdbPolicy.normalizeHost(" 192.168.1.25 ")), "accepts valid IPv4");
        check(WirelessAdbPolicy.normalizeHost("999.1.1.1") == null, "rejects out-of-range octet");
        check(WirelessAdbPolicy.normalizeHost("127.0.0.1;rm -rf /") == null, "rejects shell injection in host");
    }

    private static void shellQuotingAndSentinel() {
        check("'pm' 'list' 'users'; printf '\\n__AE_EXIT_CODE__=%d\\n' $?"
                .equals(WirelessAdbPolicy.buildShellCommandWithExitMarker(new String[] {"pm", "list", "users"})),
                "formats basic argv safely");

        String quoted = WirelessAdbPolicy.quotePosixArg("a'b;rm -rf $(id)");
        check("'a'\\''b;rm -rf $(id)'".equals(quoted), "escapes single quote and preserves literals");

        checkThrows(new Runnable() {
            @Override
            public void run() {
                WirelessAdbPolicy.quotePosixArg("line1\nline2");
            }
        }, "rejects newline in arg");
        checkThrows(new Runnable() {
            @Override
            public void run() {
                WirelessAdbPolicy.quotePosixArg("nul\0byte");
            }
        }, "rejects NUL byte in arg");
        checkThrows(new Runnable() {
            @Override
            public void run() {
                WirelessAdbPolicy.buildShellCommandWithExitMarker(new String[0]);
            }
        }, "rejects empty argv");

        WirelessAdbPolicy.ShellOutput multi = WirelessAdbPolicy.parseShellOutput(
                "Users:\r\n\tUserInfo{0:Owner:4c13} running\r\n\r\n__AE_EXIT_CODE__=0\r\n");
        check(multi.exitCode == 0, "parses zero exit code with CRLF");
        check("Users:\n\tUserInfo{0:Owner:4c13} running\n".equals(multi.stdout), "strips marker preserving stdout");

        WirelessAdbPolicy.ShellOutput silent = WirelessAdbPolicy.parseShellOutput("\n__AE_EXIT_CODE__=0\n");
        check(silent.exitCode == 0 && silent.stdout.isEmpty(), "parses silent command output");

        WirelessAdbPolicy.ShellOutput err = WirelessAdbPolicy.parseShellOutput("Failure [INSTALL_FAILED]\n__AE_EXIT_CODE__=1\n");
        check(err.exitCode == 1 && "Failure [INSTALL_FAILED]".equals(err.stdout), "parses non-zero exit code");

        WirelessAdbPolicy.ShellOutput missing = WirelessAdbPolicy.parseShellOutput("partial output");
        check(missing.exitCode == -1 && "partial output".equals(missing.stdout), "missing marker gives -1 exit code");
    }

    private static void connectHostOrderAndErrorClassification() {
        String[] onlyLoopback = WirelessAdbPolicy.buildConnectHostOrder(null);
        check(onlyLoopback.length == 1 && "127.0.0.1".equals(onlyLoopback[0]), "null preferred host keeps 127.0.0.1 only");

        String[] sameLoopback = WirelessAdbPolicy.buildConnectHostOrder("127.0.0.1");
        check(sameLoopback.length == 1 && "127.0.0.1".equals(sameLoopback[0]), "deduplicates 127.0.0.1");

        String[] withLan = WirelessAdbPolicy.buildConnectHostOrder("192.168.1.88");
        check(withLan.length == 2 && "127.0.0.1".equals(withLan[0]) && "192.168.1.88".equals(withLan[1]),
                "prefers 127.0.0.1 first and keeps LAN IP as fallback");

        String[] badHost = WirelessAdbPolicy.buildConnectHostOrder("bad-host");
        check(badHost.length == 1 && "127.0.0.1".equals(badHost[0]), "ignores malformed host");

        check(WirelessAdbPolicy.isNormalStreamClosedError("Stream closed."), "recognizes Stream closed.");
        check(!WirelessAdbPolicy.isNormalStreamClosedError("Connection closed by peer"), "does not treat peer close as normal stream EOF");

        check("connection_closed".equals(WirelessAdbPolicy.classifyAdbFailureReason("Connection closed by peer", false)),
                "classifies TLS peer close");
        check("connection_closed".equals(WirelessAdbPolicy.classifyAdbFailureReason("Connection closed with errors.", true)),
                "classifies pairing connection closed with errors");
        check("connection_closed".equals(WirelessAdbPolicy.classifyAdbFailureReason("Stream closed.", false)),
                "classifies unexpected stream closed");
        check("pairing_required".equals(WirelessAdbPolicy.classifyAdbFailureReason("Read error: protocol error", false)),
                "classifies TLS protocol error as pairing required");
        check("bad_pairing_code".equals(WirelessAdbPolicy.classifyAdbFailureReason("Exchanging message wasn't successful.", true)),
                "classifies pairing message mismatch");
        check("connection_failed".equals(WirelessAdbPolicy.classifyAdbFailureReason("Connection failed", false)),
                "classifies generic connection failed");
        check("connection_refused".equals(WirelessAdbPolicy.classifyAdbFailureReason("failed to connect to /127.0.0.1 (port 41234): ECONNREFUSED", false)),
                "classifies connection refused");
    }

    private static void backendSelection() {
        check("builtin_adb".equals(WirelessAdbPolicy.chooseActiveBackend(true, true)), "prefers builtin when connected");
        check("builtin_adb".equals(WirelessAdbPolicy.chooseActiveBackend(true, false)), "uses builtin alone");
        check("shizuku".equals(WirelessAdbPolicy.chooseActiveBackend(false, true)), "falls back to shizuku");
        check("none".equals(WirelessAdbPolicy.chooseActiveBackend(false, false)), "none when neither ready");
    }

    private static void checkThrows(Runnable r, String msg) {
        boolean threw = false;
        try {
            r.run();
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check(threw, msg);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
