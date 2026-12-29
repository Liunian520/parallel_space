package com.parallelspace.parallel_space;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 云端按应用（packageName）分发的兼容规则纯策略（不依赖 Android SDK）。
 */
public final class AppCompatRulePolicy {
    public static final int MAX_APPS = 256;
    private static final int MAX_NOTE_LEN = 120;

    public static final class AppRule {
        public final boolean compatMode;
        public final boolean universalBinderGuard;
        public final boolean skipWindowInsets;
        public final boolean recommendShizuku;
        public final String note;

        public AppRule(
                boolean compatMode,
                boolean universalBinderGuard,
                boolean skipWindowInsets,
                boolean recommendShizuku,
                String note) {
            this.compatMode = compatMode;
            this.universalBinderGuard = universalBinderGuard;
            this.skipWindowInsets = skipWindowInsets;
            this.recommendShizuku = recommendShizuku;
            this.note = sanitizeNote(note);
        }
    }

    public static final class ParsedRules {
        public final int version;
        public final Map<String, AppRule> apps;

        public ParsedRules(int version, Map<String, AppRule> apps) {
            this.version = Math.max(0, version);
            this.apps = Collections.unmodifiableMap(apps);
        }

        public static ParsedRules empty() {
            return new ParsedRules(0, Collections.<String, AppRule>emptyMap());
        }
    }

    private AppCompatRulePolicy() {}

    private static String sanitizeNote(String raw) {
        if (raw == null) return "";
        String t = raw.trim().replace('\r', ' ').replace('\n', ' ');
        return t.length() > MAX_NOTE_LEN ? t.substring(0, MAX_NOTE_LEN) : t;
    }

    @SuppressWarnings("unchecked")
    public static ParsedRules parseRulesJson(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) return ParsedRules.empty();
        Object parsed;
        try {
            parsed = CloneSandboxMcpPolicy.parseJson(rawJson.trim());
        } catch (Throwable ignored) {
            return ParsedRules.empty();
        }
        if (!(parsed instanceof Map)) return ParsedRules.empty();
        Map<String, Object> root = (Map<String, Object>) parsed;
        int version = root.get("version") instanceof Number ? ((Number) root.get("version")).intValue() : 1;
        if (version <= 0) version = 1;

        Object appsObj = root.get("apps");
        Map<String, AppRule> cleanApps = new LinkedHashMap<String, AppRule>();
        if (appsObj instanceof Map) {
            Map<String, Object> appsMap = (Map<String, Object>) appsObj;
            for (Map.Entry<String, Object> e : appsMap.entrySet()) {
                if (cleanApps.size() >= MAX_APPS) break;
                String pkg = e.getKey() == null ? "" : e.getKey().trim();
                if (!CloneDataPolicy.isSafePackageName(pkg)) continue;
                if (!(e.getValue() instanceof Map)) continue;
                Map<String, Object> item = (Map<String, Object>) e.getValue();
                boolean compat = item.get("compatMode") == Boolean.TRUE;
                boolean ubg = item.get("universalBinderGuard") != Boolean.FALSE;
                boolean skipInsets = item.get("skipWindowInsets") == Boolean.TRUE;
                boolean recShizuku = item.get("recommendShizuku") == Boolean.TRUE;
                String note = item.get("note") instanceof String ? (String) item.get("note") : "";
                cleanApps.put(pkg, new AppRule(compat, ubg, skipInsets, recShizuku, note));
            }
        }
        return new ParsedRules(version, cleanApps);
    }

    public static String toCanonicalJson(ParsedRules rules) {
        if (rules == null) return "{\"version\":0,\"apps\":{}}";
        StringBuilder sb = new StringBuilder();
        sb.append("{\"version\":").append(rules.version).append(",\"apps\":{");
        boolean first = true;
        for (Map.Entry<String, AppRule> e : rules.apps.entrySet()) {
            AppRule r = e.getValue();
            if (e.getKey() == null || e.getKey().isEmpty() || r == null) continue;
            if (!first) sb.append(',');
            first = false;
            sb.append(CloneSandboxMcpPolicy.quote(e.getKey())).append(":{")
                    .append("\"compatMode\":").append(r.compatMode ? "true" : "false")
                    .append(",\"universalBinderGuard\":").append(r.universalBinderGuard ? "true" : "false")
                    .append(",\"skipWindowInsets\":").append(r.skipWindowInsets ? "true" : "false")
                    .append(",\"recommendShizuku\":").append(r.recommendShizuku ? "true" : "false")
                    .append(",\"note\":").append(CloneSandboxMcpPolicy.quote(r.note))
                    .append('}');
        }
        sb.append("}}");
        return sb.toString();
    }
}
