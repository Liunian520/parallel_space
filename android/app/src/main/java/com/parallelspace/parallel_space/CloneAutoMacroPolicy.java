package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 分身默认开启自动宏（跳过开屏、弹窗清理、完整登录链路、自定义点击、单分身排除）纯策略（不依赖 Android SDK）。
 */
public final class CloneAutoMacroPolicy {
    public static final int MAX_CUSTOM_TEXT_LEN = 120;
    public static final int MAX_TERM_LEN = 20;
    public static final int MAX_CUSTOM_TERMS = 12;
    public static final int MAX_BUTTON_LABEL_LEN = 12;
    public static final int MAX_EXCLUDED_CLONES = 64;

    private static final Pattern SPLASH_SKIP_PATTERN = Pattern.compile(
            "^(?:(?:"
                    + "(?:\\(?\\d{1,2}\\s*(?:s|sec|秒)?\\)?\\s*[|｜·/]?\\s*)?"
                    + "(?:点击)?"
                    + "(?:跳过(?:此?广告|开屏)?|skip(?:\\s*ads?)?)"
                    + "(?:\\s*[|｜·/]?\\s*\\(?\\d{1,2}\\s*(?:s|sec|秒)?\\)?)?"
                    + ")|(?:"
                    + "广告\\s*[|｜·/]\\s*跳过(?:广告)?"
                    + ")|(?:"
                    + "跳过(?:广告)?\\s*[|｜·/]\\s*广告"
                    + "))\\s*[>›]?$",
            Pattern.CASE_INSENSITIVE);

    private static final List<String> SPLASH_SKIP_VIEW_IDS = Collections.unmodifiableList(Arrays.asList(
            "splash_skip", "tt_splash_skip", "skip_splash",
            "iv_skip", "btn_skip", "tv_skip", "skip_btn", "ad_skip"));

    private static final Set<String> LOGIN_EXACT_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "登录",
                    "立即登录",
                    "一键登录",
                    "确认登录",
                    "安全登录",
                    "账号登录",
                    "密码登录",
                    "登陆",
                    "login",
                    "signin",
                    "logon")));

    private static final List<String> LOGIN_REJECT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "注册", "忘记", "找回", "切换", "其他", "协议", "隐私", "客服", "帮助", "验证码",
            "register", "signup", "sign up", "forgot", "switch"));

    private static final List<String> UPDATE_CONTEXT_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "更新", "新版本", "升级", "发现版本", "update", "new version", "upgrade"));
    private static final Set<String> UPDATE_UNCONDITIONAL_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "暂不更新", "忽略此版本", "暂不升级", "不更新", "跳过更新", "skipthisversion")));
    private static final Set<String> UPDATE_CONTEXT_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "以后再说", "下次再说", "稍后再说", "下次提醒", "忽略", "later", "notnow", "remindmelater", "ignore")));
    private static final List<String> UPDATE_REJECT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "立即", "马上", "现在", "下载", "安装", "确定", "去更新", "升级到", "updatenow", "install", "download"));

    private static final List<String> TEEN_CONTEXT_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "青少年模式", "未成年人模式", "未成年模式", "儿童模式", "teen mode", "youth mode"));
    private static final Set<String> TEEN_DISMISS_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "我知道了", "知道了", "暂不开启", "稍后再说", "以后再说", "下次再说", "关闭", "好的", "gotit", "iknow", "dismiss")));
    private static final List<String> TEEN_REJECT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "进入", "立即开启", "去开启", "开启青少年", "去设置", "设置", "了解详情", "查看", "enable", "open"));

    private static final List<String> REVIEW_CONTEXT_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "好评", "评分", "打分", "五星", "评价我们", "开启通知", "通知权限", "消息通知", "推送通知", "打开通知",
            "rate us", "enable notifications", "turn on notifications"));
    private static final Set<String> REVIEW_DISMISS_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "残忍拒绝", "暂不开启", "不再提示", "以后再说", "下次再说", "暂不评价", "下次吧", "不用了",
                    "取消", "拒绝", "暂不", "nothanks", "notnow", "later", "cancel", "decline")));
    private static final List<String> REVIEW_REJECT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "去好评", "立即", "去开启", "开启通知", "去设置", "允许", "同意", "给好评", "rate", "allow", "enable"));

    private static final List<String> LOGIN_CONTEXT_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "登录", "登陆", "一键登录", "验证码登录", "手机号登录", "sign in", "log in"));
    private static final Set<String> PWD_SWITCH_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "密码登录", "账号密码登录", "帐号密码登录", "使用密码登录", "账号登录", "帐号登录",
                    "其他方式登录", "其他登录方式", "密码登陆", "passwordlogin", "loginwithpassword")));
    private static final List<String> PWD_SWITCH_REJECT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "注册", "忘记", "找回", "验证码", "短信", "扫码", "微信", "qq", "本机", "一键"));

    private static final List<String> AGREEMENT_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "协议", "隐私", "privacy", "terms", "policy"));
    private static final List<String> CONSENT_CONTEXT_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "协议", "隐私", "条款", "privacy", "terms"));
    private static final Set<String> CONSENT_CONFIRM_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "同意并登录", "同意并继续", "同意并使用", "已阅读并同意", "同意", "agree", "agreeandcontinue")));
    private static final List<String> CONSENT_REJECT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "不同意", "拒绝", "取消", "退出", "查看", "详情", "disagree", "decline", "cancel"));

    private static final List<String> SMS_OR_EMAIL_OTP_REJECT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "短信验证码", "手机验证码", "发送验证码", "获取验证码", "重新发送", "邮箱验证码", "sms", "text message"));
    private static final List<String> TOTP_SIGNAL_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "二步", "两步", "双重", "动态码", "动态口令", "身份验证器", "验证器", "安全码",
            "totp", "2fa", "otp", "authenticator", "two-factor", "verification code"));
    private static final Set<String> OTP_SUBMIT_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "验证", "确认", "提交", "下一步", "继续", "完成", "登录",
                    "verify", "confirm", "submit", "continue", "next", "done")));
    private static final List<String> OTP_SUBMIT_REJECT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "取消", "返回", "重发", "重新", "获取", "发送", "cancel", "back", "resend"));

    public static final class Config {
        public final boolean autoSkipSplash;
        public final boolean autoLogin;
        public final boolean autoClickCustom;
        public final String customClickText;
        public final boolean autoDismissUpdate;
        public final boolean autoDismissTeenMode;
        public final boolean autoDismissReview;
        public final boolean autoAgreeLogin;
        public final boolean autoSwitchPasswordLogin;
        public final boolean autoFillTotp;
        public final boolean customClickOncePerDay;
        public final List<String> excludedCloneUids;
        public final boolean autoSkipHongguoAds;
        public final long updatedAtMs;
        public final HostAutoMacroPolicy.HostConfig hostConfig;

        public Config(
                boolean autoSkipSplash,
                boolean autoLogin,
                boolean autoClickCustom,
                String customClickText,
                long updatedAtMs) {
            this(
                    autoSkipSplash,
                    autoLogin,
                    autoClickCustom,
                    customClickText,
                    true,
                    true,
                    false,
                    true,
                    true,
                    true,
                    false,
                    Collections.<String>emptyList(),
                    true,
                    updatedAtMs,
                    HostAutoMacroPolicy.HostConfig.defaults());
        }

        public Config(
                boolean autoSkipSplash,
                boolean autoLogin,
                boolean autoClickCustom,
                String customClickText,
                boolean autoDismissUpdate,
                boolean autoDismissTeenMode,
                boolean autoDismissReview,
                boolean autoAgreeLogin,
                boolean autoSwitchPasswordLogin,
                boolean autoFillTotp,
                boolean customClickOncePerDay,
                List<String> excludedCloneUids,
                long updatedAtMs) {
            this(
                    autoSkipSplash,
                    autoLogin,
                    autoClickCustom,
                    customClickText,
                    autoDismissUpdate,
                    autoDismissTeenMode,
                    autoDismissReview,
                    autoAgreeLogin,
                    autoSwitchPasswordLogin,
                    autoFillTotp,
                    customClickOncePerDay,
                    excludedCloneUids,
                    true,
                    updatedAtMs,
                    HostAutoMacroPolicy.HostConfig.defaults());
        }

        public Config(
                boolean autoSkipSplash,
                boolean autoLogin,
                boolean autoClickCustom,
                String customClickText,
                boolean autoDismissUpdate,
                boolean autoDismissTeenMode,
                boolean autoDismissReview,
                boolean autoAgreeLogin,
                boolean autoSwitchPasswordLogin,
                boolean autoFillTotp,
                boolean customClickOncePerDay,
                List<String> excludedCloneUids,
                boolean autoSkipHongguoAds,
                long updatedAtMs) {
            this(
                    autoSkipSplash,
                    autoLogin,
                    autoClickCustom,
                    customClickText,
                    autoDismissUpdate,
                    autoDismissTeenMode,
                    autoDismissReview,
                    autoAgreeLogin,
                    autoSwitchPasswordLogin,
                    autoFillTotp,
                    customClickOncePerDay,
                    excludedCloneUids,
                    autoSkipHongguoAds,
                    updatedAtMs,
                    HostAutoMacroPolicy.HostConfig.defaults());
        }

        public Config(
                boolean autoSkipSplash,
                boolean autoLogin,
                boolean autoClickCustom,
                String customClickText,
                boolean autoDismissUpdate,
                boolean autoDismissTeenMode,
                boolean autoDismissReview,
                boolean autoAgreeLogin,
                boolean autoSwitchPasswordLogin,
                boolean autoFillTotp,
                boolean customClickOncePerDay,
                List<String> excludedCloneUids,
                boolean autoSkipHongguoAds,
                long updatedAtMs,
                HostAutoMacroPolicy.HostConfig hostConfig) {
            this.autoSkipSplash = autoSkipSplash;
            this.autoLogin = autoLogin;
            this.autoClickCustom = autoClickCustom;
            this.customClickText = normalizeCustomClickText(customClickText);
            this.autoDismissUpdate = autoDismissUpdate;
            this.autoDismissTeenMode = autoDismissTeenMode;
            this.autoDismissReview = autoDismissReview;
            this.autoAgreeLogin = autoAgreeLogin;
            this.autoSwitchPasswordLogin = autoSwitchPasswordLogin;
            this.autoFillTotp = autoFillTotp;
            this.customClickOncePerDay = customClickOncePerDay;
            this.excludedCloneUids = normalizeExcludedCloneUids(excludedCloneUids);
            this.autoSkipHongguoAds = autoSkipHongguoAds;
            this.updatedAtMs = Math.max(0L, updatedAtMs);
            this.hostConfig = hostConfig == null
                    ? HostAutoMacroPolicy.HostConfig.defaults()
                    : hostConfig;
        }

        public static Config defaults() {
            return new Config(
                    true,
                    true,
                    false,
                    "",
                    true,
                    true,
                    false,
                    true,
                    true,
                    true,
                    false,
                    Collections.<String>emptyList(),
                    true,
                    0L,
                    HostAutoMacroPolicy.HostConfig.defaults());
        }

        public boolean isAnyEnabled() {
            return autoSkipSplash
                    || autoLogin
                    || autoDismissUpdate
                    || autoDismissTeenMode
                    || autoDismissReview
                    || autoSkipHongguoAds
                    || (autoClickCustom && !parseCustomTerms(customClickText).isEmpty());
        }
    }

    public static final class VaultCandidate {
        public final String id;
        public final String pkg;
        public final String cloneUid;
        public final String username;
        public final String password;
        public final String totp;

        public VaultCandidate(String id, String pkg, String cloneUid, String username, String password) {
            this(id, pkg, cloneUid, username, password, "");
        }

        public VaultCandidate(String id, String pkg, String cloneUid, String username, String password, String totp) {
            this.id = id == null ? "" : id.trim();
            this.pkg = pkg == null ? "" : pkg.trim();
            this.cloneUid = cloneUid == null ? "" : cloneUid.trim();
            this.username = username == null ? "" : username;
            this.password = password == null ? "" : password;
            this.totp = totp == null ? "" : totp.trim();
        }
    }

    private CloneAutoMacroPolicy() {}

    public static String normalizeCustomClickText(String raw) {
        if (raw == null) return "";
        String clean = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (clean.length() > MAX_CUSTOM_TEXT_LEN) {
            clean = clean.substring(0, MAX_CUSTOM_TEXT_LEN).trim();
        }
        return clean;
    }

    public static List<String> parseCustomTerms(String raw) {
        String norm = normalizeCustomClickText(raw);
        if (norm.isEmpty()) return Collections.emptyList();
        String[] parts = norm.split("[,，、;；\\s\\r\\n\\t]+");
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        for (String part : parts) {
            String t = part == null ? "" : part.trim();
            if (t.isEmpty() || t.length() > MAX_TERM_LEN) continue;
            out.add(t);
            if (out.size() >= MAX_CUSTOM_TERMS) break;
        }
        return Collections.unmodifiableList(new ArrayList<String>(out));
    }

    public static List<String> normalizeExcludedCloneUids(List<String> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        for (String item : raw) {
            if (item == null) continue;
            String clean = item.replace('\r', ' ').replace('\n', ' ').trim();
            if (clean.isEmpty() || clean.length() > 220) continue;
            out.add(clean);
            if (out.size() >= MAX_EXCLUDED_CLONES) break;
        }
        return out.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(out));
    }

    public static String targetCloneUid(String pkg, int userId) {
        String p = pkg == null ? "" : pkg.trim();
        if (p.isEmpty()) return "";
        return userId <= 0 ? "w:" + p : "w:" + p + "#" + userId;
    }

    public static boolean isCloneExcluded(Config cfg, String pkg, int userId) {
        if (cfg == null || cfg.excludedCloneUids.isEmpty()) return false;
        String uid = targetCloneUid(pkg, userId);
        return !uid.isEmpty() && cfg.excludedCloneUids.contains(uid);
    }

    public static VaultCandidate pickVaultEntry(String pkg, int userId, List<VaultCandidate> entries) {
        String p = pkg == null ? "" : pkg.trim();
        if (p.isEmpty() || entries == null || entries.isEmpty()) return null;
        String targetUid = targetCloneUid(p, userId);
        VaultCandidate unbound = null;
        for (VaultCandidate c : entries) {
            if (c == null || !p.equals(c.pkg)) continue;
            boolean hasUser = c.username != null && !c.username.trim().isEmpty();
            boolean hasPass = c.password != null && !c.password.isEmpty();
            boolean hasTotp = c.totp != null && !c.totp.trim().isEmpty();
            if (!hasUser && !hasPass && !hasTotp) continue;
            if (targetUid.equals(c.cloneUid)) {
                return c;
            }
            if (unbound == null && (c.cloneUid.isEmpty() || (userId <= 0 && ("w:" + p).equals(c.cloneUid)))) {
                unbound = c;
            }
        }
        return unbound;
    }

    private static String primaryLabel(CloneViewActionPolicy.UiNode n) {
        if (n == null) return "";
        String t = n.text == null ? "" : n.text.trim();
        if (!t.isEmpty()) return t;
        return n.contentDesc == null ? "" : n.contentDesc.trim();
    }

    private static String compactLower(String raw) {
        return raw.toLowerCase(Locale.US).replaceAll("[\\s\\-_·•.！!>|｜›»]+", "");
    }

    private static String nodeTextLower(CloneViewActionPolicy.UiNode n) {
        if (n == null) return "";
        return (n.text + " " + n.contentDesc + " " + n.hint).toLowerCase(Locale.US);
    }

    private static String nodeMetaLower(CloneViewActionPolicy.UiNode n) {
        if (n == null) return "";
        return (n.text + " " + n.contentDesc + " " + n.hint + " " + n.viewId).toLowerCase(Locale.US);
    }

    private static boolean containsAnyToken(String lower, List<String> tokens) {
        if (lower == null || lower.isEmpty() || tokens == null || tokens.isEmpty()) return false;
        for (String t : tokens) {
            if (t != null && !t.isEmpty() && lower.contains(t)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAnyContext(List<CloneViewActionPolicy.UiNode> nodes, List<String> keywords) {
        if (nodes == null || nodes.isEmpty() || keywords == null || keywords.isEmpty()) return false;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null) continue;
            if (containsAnyToken(nodeTextLower(n), keywords)) return true;
        }
        return false;
    }

    private static CloneViewActionPolicy.UiNode matchExactButton(
            List<CloneViewActionPolicy.UiNode> nodes,
            List<String> contextKeywords,
            Set<String> contextRequiredLabels,
            Set<String> unconditionalLabels,
            List<String> rejectTokens) {
        if (nodes == null || nodes.isEmpty()) return null;
        boolean hasCtx = hasAnyContext(nodes, contextKeywords);
        if (!hasCtx && (unconditionalLabels == null || unconditionalLabels.isEmpty())) {
            return null;
        }
        CloneViewActionPolicy.UiNode best = null;
        int bestScore = Integer.MIN_VALUE;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || n.editable) continue;
            String label = primaryLabel(n);
            if (label.isEmpty() || label.length() > MAX_BUTTON_LABEL_LEN) continue;
            String lower = label.toLowerCase(Locale.US);
            if (containsAnyToken(lower, rejectTokens)) continue;
            String compact = compactLower(label);
            boolean hitUncond = unconditionalLabels != null && unconditionalLabels.contains(compact);
            boolean hitCtx = hasCtx && contextRequiredLabels != null && contextRequiredLabels.contains(compact);
            if (!hitUncond && !hitCtx) continue;
            int score = (n.clickable ? 1000 : 0) + (hitUncond ? 300 : 100) + (20 - label.length());
            if (score > bestScore) {
                bestScore = score;
                best = n;
            }
        }
        return best;
    }

    public static CloneViewActionPolicy.UiNode findSplashSkipTarget(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return null;
        CloneViewActionPolicy.UiNode best = null;
        int bestScore = Integer.MIN_VALUE;
        Boolean countdownActive = null;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || n.editable) continue;
            String matchedLabel = null;
            String t = n.text == null ? "" : n.text.trim();
            String d = n.contentDesc == null ? "" : n.contentDesc.trim();
            if (!t.isEmpty() && t.length() <= 14 && SPLASH_SKIP_PATTERN.matcher(t).matches()) {
                matchedLabel = t;
            }
            if (!d.isEmpty() && d.length() <= 14 && SPLASH_SKIP_PATTERN.matcher(d).matches()) {
                if (matchedLabel == null
                        || "跳过".equals(d)
                        || "skip".equalsIgnoreCase(d)
                        || (d.length() < matchedLabel.length()
                        && !"跳过".equals(matchedLabel)
                        && !"skip".equalsIgnoreCase(matchedLabel))) {
                    matchedLabel = d;
                }
            }
            boolean idMatch = false;
            if (matchedLabel == null && n.clickable) {
                String idLower = n.viewId == null ? "" : n.viewId.trim().toLowerCase(Locale.US);
                if (!idLower.isEmpty()
                        && !idLower.contains("reward")
                        && containsAnyToken(idLower, SPLASH_SKIP_VIEW_IDS)
                        && !containsAnyToken(nodeMetaLower(n), AD_CLOSE_REJECT_TOKENS)) {
                    if (countdownActive == null) {
                        countdownActive = hasActiveAdCountdown(nodes);
                    }
                    if (!countdownActive) {
                        idMatch = true;
                    }
                }
            }
            if (matchedLabel == null && !idMatch) continue;
            int score = (n.clickable ? 1000 : 0)
                    + (matchedLabel != null ? 500 + (20 - matchedLabel.length()) : 100);
            if ("跳过".equals(matchedLabel) || "skip".equalsIgnoreCase(matchedLabel)) {
                score += 200;
            }
            if (score > bestScore) {
                bestScore = score;
                best = n;
            }
        }
        return best;
    }

    public static CloneViewActionPolicy.UiNode findUpdateDismissTarget(List<CloneViewActionPolicy.UiNode> nodes) {
        return matchExactButton(
                nodes,
                UPDATE_CONTEXT_KEYWORDS,
                UPDATE_CONTEXT_LABELS,
                UPDATE_UNCONDITIONAL_LABELS,
                UPDATE_REJECT_TOKENS);
    }

    public static CloneViewActionPolicy.UiNode findTeenModeDismissTarget(List<CloneViewActionPolicy.UiNode> nodes) {
        return matchExactButton(
                nodes,
                TEEN_CONTEXT_KEYWORDS,
                TEEN_DISMISS_LABELS,
                null,
                TEEN_REJECT_TOKENS);
    }

    public static CloneViewActionPolicy.UiNode findReviewOrNotifyDismissTarget(List<CloneViewActionPolicy.UiNode> nodes) {
        return matchExactButton(
                nodes,
                REVIEW_CONTEXT_KEYWORDS,
                REVIEW_DISMISS_LABELS,
                null,
                REVIEW_REJECT_TOKENS);
    }

    public static boolean hasPasswordInputField(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return false;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || !n.editable) continue;
            String meta = nodeMetaLower(n);
            if (meta.contains("密码") || meta.contains("password") || meta.contains("pwd") || meta.contains("pass")) {
                return true;
            }
        }
        return false;
    }

    public static CloneViewActionPolicy.UiNode findPasswordLoginSwitchTarget(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty() || hasPasswordInputField(nodes)) return null;
        return matchExactButton(
                nodes,
                LOGIN_CONTEXT_KEYWORDS,
                PWD_SWITCH_LABELS,
                null,
                PWD_SWITCH_REJECT_TOKENS);
    }

    public static CloneViewActionPolicy.UiNode findLoginAgreementCheckbox(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return null;
        List<CloneViewActionPolicy.UiNode> agreementNodes = new ArrayList<CloneViewActionPolicy.UiNode>();
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null) continue;
            if (containsAnyToken(nodeTextLower(n), AGREEMENT_KEYWORDS)) {
                agreementNodes.add(n);
            }
        }
        if (agreementNodes.isEmpty()) return null;

        CloneViewActionPolicy.UiNode bestCheckable = null;
        int bestCheckableScore = Integer.MIN_VALUE;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || n.editable || !n.checkable || n.checked) continue;
            String meta = nodeMetaLower(n);
            if (meta.contains("记住") || meta.contains("remember") || meta.contains("保存密码")) continue;
            boolean ownSignal = containsAnyToken(meta, AGREEMENT_KEYWORDS)
                    || meta.contains("同意")
                    || meta.contains("agree")
                    || meta.contains("protocol");
            int nearDist = minDistanceToAgreement(n, agreementNodes);
            boolean near = nearDist >= 0;
            if (!ownSignal && !near) continue;
            int score = (ownSignal ? 500 : 0) + (near ? 300 - Math.min(90, nearDist) : 0) + (n.clickable ? 200 : 0);
            if (score > bestCheckableScore) {
                bestCheckableScore = score;
                bestCheckable = n;
            }
        }
        if (bestCheckable != null) return bestCheckable;

        CloneViewActionPolicy.UiNode bestFallback = null;
        int bestFallbackScore = Integer.MIN_VALUE;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || n.editable || n.checkable || !n.clickable) continue;
            String idAndDesc = (n.viewId + " " + n.contentDesc).toLowerCase(Locale.US);
            if (idAndDesc.trim().isEmpty()) continue;
            boolean hasCbHint = idAndDesc.contains("agree")
                    || idAndDesc.contains("protocol")
                    || idAndDesc.contains("privacy_check")
                    || idAndDesc.contains("cb_agree")
                    || idAndDesc.contains("checkbox")
                    || idAndDesc.contains("check_box");
            if (!hasCbHint) continue;
            boolean looksChecked = (idAndDesc.contains("checked") && !idAndDesc.contains("unchecked"))
                    || (idAndDesc.contains("selected") && !idAndDesc.contains("unselected"))
                    || idAndDesc.contains("已勾选")
                    || idAndDesc.contains("已选中");
            if (looksChecked) continue;
            String meta = nodeMetaLower(n);
            boolean ownSignal = containsAnyToken(meta, AGREEMENT_KEYWORDS)
                    || idAndDesc.contains("agree")
                    || idAndDesc.contains("protocol");
            int nearDist = minDistanceToAgreement(n, agreementNodes);
            boolean near = nearDist >= 0;
            if (!ownSignal && !near) continue;
            int score = (ownSignal ? 400 : 0) + (near ? 300 - Math.min(90, nearDist) : 0);
            if (score > bestFallbackScore) {
                bestFallbackScore = score;
                bestFallback = n;
            }
        }
        return bestFallback;
    }

    private static int minDistanceToAgreement(
            CloneViewActionPolicy.UiNode candidate,
            List<CloneViewActionPolicy.UiNode> agreementNodes) {
        if (candidate.right <= candidate.left || candidate.bottom <= candidate.top) return -1;
        int cy = (candidate.top + candidate.bottom) / 2;
        int bestDy = -1;
        for (CloneViewActionPolicy.UiNode ag : agreementNodes) {
            if (ag.right <= ag.left || ag.bottom <= ag.top) continue;
            int agCy = (ag.top + ag.bottom) / 2;
            int dy = Math.abs(cy - agCy);
            if (dy > 90) continue;
            int hGap = 0;
            if (candidate.right < ag.left) hGap = ag.left - candidate.right;
            else if (ag.right < candidate.left) hGap = candidate.left - ag.right;
            if (hGap > 260) continue;
            if (bestDy < 0 || dy < bestDy) {
                bestDy = dy;
            }
        }
        return bestDy;
    }

    public static CloneViewActionPolicy.UiNode findLoginConsentConfirmTarget(List<CloneViewActionPolicy.UiNode> nodes) {
        return matchExactButton(
                nodes,
                CONSENT_CONTEXT_KEYWORDS,
                CONSENT_CONFIRM_LABELS,
                null,
                CONSENT_REJECT_TOKENS);
    }

    public static boolean hasTotpPromptSignal(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return false;
        boolean hasEditable = false;
        boolean hasTotpSignal = false;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null) continue;
            String meta = nodeMetaLower(n);
            if (containsAnyToken(meta, SMS_OR_EMAIL_OTP_REJECT_TOKENS)) {
                return false;
            }
            if (n.editable) {
                hasEditable = true;
            }
            if (!hasTotpSignal && containsAnyToken(meta, TOTP_SIGNAL_KEYWORDS)) {
                hasTotpSignal = true;
            }
        }
        return hasEditable && hasTotpSignal;
    }

    public static CloneViewActionPolicy.UiNode findOtpSubmitTarget(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return null;
        CloneViewActionPolicy.UiNode best = null;
        int bestScore = Integer.MIN_VALUE;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || n.editable) continue;
            String label = primaryLabel(n);
            if (label.isEmpty() || label.length() > MAX_BUTTON_LABEL_LEN) continue;
            String lower = label.toLowerCase(Locale.US);
            if (containsAnyToken(lower, OTP_SUBMIT_REJECT_TOKENS)) continue;
            String compact = compactLower(label);
            if (!OTP_SUBMIT_LABELS.contains(compact)) continue;
            int score = (n.clickable ? 1000 : 0) + (20 - label.length());
            if ("验证".equals(compact) || "确认".equals(compact) || "verify".equals(compact)) score += 200;
            if (score > bestScore) {
                bestScore = score;
                best = n;
            }
        }
        return best;
    }

    public static CloneViewActionPolicy.UiNode findLoginButtonTarget(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return null;
        CloneViewActionPolicy.UiNode best = null;
        int bestScore = Integer.MIN_VALUE;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || n.editable) continue;
            String label = primaryLabel(n);
            if (label.isEmpty() || label.length() > MAX_BUTTON_LABEL_LEN) continue;
            String lower = label.toLowerCase(Locale.US);
            if (containsAnyToken(lower, LOGIN_REJECT_TOKENS)) continue;
            String compact = compactLower(label);
            if (!LOGIN_EXACT_LABELS.contains(compact)) continue;
            int score = (n.clickable ? 1000 : 0) + (20 - label.length());
            if ("登录".equals(compact) || "login".equals(compact)) score += 200;
            if (score > bestScore) {
                bestScore = score;
                best = n;
            }
        }
        return best;
    }

    public static CloneViewActionPolicy.UiNode findCustomClickTarget(
            List<CloneViewActionPolicy.UiNode> nodes,
            List<String> terms) {
        if (nodes == null || nodes.isEmpty() || terms == null || terms.isEmpty()) return null;
        CloneViewActionPolicy.UiNode best = null;
        int bestScore = Integer.MIN_VALUE;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || n.editable) continue;
            String label = primaryLabel(n);
            if (label.isEmpty()) continue;
            String lowerLabel = label.toLowerCase(Locale.US);
            for (String term : terms) {
                if (term == null || term.trim().isEmpty()) continue;
                String q = term.trim().toLowerCase(Locale.US);
                boolean exact = lowerLabel.equals(q);
                boolean contains = !exact && label.length() <= 16 && lowerLabel.contains(q);
                if (!exact && !contains) continue;
                int score = (n.clickable ? 1000 : 0) + (exact ? 500 : 100) + (30 - Math.min(30, label.length()));
                if (score > bestScore) {
                    bestScore = score;
                    best = n;
                }
            }
        }
        return best;
    }

    // ---------------- 红果免费短剧 / 红果漫剧专用自动跳广告策略 ----------------

    public static final Set<String> HONGGUO_DRAMA_PACKAGES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("com.phoenix.read", "com.kylin.read")));

    public enum HongguoAdActionType {
        NONE,
        CLICK,
        SWIPE_UP
    }

    public static final class HongguoAdAction {
        public final HongguoAdActionType type;
        public final CloneViewActionPolicy.UiNode target;
        public final String reason;

        private HongguoAdAction(HongguoAdActionType type, CloneViewActionPolicy.UiNode target, String reason) {
            this.type = type;
            this.target = target;
            this.reason = reason == null ? "" : reason;
        }

        public static HongguoAdAction none() {
            return new HongguoAdAction(HongguoAdActionType.NONE, null, "");
        }

        public static HongguoAdAction click(CloneViewActionPolicy.UiNode target, String reason) {
            return target == null ? none() : new HongguoAdAction(HongguoAdActionType.CLICK, target, reason);
        }

        public static HongguoAdAction swipeUp(String reason) {
            return new HongguoAdAction(HongguoAdActionType.SWIPE_UP, null, reason);
        }
    }

    private static final Pattern AD_COUNTDOWN_BEFORE_UNIT_PATTERN = Pattern.compile(
            "(\\d{1,3})\\s*(?:s|sec|秒)\\s*(?:后|内)?\\s*"
                    + "(?:可(?:以)?(?:领|领取|跳过|关闭|上滑|滑|继续|看|免广告|解锁)"
                    + "|(?:跳过|关闭|上滑|滑动|领取|获得|解锁|免广告|继续|看下一集))",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern AD_COUNTDOWN_AFTER_PREFIX_PATTERN = Pattern.compile(
            "(?:剩余|还剩|仅剩|倒计时|观看|再看|需看|继续观看|浏览|看视频)\\s*(\\d{1,3})\\s*(?:s|sec|秒)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern AD_COUNTDOWN_MMSS_PATTERN = Pattern.compile(
            "(?:(?:剩余|还剩|仅剩|倒计时|观看|再看|需看|继续观看)\\s*(\\d{1,2}):([0-5]\\d)"
                    + "|(\\d{1,2}):([0-5]\\d)\\s*(?:后)?\\s*(?:可|领|跳过|关闭|上滑|解锁|免广告|继续))",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern AD_COUNTDOWN_STANDALONE_PATTERN = Pattern.compile(
            "^(?:还剩|剩余|仅剩|倒计时)?\\s*(\\d{1,3})\\s*(?:s|sec|秒)$",
            Pattern.CASE_INSENSITIVE);

    private static final List<String> AD_COUNTDOWN_CONTEXT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "广告", "奖励", "解锁", "直播", "上滑", "跳过", "关闭"));

    private static final List<String> AD_REWARD_COMPLETE_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "领取成功", "已获得奖励", "已获得", "已解锁", "解锁成功", "可滑动跳过", "可跳过",
            "奖励已领取", "已领取", "已发放", "已免广告", "免广告已生效", "可关闭",
            "已看够", "奖励已到账", "已达标"));

    private static final List<String> AD_RETENTION_CONTEXT_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "继续观看", "放弃奖励", "放弃领取", "确认放弃", "确定放弃", "退出将无法", "再看", "看广告领", "解锁下", "确定退出", "确认退出"));

    private static final Set<String> AD_RETENTION_DISMISS_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "坚持退出", "残忍离开", "直接退出", "放弃奖励", "放弃领取",
                    "继续看剧", "暂不领取", "不了谢谢",
                    "残忍退出", "放弃观看", "退出广告", "直接离开", "不领了")));

    private static final List<String> AD_RETENTION_REJECT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "立即", "去领取", "继续看广告", "下载", "安装", "查看详情", "打开", "去看看", "领金币", "看视频"));

    private static final Set<String> AD_CLOSE_EXACT_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "关闭", "关闭广告", "跳过", "跳过广告", "x", "×", "✕", "close",
                    "跳过视频", "跳过此广告", "跳过当前广告", "关闭视频", "关闭弹窗",
                    "✖", "╳", "×关闭", "✕关闭", "关闭×", "关闭✕", "skip", "skipad", "closead")));

    private static final List<String> AD_CLOSE_REJECT_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "下载", "安装", "详情", "了解更多", "立即", "打开", "去看看", "领取", "红包",
            "抽奖", "预约", "购买", "开通", "充值", "反馈", "举报", "不感兴趣", "logo", "dislike",
            "feedback", "download", "install", "share", "like", "comment", "collect", "favorite", "search"));

    private static final List<String> AD_SWIPE_PROMPT_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "滑动跳过", "上滑跳过", "上滑继续看", "上滑观看下一集", "滑动继续观看", "继续上滑",
            "上滑继续看短剧", "上滑看短剧", "上滑看下一集", "上滑观看", "上滑刷下一条", "向上滑动继续观看",
            "上滑继续", "可上滑", "上滑领", "上滑免广告", "上滑解锁", "滑动看下一集", "上滑看下集"));

    private static final List<String> AD_SWIPE_HARD_DENY_ACTIVITIES = Collections.unmodifiableList(Arrays.asList(
            "login", "setting", "pay", "cashier", "profile", "wallet", "recharge", "account", "auth"));

    private static final List<String> AD_SWIPE_SOFT_DENY_ACTIVITIES = Collections.unmodifiableList(Arrays.asList(
            "splash", "welcome", "launch", "boot", "guide", "privacy", "permission", "search"));

    private static final List<String> LIVE_AD_STRONG_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "点击进入直播间", "进入直播间", "点击进入直播", "点击观看直播", "去直播间看看"));

    private static final List<String> LIVE_AD_STATUS_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "直播中", "正在直播"));

    private static final List<String> LIVE_AD_CONTEXT_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "讲解中", "已售", "购物袋", "小黄车", "去购买", "立即购买", "热卖", "领券",
            "限时", "厂家直营", "旗舰店", "直播间", "点击进入", "上滑继续看", "上滑跳过",
            "正在直播", "进直播间", "观看直播"));

    private static final Set<String> AD_BADGE_EXACT_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "广告", "推广", "赞助", "ad", "ads",
                    "商业推广", "视频广告", "精选广告", "品牌广告", "内容广告",
                    "应用广告", "直播广告", "商品广告")));

    private static final List<String> AD_BADGE_PREFIXES = Collections.unmodifiableList(Arrays.asList(
            "广告 ", "广告·", "广告|", "广告｜", "广告/", "广告-", "广告:", "广告：",
            "推广 ", "推广·", "推广|"));

    private static final List<String> AD_BADGE_NEGATIONS = Collections.unmodifiableList(Arrays.asList(
            "免广告", "去广告", "无广告", "关闭广告", "跳过广告", "看广告", "广告设置", "广告反馈", "不看广告"));

    private static final Set<String> HONGGUO_NAV_TAB_LABELS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "剧场", "短剧", "福利", "赚钱", "书架", "我的", "分类", "发现", "首页", "商城", "找剧")));

    private static final List<String> HONGGUO_REWARD_OR_AD_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "看视频领", "看广告领", "看视频免广告", "解锁下一集", "免费解锁", "看视频再领",
            "商业推广", "赞助", "点击进入直播间"));

    private static final List<String> HONGGUO_AD_ACTIVITY_MARKERS = Collections.unmodifiableList(Arrays.asList(
            "adactivity", "reward", "shortseries", "readeractivity",
            "excitingvideo", "openadsdk", "stub_standard", "pangle", "pangolin", "csj", "interstitial", "livesdk"));

    private static final List<String> SWIPE_BLOCK_EDITABLE_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "搜索", "search", "密码", "password", "pwd", "登录", "login", "手机", "phone", "验证码", "otp"));

    private static final List<String> HONGGUO_MODAL_OVERLAY_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "全部评论", "写评论", "发表评论", "倍速播放", "选集目录", "分享到", "复制链接"));

    private static final List<String> REAL_LIVE_ROOM_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "说点什么", "发弹幕", "送礼物", "连麦"));

    private static final List<String> DRAMA_EPISODE_GUARD_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "追剧", "在追", "已追", "收藏"));

    public static boolean isHongguoDramaPackage(String pkg) {
        if (pkg == null) return false;
        String clean = pkg.trim();
        if (clean.isEmpty()) return false;
        return HONGGUO_DRAMA_PACKAGES.contains(clean)
                || clean.startsWith("com.phoenix.read.")
                || clean.startsWith("com.kylin.read.");
    }

    private static boolean hasHongguoModalOverlay(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return false;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null) continue;
            String textLower = nodeTextLower(n);
            if (!textLower.isEmpty() && containsAnyToken(textLower, HONGGUO_MODAL_OVERLAY_TOKENS)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isHongguoLivestreamAd(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return false;
        boolean onNavTabs = hasBottomNavigationTabs(nodes);
        boolean hasStrongLiveAd = false;
        boolean hasSwipePrompt = false;
        boolean hasRealLiveRoomSignals = false;
        boolean hasSelectEpisodesLabel = false;
        boolean hasDramaEpisodeGuard = false;
        boolean hasStandaloneLiveNow = false;
        boolean hasLiveBadge = false;
        boolean hasLiveStatus = false;
        boolean hasLiveContext = false;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null) continue;
            String textLower = nodeTextLower(n);
            if (textLower.trim().isEmpty()) continue;
            if (!hasStrongLiveAd && containsAnyToken(textLower, LIVE_AD_STRONG_KEYWORDS)) {
                hasStrongLiveAd = true;
            }
            if (!hasSwipePrompt && containsAnyToken(textLower, AD_SWIPE_PROMPT_KEYWORDS)) {
                hasSwipePrompt = true;
            }
            if (!hasRealLiveRoomSignals && containsAnyToken(textLower, REAL_LIVE_ROOM_TOKENS)) {
                hasRealLiveRoomSignals = true;
            }
            if (!hasDramaEpisodeGuard && containsAnyToken(textLower, DRAMA_EPISODE_GUARD_TOKENS)) {
                hasDramaEpisodeGuard = true;
            }
            if (!n.editable) {
                String rawText = n.text == null ? "" : n.text.trim();
                String rawDesc = n.contentDesc == null ? "" : n.contentDesc.trim();
                if ("选集".equals(rawText) || "选集".equals(rawDesc)) {
                    hasSelectEpisodesLabel = true;
                }
                if ("直播中".equals(rawText) || "直播中".equals(rawDesc)) {
                    hasLiveBadge = true;
                }
            }
            if (!hasStandaloneLiveNow && textLower.contains("正在直播")) {
                hasStandaloneLiveNow = true;
            }
            if (!hasLiveStatus && containsAnyToken(textLower, LIVE_AD_STATUS_KEYWORDS)) {
                hasLiveStatus = true;
            }
            if (!hasLiveContext && containsAnyToken(textLower, LIVE_AD_CONTEXT_KEYWORDS)) {
                hasLiveContext = true;
            }
        }
        if (hasRealLiveRoomSignals && !hasStrongLiveAd && !hasSwipePrompt) {
            return false;
        }
        if (hasSelectEpisodesLabel && hasDramaEpisodeGuard && !hasStrongLiveAd && !hasSwipePrompt) {
            return false;
        }
        if (hasStrongLiveAd) {
            return true;
        }
        if (onNavTabs) {
            return false;
        }
        return hasStandaloneLiveNow || hasLiveBadge || (hasLiveStatus && hasLiveContext);
    }

    private static boolean isInStreamAdBadge(String raw) {
        if (raw == null) return false;
        String clean = raw.trim().toLowerCase(Locale.US);
        if (clean.isEmpty() || clean.length() > 20) return false;
        if (containsAnyToken(clean, AD_BADGE_NEGATIONS)) return false;
        if (AD_BADGE_EXACT_LABELS.contains(clean)) return true;
        for (String prefix : AD_BADGE_PREFIXES) {
            if (clean.startsWith(prefix)) return true;
        }
        return false;
    }

    private static boolean hasBottomNavigationTabs(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return false;
        Set<String> matched = new HashSet<String>();
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || n.editable) continue;
            String label = primaryLabel(n);
            if (label.isEmpty() || label.length() > 4) continue;
            if (HONGGUO_NAV_TAB_LABELS.contains(label)) {
                matched.add(label);
                if (matched.size() >= 2) return true;
            }
        }
        return false;
    }

    private static int parseBoundedSeconds(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        try {
            int val = Integer.parseInt(raw);
            return (val > 0 && val <= 180) ? val : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static int extractNodeCountdownSeconds(String combined) {
        if (combined == null || combined.isEmpty()) return 0;
        int best = 0;
        Matcher m1 = AD_COUNTDOWN_BEFORE_UNIT_PATTERN.matcher(combined);
        if (m1.find()) {
            best = Math.max(best, parseBoundedSeconds(m1.group(1)));
        }
        Matcher m2 = AD_COUNTDOWN_AFTER_PREFIX_PATTERN.matcher(combined);
        if (m2.find()) {
            best = Math.max(best, parseBoundedSeconds(m2.group(1)));
        }
        Matcher m3 = AD_COUNTDOWN_MMSS_PATTERN.matcher(combined);
        if (m3.find()) {
            String minStr = m3.group(1) != null ? m3.group(1) : m3.group(3);
            String secStr = m3.group(2) != null ? m3.group(2) : m3.group(4);
            try {
                int total = Integer.parseInt(minStr) * 60 + Integer.parseInt(secStr);
                if (total > 0 && total <= 180) {
                    best = Math.max(best, total);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return best;
    }

    public static int parseHongguoCountdownSeconds(List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return 0;
        int maxSec = 0;
        int standaloneSec = 0;
        boolean hasRewardComplete = false;
        boolean hasAdOrCountdownContext = false;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null) continue;
            String text = n.text == null ? "" : n.text.trim();
            String desc = n.contentDesc == null ? "" : n.contentDesc.trim();
            String combined = (text + " " + desc).trim();
            if (combined.isEmpty()) continue;
            String combinedLower = combined.toLowerCase(Locale.US);
            if (!hasAdOrCountdownContext && containsAnyToken(combinedLower, AD_COUNTDOWN_CONTEXT_TOKENS)) {
                hasAdOrCountdownContext = true;
            }
            int nodeSec = Math.max(
                    extractNodeCountdownSeconds(text),
                    extractNodeCountdownSeconds(desc));
            if (nodeSec > 0) {
                if (nodeSec > maxSec) {
                    maxSec = nodeSec;
                }
                continue;
            }
            boolean standaloneChecked = false;
            String idLower = n.viewId == null ? "" : n.viewId.trim().toLowerCase(Locale.US);
            boolean looksCloseOrSkip = AD_CLOSE_EXACT_LABELS.contains(compactLower(text))
                    || AD_CLOSE_EXACT_LABELS.contains(compactLower(desc))
                    || idLower.contains("close")
                    || idLower.contains("skip");
            if (!looksCloseOrSkip) {
                String candidate = !text.isEmpty() ? text : desc;
                Matcher sm = AD_COUNTDOWN_STANDALONE_PATTERN.matcher(candidate);
                if (sm.matches()) {
                    standaloneChecked = true;
                    int sec = parseBoundedSeconds(sm.group(1));
                    if (sec > standaloneSec) {
                        standaloneSec = sec;
                    }
                }
            }
            if (!standaloneChecked && containsAnyToken(combinedLower, AD_REWARD_COMPLETE_KEYWORDS)) {
                hasRewardComplete = true;
            }
        }
        if (hasRewardComplete) {
            return 0;
        }
        if (maxSec > 0) {
            return maxSec;
        }
        if (standaloneSec > 0 && hasAdOrCountdownContext) {
            return standaloneSec;
        }
        return 0;
    }

    public static boolean hasActiveAdCountdown(List<CloneViewActionPolicy.UiNode> nodes) {
        return parseHongguoCountdownSeconds(nodes) > 0;
    }

    public static HongguoAdAction decideHongguoAdAction(
            String activityName,
            List<CloneViewActionPolicy.UiNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return HongguoAdAction.none();
        String actLower = activityName == null ? "" : activityName.trim().toLowerCase(Locale.US);

        CloneViewActionPolicy.UiNode splash = findSplashSkipTarget(nodes);
        if (splash != null) {
            return HongguoAdAction.click(splash, "splash_skip");
        }

        CloneViewActionPolicy.UiNode retention = matchExactButton(
                nodes,
                AD_RETENTION_CONTEXT_KEYWORDS,
                AD_RETENTION_DISMISS_LABELS,
                null,
                AD_RETENTION_REJECT_TOKENS);
        if (retention != null) {
            return HongguoAdAction.click(retention, "ad_retention_dismiss");
        }

        boolean splashOrLaunch = isSplashOrLaunchActivity(actLower);
        boolean countdownActive = hasActiveAdCountdown(nodes);
        boolean livestreamAd = isHongguoLivestreamAd(nodes);
        if (!countdownActive && !splashOrLaunch && livestreamAd && isEligibleForHongguoSwipeUp(actLower, nodes)) {
            return HongguoAdAction.swipeUp("ad_live_swipe_up");
        }
        if (!countdownActive && !splashOrLaunch && hasHongguoAdContext(actLower, nodes)) {
            CloneViewActionPolicy.UiNode closeNode = findHongguoCloseTarget(nodes);
            if (closeNode != null) {
                String reason = actLower.contains("reader") ? "ad_card_close" : "ad_close_btn";
                return HongguoAdAction.click(closeNode, reason);
            }
        }

        if (!countdownActive && isEligibleForHongguoSwipeUp(actLower, nodes)) {
            String reason = livestreamAd ? "ad_live_swipe_up" : "ad_swipe_up";
            return HongguoAdAction.swipeUp(reason);
        }
        return HongguoAdAction.none();
    }

    private static boolean isSplashOrLaunchActivity(String actLower) {
        return actLower.contains("splash")
                || actLower.contains("welcome")
                || actLower.contains("launch")
                || actLower.contains("boot");
    }

    private static boolean hasHongguoAdContext(String actLower, List<CloneViewActionPolicy.UiNode> nodes) {
        boolean hasRewardSignal = false;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null) continue;
            String meta = nodeTextLower(n);
            if (meta.contains("广告")
                    || containsAnyToken(meta, AD_REWARD_COMPLETE_KEYWORDS)
                    || containsAnyToken(meta, HONGGUO_REWARD_OR_AD_TOKENS)
                    || meta.contains("跳过广告")) {
                return true;
            }
            if (!hasRewardSignal && (meta.contains("奖励") || meta.contains("解锁"))) {
                hasRewardSignal = true;
            }
        }
        boolean adActivity = containsAnyToken(actLower, HONGGUO_AD_ACTIVITY_MARKERS);
        return adActivity && hasRewardSignal;
    }

    private static CloneViewActionPolicy.UiNode findHongguoCloseTarget(List<CloneViewActionPolicy.UiNode> nodes) {
        CloneViewActionPolicy.UiNode best = null;
        int bestScore = Integer.MIN_VALUE;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null || n.editable) continue;
            String meta = nodeMetaLower(n);
            if (containsAnyToken(meta, AD_CLOSE_REJECT_TOKENS)) continue;

            String matchedRaw = null;
            String matchedCompact = "";
            String t = n.text == null ? "" : n.text.trim();
            String d = n.contentDesc == null ? "" : n.contentDesc.trim();
            if (!t.isEmpty() && t.length() <= MAX_BUTTON_LABEL_LEN) {
                String c = compactLower(t);
                if (AD_CLOSE_EXACT_LABELS.contains(c)) {
                    matchedRaw = t;
                    matchedCompact = c;
                }
            }
            if (!d.isEmpty() && d.length() <= MAX_BUTTON_LABEL_LEN) {
                String c = compactLower(d);
                if (AD_CLOSE_EXACT_LABELS.contains(c)) {
                    boolean betterDesc = matchedRaw == null
                            || "关闭广告".equals(c)
                            || "跳过广告".equals(c)
                            || (d.length() < matchedRaw.length()
                            && !"关闭广告".equals(matchedCompact)
                            && !"跳过广告".equals(matchedCompact));
                    if (betterDesc) {
                        matchedRaw = d;
                        matchedCompact = c;
                    }
                }
            }
            boolean textMatch = matchedRaw != null;
            String label = matchedRaw != null ? matchedRaw : primaryLabel(n);
            String compact = textMatch ? matchedCompact : compactLower(label);

            String idLower = n.viewId == null ? "" : n.viewId.trim().toLowerCase(Locale.US);
            int w = n.right - n.left;
            int h = n.bottom - n.top;
            boolean hasBounds = w > 0 && h > 0;
            boolean compactBounds = hasBounds && w <= 260 && h <= 260;
            boolean strongCloseId = idLower.contains("ad_close")
                    || idLower.contains("close_ad")
                    || idLower.contains("iv_close")
                    || idLower.contains("btn_close")
                    || idLower.contains("img_close")
                    || idLower.contains("icon_close")
                    || idLower.contains("close_btn")
                    || idLower.contains("close_iv")
                    || idLower.contains("close_icon")
                    || idLower.contains("close_img")
                    || idLower.contains("close_view")
                    || idLower.contains("ad_skip")
                    || idLower.contains("skip_ad")
                    || idLower.contains("skip_btn")
                    || idLower.contains("tv_skip")
                    || idLower.contains("btn_skip")
                    || idLower.contains("tt_video_ad_close")
                    || idLower.contains("tt_reward_full_skip")
                    || idLower.contains("tt_splash_skip")
                    || idLower.contains("skip")
                    || idLower.contains("dismiss");
            boolean suffixCloseId = compactBounds && (idLower.endsWith(":id/close")
                    || idLower.endsWith("_close")
                    || idLower.endsWith("/close")
                    || "close".equals(idLower));
            boolean idMatch = strongCloseId || suffixCloseId;

            if (!textMatch && !idMatch) continue;
            if (!textMatch && !n.clickable) continue;

            int score = (n.clickable ? 1000 : 0)
                    + (textMatch ? 400 : 0)
                    + (strongCloseId ? 300 : (suffixCloseId ? 200 : 0))
                    + (compactBounds ? 50 : 0)
                    + (20 - Math.min(20, label.length()));
            if ("关闭广告".equals(compact) || "跳过广告".equals(compact)) score += 100;
            if (score > bestScore) {
                bestScore = score;
                best = n;
            }
        }
        return best;
    }

    private static boolean isEligibleForHongguoSwipeUp(String actLower, List<CloneViewActionPolicy.UiNode> nodes) {
        if (!actLower.isEmpty() && containsAnyToken(actLower, AD_SWIPE_HARD_DENY_ACTIVITIES)) {
            return false;
        }
        boolean softDeny = !actLower.isEmpty() && containsAnyToken(actLower, AD_SWIPE_SOFT_DENY_ACTIVITIES);
        boolean hasAnyEditable = false;
        boolean hasSearchOrLoginEditable = false;
        boolean hasSwipePrompt = false;
        boolean hasAdBadge = false;
        for (CloneViewActionPolicy.UiNode n : nodes) {
            if (n == null) continue;
            if (n.editable) {
                hasAnyEditable = true;
                if (containsAnyToken(nodeMetaLower(n), SWIPE_BLOCK_EDITABLE_TOKENS)) {
                    hasSearchOrLoginEditable = true;
                }
                continue;
            }
            String rawText = n.text == null ? "" : n.text.trim();
            String rawDesc = n.contentDesc == null ? "" : n.contentDesc.trim();
            if (isInStreamAdBadge(rawText) || isInStreamAdBadge(rawDesc)) {
                hasAdBadge = true;
            }
            if (!hasSwipePrompt) {
                String lower = (rawText + " " + rawDesc).toLowerCase(Locale.US);
                if (containsAnyToken(lower, AD_SWIPE_PROMPT_KEYWORDS)) {
                    hasSwipePrompt = true;
                }
            }
        }
        if (hasSearchOrLoginEditable) {
            return false;
        }
        if (!hasSwipePrompt && hasHongguoModalOverlay(nodes)) {
            return false;
        }
        if (softDeny && !hasSwipePrompt) {
            return false;
        }
        if (hasSwipePrompt || isHongguoLivestreamAd(nodes)) {
            return true;
        }
        if (hasAnyEditable) {
            return false;
        }
        return hasAdBadge && !hasBottomNavigationTabs(nodes);
    }
}
