package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 厂商适配规则云端热更新纯策略：校验并规范化远程下发的 Intent 跳转链表（不依赖 Android SDK）。
 */
public final class OemCompatRulePolicy {
    public static final int MAX_RULES_PER_CHECK = 6;
    public static final int MAX_CHECKS_PER_FAMILY = 12;

    private static final Set<String> VALID_FAMILIES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("XIAOMI", "HUAWEI", "HONOR", "OPPO", "VIVO", "SAMSUNG", "MEIZU", "STOCK")));
    private static final Set<String> VALID_CHECKS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("overlay", "autostart", "popup", "battery", "oem-battery", "shortcut", "notification", "lock")));
    private static final Pattern CLASS_PATTERN =
            Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_$]+)+$");
    private static final Pattern ACTION_PATTERN =
            Pattern.compile("^(?:android\\.settings\\.[a-zA-Z0-9_.]+|android\\.provider\\.[a-zA-Z0-9_.]+|miui\\.[a-zA-Z0-9_.]+|com\\.[a-zA-Z0-9_.]+|oplus\\.[a-zA-Z0-9_.]+)$");

    public static final class IntentRule {
        public final String type; // "component" | "action"
        public final String pkg;
        public final String cls;
        public final String action;

        public IntentRule(String type, String pkg, String cls, String action) {
            this.type = type;
            this.pkg = pkg == null ? "" : pkg.trim();
            this.cls = cls == null ? "" : cls.trim();
            this.action = action == null ? "" : action.trim();
        }
    }

    public static final class ParsedRules {
        public final int version;
        public final Map<String, Map<String, List<IntentRule>>> families;

        public ParsedRules(int version, Map<String, Map<String, List<IntentRule>>> families) {
            this.version = Math.max(0, version);
            this.families = Collections.unmodifiableMap(families);
        }

        public static ParsedRules empty() {
            return new ParsedRules(0, Collections.<String, Map<String, List<IntentRule>>>emptyMap());
        }
    }

    private OemCompatRulePolicy() {}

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
        Object famObj = root.get("families");
        if (!(famObj instanceof Map)) return new ParsedRules(version, new LinkedHashMap<String, Map<String, List<IntentRule>>>());

        Map<String, Object> famMap = (Map<String, Object>) famObj;
        Map<String, Map<String, List<IntentRule>>> cleanFamilies = new LinkedHashMap<String, Map<String, List<IntentRule>>>();
        for (Map.Entry<String, Object> fe : famMap.entrySet()) {
            String fam = fe.getKey() == null ? "" : fe.getKey().trim().toUpperCase(Locale.US);
            if (!VALID_FAMILIES.contains(fam) || !(fe.getValue() instanceof Map)) continue;
            Map<String, Object> checksObj = (Map<String, Object>) fe.getValue();
            Map<String, List<IntentRule>> cleanChecks = new LinkedHashMap<String, List<IntentRule>>();
            for (Map.Entry<String, Object> ce : checksObj.entrySet()) {
                if (cleanChecks.size() >= MAX_CHECKS_PER_FAMILY) break;
                String checkId = ce.getKey() == null ? "" : ce.getKey().trim().toLowerCase(Locale.US);
                if (!VALID_CHECKS.contains(checkId) || !(ce.getValue() instanceof List)) continue;
                List<Object> arr = (List<Object>) ce.getValue();
                List<IntentRule> validRules = new ArrayList<IntentRule>();
                for (Object itemObj : arr) {
                    if (validRules.size() >= MAX_RULES_PER_CHECK) break;
                    if (!(itemObj instanceof Map)) continue;
                    IntentRule r = parseRuleItem((Map<String, Object>) itemObj);
                    if (r != null) validRules.add(r);
                }
                if (!validRules.isEmpty()) {
                    cleanChecks.put(checkId, Collections.unmodifiableList(validRules));
                }
            }
            if (!cleanChecks.isEmpty()) {
                cleanFamilies.put(fam, Collections.unmodifiableMap(cleanChecks));
            }
        }
        return new ParsedRules(version, cleanFamilies);
    }

    private static IntentRule parseRuleItem(Map<String, Object> m) {
        String action = m.get("action") instanceof String ? ((String) m.get("action")).trim() : "";
        String pkg = m.get("pkg") instanceof String ? ((String) m.get("pkg")).trim() : "";
        String cls = m.get("cls") instanceof String ? ((String) m.get("cls")).trim() : "";
        if (!pkg.isEmpty() && !cls.isEmpty()) {
            if (!ShizukuClonePolicy.isValidPackageName(pkg) || cls.length() > 200 || !CLASS_PATTERN.matcher(cls).matches()) {
                return null;
            }
            return new IntentRule("component", pkg, cls, "");
        }
        if (!action.isEmpty()) {
            if (action.length() > 160 || !ACTION_PATTERN.matcher(action).matches()) {
                return null;
            }
            if (!pkg.isEmpty() && !ShizukuClonePolicy.isValidPackageName(pkg)) {
                return null;
            }
            return new IntentRule("action", pkg, "", action);
        }
        return null;
    }

    public static String toCanonicalJson(ParsedRules rules) {
        if (rules == null) return "{\"version\":0,\"families\":{}}";
        StringBuilder sb = new StringBuilder();
        sb.append("{\"version\":").append(rules.version).append(",\"families\":{");
        boolean firstFam = true;
        for (Map.Entry<String, Map<String, List<IntentRule>>> fe : rules.families.entrySet()) {
            if (!firstFam) sb.append(',');
            firstFam = false;
            sb.append(CloneSandboxMcpPolicy.quote(fe.getKey())).append(":{");
            boolean firstChk = true;
            for (Map.Entry<String, List<IntentRule>> ce : fe.getValue().entrySet()) {
                if (!firstChk) sb.append(',');
                firstChk = false;
                sb.append(CloneSandboxMcpPolicy.quote(ce.getKey())).append(":[");
                List<IntentRule> list = ce.getValue();
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) sb.append(',');
                    IntentRule r = list.get(i);
                    sb.append("{\"type\":").append(CloneSandboxMcpPolicy.quote(r.type));
                    if (!r.pkg.isEmpty()) sb.append(",\"pkg\":").append(CloneSandboxMcpPolicy.quote(r.pkg));
                    if (!r.cls.isEmpty()) sb.append(",\"cls\":").append(CloneSandboxMcpPolicy.quote(r.cls));
                    if (!r.action.isEmpty()) sb.append(",\"action\":").append(CloneSandboxMcpPolicy.quote(r.action));
                    sb.append('}');
                }
                sb.append(']');
            }
            sb.append('}');
        }
        sb.append("}}");
        return sb.toString();
    }
}
