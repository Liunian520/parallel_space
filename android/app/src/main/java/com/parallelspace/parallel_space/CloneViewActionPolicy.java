package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 容器内 UI 自动化定位与动作宏校验规则（不依赖 Android SDK）。
 */
public final class CloneViewActionPolicy {
    public static final int MAX_TEXT_LEN = 80;
    public static final int MAX_MACRO_STEPS = 12;
    public static final int MAX_DELAY_MS = 15000;

    public static final Set<String> ALLOWED_ACTIONS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "wait",
                    "fill_vault",
                    "fill_otp",
                    "click_text",
                    "click_id",
                    "type_text",
                    "back")));

    public static final class UiNode {
        public final int index;
        public final String className;
        public final String text;
        public final String contentDesc;
        public final String hint;
        public final String viewId;
        public final boolean clickable;
        public final boolean editable;
        public final boolean checkable;
        public final boolean checked;
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;

        public UiNode(
                int index,
                String className,
                String text,
                String contentDesc,
                String hint,
                String viewId,
                boolean clickable,
                boolean editable,
                int left,
                int top,
                int right,
                int bottom) {
            this(
                    index,
                    className,
                    text,
                    contentDesc,
                    hint,
                    viewId,
                    clickable,
                    editable,
                    false,
                    false,
                    left,
                    top,
                    right,
                    bottom);
        }

        public UiNode(
                int index,
                String className,
                String text,
                String contentDesc,
                String hint,
                String viewId,
                boolean clickable,
                boolean editable,
                boolean checkable,
                boolean checked,
                int left,
                int top,
                int right,
                int bottom) {
            this.index = index;
            this.className = className == null ? "" : className;
            this.text = text == null ? "" : text;
            this.contentDesc = contentDesc == null ? "" : contentDesc;
            this.hint = hint == null ? "" : hint;
            this.viewId = viewId == null ? "" : viewId;
            this.clickable = clickable;
            this.editable = editable;
            this.checkable = checkable;
            this.checked = checked;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }
    }

    public static final class MacroStep {
        public final String action;
        public final String target;
        public final String value;
        public final int delayMs;

        public MacroStep(String action, String target, String value, int delayMs) {
            this.action = action == null ? "" : action.trim().toLowerCase(Locale.US);
            this.target = target == null ? "" : target.trim();
            this.value = value == null ? "" : value;
            this.delayMs = Math.max(0, Math.min(MAX_DELAY_MS, delayMs));
        }
    }

    private CloneViewActionPolicy() {}

    public static String truncate(String raw, int maxLen) {
        if (raw == null || maxLen <= 0) return "";
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            sb.append(c < ' ' ? ' ' : c);
        }
        String clean = sb.toString().trim();
        if (clean.length() <= maxLen) return clean;
        return clean.substring(0, maxLen);
    }

    public static int findBestClickTarget(List<UiNode> nodes, String queryText, String queryId) {
        if (nodes == null || nodes.isEmpty()) return -1;
        String qId = queryId == null ? "" : queryId.trim();
        String qText = queryText == null ? "" : queryText.trim().toLowerCase(Locale.US);

        if (!qId.isEmpty() && !qText.isEmpty()) {
            int bothClickable = -1;
            int bothAny = -1;
            for (UiNode n : nodes) {
                if (n == null || n.viewId.isEmpty()) continue;
                boolean idOk = n.viewId.equals(qId) || (!qId.contains(":") && n.viewId.endsWith(":id/" + qId));
                if (!idOk) continue;
                String t = n.text.trim().toLowerCase(Locale.US);
                String d = n.contentDesc.trim().toLowerCase(Locale.US);
                String h = n.hint.trim().toLowerCase(Locale.US);
                boolean textOk = t.equals(qText) || d.equals(qText)
                        || t.contains(qText) || d.contains(qText) || h.contains(qText);
                if (!textOk) continue;
                if (n.clickable && bothClickable < 0) bothClickable = n.index;
                if (bothAny < 0) bothAny = n.index;
            }
            if (bothClickable >= 0) return bothClickable;
            if (bothAny >= 0) return bothAny;
        }

        if (!qId.isEmpty()) {
            int exactClickable = -1;
            int exactAny = -1;
            int suffixMatch = -1;
            for (UiNode n : nodes) {
                if (n == null || n.viewId.isEmpty()) continue;
                if (n.viewId.equals(qId)) {
                    if (n.clickable && exactClickable < 0) exactClickable = n.index;
                    if (exactAny < 0) exactAny = n.index;
                } else if (!qId.contains(":") && n.viewId.endsWith(":id/" + qId) && suffixMatch < 0) {
                    suffixMatch = n.index;
                }
            }
            if (exactClickable >= 0) return exactClickable;
            if (exactAny >= 0) return exactAny;
            if (suffixMatch >= 0) return suffixMatch;
        }

        if (qText.isEmpty()) return -1;

        int exactClickable = -1;
        int exactAny = -1;
        int containsClickable = -1;
        int containsAny = -1;

        for (UiNode n : nodes) {
            if (n == null) continue;
            String t = n.text.trim().toLowerCase(Locale.US);
            String d = n.contentDesc.trim().toLowerCase(Locale.US);
            String h = n.hint.trim().toLowerCase(Locale.US);

            boolean exact = t.equals(qText) || d.equals(qText);
            if (exact) {
                if (n.clickable && exactClickable < 0) exactClickable = n.index;
                if (exactAny < 0) exactAny = n.index;
            }
            boolean contains = t.contains(qText) || d.contains(qText) || (!exact && h.contains(qText));
            if (contains) {
                if (n.clickable && containsClickable < 0) containsClickable = n.index;
                if (containsAny < 0) containsAny = n.index;
            }
        }
        if (exactClickable >= 0) return exactClickable;
        if (exactAny >= 0) return exactAny;
        if (containsClickable >= 0) return containsClickable;
        return containsAny;
    }

    public static List<MacroStep> validateMacroSteps(List<MacroStep> steps) {
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("宏步骤不能为空");
        }
        if (steps.size() > MAX_MACRO_STEPS) {
            throw new IllegalArgumentException("单条宏最多支持 " + MAX_MACRO_STEPS + " 步");
        }
        List<MacroStep> out = new ArrayList<MacroStep>(steps.size());
        for (MacroStep s : steps) {
            if (s == null || !ALLOWED_ACTIONS.contains(s.action)) {
                throw new IllegalArgumentException("不支持的宏动作");
            }
            out.add(new MacroStep(s.action, s.target, s.value, s.delayMs));
        }
        return Collections.unmodifiableList(out);
    }
}
