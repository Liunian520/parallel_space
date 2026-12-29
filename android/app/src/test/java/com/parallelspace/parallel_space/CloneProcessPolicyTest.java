package com.parallelspace.parallel_space;

/**
 * CloneProcessPolicy 纯 Java 单元测试。
 */
public final class CloneProcessPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        check(CloneProcessPolicy.parseVmRssKb(null) == 0L, "null status returns 0");
        check(CloneProcessPolicy.parseVmRssKb("") == 0L, "empty status returns 0");

        String status = "Name:\tApp\nVmPeak:\t204800 kB\nVmSize:\t196608 kB\nVmRSS:\t 84512 kB\nThreads:\t12\n";
        check(CloneProcessPolicy.parseVmRssKb(status) == 84512L, "parses VmRSS kB");
        check(CloneProcessPolicy.parseVmRssKb("Name:\tApp\nVmPeak:\t100 kB\n") == 0L, "missing VmRSS returns 0");

        String host = "com.parallelspace.parallel_space";
        check(CloneProcessPolicy.isCloneProcessName(host, host + ":p0"), "p0 is clone process");
        check(CloneProcessPolicy.isCloneProcessName(host, host + ":p14"), "p14 is clone process");
        check(!CloneProcessPolicy.isCloneProcessName(host, host + ":p"), "trailing p without digit rejected");
        check(!CloneProcessPolicy.isCloneProcessName(host, host + ":p0a"), "non-digit suffix rejected");
        check(!CloneProcessPolicy.isCloneProcessName(host, host + ":black"), ":black rejected");
        check(!CloneProcessPolicy.isCloneProcessName(host, host), "main process rejected");
        check(!CloneProcessPolicy.isCloneProcessName("other.pkg", host + ":p0"), "different host rejected");
        check(!CloneProcessPolicy.isCloneProcessName(null, host + ":p0"), "null host rejected");

        check(CloneProcessPolicy.summarizeMemoryKb(null) == 0L, "null array sums to 0");
        check(CloneProcessPolicy.summarizeMemoryKb(new long[]{100L, -5L, 250L}) == 350L, "ignores negatives");

        check("512 KB".equals(CloneProcessPolicy.formatMemoryKb(512L)), "formats KB");
        check("1.5 MB".equals(CloneProcessPolicy.formatMemoryKb(1536L)), "formats MB");
        check("1.0 GB".equals(CloneProcessPolicy.formatMemoryKb(1024L * 1024L)), "formats GB");

        check("500 B".equals(CloneProcessPolicy.formatBytes(500L)), "formats B");
        check("2 KB".equals(CloneProcessPolicy.formatBytes(2048L)), "formats bytes KB");
        check("1.5 MB".equals(CloneProcessPolicy.formatBytes(1536L * 1024L)), "formats bytes MB");
        check("1.00 GB".equals(CloneProcessPolicy.formatBytes(1024L * 1024L * 1024L)), "formats bytes GB");

        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneProcessPolicyTest ok");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
