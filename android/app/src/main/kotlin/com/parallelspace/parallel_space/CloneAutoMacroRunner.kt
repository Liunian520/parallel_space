package com.parallelspace.parallel_space

import android.content.Context
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 分身默认开启自动宏执行器（免无障碍、基于宿主 -> 容器直连 Bridge）：
 * - 启动分身时自动后台轮询窗口就绪并按配置执行：
 *   1. 自动跳过开屏广告 / 引导「跳过」按钮
 *   2. 自动关闭更新提醒 / 青少年模式 / 好评与通知弹窗
 *   3. 自动登录完整链路（切换密码登录 -> 勾选协议 -> 填入密码登录 -> 二次同意 -> 填入 2FA 动态码）
 *   4. 按需自动点击用户设定的按钮文字（支持每日一次）
 *   5. 针对红果免费短剧 / 红果漫剧在前台播放期间持续守护，自动点击关闭与上滑跳过广告
 * - 支持按 (pkg, userId) 排除指定分身，且全程不写入任何账号/密码/密钥/验证码明文至日志。
 */
object CloneAutoMacroRunner {
    private const val USER_TOUCH_QUIET_MS = 550L
    private const val USER_MOVE_QUIET_MS = 650L
    private const val USER_INTERRUPTED_BACKOFF_MS = 1500L
    private const val POST_SWIPE_SETTLE_LOCK_MS = 1150L
    private const val HONGGUO_SWIPE_DURATION_MS = 180L

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ae-auto-macro").apply { isDaemon = true }
    }
    private val hongguoExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ae-hongguo-ad").apply { isDaemon = true }
    }
    private val generation = AtomicLong(0L)
    private val hongguoLock = Any()
    @Volatile private var watchedHongguoTarget: CloneViewBridge.ForegroundClone? = null
    @Volatile private var hongguoLaunchGraceUntilMs = 0L
    @Volatile private var hongguoTask: ScheduledFuture<*>? = null
    @Volatile private var countdownWakeTask: ScheduledFuture<*>? = null
    @Volatile private var lastHongguoActionAtMs = 0L
    @Volatile private var lastHongguoDumpAtMs = 0L
    @Volatile private var lastHongguoActionSig = ""
    @Volatile private var lastCountdownSec = 0
    @Volatile private var countdownTargetKey = ""
    @Volatile private var countdownExpiryAtMs = 0L
    @Volatile private var userPauseUntilUptimeMs = 0L
    @Volatile private var postSwipeLockUntilUptimeMs = 0L
    @Volatile private var lastSwipedCardFp = ""
    @Volatile private var sameCardSwipeCount = 0

    private fun clearCountdownStateLocked() {
        countdownWakeTask?.cancel(false)
        countdownWakeTask = null
        lastCountdownSec = 0
        countdownTargetKey = ""
        countdownExpiryAtMs = 0L
    }

    private fun resetHongguoInteractionStateLocked() {
        userPauseUntilUptimeMs = 0L
        postSwipeLockUntilUptimeMs = 0L
        lastSwipedCardFp = ""
        sameCardSwipeCount = 0
    }

    fun onCloneLaunched(ctx: Context, pkg: String, userId: Int) {
        val cleanPkg = pkg.trim()
        if (cleanPkg.isEmpty()) return
        val uid = userId.coerceAtLeast(0)
        val appCtx = ctx.applicationContext ?: ctx
        if (CloneCompatModePolicy.shouldSkipOptionalHooks(CloneCompatModeFile.getEffective(appCtx.filesDir, cleanPkg, uid))) {
            return
        }
        val myGen = generation.incrementAndGet()
        executor.execute {
            runCatching { executeForLaunch(appCtx, cleanPkg, uid, myGen) }
        }
        if (CloneAutoMacroPolicy.isHongguoDramaPackage(cleanPkg)) {
            hongguoLaunchGraceUntilMs = System.currentTimeMillis() + 12_000L
            onCloneForegroundChanged(appCtx, CloneViewBridge.ForegroundClone(cleanPkg, uid, 0))
        }
    }

    /** 宿主感知分身前后台变化：仅当红果短剧/漫剧处于前台且未被排除时开启轻量轮询，切回桌面立刻停表。 */
    fun onCloneForegroundChanged(ctx: Context?, fg: CloneViewBridge.ForegroundClone?) {
        if (ctx == null || fg == null || !CloneAutoMacroPolicy.isHongguoDramaPackage(fg.pkg)) {
            stopHongguoWatcher()
            return
        }
        val appCtx = ctx.applicationContext ?: ctx
        if (CloneCompatModePolicy.shouldSkipOptionalHooks(CloneCompatModeFile.getEffective(appCtx.filesDir, fg.pkg, fg.userId))) {
            stopHongguoWatcher()
            return
        }
        val cfg = CloneAutoMacroFile.get(appCtx.filesDir)
        if (!cfg.autoSkipHongguoAds || CloneAutoMacroPolicy.isCloneExcluded(cfg, fg.pkg, fg.userId)) {
            stopHongguoWatcher()
            return
        }
        synchronized(hongguoLock) {
            val prev = watchedHongguoTarget
            if (prev == null || prev.pkg != fg.pkg || prev.userId != fg.userId) {
                lastHongguoActionSig = ""
                clearCountdownStateLocked()
                resetHongguoInteractionStateLocked()
            }
            if (fg.pid > 0) {
                hongguoLaunchGraceUntilMs = 0L
            }
            watchedHongguoTarget = fg
            val curTask = hongguoTask
            if (curTask == null || curTask.isCancelled || curTask.isDone) {
                hongguoTask = hongguoExecutor.scheduleWithFixedDelay(
                    { runCatching { tickHongguoWatcher(appCtx) } },
                    1000L,
                    350L,
                    TimeUnit.MILLISECONDS,
                )
            }
        }
    }

    private fun stopHongguoWatcher() {
        synchronized(hongguoLock) {
            watchedHongguoTarget = null
            hongguoLaunchGraceUntilMs = 0L
            hongguoTask?.cancel(false)
            hongguoTask = null
            clearCountdownStateLocked()
            resetHongguoInteractionStateLocked()
        }
    }

    private fun scheduleCountdownWakeLocked(
        ctx: Context,
        targetKey: String,
        remSec: Int,
        nowWallMs: Long,
    ) {
        val prevSec = lastCountdownSec
        val existing = countdownWakeTask
        val hasActiveTask = existing != null && !existing.isDone && !existing.isCancelled
        val sameTarget = countdownTargetKey == targetKey
        if (sameTarget && hasActiveTask && remSec == prevSec) {
            return
        }
        lastCountdownSec = remSec
        countdownTargetKey = targetKey
        countdownExpiryAtMs = nowWallMs + remSec * 1000L
        countdownWakeTask?.cancel(false)
        val delayMs = ((remSec * 1000L) + 120L).coerceIn(250L, 65_000L)
        countdownWakeTask = hongguoExecutor.schedule(
            {
                synchronized(hongguoLock) {
                    countdownWakeTask = null
                    val cur = watchedHongguoTarget ?: return@synchronized
                    if ("${cur.pkg}#${cur.userId}" != targetKey) return@synchronized
                }
                runCatching { evaluateHongguoImmediate(ctx, targetKey) }
            },
            delayMs,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun evaluateHongguoImmediate(ctx: Context, expectedKey: String) {
        val cur = watchedHongguoTarget ?: return
        if ("${cur.pkg}#${cur.userId}" != expectedKey) return
        evaluateHongguoWatcher(ctx, bypassDumpThrottle = true)
    }

    private fun tickHongguoWatcher(ctx: Context) {
        evaluateHongguoWatcher(ctx, bypassDumpThrottle = false)
    }

    private fun evaluateHongguoWatcher(ctx: Context, bypassDumpThrottle: Boolean) {
        val target = watchedHongguoTarget ?: run {
            stopHongguoWatcher()
            return
        }
        val liveFg = CloneViewBridge.foregroundClone()
        if (liveFg == null || liveFg.pkg != target.pkg || liveFg.userId != target.userId) {
            val inLaunchGrace = liveFg == null &&
                target.pid == 0 &&
                System.currentTimeMillis() < hongguoLaunchGraceUntilMs
            if (!inLaunchGrace) {
                stopHongguoWatcher()
            }
            return
        }
        val cfg = CloneAutoMacroFile.get(ctx.filesDir)
        if (!cfg.autoSkipHongguoAds || CloneAutoMacroPolicy.isCloneExcluded(cfg, target.pkg, target.userId)) {
            stopHongguoWatcher()
            return
        }
        val nowUptime = SystemClock.uptimeMillis()
        if (nowUptime < userPauseUntilUptimeMs || nowUptime < postSwipeLockUntilUptimeMs) {
            return
        }
        val nowBeforeDump = System.currentTimeMillis()
        if (nowBeforeDump - lastHongguoActionAtMs < 700L) return
        val targetKey = "${target.pkg}#${target.userId}"
        val nearExpiry = countdownTargetKey == targetKey &&
            countdownExpiryAtMs > 0L &&
            (countdownExpiryAtMs - nowBeforeDump) <= 2500L &&
            (nowBeforeDump - countdownExpiryAtMs) <= 2500L
        val minDumpMs = if (nearExpiry) 280L else 450L
        if (!bypassDumpThrottle && nowBeforeDump - lastHongguoDumpAtMs < minDumpMs) return
        lastHongguoDumpAtMs = nowBeforeDump

        val dump = CloneViewBridge.dumpCloneUiFromHost(ctx, target.pkg, target.userId)
        if (dump["ok"] != true) return

        val userTouching = dump["userTouching"] == true
        val msSinceTouch = (dump["msSinceUserTouch"] as? Number)?.toLong() ?: -1L
        val msSinceMove = (dump["msSinceUserMove"] as? Number)?.toLong() ?: -1L
        if (HostAutoMacroPolicy.shouldYieldToRecentUserTouch(
                userTouching,
                msSinceTouch,
                msSinceMove,
                USER_TOUCH_QUIET_MS,
                USER_MOVE_QUIET_MS,
            )
        ) {
            val pauseUntil = SystemClock.uptimeMillis() + USER_TOUCH_QUIET_MS
            synchronized(hongguoLock) {
                clearCountdownStateLocked()
                userPauseUntilUptimeMs = maxOf(userPauseUntilUptimeMs, pauseUntil)
            }
            return
        }

        val activity = dump["activity"]?.toString() ?: ""
        val nodes = parseUiNodes(dump["nodes"])
        val action = CloneAutoMacroPolicy.decideHongguoAdAction(activity, nodes)
        if (action.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE) {
            val remSec = CloneAutoMacroPolicy.parseHongguoCountdownSeconds(nodes)
            val nowWall = System.currentTimeMillis()
            synchronized(hongguoLock) {
                if (remSec > 0) {
                    scheduleCountdownWakeLocked(ctx, targetKey, remSec, nowWall)
                } else {
                    clearCountdownStateLocked()
                    lastSwipedCardFp = ""
                    sameCardSwipeCount = 0
                }
            }
            return
        }

        synchronized(hongguoLock) {
            clearCountdownStateLocked()
        }
        val nowMs = System.currentTimeMillis()
        val uptimeNow = SystemClock.uptimeMillis()
        val sig = "${action.type.name}:${action.reason}:${action.target?.viewId ?: ""}:${action.target?.text ?: ""}"

        when (action.type) {
            CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP -> {
                val cardFp = HostAutoMacroPolicy.buildHongguoAdFingerprint(nodes)
                val canSwipe = HostAutoMacroPolicy.canExecuteHongguoSwipe(
                    uptimeNow,
                    userPauseUntilUptimeMs,
                    postSwipeLockUntilUptimeMs,
                    cardFp,
                    lastSwipedCardFp,
                    sameCardSwipeCount,
                    nowMs,
                    lastHongguoActionAtMs,
                )
                if (!canSwipe) return

                val swipeRes = CloneViewBridge.swipeCloneFromHost(
                    ctx,
                    target.pkg,
                    target.userId,
                    0.5f,
                    0.78f,
                    0.5f,
                    0.22f,
                    HONGGUO_SWIPE_DURATION_MS,
                )
                if (swipeRes["ok"] != true) {
                    if (swipeRes["reason"] == "user_touching") {
                        val pauseUntil = SystemClock.uptimeMillis() + USER_INTERRUPTED_BACKOFF_MS
                        synchronized(hongguoLock) {
                            userPauseUntilUptimeMs = maxOf(userPauseUntilUptimeMs, pauseUntil)
                        }
                    }
                    return
                }
                val doneWall = System.currentTimeMillis()
                val doneUptime = SystemClock.uptimeMillis()
                lastHongguoActionAtMs = doneWall
                lastHongguoActionSig = sig
                synchronized(hongguoLock) {
                    postSwipeLockUntilUptimeMs = maxOf(
                        postSwipeLockUntilUptimeMs,
                        doneUptime + HONGGUO_SWIPE_DURATION_MS + POST_SWIPE_SETTLE_LOCK_MS,
                    )
                    if (cardFp.isNotEmpty() && cardFp == lastSwipedCardFp) {
                        sameCardSwipeCount++
                    } else {
                        lastSwipedCardFp = cardFp
                        sameCardSwipeCount = 1
                    }
                }
                CloneAutoMacroStatsFile.recordHit(ctx.filesDir, "hongguo_ad", doneWall)
                ToolboxCrashLog.append(
                    ctx,
                    "INFO",
                    "auto_macro hongguo_${action.reason} pkg=${target.pkg} userId=${target.userId}",
                )
            }
            CloneAutoMacroPolicy.HongguoAdActionType.CLICK -> {
                if (HostAutoMacroPolicy.isDuplicateAction(sig, lastHongguoActionSig, nowMs, lastHongguoActionAtMs, 2200L)) {
                    return
                }
                val n = action.target ?: return
                val res = clickTargetNodeWithRes(
                    ctx,
                    target.pkg,
                    target.userId,
                    n,
                    preferTap = true,
                    yieldUserTouch = true,
                )
                if (res["ok"] != true) {
                    if (res["reason"] == "user_touching") {
                        val pauseUntil = SystemClock.uptimeMillis() + USER_INTERRUPTED_BACKOFF_MS
                        synchronized(hongguoLock) {
                            userPauseUntilUptimeMs = maxOf(userPauseUntilUptimeMs, pauseUntil)
                        }
                    }
                    return
                }
                val doneWall = System.currentTimeMillis()
                lastHongguoActionAtMs = doneWall
                lastHongguoActionSig = sig
                CloneAutoMacroStatsFile.recordHit(ctx.filesDir, "hongguo_ad", doneWall)
                ToolboxCrashLog.append(
                    ctx,
                    "INFO",
                    "auto_macro hongguo_${action.reason} pkg=${target.pkg} userId=${target.userId}",
                )
            }
            CloneAutoMacroPolicy.HongguoAdActionType.NONE -> {
            }
        }
    }

    private fun executeForLaunch(ctx: Context, pkg: String, userId: Int, myGen: Long) {
        val cfg = CloneAutoMacroFile.get(ctx.filesDir)
        if (!cfg.isAnyEnabled()) return
        if (CloneAutoMacroPolicy.isCloneExcluded(cfg, pkg, userId)) return

        val matchedEntry = if (cfg.autoLogin && !VaultStore.isLocked(ctx)) {
            val candidates = VaultStore.list(ctx).map { e ->
                CloneAutoMacroPolicy.VaultCandidate(e.id, e.pkg, e.cloneUid, e.username, e.password, e.totp)
            }
            CloneAutoMacroPolicy.pickVaultEntry(pkg, userId, candidates)
        } else {
            null
        }
        val customTerms = if (cfg.autoClickCustom) {
            CloneAutoMacroPolicy.parseCustomTerms(cfg.customClickText)
        } else {
            emptyList()
        }

        val cloneUid = CloneAutoMacroPolicy.targetCloneUid(pkg, userId)
        val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        val hasLoginCreds = matchedEntry != null &&
            (matchedEntry.username.isNotEmpty() || matchedEntry.password.isNotEmpty())
        val hasTotpSecret = matchedEntry != null && matchedEntry.totp.isNotEmpty()

        var skipDone = !cfg.autoSkipSplash
        var updateDismissDone = !cfg.autoDismissUpdate
        var teenDismissDone = !cfg.autoDismissTeenMode
        var reviewDismissDone = !cfg.autoDismissReview
        var switchPwdDone = !cfg.autoLogin || !cfg.autoSwitchPasswordLogin || !hasLoginCreds
        var agreeCheckedDone = !cfg.autoLogin || !cfg.autoAgreeLogin || !hasLoginCreds
        var loginDone = !cfg.autoLogin || !hasLoginCreds
        var consentConfirmDone = !cfg.autoLogin || !cfg.autoAgreeLogin || !hasLoginCreds
        var totpDone = !cfg.autoLogin || !cfg.autoFillTotp || !hasTotpSecret
        var customDone = customTerms.isEmpty() ||
            (cfg.customClickOncePerDay &&
                CloneAutoMacroStatsFile.hasCustomClickedOnDay(ctx.filesDir, cloneUid, todayKey))

        if (skipDone && updateDismissDone && teenDismissDone && reviewDismissDone &&
            loginDone && consentConfirmDone && totpDone && customDone
        ) {
            return
        }

        Thread.sleep(500L)
        var fillAttempts = 0
        for (iter in 0 until 22) {
            if (generation.get() != myGen) return
            if (skipDone && updateDismissDone && teenDismissDone && reviewDismissDone &&
                loginDone && consentConfirmDone && totpDone && customDone
            ) {
                return
            }

            val dump = CloneViewBridge.dumpCloneUiFromHost(ctx, pkg, userId)
            if (dump["ok"] != true) {
                Thread.sleep(420L)
                continue
            }
            val nodes = parseUiNodes(dump["nodes"])

            if (!skipDone) {
                val skipNode = CloneAutoMacroPolicy.findSplashSkipTarget(nodes)
                if (skipNode != null && clickTargetNode(ctx, pkg, userId, skipNode, preferTap = true)) {
                    skipDone = true
                    if (CloneAutoMacroPolicy.isHongguoDramaPackage(pkg)) {
                        lastHongguoActionAtMs = System.currentTimeMillis()
                    }
                    CloneAutoMacroStatsFile.recordHit(ctx.filesDir, "splash", System.currentTimeMillis())
                    ToolboxCrashLog.append(ctx, "INFO", "auto_macro splash_skip pkg=$pkg userId=$userId")
                    Thread.sleep(420L)
                    continue
                }
            }

            if (!updateDismissDone) {
                val updNode = CloneAutoMacroPolicy.findUpdateDismissTarget(nodes)
                if (updNode != null && clickTargetNode(ctx, pkg, userId, updNode, preferTap = true)) {
                    updateDismissDone = true
                    CloneAutoMacroStatsFile.recordHit(ctx.filesDir, "popup", System.currentTimeMillis())
                    ToolboxCrashLog.append(ctx, "INFO", "auto_macro dismiss_update pkg=$pkg userId=$userId")
                    Thread.sleep(400L)
                    continue
                }
            }

            if (!teenDismissDone) {
                val teenNode = CloneAutoMacroPolicy.findTeenModeDismissTarget(nodes)
                if (teenNode != null && clickTargetNode(ctx, pkg, userId, teenNode, preferTap = true)) {
                    teenDismissDone = true
                    CloneAutoMacroStatsFile.recordHit(ctx.filesDir, "popup", System.currentTimeMillis())
                    ToolboxCrashLog.append(ctx, "INFO", "auto_macro dismiss_teen pkg=$pkg userId=$userId")
                    Thread.sleep(400L)
                    continue
                }
            }

            if (!reviewDismissDone) {
                val reviewNode = CloneAutoMacroPolicy.findReviewOrNotifyDismissTarget(nodes)
                if (reviewNode != null && clickTargetNode(ctx, pkg, userId, reviewNode, preferTap = true)) {
                    reviewDismissDone = true
                    CloneAutoMacroStatsFile.recordHit(ctx.filesDir, "popup", System.currentTimeMillis())
                    ToolboxCrashLog.append(ctx, "INFO", "auto_macro dismiss_review pkg=$pkg userId=$userId")
                    Thread.sleep(400L)
                    continue
                }
            }

            if (matchedEntry != null) {
                if (!switchPwdDone && !loginDone) {
                    val switchNode = CloneAutoMacroPolicy.findPasswordLoginSwitchTarget(nodes)
                    if (switchNode != null && clickTargetNode(ctx, pkg, userId, switchNode)) {
                        switchPwdDone = true
                        ToolboxCrashLog.append(ctx, "INFO", "auto_macro switch_pwd pkg=$pkg userId=$userId")
                        Thread.sleep(450L)
                        continue
                    }
                }

                if (!loginDone && hasLoginCreds) {
                    val hasLoginSignal = CloneAutoMacroPolicy.findLoginButtonTarget(nodes) != null ||
                        CloneAutoMacroPolicy.hasPasswordInputField(nodes)
                    if (hasLoginSignal && fillAttempts < 4) {
                        if (!agreeCheckedDone) {
                            val agreeNode = CloneAutoMacroPolicy.findLoginAgreementCheckbox(nodes)
                            if (agreeNode != null) {
                                val res = CloneViewBridge.clickCloneFromHost(
                                    ctx,
                                    pkg,
                                    userId,
                                    nodeIndex = agreeNode.index,
                                )
                                if (res["ok"] == true) {
                                    agreeCheckedDone = true
                                    Thread.sleep(250L)
                                }
                            }
                        }

                        fillAttempts++
                        val fillRes = CloneViewBridge.fillCloneFromHost(
                            ctx, pkg, userId, matchedEntry.username, matchedEntry.password,
                        )
                        if (fillRes == CloneViewBridge.HostResult.FILLED) {
                            loginDone = true
                            Thread.sleep(350L)
                            val afterDump = CloneViewBridge.dumpCloneUiFromHost(ctx, pkg, userId)
                            val freshNodes = if (afterDump["ok"] == true) parseUiNodes(afterDump["nodes"]) else nodes
                            if (!agreeCheckedDone) {
                                val lateAgree = CloneAutoMacroPolicy.findLoginAgreementCheckbox(freshNodes)
                                if (lateAgree != null) {
                                    val agreeRes = CloneViewBridge.clickCloneFromHost(
                                        ctx,
                                        pkg,
                                        userId,
                                        nodeIndex = lateAgree.index,
                                    )
                                    if (agreeRes["ok"] == true) {
                                        agreeCheckedDone = true
                                        Thread.sleep(200L)
                                    }
                                }
                            }
                            val loginBtn = CloneAutoMacroPolicy.findLoginButtonTarget(freshNodes)
                            val clickedLogin = loginBtn != null && clickTargetNode(ctx, pkg, userId, loginBtn)
                            CloneAutoMacroStatsFile.recordHit(ctx.filesDir, "login", System.currentTimeMillis())
                            ToolboxCrashLog.append(
                                ctx,
                                "INFO",
                                "auto_macro auto_login pkg=$pkg userId=$userId filled=true clicked=$clickedLogin",
                            )
                            Thread.sleep(450L)
                            continue
                        }
                    }
                }

                if (loginDone && !consentConfirmDone) {
                    val consentBtn = CloneAutoMacroPolicy.findLoginConsentConfirmTarget(nodes)
                    if (consentBtn != null && clickTargetNode(ctx, pkg, userId, consentBtn)) {
                        consentConfirmDone = true
                        ToolboxCrashLog.append(ctx, "INFO", "auto_macro login_consent pkg=$pkg userId=$userId")
                        Thread.sleep(350L)
                        continue
                    }
                }

                if (!totpDone && hasTotpSecret && CloneAutoMacroPolicy.hasTotpPromptSignal(nodes)) {
                    val totpCode = TotpEngine.generate(matchedEntry.totp, System.currentTimeMillis() / 1000L)?.code
                    if (!totpCode.isNullOrEmpty()) {
                        val otpRes = CloneViewBridge.fillOtpCloneFromHost(ctx, pkg, userId, totpCode)
                        if (otpRes == CloneViewBridge.HostResult.FILLED) {
                            totpDone = true
                            Thread.sleep(350L)
                            val afterOtp = CloneViewBridge.dumpCloneUiFromHost(ctx, pkg, userId)
                            val freshNodes = if (afterOtp["ok"] == true) parseUiNodes(afterOtp["nodes"]) else nodes
                            val submitBtn = CloneAutoMacroPolicy.findOtpSubmitTarget(freshNodes)
                            val clickedOtp = submitBtn != null && clickTargetNode(ctx, pkg, userId, submitBtn)
                            CloneAutoMacroStatsFile.recordHit(ctx.filesDir, "totp", System.currentTimeMillis())
                            ToolboxCrashLog.append(
                                ctx,
                                "INFO",
                                "auto_macro auto_totp pkg=$pkg userId=$userId filled=true clicked=$clickedOtp",
                            )
                            Thread.sleep(400L)
                            continue
                        }
                    }
                }
            }

            if (!customDone) {
                val customNode = CloneAutoMacroPolicy.findCustomClickTarget(nodes, customTerms)
                if (customNode != null && clickTargetNode(ctx, pkg, userId, customNode, preferTap = true)) {
                    customDone = true
                    val nowMs = System.currentTimeMillis()
                    if (cfg.customClickOncePerDay) {
                        CloneAutoMacroStatsFile.markCustomClickedOnDay(ctx.filesDir, cloneUid, todayKey, nowMs)
                    } else {
                        CloneAutoMacroStatsFile.recordHit(ctx.filesDir, "custom", nowMs)
                    }
                    ToolboxCrashLog.append(ctx, "INFO", "auto_macro custom_click pkg=$pkg userId=$userId")
                }
            }

            Thread.sleep(420L)
        }
    }

    private fun clickTargetNodeWithRes(
        ctx: Context,
        pkg: String,
        userId: Int,
        node: CloneViewActionPolicy.UiNode,
        preferTap: Boolean = false,
        yieldUserTouch: Boolean = false,
    ): Map<String, Any?> {
        val label = node.text.ifBlank { node.contentDesc }
        return CloneViewBridge.clickCloneFromHost(
            ctx,
            pkg,
            userId,
            text = label,
            viewId = node.viewId,
            nodeIndex = node.index,
            preferTap = preferTap,
            yieldUserTouch = yieldUserTouch,
        )
    }

    private fun clickTargetNode(
        ctx: Context,
        pkg: String,
        userId: Int,
        node: CloneViewActionPolicy.UiNode,
        preferTap: Boolean = false,
        yieldUserTouch: Boolean = false,
    ): Boolean = clickTargetNodeWithRes(ctx, pkg, userId, node, preferTap, yieldUserTouch)["ok"] == true

    private fun parseUiNodes(raw: Any?): List<CloneViewActionPolicy.UiNode> {
        val list = raw as? List<*> ?: return emptyList()
        val out = ArrayList<CloneViewActionPolicy.UiNode>(list.size)
        for (item in list) {
            val m = item as? Map<*, *> ?: continue
            val bounds = m["bounds"] as? List<*>
            val left = (bounds?.getOrNull(0) as? Number)?.toInt() ?: 0
            val top = (bounds?.getOrNull(1) as? Number)?.toInt() ?: 0
            val right = (bounds?.getOrNull(2) as? Number)?.toInt() ?: 0
            val bottom = (bounds?.getOrNull(3) as? Number)?.toInt() ?: 0
            out += CloneViewActionPolicy.UiNode(
                (m["index"] as? Number)?.toInt() ?: out.size,
                m["className"]?.toString() ?: "",
                m["text"]?.toString() ?: "",
                m["desc"]?.toString() ?: "",
                m["hint"]?.toString() ?: "",
                m["viewId"]?.toString() ?: "",
                m["clickable"] == true,
                m["editable"] == true,
                m["checkable"] == true,
                m["checked"] == true,
                left,
                top,
                right,
                bottom,
            )
        }
        return out
    }
}
