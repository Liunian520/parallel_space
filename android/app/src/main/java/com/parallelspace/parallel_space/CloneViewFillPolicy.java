package com.parallelspace.parallel_space;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 分身窗口内输入框识别与填入决策（纯 Java，不依赖 Android SDK）。
 * 供容器内直连填入与无障碍兜底复用，确保凭证与 2FA 动态码写入目标清晰、不叠字。
 */
public final class CloneViewFillPolicy {
    private static final String[] USER_HINTS = {
        "user", "email", "mail", "phone", "account", "acct", "login", "name", "mobile", "uid",
        "用户", "账号", "帐号", "手机", "邮箱", "学号", "工号", "电话", "号码"
    };

    private static final String[] PASS_HINTS = {
        "pass", "pwd", "password", "密码", "口令"
    };

    private static final String[] OTP_HINTS = {
        "otp", "totp", "2fa", "mfa", "authcode", "auth_code", "verify", "verification",
        "vcode", "smscode", "pin", "code", "验证", "动态码", "安全码", "校验码", "动态口令", "一次性口令"
    };

    private static final String[] NON_OTP_CODE_EXCLUSIONS = {
        "country", "area", "zip", "postal", "promo", "coupon", "invite", "referral", "region", "区号", "邮编", "邀请"
    };

    private static final String[] NON_USER_SELECTOR_HINTS = {
        "学校", "校区", "school", "college", "university", "机构", "单位", "租户", "tenant",
        "组织", "国家", "地区", "区域", "country", "region", "captcha", "图形码", "图形验证码"
    };

    public static final class FieldInfo {
        public final int index;
        public final boolean isPassword;
        public final boolean isOtp;
        public final boolean isUser;
        public final boolean isFocused;
        public final boolean isEditable;
        public final boolean isVisible;
        public final boolean isNumeric;
        public final int maxLength;
        public final String hintText;

        public FieldInfo(
                int index,
                boolean isPassword,
                boolean isOtp,
                boolean isUser,
                boolean isFocused,
                boolean isEditable,
                boolean isVisible,
                boolean isNumeric,
                int maxLength,
                String hintText) {
            this.index = index;
            this.isPassword = isPassword;
            this.isOtp = isOtp;
            this.isUser = isUser;
            this.isFocused = isFocused;
            this.isEditable = isEditable;
            this.isVisible = isVisible;
            this.isNumeric = isNumeric;
            this.maxLength = maxLength;
            this.hintText = hintText == null ? "" : hintText;
        }
    }

    public static final class CredentialPlan {
        public final int userIndex;
        public final int passIndex;

        public CredentialPlan(int userIndex, int passIndex) {
            this.userIndex = userIndex;
            this.passIndex = passIndex;
        }

        public boolean any() {
            return userIndex >= 0 || passIndex >= 0;
        }
    }

    public static final class OtpPlan {
        public final int[] indices;
        public final boolean splitPerBox;

        public OtpPlan(int[] indices, boolean splitPerBox) {
            this.indices = indices == null ? new int[0] : indices;
            this.splitPerBox = splitPerBox;
        }

        public boolean any() {
            return indices.length > 0;
        }
    }

    private CloneViewFillPolicy() {}

    public static boolean looksLikeOtp(String hintOrId, boolean isNumeric, int maxLength) {
        String s = hintOrId == null ? "" : hintOrId.toLowerCase(Locale.ROOT);
        if (isNumeric && maxLength == 1) return true;
        boolean excluded = containsAny(s, NON_OTP_CODE_EXCLUSIONS);
        if (!excluded && containsAny(s, OTP_HINTS)) return true;
        return isNumeric && maxLength >= 4 && maxLength <= 8 && !containsAny(s, USER_HINTS);
    }

    public static boolean looksLikePassword(String hintOrId, boolean inputTypePassword) {
        if (inputTypePassword) return true;
        String s = hintOrId == null ? "" : hintOrId.toLowerCase(Locale.ROOT);
        if (looksLikeOtp(s, false, -1) && !s.contains("pass") && !s.contains("pwd") && !s.contains("密码")) {
            return false;
        }
        return containsAny(s, PASS_HINTS);
    }

    public static boolean looksLikeUser(String hintOrId) {
        String s = hintOrId == null ? "" : hintOrId.toLowerCase(Locale.ROOT);
        return containsAny(s, USER_HINTS);
    }

    public static boolean looksLikeNonUserSelector(String hintOrId) {
        String s = hintOrId == null ? "" : hintOrId.toLowerCase(Locale.ROOT);
        return containsAny(s, NON_USER_SELECTOR_HINTS) && !containsAny(s, USER_HINTS);
    }

    public static CredentialPlan planCredentialFill(List<FieldInfo> fields, boolean hasUser, boolean hasPass) {
        if (fields == null || fields.isEmpty() || (!hasUser && !hasPass)) {
            return new CredentialPlan(-1, -1);
        }
        List<FieldInfo> eligible = new ArrayList<FieldInfo>();
        for (FieldInfo f : fields) {
            if (f != null && f.isVisible && f.isEditable) {
                eligible.add(f);
            }
        }
        if (eligible.isEmpty()) return new CredentialPlan(-1, -1);

        FieldInfo passField = firstWhere(eligible, new Pred() {
            @Override public boolean test(FieldInfo f) { return f.isPassword; }
        });
        FieldInfo userField = null;
        if (hasUser) {
            userField = firstWhere(eligible, new Pred() {
                @Override public boolean test(FieldInfo f) { return !f.isPassword && !isSplitOtpBox(f) && f.isUser; }
            });
            if (userField == null && passField != null) {
                int pPos = eligible.indexOf(passField);
                for (int i = pPos - 1; i >= 0; i--) {
                    FieldInfo cand = eligible.get(i);
                    if (!cand.isPassword && !isSplitOtpBox(cand) && !looksLikeNonUserSelector(cand.hintText)) {
                        userField = cand;
                        break;
                    }
                }
                if (userField == null) {
                    for (int i = pPos - 1; i >= 0; i--) {
                        FieldInfo cand = eligible.get(i);
                        if (!cand.isPassword && !isSplitOtpBox(cand)) {
                            userField = cand;
                            break;
                        }
                    }
                }
            }
            if (userField == null) {
                userField = firstWhere(eligible, new Pred() {
                    @Override public boolean test(FieldInfo f) {
                        return !f.isPassword && !isSplitOtpBox(f) && !looksLikeNonUserSelector(f.hintText);
                    }
                });
            }
            if (userField == null) {
                userField = firstWhere(eligible, new Pred() {
                    @Override public boolean test(FieldInfo f) { return !f.isPassword && !isSplitOtpBox(f); }
                });
            }
        }
        FieldInfo focused = firstWhere(eligible, new Pred() {
            @Override public boolean test(FieldInfo f) { return f.isFocused; }
        });

        int userIdx = -1;
        int passIdx = -1;
        if (hasUser && hasPass && userField != null && passField != null) {
            userIdx = userField.index;
            passIdx = passField.index;
        } else if (focused != null && focused.isPassword && hasPass) {
            passIdx = focused.index;
            if (hasUser && userField != null && userField.index != passIdx) {
                userIdx = userField.index;
            }
        } else if (focused != null) {
            if (hasUser && !focused.isPassword && !isSplitOtpBox(focused) && !looksLikeNonUserSelector(focused.hintText)) {
                userIdx = focused.index;
            } else if (hasUser && userField != null && (passField == null || userField.index != passField.index)) {
                userIdx = userField.index;
            }
            if (hasPass) {
                if (passField != null) passIdx = passField.index;
                else if (focused.isPassword) passIdx = focused.index;
            }
        } else {
            if (hasPass && passField != null) passIdx = passField.index;
            if (hasUser && userField != null) userIdx = userField.index;
        }

        if (userIdx >= 0 && userIdx == passIdx) {
            userIdx = -1;
        }
        return new CredentialPlan(userIdx, passIdx);
    }

    public static OtpPlan planOtpFill(List<FieldInfo> fields, String code) {
        if (fields == null || fields.isEmpty() || code == null || code.isEmpty()) {
            return new OtpPlan(new int[0], false);
        }
        List<FieldInfo> eligible = new ArrayList<FieldInfo>();
        for (FieldInfo f : fields) {
            if (f != null && f.isVisible && f.isEditable) {
                eligible.add(f);
            }
        }
        if (eligible.isEmpty()) return new OtpPlan(new int[0], false);

        int len = code.length();
        // 1. 优先识别连续 len 个单字符格子（如 6 格验证码输入框）
        for (int i = 0; i <= eligible.size() - len; i++) {
            boolean allSingle = true;
            for (int j = 0; j < len; j++) {
                if (eligible.get(i + j).maxLength != 1) {
                    allSingle = false;
                    break;
                }
            }
            if (allSingle) {
                int[] boxIndices = new int[len];
                for (int j = 0; j < len; j++) {
                    boxIndices[j] = eligible.get(i + j).index;
                }
                return new OtpPlan(boxIndices, true);
            }
        }

        // 2. 单个验证码输入框优先级：显式 OTP(非密码) -> 显式 OTP -> 当前聚焦 -> 合适长度数字框 -> 唯一可编辑框
        FieldInfo picked = firstFocusedOrAny(eligible, new Pred() {
            @Override public boolean test(FieldInfo f) { return f.isOtp && !f.isPassword; }
        });
        if (picked == null) {
            picked = firstFocusedOrAny(eligible, new Pred() {
                @Override public boolean test(FieldInfo f) { return f.isOtp; }
            });
        }
        if (picked == null) {
            picked = firstWhere(eligible, new Pred() {
                @Override public boolean test(FieldInfo f) { return f.isFocused && f.maxLength != 1; }
            });
        }
        if (picked == null) {
            picked = firstFocusedOrAny(eligible, new Pred() {
                @Override public boolean test(FieldInfo f) {
                    return f.isNumeric && (f.maxLength <= 0 || (f.maxLength >= len && f.maxLength <= 10));
                }
            });
        }
        if (picked == null && eligible.size() == 1) {
            FieldInfo only = eligible.get(0);
            if (only.maxLength <= 0 || only.maxLength >= len) picked = only;
        }
        if (picked == null) return new OtpPlan(new int[0], false);
        return new OtpPlan(new int[]{picked.index}, false);
    }

    private static boolean isSplitOtpBox(FieldInfo f) {
        return f.maxLength == 1 && (f.isOtp || f.isNumeric);
    }

    private static FieldInfo firstFocusedOrAny(List<FieldInfo> eligible, Pred pred) {
        FieldInfo first = null;
        for (FieldInfo f : eligible) {
            if (!pred.test(f)) continue;
            if (f.isFocused) return f;
            if (first == null) first = f;
        }
        return first;
    }

    private static FieldInfo firstWhere(List<FieldInfo> eligible, Pred pred) {
        for (FieldInfo f : eligible) {
            if (pred.test(f)) return f;
        }
        return null;
    }

    private static boolean containsAny(String haystack, String[] needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    private interface Pred {
        boolean test(FieldInfo f);
    }
}
