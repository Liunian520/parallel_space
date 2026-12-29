package com.parallelspace.parallel_space;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * CloneViewFillPolicy 纯 Java 单元测试。
 */
public final class CloneViewFillPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        fieldClassification();
        credentialPlanning();
        otpPlanningSingleAndSplit();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneViewFillPolicyTest ok");
    }

    private static CloneViewFillPolicy.FieldInfo field(
            int idx,
            boolean isPass,
            boolean isOtp,
            boolean isUser,
            boolean isFocused,
            boolean isEditable,
            boolean isVisible,
            boolean isNumeric,
            int maxLength,
            String hint) {
        return new CloneViewFillPolicy.FieldInfo(
                idx, isPass, isOtp, isUser, isFocused, isEditable, isVisible, isNumeric, maxLength, hint);
    }

    private static void fieldClassification() {
        check(CloneViewFillPolicy.looksLikeOtp("请输入6位动态码", true, 6), "Chinese OTP hint");
        check(CloneViewFillPolicy.looksLikeOtp("Enter 2FA code", false, 0), "2FA hint");
        check(CloneViewFillPolicy.looksLikeOtp("single_box", true, 1), "single numeric box is OTP");
        check(CloneViewFillPolicy.looksLikeOtp("pin", true, 6), "numeric maxLen=6");
        check(!CloneViewFillPolicy.looksLikeOtp("Country code", false, 0), "country code excluded");
        check(!CloneViewFillPolicy.looksLikeOtp("Promo code", false, 0), "promo code excluded");
        check(!CloneViewFillPolicy.looksLikeOtp("邮编", false, 6), "postal code excluded");
        check(!CloneViewFillPolicy.looksLikeOtp("Phone number", true, 11), "11-digit phone not OTP");

        check(!CloneViewFillPolicy.looksLikePassword("验证码", false), "OTP hint not treated as password");
        check(CloneViewFillPolicy.looksLikePassword("验证码", true), "inputTypePassword always wins");
        check(CloneViewFillPolicy.looksLikePassword("登录密码", false), "Chinese password hint");
        check(CloneViewFillPolicy.looksLikeUser("账号 / Email"), "user hint");
        check(!CloneViewFillPolicy.looksLikeUser("验证码"), "OTP hint not user");
        check(CloneViewFillPolicy.looksLikeNonUserSelector("请选择学校"), "school selector");
        check(CloneViewFillPolicy.looksLikeNonUserSelector("图形验证码"), "captcha selector");
        check(CloneViewFillPolicy.looksLikeUser("学校账号")
                && !CloneViewFillPolicy.looksLikeNonUserSelector("学校账号"),
                "school account treated as user field, not selector");
    }

    private static void credentialPlanning() {
        List<CloneViewFillPolicy.FieldInfo> standard = Arrays.asList(
                field(0, false, false, false, false, false, true, false, -1, "readonly"),
                field(1, false, false, true, false, true, true, false, -1, "Email"),
                field(2, true, false, false, true, true, true, false, -1, "Password"),
                field(3, true, false, false, false, true, false, false, -1, "hidden"));
        CloneViewFillPolicy.CredentialPlan p1 = CloneViewFillPolicy.planCredentialFill(standard, true, true);
        check(p1.userIndex == 1 && p1.passIndex == 2, "standard login picks user=1 pass=2");

        // Split single-char OTP boxes must NOT be hijacked as username field
        List<CloneViewFillPolicy.FieldInfo> withSplitOtp = Arrays.asList(
                field(0, false, true, false, false, true, true, true, 1, ""),
                field(1, false, true, false, false, true, true, true, 1, ""),
                field(2, false, false, false, true, true, true, false, -1, "Username"),
                field(3, true, false, false, false, true, true, false, -1, ""));
        CloneViewFillPolicy.CredentialPlan p2 = CloneViewFillPolicy.planCredentialFill(withSplitOtp, true, true);
        check(p2.userIndex == 2 && p2.passIndex == 3, "skips split OTP boxes for credential user field");

        // Pass-only fill leaves userIndex=-1
        CloneViewFillPolicy.CredentialPlan passOnly = CloneViewFillPolicy.planCredentialFill(standard, false, true);
        check(passOnly.userIndex == -1 && passOnly.passIndex == 2, "pass-only plan");

        // Single field should never return same index for user & pass
        List<CloneViewFillPolicy.FieldInfo> singlePass = Collections.singletonList(
                field(0, true, false, false, true, true, true, false, -1, "Password"));
        CloneViewFillPolicy.CredentialPlan singlePlan = CloneViewFillPolicy.planCredentialFill(singlePass, true, true);
        check(singlePlan.userIndex == -1 && singlePlan.passIndex == 0, "userIndex != passIndex guard");

        // 1. Exact 理工智课 3-field layout: school box + phone/account + password
        List<CloneViewFillPolicy.FieldInfo> lgzk = Arrays.asList(
                field(0, false, false, false, false, false, true, false, -1, "请选择学校"),
                field(1, false, false, true, false, true, true, false, -1, "请输入手机号/账号"),
                field(2, true, false, false, false, true, true, false, -1, "请输入密码"));
        CloneViewFillPolicy.CredentialPlan lgzkPlan = CloneViewFillPolicy.planCredentialFill(lgzk, true, true);
        check(lgzkPlan.userIndex == 1 && lgzkPlan.passIndex == 2, "lgzk 3-field layout picks user=1 pass=2");

        // 2. Editable school selector + unlabeled account box + password -> skips selector
        List<CloneViewFillPolicy.FieldInfo> unlabeledWithSelector = Arrays.asList(
                field(0, false, false, false, false, true, true, false, -1, "请选择学校"),
                field(1, false, false, false, false, true, true, false, -1, ""),
                field(2, true, false, false, false, true, true, false, -1, "请输入密码"));
        CloneViewFillPolicy.CredentialPlan unlabeledPlan = CloneViewFillPolicy.planCredentialFill(unlabeledWithSelector, true, true);
        check(unlabeledPlan.userIndex == 1 && unlabeledPlan.passIndex == 2,
                "unlabeled account field skipped past editable school selector");

        // 3. Focused school selector does NOT steal username from user field
        List<CloneViewFillPolicy.FieldInfo> focusedSelector = Arrays.asList(
                field(0, false, false, false, true, true, true, false, -1, "选择学校"),
                field(1, false, false, true, false, true, true, false, -1, "请输入手机号/账号"));
        CloneViewFillPolicy.CredentialPlan focusedPlan = CloneViewFillPolicy.planCredentialFill(focusedSelector, true, false);
        check(focusedPlan.userIndex == 1 && focusedPlan.passIndex == -1,
                "focused school selector does not steal username");
    }

    private static void otpPlanningSingleAndSplit() {
        // 6 split boxes preceded by a search box
        List<CloneViewFillPolicy.FieldInfo> splitForm = Arrays.asList(
                field(0, false, false, false, false, true, true, false, 50, "Search"),
                field(1, false, false, false, false, true, true, true, 1, ""),
                field(2, false, false, false, false, true, true, true, 1, ""),
                field(3, false, false, false, false, true, true, true, 1, ""),
                field(4, false, false, false, false, true, true, true, 1, ""),
                field(5, false, false, false, false, true, true, true, 1, ""),
                field(6, false, false, false, false, true, true, true, 1, ""));
        CloneViewFillPolicy.OtpPlan splitPlan = CloneViewFillPolicy.planOtpFill(splitForm, "287082");
        check(splitPlan.splitPerBox && splitPlan.indices.length == 6
                && splitPlan.indices[0] == 1 && splitPlan.indices[5] == 6,
                "detects 6 consecutive maxLength=1 OTP boxes");

        // Explicit non-password OTP wins even if another non-OTP field exists
        List<CloneViewFillPolicy.FieldInfo> explicitForm = Arrays.asList(
                field(0, false, false, true, false, true, true, false, -1, "Account"),
                field(1, false, true, false, false, true, true, true, 6, "2FA Code"),
                field(2, false, false, false, true, true, true, false, -1, "Note"));
        CloneViewFillPolicy.OtpPlan explicitPlan = CloneViewFillPolicy.planOtpFill(explicitForm, "287082");
        check(!explicitPlan.splitPerBox && explicitPlan.indices.length == 1 && explicitPlan.indices[0] == 1,
                "explicit OTP field selected");

        // Unique editable field shorter than OTP length should be rejected
        List<CloneViewFillPolicy.FieldInfo> tooShort = Collections.singletonList(
                field(0, false, false, false, false, true, true, true, 4, "PIN"));
        CloneViewFillPolicy.OtpPlan shortPlan = CloneViewFillPolicy.planOtpFill(tooShort, "287082");
        check(!shortPlan.any(), "maxLength=4 rejected for 6-digit OTP when not explicit OTP");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            failed++;
            System.err.println("FAIL: " + msg);
        }
    }
}
