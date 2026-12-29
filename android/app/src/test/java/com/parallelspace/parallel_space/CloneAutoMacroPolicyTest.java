package com.parallelspace.parallel_space;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * CloneAutoMacroPolicy、CloneAutoMacroFile 与 CloneAutoMacroStatsFile 纯 Java 单元测试。
 */
public final class CloneAutoMacroPolicyTest {
    private static int failed;

    public static void main(String[] args) throws Exception {
        defaultsAndFileChecks();
        statsFileChecks();
        customTermsAndTargetsChecks();
        popupDismissChecks();
        loginUpgradeAndTotpChecks();
        vaultSelectionChecks();
        hongguoDramaAdChecks();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("CloneAutoMacroPolicyTest ok");
    }

    private static void defaultsAndFileChecks() throws Exception {
        CloneAutoMacroPolicy.Config def = CloneAutoMacroPolicy.Config.defaults();
        check(def.autoSkipSplash
                        && def.autoLogin
                        && !def.autoClickCustom
                        && def.customClickText.isEmpty()
                        && def.autoDismissUpdate
                        && def.autoDismissTeenMode
                        && !def.autoDismissReview
                        && def.autoAgreeLogin
                        && def.autoSwitchPasswordLogin
                        && def.autoFillTotp
                        && !def.customClickOncePerDay
                        && def.excludedCloneUids.isEmpty(),
                "defaults match expected preset values");
        check(def.isAnyEnabled(), "defaults are enabled");

        File dir = Files.createTempDirectory("automacro_test").toFile();
        try {
            CloneAutoMacroPolicy.Config missing = CloneAutoMacroFile.get(dir);
            check(missing.autoSkipSplash && missing.autoLogin && !missing.autoClickCustom && missing.autoDismissUpdate,
                    "missing file yields defaults");

            CloneAutoMacroPolicy.Config saved = CloneAutoMacroFile.save(
                    dir, false, true, true, "签到、我知道了", 999L);
            check(!saved.autoSkipSplash && saved.autoLogin && saved.autoClickCustom
                    && "签到、我知道了".equals(saved.customClickText), "save returns normalized config");

            CloneAutoMacroPolicy.Config loaded = CloneAutoMacroFile.get(dir);
            check(!loaded.autoSkipSplash && loaded.autoLogin && loaded.autoClickCustom
                    && "签到、我知道了".equals(loaded.customClickText), "roundtrip persists cleanly");

            CloneAutoMacroPolicy.Config v2Cfg = new CloneAutoMacroPolicy.Config(
                    true,
                    true,
                    true,
                    "签到",
                    false,
                    true,
                    true,
                    false,
                    false,
                    true,
                    true,
                    Arrays.asList(" w:com.bank.app ", "w:com.pay.app#1", "w:com.bank.app", ""),
                    123456L);
            CloneAutoMacroFile.save(dir, v2Cfg);
            CloneAutoMacroPolicy.Config loadedV2 = CloneAutoMacroFile.get(dir);
            check(!loadedV2.autoDismissUpdate
                            && loadedV2.autoDismissTeenMode
                            && loadedV2.autoDismissReview
                            && !loadedV2.autoAgreeLogin
                            && !loadedV2.autoSwitchPasswordLogin
                            && loadedV2.autoFillTotp
                            && loadedV2.customClickOncePerDay
                            && loadedV2.excludedCloneUids.size() == 2
                            && "w:com.bank.app".equals(loadedV2.excludedCloneUids.get(0))
                            && "w:com.pay.app#1".equals(loadedV2.excludedCloneUids.get(1)),
                    "v2 config roundtrip persists all flags and deduplicates excludedCloneUids");

            check(CloneAutoMacroPolicy.isCloneExcluded(loadedV2, "com.bank.app", 0),
                    "isCloneExcluded matches user 0");
            check(CloneAutoMacroPolicy.isCloneExcluded(loadedV2, "com.pay.app", 1),
                    "isCloneExcluded matches user 1");
            check(!CloneAutoMacroPolicy.isCloneExcluded(loadedV2, "com.pay.app", 0),
                    "isCloneExcluded does not match other instance");

            // 兼容 v1 旧格式
            String v1Json = "{\"v\":1,\"autoSkipSplash\":false,\"autoLogin\":true,\"autoClickCustom\":true,\"customClickText\":\"打卡\",\"updatedAt\":88}";
            try (FileOutputStream out = new FileOutputStream(CloneAutoMacroFile.storeFile(dir))) {
                out.write(v1Json.getBytes(StandardCharsets.UTF_8));
            }
            CloneAutoMacroPolicy.Config upgraded = CloneAutoMacroFile.get(dir);
            check(!upgraded.autoSkipSplash
                            && upgraded.autoLogin
                            && upgraded.autoClickCustom
                            && "打卡".equals(upgraded.customClickText)
                            && upgraded.autoDismissUpdate
                            && upgraded.autoDismissTeenMode
                            && !upgraded.autoDismissReview
                            && upgraded.autoAgreeLogin
                            && upgraded.autoFillTotp,
                    "v1 file upgrades cleanly with v2 defaults");

            try (FileOutputStream out = new FileOutputStream(CloneAutoMacroFile.storeFile(dir))) {
                out.write("not-json".getBytes(StandardCharsets.UTF_8));
            }
            CloneAutoMacroPolicy.Config fallback = CloneAutoMacroFile.get(dir);
            check(fallback.autoSkipSplash && fallback.autoLogin && !fallback.autoClickCustom,
                    "corrupt file falls back safely to defaults");
        } finally {
            deleteRec(dir);
        }
    }

    private static void statsFileChecks() throws Exception {
        File dir = Files.createTempDirectory("automacro_stats_test").toFile();
        try {
            CloneAutoMacroStatsFile.Stats empty = CloneAutoMacroStatsFile.get(dir);
            check(empty.totalHits() == 0L, "missing stats file returns zero counters");

            CloneAutoMacroStatsFile.recordHit(dir, "splash", 100L);
            CloneAutoMacroStatsFile.recordHit(dir, "popup", 200L);
            CloneAutoMacroStatsFile.recordHit(dir, "login", 300L);
            CloneAutoMacroStatsFile.recordHit(dir, "totp", 400L);
            CloneAutoMacroStatsFile.recordHit(dir, "custom", 500L);
            CloneAutoMacroStatsFile.Stats after = CloneAutoMacroStatsFile.get(dir);
            check(after.splashSkipped == 1
                            && after.popupsDismissed == 1
                            && after.autoLogins == 1
                            && after.totpFilled == 1
                            && after.customClicked == 1
                            && after.lastHitAtMs == 500L
                            && after.totalHits() == 5L,
                    "recordHit increments each counter");

            check(!CloneAutoMacroStatsFile.hasCustomClickedOnDay(dir, "w:com.app", "2026-11-29"),
                    "not marked before first custom click");
            CloneAutoMacroStatsFile.markCustomClickedOnDay(dir, "w:com.app", "2026-11-29", 600L);
            check(CloneAutoMacroStatsFile.hasCustomClickedOnDay(dir, "w:com.app", "2026-11-29"),
                    "same day custom click deduped");
            check(!CloneAutoMacroStatsFile.hasCustomClickedOnDay(dir, "w:com.app", "2026-11-30"),
                    "next day custom click allowed again");
            check(CloneAutoMacroStatsFile.get(dir).customClicked == 2L,
                    "markCustomClickedOnDay also increments customClicked");

            CloneAutoMacroStatsFile.Stats cleared = CloneAutoMacroStatsFile.reset(dir);
            check(cleared.totalHits() == 0L && cleared.customDoneDayByUid.isEmpty(),
                    "reset zeroes counters and clears daily state");
        } finally {
            deleteRec(dir);
        }
    }

    private static CloneViewActionPolicy.UiNode node(int idx, String text, String desc, boolean clickable, boolean editable) {
        return new CloneViewActionPolicy.UiNode(idx, "android.widget.TextView", text, desc, "", "", clickable, editable, 0, 0, 100, 40);
    }

    private static CloneViewActionPolicy.UiNode fullNode(
            int idx,
            String text,
            String desc,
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
        return new CloneViewActionPolicy.UiNode(
                idx, "android.view.View", text, desc, hint, viewId,
                clickable, editable, checkable, checked, left, top, right, bottom);
    }

    private static void customTermsAndTargetsChecks() {
        List<String> terms = CloneAutoMacroPolicy.parseCustomTerms(" 签到 ， 我知道了、签到;确认\n领取 ");
        check(terms.size() == 4 && "签到".equals(terms.get(0)) && "领取".equals(terms.get(3)),
                "parseCustomTerms splits Chinese/ASCII delimiters and deduplicates");

        List<CloneViewActionPolicy.UiNode> splashNodes = Arrays.asList(
                node(0, "欢迎来到长句说明点击跳过广告即可设置隐私协议", "", true, false),
                node(1, "跳过", "", true, true),
                node(2, "3s 跳过", "", false, false),
                node(3, "跳过广告", "", true, false));
        CloneViewActionPolicy.UiNode skip = CloneAutoMacroPolicy.findSplashSkipTarget(splashNodes);
        check(skip != null && skip.index == 3, "prefers clickable valid splash skip button");

        CloneViewActionPolicy.UiNode skipEn = CloneAutoMacroPolicy.findSplashSkipTarget(
                Arrays.asList(node(10, "Skip Ad", "", true, false)));
        check(skipEn != null && skipEn.index == 10, "matches English Skip Ad");

        List<CloneViewActionPolicy.UiNode> loginNodes = Arrays.asList(
                node(0, "忘记密码", "", true, false),
                node(1, "立即注册", "", true, false),
                node(2, "切换账号登录", "", true, false),
                node(3, "登录", "", true, true),
                node(4, "立即登录", "", true, false));
        CloneViewActionPolicy.UiNode login = CloneAutoMacroPolicy.findLoginButtonTarget(loginNodes);
        check(login != null && login.index == 4, "rejects forget/register/switch and editable, picks clickable login");

        List<CloneViewActionPolicy.UiNode> customNodes = Arrays.asList(
                node(0, "每日签到中心详细说明页面", "", true, false),
                node(1, "明日再来签到", "", false, false),
                node(2, "我知道了", "", true, false));
        CloneViewActionPolicy.UiNode custom = CloneAutoMacroPolicy.findCustomClickTarget(customNodes, Arrays.asList("签到", "我知道了"));
        check(custom != null && custom.index == 2, "custom click prefers exact clickable match");
    }

    private static void popupDismissChecks() {
        // 更新提醒：无上下文时只匹配显式「暂不更新」，不误点「以后再说」
        CloneViewActionPolicy.UiNode genericLaterNoCtx = CloneAutoMacroPolicy.findUpdateDismissTarget(
                Arrays.asList(node(0, "以后再说", "", true, false)));
        check(genericLaterNoCtx == null, "does not click generic later without update context");

        CloneViewActionPolicy.UiNode explicitSkipUpdate = CloneAutoMacroPolicy.findUpdateDismissTarget(
                Arrays.asList(
                        node(0, "立即更新", "", true, false),
                        node(1, "暂不更新", "", true, false)));
        check(explicitSkipUpdate != null && explicitSkipUpdate.index == 1,
                "explicit skip update works and avoids immediate update");

        CloneViewActionPolicy.UiNode ctxUpdateLater = CloneAutoMacroPolicy.findUpdateDismissTarget(
                Arrays.asList(
                        node(0, "发现新版本 v2.0，建议立即升级", "", false, false),
                        node(1, "立即升级", "", true, false),
                        node(2, "以后再说", "", true, false)));
        check(ctxUpdateLater != null && ctxUpdateLater.index == 2,
                "clicks 以后再说 when update context present");

        // 青少年模式：无上下文不点「我知道了」
        check(CloneAutoMacroPolicy.findTeenModeDismissTarget(
                Arrays.asList(node(0, "我知道了", "", true, false))) == null,
                "teen mode requires context before clicking 我知道了");

        CloneViewActionPolicy.UiNode teenDismiss = CloneAutoMacroPolicy.findTeenModeDismissTarget(
                Arrays.asList(
                        node(0, "开启青少年模式，守护未成年人健康成长", "", false, false),
                        node(1, "进入青少年模式", "", true, false),
                        node(2, "暂不开启", "", true, false)));
        check(teenDismiss != null && teenDismiss.index == 2,
                "clicks 暂不开启 on teen mode popup");

        // 好评与通知权限弹窗
        check(CloneAutoMacroPolicy.findReviewOrNotifyDismissTarget(
                Arrays.asList(node(0, "取消", "", true, false))) == null,
                "review/notify requires context before clicking 取消");

        CloneViewActionPolicy.UiNode reviewDismiss = CloneAutoMacroPolicy.findReviewOrNotifyDismissTarget(
                Arrays.asList(
                        node(0, "喜欢我们的应用吗？给个五星好评吧", "", false, false),
                        node(1, "去好评", "", true, false),
                        node(2, "残忍拒绝", "", true, false)));
        check(reviewDismiss != null && reviewDismiss.index == 2,
                "clicks 残忍拒绝 on rating popup");
    }

    private static void loginUpgradeAndTotpChecks() {
        // 已有密码框时不再触发切换
        List<CloneViewActionPolicy.UiNode> withPwdField = Arrays.asList(
                node(0, "登录", "", false, false),
                fullNode(1, "", "", "请输入密码", "com.app:id/et_pwd", true, true, false, false, 0, 100, 300, 160),
                node(2, "密码登录", "", true, false));
        check(CloneAutoMacroPolicy.hasPasswordInputField(withPwdField), "detects password field");
        check(CloneAutoMacroPolicy.findPasswordLoginSwitchTarget(withPwdField) == null,
                "does not switch when password input already visible");

        // 一键登录页切换到密码登录
        List<CloneViewActionPolicy.UiNode> oneKeyPage = Arrays.asList(
                node(0, "本机号码一键登录", "", true, false),
                node(1, "忘记密码", "", true, false),
                node(2, "密码登录", "", true, false));
        CloneViewActionPolicy.UiNode switchBtn = CloneAutoMacroPolicy.findPasswordLoginSwitchTarget(oneKeyPage);
        check(switchBtn != null && switchBtn.index == 2, "picks 密码登录 on one-key page");

        // 协议勾选：跳过已勾选 CheckBox 与“记住密码”，准确选中协议 CheckBox
        List<CloneViewActionPolicy.UiNode> agreeNodes = Arrays.asList(
                fullNode(0, "记住密码", "", "", "com.app:id/cb_remember", true, false, true, false, 20, 200, 60, 240),
                fullNode(1, "", "", "", "com.app:id/cb_agree", true, false, true, false, 20, 300, 60, 340),
                fullNode(2, "我已阅读并同意《用户协议》和《隐私政策》", "", "", "", true, false, false, false, 70, 300, 500, 340));
        CloneViewActionPolicy.UiNode cb = CloneAutoMacroPolicy.findLoginAgreementCheckbox(agreeNodes);
        check(cb != null && cb.index == 1, "picks unchecked CheckBox near agreement text, ignores remember-password");

        List<CloneViewActionPolicy.UiNode> alreadyChecked = Arrays.asList(
                fullNode(0, "", "", "", "com.app:id/cb_agree", true, false, true, true, 20, 300, 60, 340),
                fullNode(1, "我已阅读并同意《用户协议》", "", "", "", true, false, false, false, 70, 300, 500, 340));
        check(CloneAutoMacroPolicy.findLoginAgreementCheckbox(alreadyChecked) == null,
                "never unchecks an already checked agreement CheckBox");

        List<CloneViewActionPolicy.UiNode> customFallback = Arrays.asList(
                fullNode(0, "", "未勾选协议", "", "com.app:id/checkbox_agree_unchecked", true, false, false, false, 20, 300, 60, 340),
                fullNode(1, "同意《隐私政策》", "", "", "", true, false, false, false, 70, 300, 500, 340));
        CloneViewActionPolicy.UiNode cbFallback = CloneAutoMacroPolicy.findLoginAgreementCheckbox(customFallback);
        check(cbFallback != null && cbFallback.index == 0, "falls back to clickable custom checkbox viewId");

        // 二次协议同意弹窗
        CloneViewActionPolicy.UiNode consentBtn = CloneAutoMacroPolicy.findLoginConsentConfirmTarget(
                Arrays.asList(
                        node(0, "请阅读《用户服务协议》和《隐私政策》", "", false, false),
                        node(1, "不同意", "", true, false),
                        node(2, "同意并登录", "", true, false)));
        check(consentBtn != null && consentBtn.index == 2, "clicks 同意并登录 on consent dialog");

        // 2FA TOTP 信号检测与短信验证码排斥
        List<CloneViewActionPolicy.UiNode> totpNodes = Arrays.asList(
                node(0, "请输入身份验证器中的 6 位动态码", "", false, false),
                fullNode(1, "", "", "6 位验证码", "com.app:id/et_2fa", true, true, false, false, 0, 100, 300, 160),
                node(2, "验证", "", true, false));
        check(CloneAutoMacroPolicy.hasTotpPromptSignal(totpNodes), "detects TOTP prompt signal");
        CloneViewActionPolicy.UiNode otpBtn = CloneAutoMacroPolicy.findOtpSubmitTarget(totpNodes);
        check(otpBtn != null && otpBtn.index == 2, "picks 验证 submit button for TOTP");

        List<CloneViewActionPolicy.UiNode> smsNodes = Arrays.asList(
                node(0, "请输入短信验证码", "", false, false),
                node(1, "获取验证码", "", true, false),
                fullNode(2, "", "", "验证码", "com.app:id/et_otp", true, true, false, false, 0, 100, 300, 160));
        check(!CloneAutoMacroPolicy.hasTotpPromptSignal(smsNodes),
                "rejects SMS verification screens so TOTP is not filled into SMS boxes");
    }

    private static void vaultSelectionChecks() {
        CloneAutoMacroPolicy.VaultCandidate v0 = new CloneAutoMacroPolicy.VaultCandidate("1", "com.tencent.mm", "w:com.tencent.mm", "u0", "p0");
        CloneAutoMacroPolicy.VaultCandidate v1 = new CloneAutoMacroPolicy.VaultCandidate("2", "com.tencent.mm", "w:com.tencent.mm#1", "u1", "p1");
        CloneAutoMacroPolicy.VaultCandidate unbound = new CloneAutoMacroPolicy.VaultCandidate("3", "com.tencent.mm", "", "ug", "pg");
        CloneAutoMacroPolicy.VaultCandidate totpOnly = new CloneAutoMacroPolicy.VaultCandidate("4", "com.totp.app", "w:com.totp.app", "", "", "JBSWY3DPEHPK3PXP");

        CloneAutoMacroPolicy.VaultCandidate hit1 = CloneAutoMacroPolicy.pickVaultEntry("com.tencent.mm", 1, Arrays.asList(v0, v1, unbound));
        check(hit1 != null && "2".equals(hit1.id), "exact cloneUid matches user 1");

        CloneAutoMacroPolicy.VaultCandidate hit2 = CloneAutoMacroPolicy.pickVaultEntry("com.tencent.mm", 2, Arrays.asList(v0, v1, unbound));
        check(hit2 != null && "3".equals(hit2.id), "falls back to unbound entry when exact clone missing");

        CloneAutoMacroPolicy.VaultCandidate ambiguous = CloneAutoMacroPolicy.pickVaultEntry("com.tencent.mm", 2, Arrays.asList(v0, v1));
        check(ambiguous == null, "ambiguous multi-clone without unbound entry returns null");

        CloneAutoMacroPolicy.VaultCandidate boundLeak = CloneAutoMacroPolicy.pickVaultEntry("com.tencent.mm", 0, Arrays.asList(v1));
        check(boundLeak == null, "clone-bound entry for user 1 must not leak to user 0");

        CloneAutoMacroPolicy.VaultCandidate singleUnbound = CloneAutoMacroPolicy.pickVaultEntry("com.tencent.mm", 0, Arrays.asList(unbound));
        check(singleUnbound != null && "3".equals(singleUnbound.id), "unbound entry matches any instance");

        CloneAutoMacroPolicy.VaultCandidate hitTotp = CloneAutoMacroPolicy.pickVaultEntry("com.totp.app", 0, Arrays.asList(totpOnly));
        check(hitTotp != null && "4".equals(hitTotp.id), "TOTP-only vault entry matches");
    }

    private static void hongguoDramaAdChecks() throws Exception {
        // 1. 包名识别
        check(CloneAutoMacroPolicy.isHongguoDramaPackage("com.phoenix.read"), "detects Hongguo free short drama");
        check(CloneAutoMacroPolicy.isHongguoDramaPackage("com.kylin.read"), "detects Hongguo comic drama");
        check(!CloneAutoMacroPolicy.isHongguoDramaPackage("com.tencent.mm"), "rejects unrelated packages");

        // 2. 开屏跳过优先点击
        CloneAutoMacroPolicy.HongguoAdAction splashAct = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.phoenix.read.SplashActivity",
                Arrays.asList(
                        node(0, "红果免费短剧", "", false, false),
                        node(1, "3s 跳过", "", true, false)));
        check(splashAct.type == CloneAutoMacroPolicy.HongguoAdActionType.CLICK
                        && splashAct.target != null
                        && splashAct.target.index == 1
                        && "splash_skip".equals(splashAct.reason),
                "clicks splash skip button on Hongguo launch");

        // 3. 激励广告读秒未结束时：既不点关闭也不上滑，防止奖励中断或误跳
        List<CloneViewActionPolicy.UiNode> countingNodes = Arrays.asList(
                node(0, "15秒后可领奖励", "", false, false),
                fullNode(1, "", "", "", "com.phoenix.read:id/ad_close", true, false, false, false, 960, 40, 1040, 120),
                node(2, "广告", "广告", false, false));
        check(CloneAutoMacroPolicy.hasActiveAdCountdown(countingNodes), "detects active reward countdown");
        check(CloneAutoMacroPolicy.decideHongguoAdAction("com.dragon.read.AdActivity", countingNodes).type
                        == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "waits cleanly while ad countdown still active");

        // 4. 激励读秒完成 / 弹窗关闭：准确点击关闭图标，避开“立即下载”/“反馈”等诱导陷阱
        List<CloneViewActionPolicy.UiNode> finishedNodes = Arrays.asList(
                node(0, "已获得奖励", "", false, false),
                node(1, "立即下载", "", true, false),
                node(2, "反馈", "", true, false),
                fullNode(3, "", "", "", "com.phoenix.read:id/iv_close", true, false, false, false, 960, 40, 1040, 120));
        CloneAutoMacroPolicy.HongguoAdAction closeAct = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.RewardVideoActivity", finishedNodes);
        check(closeAct.type == CloneAutoMacroPolicy.HongguoAdActionType.CLICK
                        && closeAct.target != null
                        && closeAct.target.index == 3,
                "clicks close icon after reward finishes and ignores download/feedback traps");

        // 阅读器底部卡片广告识别为 ad_card_close
        CloneAutoMacroPolicy.HongguoAdAction cardAct = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.phoenix.read.reader.ReaderActivity",
                Arrays.asList(
                        node(0, "广告", "", false, false),
                        fullNode(1, "", "关闭广告", "", "com.phoenix.read:id/close", true, false, false, false, 920, 1600, 990, 1670),
                        node(2, "免费领红包", "", true, false)));
        check(cardAct.type == CloneAutoMacroPolicy.HongguoAdActionType.CLICK
                        && cardAct.target != null
                        && cardAct.target.index == 1
                        && "ad_card_close".equals(cardAct.reason),
                "closes reader bottom card ad with ad_card_close reason");

        // 5. 挽留弹窗：优先点「坚持退出」等放弃项，拒绝「继续看广告」
        CloneAutoMacroPolicy.HongguoAdAction retAct = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.RewardVideoActivity",
                Arrays.asList(
                        node(0, "再看 10 秒即可解锁下一集，确认放弃奖励吗？", "", false, false),
                        node(1, "继续看广告", "", true, false),
                        node(2, "坚持退出", "", true, false)));
        check(retAct.type == CloneAutoMacroPolicy.HongguoAdActionType.CLICK
                        && retAct.target != null
                        && retAct.target.index == 2
                        && "ad_retention_dismiss".equals(retAct.reason),
                "dismisses Hongguo retention popup by choosing 坚持退出");

        // 6. 横屏/竖屏短剧流无关闭按钮时：GKD 同款上滑跳过，同时登录页/输入框界面严禁误滑
        CloneAutoMacroPolicy.HongguoAdAction swipeAct = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.component.shortvideo.impl.ShortSeriesActivity",
                Arrays.asList(
                        node(0, "", "广告", false, false),
                        node(1, "免费看全集 · 上滑继续看", "", false, false)));
        check(swipeAct.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP
                        && "ad_swipe_up".equals(swipeAct.reason),
                "swipes up on ShortSeriesActivity in-stream ad");

        CloneAutoMacroPolicy.HongguoAdAction blockedOnInput = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.component.shortvideo.impl.ShortSeriesActivity",
                Arrays.asList(
                        node(0, "", "广告", false, false),
                        fullNode(1, "", "", "搜索短剧", "et_search", true, true, false, false, 10, 10, 300, 80)));
        check(blockedOnInput.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "never swipes when editable input is visible");

        CloneAutoMacroPolicy.HongguoAdAction blockedOnLogin = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.phoenix.read.LoginActivity",
                Arrays.asList(node(0, "广告", "广告", false, false)));
        check(blockedOnLogin.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "never swipes on login/settings activity");

        // 开屏页无明确「跳过」按钮时，严禁自动上滑或盲点关闭导致卡死
        CloneAutoMacroPolicy.HongguoAdAction splashNoSkip = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.pages.splash.SplashActivity",
                Arrays.asList(
                        node(0, "广告", "广告", false, false),
                        fullNode(1, "", "", "", "com.phoenix.read:id/iv_close", true, false, false, false, 960, 40, 1040, 120)));
        check(splashNoSkip.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "never swipes or blindly clicks iv_close on SplashActivity without explicit skip button");

        CloneAutoMacroPolicy.HongguoAdAction splashWithSkip = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.pages.splash.SplashActivity",
                Arrays.asList(
                        node(0, "广告", "", false, false),
                        fullNode(1, "跳过", "", "", "com.phoenix.read:id/splash_skip", true, false, false, false, 900, 60, 1040, 130)));
        check(splashWithSkip.type == CloneAutoMacroPolicy.HongguoAdActionType.CLICK
                        && "splash_skip".equals(splashWithSkip.reason),
                "still clicks explicit skip button on SplashActivity");

        // 7. 配置 v3 读写、v2 兼容升级与 statsFile hongguo_ad 计数
        File dir = Files.createTempDirectory("hongguo_macro_test").toFile();
        try {
            String v2Json = "{\"v\":2,\"autoSkipSplash\":true,\"autoLogin\":true,\"autoClickCustom\":false,\"updatedAt\":77}";
            try (FileOutputStream out = new FileOutputStream(CloneAutoMacroFile.storeFile(dir))) {
                out.write(v2Json.getBytes(StandardCharsets.UTF_8));
            }
            CloneAutoMacroPolicy.Config upgraded = CloneAutoMacroFile.get(dir);
            check(upgraded.autoSkipHongguoAds, "v2 config upgrades with autoSkipHongguoAds enabled by default");

            CloneAutoMacroPolicy.Config turnedOff = new CloneAutoMacroPolicy.Config(
                    true, true, false, "", true, true, false, true, true, true, false,
                    Arrays.<String>asList(), false, 88L);
            CloneAutoMacroFile.save(dir, turnedOff);
            check(!CloneAutoMacroFile.get(dir).autoSkipHongguoAds, "v3 config persists autoSkipHongguoAds=false");

            CloneAutoMacroStatsFile.recordHit(dir, "hongguo_ad", 900L);
            CloneAutoMacroStatsFile.Stats st = CloneAutoMacroStatsFile.get(dir);
            check(st.hongguoAdsSkipped == 1L && st.totalHits() == 1L, "hongguo_ad increments hongguoAdsSkipped and totalHits");
        } finally {
            deleteRec(dir);
        }

        // 8. 直播引流广告（截图同款与无引导语变体）
        CloneAutoMacroPolicy.HongguoAdAction liveScreenshotAct = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.ss.android.ugc.aweme.live.LivePlayActivity",
                Arrays.asList(
                        node(0, "点击进入直播间", "", true, false),
                        node(1, "直播中", "", false, false),
                        node(2, "开心零食厂家直营", "", false, false),
                        node(3, "讲解中 | 忠厚青提栀子草莓牛奶200... 已售29.7万+件", "", false, false),
                        node(4, "上滑继续看短剧", "", false, false)));
        check(liveScreenshotAct.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP
                        && "ad_live_swipe_up".equals(liveScreenshotAct.reason),
                "swipes up on Hongguo livestream ad with screenshot cues");

        CloneAutoMacroPolicy.HongguoAdAction liveNoPromptAct = CloneAutoMacroPolicy.decideHongguoAdAction(
                "",
                Arrays.asList(
                        node(0, "直播中", "", false, false),
                        node(1, "点击进入直播间", "", true, false),
                        node(2, "已售29.7万+件", "", false, false)));
        check(liveNoPromptAct.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP
                        && "ad_live_swipe_up".equals(liveNoPromptAct.reason),
                "swipes up on livestream ad even without 上滑继续看短剧 prompt");

        // 9. 非精确广告角标（穿山甲/字节 Stub Activity）
        CloneAutoMacroPolicy.HongguoAdAction pangleBadgeAct = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.bytedance.sdk.openadsdk.stub.activity.Stub_Standard_Portrait_Activity",
                Arrays.asList(
                        node(0, "广告 · 品牌推广", "", false, false),
                        node(1, "了解更多", "", true, false)));
        check(pangleBadgeAct.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP
                        && "ad_swipe_up".equals(pangleBadgeAct.reason),
                "swipes up on 广告 · 品牌推广 in Pangle Stub activity");

        CloneAutoMacroPolicy.HongguoAdAction featuredAdAct = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.bytedance.sdk.openadsdk.stub.activity.Stub_Standard_Portrait_Activity",
                Arrays.asList(node(0, "精选广告", "", false, false)));
        check(featuredAdAct.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP,
                "swipes up on 精选广告 badge");

        // 10. 负向护栏：免广告/去广告 与 底部导航栏主页不误滑
        CloneAutoMacroPolicy.HongguoAdAction freeAdGuard = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.component.shortvideo.impl.ShortSeriesActivity",
                Arrays.asList(
                        node(0, "免广告", "", true, false),
                        node(1, "去广告看全集", "", true, false)));
        check(freeAdGuard.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "never swipes on 免广告 or 去广告 labels");

        CloneAutoMacroPolicy.HongguoAdAction homeTabsGuard = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.pages.main.MainActivity",
                Arrays.asList(
                        node(0, "剧场", "", true, false),
                        node(1, "福利", "", true, false),
                        node(2, "我的", "", true, false),
                        node(3, "广告", "", false, false)));
        check(homeTabsGuard.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "never swipes when bottom navigation tabs are visible");

        // 11. 穿山甲关闭按钮（| 跳过、tt_reward_full_skip、2K 屏 220x220 close）与 logo 防误触
        CloneAutoMacroPolicy.HongguoAdAction panglePipeSkip = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.bytedance.sdk.openadsdk.stub.activity.Stub_Standard_Portrait_Activity",
                Arrays.asList(
                        node(0, "广告", "", false, false),
                        node(1, "| 跳过", "", true, false)));
        check(panglePipeSkip.type == CloneAutoMacroPolicy.HongguoAdActionType.CLICK
                        && panglePipeSkip.target != null
                        && panglePipeSkip.target.index == 1
                        && "ad_close_btn".equals(panglePipeSkip.reason),
                "clicks | 跳过 close button on Pangle ad");

        CloneAutoMacroPolicy.HongguoAdAction rewardSkipId = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.bytedance.sdk.openadsdk.activity.TTRewardVideoActivity",
                Arrays.asList(
                        node(0, "广告", "", false, false),
                        fullNode(1, "", "", "", "com.phoenix.read:id/tt_reward_full_skip", true, false, false, false, 900, 40, 1020, 110)));
        check(rewardSkipId.type == CloneAutoMacroPolicy.HongguoAdActionType.CLICK
                        && rewardSkipId.target != null
                        && rewardSkipId.target.index == 1,
                "clicks tt_reward_full_skip close target");

        CloneAutoMacroPolicy.HongguoAdAction close2kBtn = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.AdActivity",
                Arrays.asList(
                        node(0, "广告", "", false, false),
                        fullNode(1, "", "", "", "com.phoenix.read:id/close", true, false, false, false, 1180, 40, 1400, 260)));
        check(close2kBtn.type == CloneAutoMacroPolicy.HongguoAdActionType.CLICK
                        && close2kBtn.target != null
                        && close2kBtn.target.index == 1,
                "clicks 220x220 close button on 2K screen");

        CloneAutoMacroPolicy.HongguoAdAction closedLogoGuard = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.pages.splash.SplashActivity",
                Arrays.asList(
                        node(0, "广告", "", false, false),
                        fullNode(1, "", "", "", "com.phoenix.read:id/tt_ad_closed_page_logo", true, false, false, false, 40, 1800, 120, 1880)));
        check(closedLogoGuard.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "never clicks tt_ad_closed_page_logo");

        // 12. 开屏「点击跳过」匹配
        CloneAutoMacroPolicy.HongguoAdAction clickSplashAct = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.phoenix.read.SplashActivity",
                Arrays.asList(node(0, "点击跳过", "", true, false)));
        check(clickSplashAct.type == CloneAutoMacroPolicy.HongguoAdActionType.CLICK
                        && "splash_skip".equals(clickSplashAct.reason),
                "clicks 点击跳过 on SplashActivity");

        // 13. 开屏同时检查 contentDesc 与 viewId 兜底，且不误伤激励广告 viewId
        CloneViewActionPolicy.UiNode splashDescMatch = CloneAutoMacroPolicy.findSplashSkipTarget(
                Arrays.asList(node(0, "3s", "跳过广告", true, false)));
        check(splashDescMatch != null && splashDescMatch.index == 0,
                "findSplashSkipTarget checks contentDesc even when text is non-empty");

        CloneViewActionPolicy.UiNode splashViewIdMatch = CloneAutoMacroPolicy.findSplashSkipTarget(
                Arrays.asList(fullNode(1, "", "", "", "com.phoenix.read:id/tt_splash_skip_btn", true, false, false, false, 900, 40, 1020, 110)));
        check(splashViewIdMatch != null && splashViewIdMatch.index == 1,
                "findSplashSkipTarget matches tt_splash_skip_btn by viewId");

        CloneViewActionPolicy.UiNode rewardSkipNotSplash = CloneAutoMacroPolicy.findSplashSkipTarget(
                Arrays.asList(fullNode(2, "", "", "", "com.phoenix.read:id/tt_reward_full_skip", true, false, false, false, 900, 40, 1020, 110)));
        check(rewardSkipNotSplash == null,
                "findSplashSkipTarget never treats tt_reward_full_skip as splash_skip");

        CloneViewActionPolicy.UiNode adPrefixSkip = CloneAutoMacroPolicy.findSplashSkipTarget(
                Arrays.asList(
                        node(0, "广告 | 跳过", "", true, false),
                        node(1, "跳过 | 广告", "", true, false)));
        check(adPrefixSkip != null && adPrefixSkip.index == 0,
                "findSplashSkipTarget matches 广告 | 跳过");
        CloneViewActionPolicy.UiNode adSuffixSkip = CloneAutoMacroPolicy.findSplashSkipTarget(
                Arrays.asList(node(1, "跳过 | 广告", "", true, false)));
        check(adSuffixSkip != null && adSuffixSkip.index == 1,
                "findSplashSkipTarget matches 跳过 | 广告");

        // 14. 关闭按钮同时检查 contentDesc（即使 text="5s"）
        CloneAutoMacroPolicy.HongguoAdAction closeDescAction = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.bytedance.sdk.openadsdk.activity.TTRewardVideoActivity",
                Arrays.asList(
                        node(0, "广告", "", false, false),
                        node(1, "5s", "关闭广告", true, false)));
        check(closeDescAction.type == CloneAutoMacroPolicy.HongguoAdActionType.CLICK
                        && closeDescAction.target != null
                        && closeDescAction.target.index == 1,
                "clicks close target when contentDesc=关闭广告 and text=5s");

        // 15. 直播引流广告含普通评论输入框时仍上滑，搜索输入框仍拦截
        CloneAutoMacroPolicy.HongguoAdAction liveWithCommentInput = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.ss.android.ugc.aweme.live.LivePlayActivity",
                Arrays.asList(
                        node(0, "点击进入直播间", "", true, false),
                        node(1, "上滑继续看短剧", "", false, false),
                        fullNode(2, "", "", "说点什么...", "et_comment", true, true, false, false, 20, 1800, 500, 1880)));
        check(liveWithCommentInput.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP
                        && "ad_live_swipe_up".equals(liveWithCommentInput.reason),
                "swipes up on livestream ad even with non-search comment EditText");

        CloneAutoMacroPolicy.HongguoAdAction liveWithSearchInput = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.ss.android.ugc.aweme.live.LivePlayActivity",
                Arrays.asList(
                        node(0, "点击进入直播间", "", true, false),
                        node(1, "上滑继续看短剧", "", false, false),
                        fullNode(2, "", "", "搜索短剧", "et_search", true, true, false, false, 20, 100, 500, 180)));
        check(liveWithSearchInput.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "still blocks swipe up when search EditText is visible");

        // 16. 渠道后缀包名识别
        check(CloneAutoMacroPolicy.isHongguoDramaPackage("com.phoenix.read.lite"),
                "detects channel-suffixed Hongguo package com.phoenix.read.lite");

        // 17. 无「点击进入直播间」的直播间广告（如第二张截图：直播中 + XXX正在直播 + 讲解中/已售 + 上滑继续看短剧）
        CloneAutoMacroPolicy.HongguoAdAction liveNoEnterBtn = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.component.shortvideo.impl.ShortSeriesActivity",
                Arrays.asList(
                        node(0, "直播中", "", false, false),
                        node(1, "@妙妙玩具坊", "", false, false),
                        node(2, "妙妙玩具坊正在直播", "", false, false),
                        node(3, "讲解中 | 超大号！可爱趴趴猪毛绒玩具... 已售5.6万+件", "", false, false),
                        node(4, "上滑继续看短剧", "", false, false)));
        check(liveNoEnterBtn.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP
                        && "ad_live_swipe_up".equals(liveNoEnterBtn.reason),
                "swipes up on livestream ad without 点击进入直播间 button");

        // 18. 极简直播广告（仅含「直播中」+「XXX正在直播」，无导航栏且无其它字段）
        CloneAutoMacroPolicy.HongguoAdAction liveMinimal = CloneAutoMacroPolicy.decideHongguoAdAction(
                "",
                Arrays.asList(
                        node(0, "直播中", "", false, false),
                        node(1, "妙妙玩具坊正在直播", "", false, false)));
        check(liveMinimal.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP
                        && "ad_live_swipe_up".equals(liveMinimal.reason),
                "swipes up on minimal livestream ad with 直播中 and 正在直播");

        // 19. 首页/剧场带底部导航栏时，即便列表卡片有「直播中」「正在直播」也不误滑
        CloneAutoMacroPolicy.HongguoAdAction liveOnHomeTabs = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.pages.main.MainActivity",
                Arrays.asList(
                        node(0, "剧场", "", true, false),
                        node(1, "福利", "", true, false),
                        node(2, "我的", "", true, false),
                        node(3, "直播中", "", false, false),
                        node(4, "妙妙玩具坊正在直播", "", false, false)));
        check(liveOnHomeTabs.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "does not swipe up on home tabs with livestream thumbnail");

        // 20. 直播广告卡片上存在可点击的 dismiss/skip 控件时不被误劫持，仍优先上滑跳过
        CloneAutoMacroPolicy.HongguoAdAction liveNotHijackedByDismiss = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.component.shortvideo.impl.ShortSeriesActivity",
                Arrays.asList(
                        node(0, "广告", "", false, false),
                        node(1, "妙妙玩具坊正在直播", "", false, false),
                        fullNode(2, "", "", "", "com.phoenix.read:id/iv_dismiss", true, false, false, false, 960, 40, 1040, 120)));
        check(liveNotHijackedByDismiss.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP
                        && "ad_live_swipe_up".equals(liveNotHijackedByDismiss.reason),
                "prioritizes ad_live_swipe_up over stray iv_dismiss on livestream ad");

        // 21. 「N秒后可跳过 / 可滑动跳过 / 可关闭」在倒计时未归零前不得提前判定完成
        check(CloneAutoMacroPolicy.parseHongguoCountdownSeconds(Arrays.asList(
                        node(0, "5秒后可跳过", "", false, false),
                        node(1, "广告", "", false, false))) == 5,
                "parses 5s countdown from 5秒后可跳过");
        check(CloneAutoMacroPolicy.parseHongguoCountdownSeconds(Arrays.asList(
                        node(0, "10秒后可滑动跳过", "", false, false),
                        node(1, "广告", "", false, false))) == 10,
                "parses 10s countdown from 10秒后可滑动跳过");
        CloneAutoMacroPolicy.HongguoAdAction waitSkipPhase = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.ad.AdActivity",
                Arrays.asList(
                        node(0, "5秒后可跳过", "", false, false),
                        node(1, "上滑继续看短剧", "", false, false)));
        check(waitSkipPhase.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "waits while 5秒后可跳过 is still counting down");
        CloneAutoMacroPolicy.HongguoAdAction waitClosePhase = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.ad.AdActivity",
                Arrays.asList(
                        node(0, "5秒后可关闭", "", false, false),
                        fullNode(1, "", "关闭", "", "", true, false, false, false, 960, 40, 1040, 120)));
        check(waitClosePhase.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "waits while 5秒后可关闭 is still counting down");

        // 22. 多样化倒计时格式识别：秒后可上滑、需看N秒、剩余MM:SS、非关闭按钮上的独立 Ns 胶囊
        check(CloneAutoMacroPolicy.parseHongguoCountdownSeconds(Arrays.asList(
                        node(0, "5秒后可上滑", "", false, false),
                        node(1, "广告", "", false, false))) == 5,
                "parses 5s countdown from 5秒后可上滑");
        check(CloneAutoMacroPolicy.parseHongguoCountdownSeconds(Arrays.asList(
                        node(0, "需看12秒", "", false, false),
                        node(1, "广告", "", false, false))) == 12,
                "parses 12s countdown from 需看12秒");
        check(CloneAutoMacroPolicy.parseHongguoCountdownSeconds(Arrays.asList(
                        node(0, "剩余 00:08", "", false, false),
                        node(1, "广告", "", false, false))) == 8,
                "parses 8s countdown from 剩余 00:08");
        check(CloneAutoMacroPolicy.parseHongguoCountdownSeconds(Arrays.asList(
                        node(0, "7s", "", false, false),
                        node(1, "广告", "", false, false))) == 7,
                "parses 7s countdown from standalone non-close pill");

        // 23. 倒计时归零（「0s后可跳过」/「0秒」）不再阻塞上滑
        check(CloneAutoMacroPolicy.parseHongguoCountdownSeconds(Arrays.asList(
                        node(0, "0s后可跳过", "", false, false),
                        node(1, "广告", "", false, false))) == 0,
                "treats 0s后可跳过 as 0 remaining seconds");
        CloneAutoMacroPolicy.HongguoAdAction zeroCountdownSwipe = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.ad.AdActivity",
                Arrays.asList(
                        node(0, "0s后可跳过", "", false, false),
                        node(1, "上滑继续看短剧", "", false, false),
                        node(2, "广告", "", false, false)));
        check(zeroCountdownSwipe.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP
                        && "ad_swipe_up".equals(zeroCountdownSwipe.reason),
                "swipes up once countdown reaches 0s");

        // 24. 倒计时完成后出现「上滑继续」「可上滑」触发上滑
        CloneAutoMacroPolicy.HongguoAdAction postCountdownPrompt = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.ad.AdActivity",
                Arrays.asList(
                        node(0, "广告", "", false, false),
                        node(1, "可上滑", "", false, false)));
        check(postCountdownPrompt.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP
                        && "ad_swipe_up".equals(postCountdownPrompt.reason),
                "swipes up on 可上滑 prompt");

        // 25. 用户主动点进真实直播间（含「说点什么」等互动控件且无「上滑继续看/点击进入直播间」）绝不误滑
        CloneAutoMacroPolicy.HongguoAdAction realLiveRoom = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.ss.android.ugc.aweme.live.LivePlayActivity",
                Arrays.asList(
                        node(0, "直播中", "", false, false),
                        node(1, "正在直播", "", false, false),
                        node(2, "送礼物", "", true, false),
                        fullNode(3, "", "", "说点什么...", "et_live_chat", true, true, false, false, 20, 2100, 600, 2200)));
        check(realLiveRoom.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "does not swipe inside real interactive livestream room");

        // 26. 打开评论/倍速弹窗遮罩时（且无上滑引导）绝不误滑
        CloneAutoMacroPolicy.HongguoAdAction commentsModalGuard = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.ad.AdActivity",
                Arrays.asList(
                        node(0, "广告", "", false, false),
                        node(1, "全部评论(128)", "", false, false),
                        node(2, "写评论...", "", true, false)));
        check(commentsModalGuard.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "does not swipe while comment/speed modal sheet is open");

        // 27. 普通短剧正片带「选集」「追剧」即便角落出现主播头像「直播中」角标也绝不误滑
        CloneAutoMacroPolicy.HongguoAdAction normalEpisodeWithLiveBadge = CloneAutoMacroPolicy.decideHongguoAdAction(
                "com.dragon.read.component.shortvideo.impl.ShortSeriesActivity",
                Arrays.asList(
                        node(0, "第5集", "", false, false),
                        node(1, "选集", "", true, false),
                        node(2, "追剧", "", true, false),
                        node(3, "直播中", "", false, false)));
        check(normalEpisodeWithLiveBadge.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE,
                "does not swipe normal drama episode with 选集+追剧 even when avatar shows 直播中");
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failed++;
        }
    }
}
