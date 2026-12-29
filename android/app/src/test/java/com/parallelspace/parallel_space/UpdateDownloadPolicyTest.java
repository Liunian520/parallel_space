package com.parallelspace.parallel_space;

import java.util.Arrays;
import java.util.List;

/**
 * UpdateDownloadPolicy 纯 Java 单元测试。
 */
public final class UpdateDownloadPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        cloudflareIpChecks();
        ipAndUrlFormattingChecks();
        cfRayAndExpiryChecks();
        chunkPlanningAndConcurrencyChecks();
        edgeScoringAndRankingChecks();
        dohParsingChecks();
        resumeMetaAndContentRangeChecks();
        sanitizeHostChecks();

        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("UpdateDownloadPolicyTest ok");
    }

    private static void cloudflareIpChecks() {
        check(UpdateDownloadPolicy.isCloudflareIp("104.21.49.253"), "104.21.x in 104.16.0.0/13");
        check(UpdateDownloadPolicy.isCloudflareIp("104.24.10.2"), "104.24.x in 104.24.0.0/14");
        check(UpdateDownloadPolicy.isCloudflareIp("172.67.198.22"), "172.67.x in 172.64.0.0/13");
        check(UpdateDownloadPolicy.isCloudflareIp("162.159.135.42"), "162.159.x in 162.158.0.0/15");
        check(UpdateDownloadPolicy.isCloudflareIp("188.114.97.3"), "188.114.97.x in /20");
        check(UpdateDownloadPolicy.isCloudflareIp("2606:4700:3033::6815:31fd"), "CF IPv6 prefix match");
        check(UpdateDownloadPolicy.isCloudflareIp("[2606:4700:3036::ac43:c616]"), "bracketed CF IPv6 match");
        check(!UpdateDownloadPolicy.isCloudflareIp("8.8.8.8"), "non-CF IPv4 rejected");
        check(!UpdateDownloadPolicy.isCloudflareIp("198.18.1.36"), "fake-ip / reserved IPv4 rejected");
        check(!UpdateDownloadPolicy.isCloudflareIp("2001:4860:4860::8888"), "non-CF IPv6 rejected");
        check(UpdateDownloadPolicy.defaultCloudflareAnycastCandidates().size() >= 8, "has curated CF anycast pool");
    }

    private static void ipAndUrlFormattingChecks() {
        check(UpdateDownloadPolicy.isValidIpLiteral("104.16.132.229"), "valid IPv4");
        check(UpdateDownloadPolicy.isValidIpLiteral("2606:4700:3033::6815:31fd"), "valid IPv6");
        check(UpdateDownloadPolicy.isValidIpLiteral("[2606:4700::1]"), "valid bracketed IPv6");
        check(!UpdateDownloadPolicy.isValidIpLiteral("999.1.2.3"), "octet > 255 rejected");
        check(!UpdateDownloadPolicy.isValidIpLiteral("cfile.lnyun.site"), "hostname is not IP literal");
        check(UpdateDownloadPolicy.isValidIpLiteral("::"), "unspecified :: IPv6 accepted");
        check(UpdateDownloadPolicy.isValidIpLiteral("::1"), "loopback ::1 IPv6 accepted");
        check(UpdateDownloadPolicy.isValidIpLiteral("::ffff:192.0.2.128"), "IPv4-mapped IPv6 accepted");
        check(UpdateDownloadPolicy.isValidIpLiteral("2001:db8:0:0:0:0:192.0.2.1"), "full 6-hextet + IPv4 accepted");
        check(!UpdateDownloadPolicy.isValidIpLiteral(":::"), "triple colon ::: rejected");
        check(!UpdateDownloadPolicy.isValidIpLiteral("2001:db8::1:"), "trailing single colon rejected");
        check(!UpdateDownloadPolicy.isValidIpLiteral(":2001:db8::1"), "leading single colon rejected");
        check(!UpdateDownloadPolicy.isValidIpLiteral("2001:db8::1::2"), "multiple :: rejected");
        check(!UpdateDownloadPolicy.isValidIpLiteral("2001:db8:::1"), "internal triple colon rejected");
        check(!UpdateDownloadPolicy.isValidIpLiteral("1:2:3:4:5:6:7:1.2.3.4"), "9-group hextets + IPv4 tail rejected");

        String url = "https://cfile.lnyun.site/apk/releases/app.apk?exp=1795655616&sig=abc_def";
        check(
                "https://104.16.132.229/apk/releases/app.apk?exp=1795655616&sig=abc_def"
                        .equals(UpdateDownloadPolicy.formatUrlWithPinnedIp(url, "104.16.132.229")),
                "IPv4 host replaced preserving path & signed query");
        check(
                "https://[2606:4700:3033::6815:31fd]/apk/releases/app.apk?exp=1795655616&sig=abc_def"
                        .equals(UpdateDownloadPolicy.formatUrlWithPinnedIp(url, "2606:4700:3033::6815:31fd")),
                "IPv6 wrapped in brackets");
        check(
                "https://172.67.198.22:8443/path?x=1"
                        .equals(UpdateDownloadPolicy.formatUrlWithPinnedIp("https://example.com:8443/path?x=1", "172.67.198.22")),
                "explicit port preserved");
        check(url.equals(UpdateDownloadPolicy.formatUrlWithPinnedIp(url, "bad-ip")), "invalid IP keeps original URL");
    }

    private static void cfRayAndExpiryChecks() {
        check("SJC".equals(UpdateDownloadPolicy.parseCfColo("a604f21c8b1f5c1f-SJC")), "parses SJC colo");
        check("HKG".equals(UpdateDownloadPolicy.parseCfColo(" 91abcf0012-hkg ")), "normalizes lowercase colo");
        check("".equals(UpdateDownloadPolicy.parseCfColo("invalid")), "invalid cf-ray returns empty");

        String signed = "https://cfile.lnyun.site/v14351.apk?exp=1795655616&sig=xyz";
        check(UpdateDownloadPolicy.parseSignedExpiryEpochSec(signed) == 1795655616L, "extracts exp epoch");
        check(!UpdateDownloadPolicy.isSignedUrlExpiring(signed, 1795655500L, 45L), "not expiring yet");
        check(UpdateDownloadPolicy.isSignedUrlExpiring(signed, 1795655580L, 45L), "within safety margin -> expiring");
        check(!UpdateDownloadPolicy.isSignedUrlExpiring("https://cfile.lnyun.site/plain.apk", 2000000000L, 60L),
                "unsigned url not treated as expiring");
    }

    private static void chunkPlanningAndConcurrencyChecks() {
        check(UpdateDownloadPolicy.planChunks(0L, 1024).isEmpty(), "zero size -> no chunks");

        List<UpdateDownloadPolicy.ChunkRange> tiny = UpdateDownloadPolicy.planChunks(500L, 1024);
        check(tiny.size() == 1 && tiny.get(0).start == 0L && tiny.get(0).end == 499L && tiny.get(0).length() == 500L,
                "tiny file single chunk");

        List<UpdateDownloadPolicy.ChunkRange> exact = UpdateDownloadPolicy.planChunks(2048L, 1024);
        check(exact.size() == 2 && exact.get(0).end == 1023L && exact.get(1).start == 1024L && exact.get(1).end == 2047L,
                "exact multiple split");

        List<UpdateDownloadPolicy.ChunkRange> rem = UpdateDownloadPolicy.planChunks(2500L, 1024);
        check(rem.size() == 3 && rem.get(2).start == 2048L && rem.get(2).end == 2499L && rem.get(2).length() == 452L,
                "remainder chunk bounds");

        check(UpdateDownloadPolicy.chooseConcurrency(20L * 1024 * 1024, 4, false) == 1, "no range -> 1 thread");
        check(UpdateDownloadPolicy.chooseConcurrency(300L * 1024, 4, true) == 1, "small file -> 1 thread");
        check(UpdateDownloadPolicy.chooseConcurrency(22L * 1024 * 1024, 99, true) == 6, "clamped max 6");
        check(UpdateDownloadPolicy.chooseConcurrency(22L * 1024 * 1024, 0, true) == 1, "clamped min 1");
        check(UpdateDownloadPolicy.chooseConcurrency(22L * 1024 * 1024, 4, true) == 4, "normal 4 threads");
    }

    private static void edgeScoringAndRankingChecks() {
        check(UpdateDownloadPolicy.scoreEdgeCandidate(20L, 1_000_000L, false) < 0.0, "failed probe scores negative");
        double fastScore = UpdateDownloadPolicy.scoreEdgeCandidate(45L, 4_000_000L, true);
        double throttledScore = UpdateDownloadPolicy.scoreEdgeCandidate(12L, 80_000L, true);
        double sameBwHighRtt = UpdateDownloadPolicy.scoreEdgeCandidate(180L, 4_000_000L, true);
        check(fastScore > throttledScore, "real bandwidth outweighs slightly lower RTT");
        check(fastScore > sameBwHighRtt, "equal bandwidth favors lower RTT");

        List<UpdateDownloadPolicy.EdgeProbeResult> ranked = UpdateDownloadPolicy.rankEdgeProbes(Arrays.asList(
                new UpdateDownloadPolicy.EdgeProbeResult("1.1.1.1", "SJC", 20L, 0L, false, -1.0),
                new UpdateDownloadPolicy.EdgeProbeResult("104.16.132.229", "HKG", 45L, 4_000_000L, true, fastScore),
                new UpdateDownloadPolicy.EdgeProbeResult("172.67.198.22", "SIN", 12L, 80_000L, true, throttledScore)
        ));
        check(ranked.size() == 2 && "104.16.132.229".equals(ranked.get(0).ip), "ranked descending omitting failed");
    }

    private static void dohParsingChecks() {
        String sampleDoh = "{\"Status\":0,\"Answer\":["
                + "{\"name\":\"cfile.lnyun.site.\",\"type\":5,\"data\":\"cname.example.com.\"},"
                + "{\"name\":\"cfile.lnyun.site.\",\"TTL\":246,\"type\":1,\"data\":\"172.67.198.22\"},"
                + "{\"name\":\"cfile.lnyun.site.\",\"TTL\":246,\"type\":1,\"data\":\"104.21.49.253\"},"
                + "{\"name\":\"cfile.lnyun.site.\",\"TTL\":300,\"type\":28,\"data\":\"2606:4700:3033::6815:31fd\"},"
                + "{\"name\":\"cfile.lnyun.site.\",\"TTL\":246,\"type\":1,\"data\":\"172.67.198.22\"}"
                + "]}";
        List<String> ips = UpdateDownloadPolicy.parseDohAnswers(sampleDoh);
        check(ips.size() == 3
                && "172.67.198.22".equals(ips.get(0))
                && "104.21.49.253".equals(ips.get(1))
                && "2606:4700:3033::6815:31fd".equals(ips.get(2)),
                "parses A and AAAA deduplicated ignoring CNAME");
        check(UpdateDownloadPolicy.parseDohAnswers("not-json").isEmpty(), "malformed json returns empty");
    }

    private static void resumeMetaAndContentRangeChecks() {
        String sha = "22cad7a64c999a17449f7f8887ff240140cf4f3cd1e6f1fa53c99348a8f0cb5b";
        String upperSha = sha.toUpperCase();
        check(UpdateDownloadPolicy.shouldReuseResumeMeta(upperSha, 22069188L, 1048576, sha, 22069188L, 1048576, 22069188L),
                "reuses valid resume meta regardless of case or expired URL");
        check(!UpdateDownloadPolicy.shouldReuseResumeMeta("deadbeef", 22069188L, 1048576, sha, 22069188L, 1048576, 22069188L),
                "rejects mismatched sha");
        check(!UpdateDownloadPolicy.shouldReuseResumeMeta(sha, 22069188L, 1048576, sha, 22069188L, 1048576, 1000L),
                "rejects mismatched .part length");

        check(UpdateDownloadPolicy.isValidContentRangeForChunk("bytes 0-1048575/22069188", 0L, 1048575L, 22069188L),
                "valid content range accepted");
        check(!UpdateDownloadPolicy.isValidContentRangeForChunk("bytes 0-1048575/999", 0L, 1048575L, 22069188L),
                "wrong total rejected");
        check(!UpdateDownloadPolicy.isValidContentRangeForChunk("bytes 1-1048575/22069188", 0L, 1048575L, 22069188L),
                "wrong start rejected");
    }

    private static void sanitizeHostChecks() {
        check("104.16.132.229".equals(UpdateDownloadPolicy.sanitizeCustomHost(" https://104.16.132.229:443/path ")),
                "strips scheme, port, path");
        check("2606:4700:3033::6815:31fd".equals(UpdateDownloadPolicy.sanitizeCustomHost("[2606:4700:3033::6815:31fd]:443")),
                "strips IPv6 brackets and port");
        check("cf.example.com".equals(UpdateDownloadPolicy.sanitizeCustomHost("CF.EXAMPLE.COM")), "lowercases hostname");
        check("".equals(UpdateDownloadPolicy.sanitizeCustomHost("bad host\nwith space")), "rejects whitespace/newline");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
