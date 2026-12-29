package com.parallelspace.parallel_space

import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Executes enabled auto-macro rules on real (non-clone) Android applications via [ToolboxAccessibilityService].
 * Never logs or persists screen text, package form values, passwords, or 2FA secrets.
 */
object HostAutoMacroRunner {
    private const val MAX_DEPTH = 60
    private const val MAX_VISITED = 1600
    private const val MAX_KEPT_NODES = 480
    private const val CONFIG_TTL_MS = 5_000L
    private const val EVAL_THROTTLE_MS = 140L
    private const val SPLASH_WINDOW_MS = 15_000L
    private const val USER_SCROLL_SETTLE_MS = 550L
    private const val USER_CLICK_PAUSE_MS = 900L
    private const val USER_INTERRUPTED_BACKOFF_MS = 1500L
    private const val OUR_SWIPE_IGNORE_SCROLL_MS = 750L
    private const val OUR_CLICK_IGNORE_MS = 450L
    private const val POST_SWIPE_SETTLE_LOCK_MS = 1150L

    private val lock = Any()
    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ae-host-macro").apply { isDaemon = true }
    }

    @Volatile private var cachedCfg: CloneAutoMacroPolicy.Config? = null
    @Volatile private var cachedCfgAtMs: Long = 0L

    @Volatile private var serviceRef: WeakReference<ToolboxAccessibilityService>? = null
    @Volatile private var activePkg: String = ""
    @Volatile private var activeActivity: String = ""
    @Volatile private var sessionEnteredAtMs: Long = 0L

    @Volatile private var splashDone = false
    @Volatile private var updateDone = false
    @Volatile private var teenDone = false
    @Volatile private var reviewDone = false
    @Volatile private var switchPwdDone = false
    @Volatile private var agreeDone = false
    @Volatile private var loginDone = false
    @Volatile private var consentDone = false
    @Volatile private var totpDone = false
    @Volatile private var customDone = false
    @Volatile private var loginAttempts = 0

    @Volatile private var lastEvalReqAtMs: Long = 0L
    @Volatile private var lastHongguoActionAtMs: Long = 0L
    @Volatile private var lastHongguoDumpAtMs: Long = 0L
    @Volatile private var lastHongguoFailWarnAtMs: Long = 0L
    @Volatile private var lastHongguoDiagLogAtMs: Long = 0L
    @Volatile private var lastActionSig: String = ""
    @Volatile private var hongguoMissCount: Int = 0

    @Volatile private var eventCount: Long = 0L
    @Volatile private var lastEventAtMs: Long = 0L
    @Volatile private var lastEventPkg: String = ""
    @Volatile private var lastEventAllowed: Boolean = false
    @Volatile private var lastRejectReason: String = ""
    @Volatile private var lastEvalNodes: Int = 0
    @Volatile private var lastEvalAct: String = ""
    @Volatile private var lastDecision: String = ""
    @Volatile private var lastActionMethod: String = ""
    @Volatile private var lastVisitedNodes: Int = 0
    @Volatile private var lastProbeHits: Int = 0
    @Volatile private var lastCountdownSec: Int = 0
    @Volatile private var countdownTargetPkg: String = ""
    @Volatile private var countdownExpiryAtMs: Long = 0L
    @Volatile private var ourGestureActive: Boolean = false
    @Volatile private var ourSwipeIgnoreScrollUntilMs: Long = 0L
    @Volatile private var ourClickIgnoreUntilMs: Long = 0L
    @Volatile private var userInteractionPauseUntilMs: Long = 0L
    @Volatile private var postSwipeLockUntilMs: Long = 0L
    @Volatile private var lastSwipedCardFp: String = ""
    @Volatile private var sameCardSwipeCount: Int = 0
    @Volatile private var lastCaptureDurationMs: Long = 0L

    private var hongguoTask: ScheduledFuture<*>? = null
    private var countdownWakeTask: ScheduledFuture<*>? = null
    private var trailingEvalTask: ScheduledFuture<*>? = null

    private class ScrollCandidate(
        val rawIndex: Int,
        val className: String,
        val width: Int,
        val height: Int,
    )

    private class CapturedTree(
        val uiNodes: List<CloneViewActionPolicy.UiNode>,
        val rawNodes: List<AccessibilityNodeInfo>,
        val scrollableCandidates: List<ScrollCandidate>,
        val screenW: Int,
        val screenH: Int,
    )

    fun invalidateConfig() {
        cachedCfg = null
        cachedCfgAtMs = 0L
    }

    fun diagnosticSnapshot(ctx: android.content.Context): Map<String, Any> {
        val cfg = CloneAutoMacroFile.get(ctx.filesDir)
        val hc = cfg.hostConfig
        return mapOf(
            "connected" to (ToolboxAccessibilityService.instance != null),
            "canPerformGestures" to ToolboxAccessibilityService.canPerformGesturesNow(),
            "hostEnabled" to hc.enabled,
            "hostScope" to hc.scope,
            "selectedCount" to hc.selectedPackages.size,
            "selectedPackages" to hc.selectedPackages.toList(),
            "autoSkipSplash" to cfg.autoSkipSplash,
            "autoSkipHongguoAds" to cfg.autoSkipHongguoAds,
            "eventCount" to eventCount,
            "lastEventAtMs" to lastEventAtMs,
            "lastEventPkg" to lastEventPkg,
            "lastEventAllowed" to lastEventAllowed,
            "lastRejectReason" to lastRejectReason,
            "lastEvalNodes" to lastEvalNodes,
            "lastEvalAct" to lastEvalAct,
            "lastDecision" to lastDecision,
            "lastActionMethod" to lastActionMethod,
            "lastVisitedNodes" to lastVisitedNodes,
            "lastProbeHits" to lastProbeHits,
            "lastCountdownSec" to lastCountdownSec,
            "lastCaptureDurationMs" to lastCaptureDurationMs,
        )
    }

    fun onServiceConnected(service: ToolboxAccessibilityService) {
        worker.execute {
            runCatching {
                val cfg = getConfig(service)
                if (!cfg.hostConfig.enabled || !cfg.isAnyEnabled()) return@runCatching
                val fgPkg = foregroundAppPackage(service)
                if (fgPkg.isEmpty()) return@runCatching
                if (!HostAutoMacroPolicy.shouldRunOnHostPackage(cfg.hostConfig, fgPkg, service.packageName)) {
                    return@runCatching
                }
                var entered = false
                synchronized(lock) {
                    serviceRef = WeakReference(service)
                    entered = updateSessionLocked(fgPkg, "", isWindowState = false)
                    syncHongguoTickerLocked(service, cfg, fgPkg)
                }
                if (entered) {
                    ToolboxCrashLog.append(
                        service.applicationContext,
                        "INFO",
                        "host_auto_macro enter pkg=$fgPkg act=$activeActivity gestures=${service.canPerformGestures()}",
                    )
                }
                evaluateNow(service, fgPkg)
            }
        }
    }

    private fun clearCountdownStateLocked() {
        countdownWakeTask?.cancel(false)
        countdownWakeTask = null
        lastCountdownSec = 0
        countdownTargetPkg = ""
        countdownExpiryAtMs = 0L
    }

    private fun cancelTrailingEvalLocked() {
        trailingEvalTask?.cancel(false)
        trailingEvalTask = null
    }

    private fun resetInteractionStateLocked() {
        ourGestureActive = false
        ourSwipeIgnoreScrollUntilMs = 0L
        ourClickIgnoreUntilMs = 0L
        userInteractionPauseUntilMs = 0L
        postSwipeLockUntilMs = 0L
        lastSwipedCardFp = ""
        sameCardSwipeCount = 0
    }

    fun stop() {
        synchronized(lock) {
            hongguoTask?.cancel(false)
            hongguoTask = null
            cancelTrailingEvalLocked()
            clearCountdownStateLocked()
            resetInteractionStateLocked()
            activePkg = ""
            activeActivity = ""
            lastActionSig = ""
            hongguoMissCount = 0
            serviceRef = null
        }
    }

    fun onAccessibilityEvent(service: ToolboxAccessibilityService, event: AccessibilityEvent?) {
        if (event == null) return
        val evType = event.eventType
        if (evType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            evType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            evType != AccessibilityEvent.TYPE_VIEW_SCROLLED &&
            evType != AccessibilityEvent.TYPE_VIEW_CLICKED
        ) {
            return
        }

        val pkg = event.packageName?.toString()?.trim().orEmpty()
        val cls = event.className?.toString()?.trim().orEmpty()
        if (!HostAutoMacroPolicy.isEventWindowAllowed(pkg, cls)) {
            return
        }

        eventCount++
        lastEventAtMs = System.currentTimeMillis()
        val trackDiag = !isSelfOrLauncher(pkg, service.packageName)
        if (trackDiag) {
            lastEventPkg = pkg
        }

        val cfg = getConfig(service)
        if (!cfg.hostConfig.enabled) {
            if (trackDiag) {
                lastEventAllowed = false
                lastRejectReason = "host_disabled"
            }
            if (activePkg.isNotEmpty() || hongguoTask != null) stop()
            return
        }
        if (!cfg.isAnyEnabled()) {
            if (trackDiag) {
                lastEventAllowed = false
                lastRejectReason = "all_rules_disabled"
            }
            if (activePkg.isNotEmpty() || hongguoTask != null) stop()
            return
        }

        val allowed = HostAutoMacroPolicy.shouldRunOnHostPackage(
            cfg.hostConfig,
            pkg,
            service.packageName,
        )
        if (trackDiag) {
            lastEventAllowed = allowed
            if (!allowed) {
                lastRejectReason = if (HostAutoMacroPolicy.isBuiltInProtectedPackage(pkg, service.packageName)) {
                    "protected_pkg"
                } else {
                    "not_selected_pkg"
                }
            }
        }

        var enteredPkg: String? = null
        if (evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (!allowed) {
                val prevActive = activePkg
                if (prevActive.isNotEmpty() && isPackageStillForeground(service, prevActive)) {
                    return
                }
                synchronized(lock) {
                    serviceRef = WeakReference(service)
                    if (activePkg.isNotEmpty() || hongguoTask != null ||
                        countdownWakeTask != null || trailingEvalTask != null
                    ) {
                        hongguoTask?.cancel(false)
                        hongguoTask = null
                        cancelTrailingEvalLocked()
                        clearCountdownStateLocked()
                        resetInteractionStateLocked()
                        activePkg = ""
                        activeActivity = ""
                        lastActionSig = ""
                        hongguoMissCount = 0
                    }
                }
                return
            }
            synchronized(lock) {
                serviceRef = WeakReference(service)
                if (updateSessionLocked(pkg, cls, isWindowState = true)) {
                    enteredPkg = pkg
                }
                syncHongguoTickerLocked(service, cfg, pkg)
            }
        } else {
            if (!allowed) return
            val curActive = activePkg
            if (curActive.isNotEmpty() && pkg != curActive) {
                val fgPkg = foregroundAppPackage(service)
                if (fgPkg != pkg) return
            }
            synchronized(lock) {
                serviceRef = WeakReference(service)
                if (activePkg.isEmpty() || pkg != activePkg) {
                    if (updateSessionLocked(pkg, "", isWindowState = false)) {
                        enteredPkg = pkg
                    }
                    syncHongguoTickerLocked(service, cfg, pkg)
                }
            }
        }

        if (enteredPkg != null) {
            ToolboxCrashLog.append(
                service.applicationContext,
                "INFO",
                "host_auto_macro enter pkg=$enteredPkg act=$activeActivity gestures=${service.canPerformGestures()}",
            )
        }

        val targetPkg = pkg
        val nowUptime = SystemClock.uptimeMillis()

        if (evType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            synchronized(lock) {
                serviceRef = WeakReference(service)
                if (HostAutoMacroPolicy.isUserScrollEvent(
                        ourGestureActive,
                        nowUptime,
                        ourSwipeIgnoreScrollUntilMs,
                    )
                ) {
                    clearCountdownStateLocked()
                    userInteractionPauseUntilMs = maxOf(
                        userInteractionPauseUntilMs,
                        nowUptime + USER_SCROLL_SETTLE_MS,
                    )
                    lastRejectReason = "user_scrolling"
                    scheduleTrailingEvalLocked(
                        targetPkg,
                        USER_SCROLL_SETTLE_MS + 30L,
                        reschedule = true,
                    )
                } else {
                    val waitMs = if (postSwipeLockUntilMs > nowUptime) {
                        (postSwipeLockUntilMs - nowUptime + 40L).coerceAtLeast(180L)
                    } else {
                        180L
                    }
                    scheduleTrailingEvalLocked(targetPkg, waitMs, reschedule = false)
                }
            }
            return
        }

        if (evType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            synchronized(lock) {
                serviceRef = WeakReference(service)
                if (!ourGestureActive && nowUptime >= ourClickIgnoreUntilMs) {
                    clearCountdownStateLocked()
                    userInteractionPauseUntilMs = maxOf(
                        userInteractionPauseUntilMs,
                        nowUptime + USER_CLICK_PAUSE_MS,
                    )
                    lastRejectReason = "user_interacting"
                    scheduleTrailingEvalLocked(
                        targetPkg,
                        USER_CLICK_PAUSE_MS + 40L,
                        reschedule = true,
                    )
                }
            }
            return
        }

        synchronized(lock) {
            serviceRef = WeakReference(service)
            val gateUntil = maxOf(userInteractionPauseUntilMs, postSwipeLockUntilMs)
            if (ourGestureActive || nowUptime < gateUntil) {
                val waitMs = (gateUntil - nowUptime + 40L).coerceAtLeast(120L)
                scheduleTrailingEvalLocked(targetPkg, waitMs, reschedule = false)
                return
            }
            if (evType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                HostAutoMacroPolicy.shouldThrottle(nowUptime, lastEvalReqAtMs, EVAL_THROTTLE_MS)
            ) {
                val elapsed = (nowUptime - lastEvalReqAtMs).coerceAtLeast(0L)
                val waitMs = (EVAL_THROTTLE_MS - elapsed).coerceAtLeast(25L)
                scheduleTrailingEvalLocked(targetPkg, waitMs, reschedule = false)
                return
            }
            lastEvalReqAtMs = nowUptime
            cancelTrailingEvalLocked()
        }
        worker.execute {
            runCatching { evaluateNow(service, targetPkg) }
        }
    }

    private fun scheduleTrailingEvalLocked(
        targetPkg: String,
        waitMs: Long,
        reschedule: Boolean = false,
    ) {
        val existing = trailingEvalTask
        if (!reschedule && existing != null && !existing.isDone && !existing.isCancelled && activePkg == targetPkg) {
            return
        }
        trailingEvalTask?.cancel(false)
        trailingEvalTask = worker.schedule(
            {
                val svc = synchronized(lock) {
                    trailingEvalTask = null
                    if (activePkg != targetPkg) return@synchronized null
                    lastEvalReqAtMs = SystemClock.uptimeMillis()
                    serviceRef?.get()
                } ?: return@schedule
                runCatching { evaluateNow(svc, targetPkg) }
            },
            waitMs,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun isSelfOrLauncher(pkg: String, selfPkg: String): Boolean {
        if (pkg == selfPkg) return true
        val lower = pkg.lowercase(Locale.US)
        return lower.endsWith(".launcher") ||
            lower.endsWith(".launcher2") ||
            lower.endsWith(".launcher3") ||
            lower.endsWith(".home") ||
            lower.contains("launcher")
    }

    private fun getConfig(service: ToolboxAccessibilityService): CloneAutoMacroPolicy.Config {
        val now = SystemClock.uptimeMillis()
        val existing = cachedCfg
        if (existing != null && now - cachedCfgAtMs < CONFIG_TTL_MS) {
            return existing
        }
        val loaded = CloneAutoMacroFile.get(service.applicationContext.filesDir)
        cachedCfg = loaded
        cachedCfgAtMs = now
        return loaded
    }

    private fun updateSessionLocked(pkg: String, cls: String, isWindowState: Boolean): Boolean {
        var newSession = false
        if (pkg != activePkg) {
            activePkg = pkg
            activeActivity = ""
            sessionEnteredAtMs = System.currentTimeMillis()
            splashDone = false
            updateDone = false
            teenDone = false
            reviewDone = false
            switchPwdDone = false
            agreeDone = false
            loginDone = false
            consentDone = false
            totpDone = false
            customDone = false
            loginAttempts = 0
            lastActionSig = ""
            hongguoMissCount = 0
            cancelTrailingEvalLocked()
            clearCountdownStateLocked()
            resetInteractionStateLocked()
            newSession = true
        }
        if (isWindowState && HostAutoMacroPolicy.isLikelyActivityClass(cls)) {
            activeActivity = cls
        }
        return newSession
    }

    private fun syncHongguoTickerLocked(
        service: ToolboxAccessibilityService,
        cfg: CloneAutoMacroPolicy.Config,
        pkg: String,
    ) {
        val needHongguo = cfg.autoSkipHongguoAds && CloneAutoMacroPolicy.isHongguoDramaPackage(pkg)
        if (!needHongguo) {
            hongguoTask?.cancel(false)
            hongguoTask = null
            clearCountdownStateLocked()
            hongguoMissCount = 0
            return
        }
        val cur = hongguoTask
        if (cur == null || cur.isCancelled || cur.isDone) {
            hongguoTask = worker.scheduleWithFixedDelay(
                {
                    val svc = serviceRef?.get() ?: run {
                        stop()
                        return@scheduleWithFixedDelay
                    }
                    runCatching { tickHongguo(svc) }
                },
                500L,
                500L,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun tickHongguo(service: ToolboxAccessibilityService) {
        val pkg = activePkg
        if (pkg.isEmpty() || !CloneAutoMacroPolicy.isHongguoDramaPackage(pkg)) {
            synchronized(lock) {
                hongguoTask?.cancel(false)
                hongguoTask = null
                clearCountdownStateLocked()
                hongguoMissCount = 0
            }
            return
        }
        val cfg = getConfig(service)
        if (!cfg.autoSkipHongguoAds ||
            !HostAutoMacroPolicy.shouldRunOnHostPackage(cfg.hostConfig, pkg, service.packageName)
        ) {
            synchronized(lock) {
                hongguoTask?.cancel(false)
                hongguoTask = null
                clearCountdownStateLocked()
                hongguoMissCount = 0
            }
            return
        }
        val nowUptime = SystemClock.uptimeMillis()
        if (ourGestureActive ||
            nowUptime < userInteractionPauseUntilMs ||
            nowUptime < postSwipeLockUntilMs
        ) {
            return
        }
        val now = System.currentTimeMillis()
        if (HostAutoMacroPolicy.shouldThrottle(now, lastHongguoActionAtMs, 700L)) return
        val nearExpiry = countdownTargetPkg == pkg &&
            countdownExpiryAtMs > 0L &&
            (countdownExpiryAtMs - now) <= 2500L &&
            (now - countdownExpiryAtMs) <= 2500L
        val dumpThrottleMs = if (nearExpiry) 350L else 950L
        if (HostAutoMacroPolicy.shouldThrottle(now, lastHongguoDumpAtMs, dumpThrottleMs)) return
        lastHongguoDumpAtMs = now
        evaluateHongguoOnly(service, cfg, pkg)
    }

    private fun evaluateHongguoImmediate(
        service: ToolboxAccessibilityService,
        expectedPkg: String,
    ) {
        if (activePkg != expectedPkg) return
        val nowUptime = SystemClock.uptimeMillis()
        if (ourGestureActive ||
            nowUptime < userInteractionPauseUntilMs ||
            nowUptime < postSwipeLockUntilMs
        ) {
            return
        }
        val cfg = getConfig(service)
        if (!cfg.autoSkipHongguoAds ||
            !HostAutoMacroPolicy.shouldRunOnHostPackage(cfg.hostConfig, expectedPkg, service.packageName)
        ) {
            return
        }
        val now = System.currentTimeMillis()
        if (HostAutoMacroPolicy.shouldThrottle(now, lastHongguoActionAtMs, 700L)) return
        lastHongguoDumpAtMs = now
        evaluateHongguoOnly(service, cfg, expectedPkg)
    }

    private fun scheduleCountdownWakeLocked(
        targetPkg: String,
        remSec: Int,
        nowMs: Long,
    ) {
        val prevSec = lastCountdownSec
        val existing = countdownWakeTask
        val hasActiveTask = existing != null && !existing.isDone && !existing.isCancelled
        val samePkg = countdownTargetPkg == targetPkg
        val newTargetExpiryAtMs = nowMs + remSec * 1000L

        if (samePkg && hasActiveTask && remSec == prevSec) {
            // Keep existing expiry window if UI text hasn't ticked down yet so we never push wakeup forward forever.
            return
        }

        lastCountdownSec = remSec
        countdownTargetPkg = targetPkg
        countdownExpiryAtMs = newTargetExpiryAtMs
        countdownWakeTask?.cancel(false)
        val delayMs = ((remSec * 1000L) + 120L).coerceIn(250L, 65_000L)
        countdownWakeTask = worker.schedule(
            {
                val svc = synchronized(lock) {
                    countdownWakeTask = null
                    if (activePkg != targetPkg) return@synchronized null
                    serviceRef?.get()
                } ?: return@schedule
                runCatching { evaluateHongguoImmediate(svc, targetPkg) }
            },
            delayMs,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun evaluateHongguoOnly(
        service: ToolboxAccessibilityService,
        cfg: CloneAutoMacroPolicy.Config,
        pkg: String,
    ) {
        val captured = captureUiTree(service, pkg)
        if (captured == null) {
            val fgPkg = foregroundAppPackage(service)
            if (fgPkg.isNotEmpty() && fgPkg != pkg) {
                hongguoMissCount++
                if (hongguoMissCount >= 3) {
                    synchronized(lock) {
                        hongguoTask?.cancel(false)
                        hongguoTask = null
                        if (activePkg == pkg) {
                            activePkg = ""
                            activeActivity = ""
                            lastActionSig = ""
                            cancelTrailingEvalLocked()
                            clearCountdownStateLocked()
                            resetInteractionStateLocked()
                        }
                        hongguoMissCount = 0
                    }
                    ToolboxCrashLog.append(
                        service.applicationContext,
                        "INFO",
                        "host_auto_macro hongguo_stop reason=fg_changed fg=$fgPkg",
                    )
                }
            } else {
                hongguoMissCount = 0
            }
            return
        }
        hongguoMissCount = 0
        try {
            tryRunHongguoAdAction(service, cfg, pkg, captured)
        } finally {
            recycleAll(captured.rawNodes)
        }
    }

    private fun evaluateNow(service: ToolboxAccessibilityService, expectedPkg: String) {
        val cfg = getConfig(service)
        if (!cfg.isAnyEnabled() ||
            !HostAutoMacroPolicy.shouldRunOnHostPackage(cfg.hostConfig, expectedPkg, service.packageName)
        ) {
            return
        }
        if (activePkg != expectedPkg) return
        val nowUptime = SystemClock.uptimeMillis()
        if (ourGestureActive || nowUptime < userInteractionPauseUntilMs) {
            return
        }

        val captured = captureUiTree(service, expectedPkg)
        if (captured == null) {
            lastEvalNodes = 0
            lastEvalAct = activeActivity
            lastRejectReason = "tree_empty"
            return
        }
        lastEvalNodes = captured.uiNodes.size
        lastEvalAct = activeActivity
        var keepOpen = false
        try {
            val appCtx = service.applicationContext
            val filesDir = appCtx.filesDir
            val nowMs = System.currentTimeMillis()

            if (cfg.autoSkipHongguoAds && CloneAutoMacroPolicy.isHongguoDramaPackage(expectedPkg)) {
                lastHongguoDumpAtMs = nowMs
                if (tryRunHongguoAdAction(service, cfg, expectedPkg, captured)) return
            }

            val nodes = captured.uiNodes
            if (cfg.autoSkipSplash &&
                !splashDone &&
                nowMs - sessionEnteredAtMs <= SPLASH_WINDOW_MS
            ) {
                val skipNode = CloneAutoMacroPolicy.findSplashSkipTarget(nodes)
                if (skipNode != null) {
                    val method = clickUiNodeWithMethod(service, captured.rawNodes, skipNode, preferTap = true)
                    if (method.isNotEmpty()) {
                        splashDone = true
                        if (CloneAutoMacroPolicy.isHongguoDramaPackage(expectedPkg)) {
                            lastHongguoActionAtMs = nowMs
                        }
                        lastDecision = "CLICK:splash_skip"
                        lastActionMethod = method
                        lastRejectReason = "ok:splash_skip"
                        CloneAutoMacroStatsFile.recordHit(filesDir, "splash", nowMs)
                        ToolboxCrashLog.append(appCtx, "INFO", "host_auto_macro splash_skip pkg=$expectedPkg method=$method")
                        return
                    }
                }
            }

            if (cfg.autoDismissUpdate && !updateDone) {
                val upd = CloneAutoMacroPolicy.findUpdateDismissTarget(nodes)
                if (upd != null) {
                    val method = clickUiNodeWithMethod(service, captured.rawNodes, upd, preferTap = true)
                    if (method.isNotEmpty()) {
                        updateDone = true
                        lastDecision = "CLICK:dismiss_update"
                        lastActionMethod = method
                        lastRejectReason = "ok:dismiss_update"
                        CloneAutoMacroStatsFile.recordHit(filesDir, "popup", nowMs)
                        ToolboxCrashLog.append(appCtx, "INFO", "host_auto_macro dismiss_update pkg=$expectedPkg method=$method")
                        return
                    }
                }
            }

            if (cfg.autoDismissTeenMode && !teenDone) {
                val teen = CloneAutoMacroPolicy.findTeenModeDismissTarget(nodes)
                if (teen != null) {
                    val method = clickUiNodeWithMethod(service, captured.rawNodes, teen, preferTap = true)
                    if (method.isNotEmpty()) {
                        teenDone = true
                        lastDecision = "CLICK:dismiss_teen"
                        lastActionMethod = method
                        lastRejectReason = "ok:dismiss_teen"
                        CloneAutoMacroStatsFile.recordHit(filesDir, "popup", nowMs)
                        ToolboxCrashLog.append(appCtx, "INFO", "host_auto_macro dismiss_teen pkg=$expectedPkg method=$method")
                        return
                    }
                }
            }

            if (cfg.autoDismissReview && !reviewDone) {
                val review = CloneAutoMacroPolicy.findReviewOrNotifyDismissTarget(nodes)
                if (review != null) {
                    val method = clickUiNodeWithMethod(service, captured.rawNodes, review, preferTap = true)
                    if (method.isNotEmpty()) {
                        reviewDone = true
                        lastDecision = "CLICK:dismiss_review"
                        lastActionMethod = method
                        lastRejectReason = "ok:dismiss_review"
                        CloneAutoMacroStatsFile.recordHit(filesDir, "popup", nowMs)
                        ToolboxCrashLog.append(appCtx, "INFO", "host_auto_macro dismiss_review pkg=$expectedPkg method=$method")
                        return
                    }
                }
            }

            if (cfg.autoLogin && cfg.hostConfig.allowAutoLogin && !VaultStore.isLocked(appCtx)) {
                val matched = pickHostVaultEntry(appCtx, expectedPkg)
                if (matched != null) {
                    val hasCreds = matched.username.isNotEmpty() || matched.password.isNotEmpty()
                    if (cfg.autoSwitchPasswordLogin && !switchPwdDone && !loginDone && hasCreds) {
                        val sw = CloneAutoMacroPolicy.findPasswordLoginSwitchTarget(nodes)
                        if (sw != null && clickUiNode(service, captured.rawNodes, sw)) {
                            switchPwdDone = true
                            ToolboxCrashLog.append(appCtx, "INFO", "host_auto_macro switch_pwd pkg=$expectedPkg")
                            return
                        }
                    }

                    if (!loginDone && hasCreds && loginAttempts < 3) {
                        val hasSignal = CloneAutoMacroPolicy.findLoginButtonTarget(nodes) != null ||
                            CloneAutoMacroPolicy.hasPasswordInputField(nodes)
                        if (hasSignal) {
                            if (cfg.autoAgreeLogin && !agreeDone) {
                                val cb = CloneAutoMacroPolicy.findLoginAgreementCheckbox(nodes)
                                if (cb != null && clickUiNode(service, captured.rawNodes, cb)) {
                                    agreeDone = true
                                    SystemClock.sleep(200L)
                                }
                            }
                            loginAttempts++
                            recycleAll(captured.rawNodes)
                            keepOpen = true
                            if (service.fill(matched.username, matched.password)) {
                                loginDone = true
                                SystemClock.sleep(280L)
                                val post = captureUiTree(service, expectedPkg)
                                if (post != null) {
                                    try {
                                        if (cfg.autoAgreeLogin && !agreeDone) {
                                            val lateCb = CloneAutoMacroPolicy.findLoginAgreementCheckbox(post.uiNodes)
                                            if (lateCb != null && clickUiNode(service, post.rawNodes, lateCb)) {
                                                agreeDone = true
                                                SystemClock.sleep(160L)
                                            }
                                        }
                                        val loginBtn = CloneAutoMacroPolicy.findLoginButtonTarget(post.uiNodes)
                                        val clicked = loginBtn != null &&
                                            clickUiNode(service, post.rawNodes, loginBtn)
                                        CloneAutoMacroStatsFile.recordHit(filesDir, "login", System.currentTimeMillis())
                                        ToolboxCrashLog.append(
                                            appCtx,
                                            "INFO",
                                            "host_auto_macro auto_login pkg=$expectedPkg filled=true clicked=$clicked",
                                        )
                                    } finally {
                                        recycleAll(post.rawNodes)
                                    }
                                }
                                return
                            }
                        }
                    }

                    if (loginDone && cfg.autoAgreeLogin && !consentDone) {
                        val consent = CloneAutoMacroPolicy.findLoginConsentConfirmTarget(nodes)
                        if (consent != null && clickUiNode(service, captured.rawNodes, consent)) {
                            consentDone = true
                            ToolboxCrashLog.append(appCtx, "INFO", "host_auto_macro login_consent pkg=$expectedPkg")
                            return
                        }
                    }

                    if (cfg.autoFillTotp &&
                        !totpDone &&
                        matched.totp.isNotEmpty() &&
                        CloneAutoMacroPolicy.hasTotpPromptSignal(nodes)
                    ) {
                        val code = TotpEngine.generate(matched.totp, nowMs / 1000L)?.code
                        if (!code.isNullOrEmpty()) {
                            recycleAll(captured.rawNodes)
                            keepOpen = true
                            if (service.fillOtp(code)) {
                                totpDone = true
                                SystemClock.sleep(250L)
                                val post = captureUiTree(service, expectedPkg)
                                if (post != null) {
                                    try {
                                        val submit = CloneAutoMacroPolicy.findOtpSubmitTarget(post.uiNodes)
                                        val clicked = submit != null &&
                                            clickUiNode(service, post.rawNodes, submit)
                                        CloneAutoMacroStatsFile.recordHit(filesDir, "totp", System.currentTimeMillis())
                                        ToolboxCrashLog.append(
                                            appCtx,
                                            "INFO",
                                            "host_auto_macro auto_totp pkg=$expectedPkg filled=true clicked=$clicked",
                                        )
                                    } finally {
                                        recycleAll(post.rawNodes)
                                    }
                                }
                                return
                            }
                        }
                    }
                }
            }

            if (cfg.autoClickCustom && !customDone) {
                val terms = CloneAutoMacroPolicy.parseCustomTerms(cfg.customClickText)
                if (terms.isNotEmpty()) {
                    val hostKey = "h:$expectedPkg"
                    val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))
                    val blockedByDay = cfg.customClickOncePerDay &&
                        CloneAutoMacroStatsFile.hasCustomClickedOnDay(filesDir, hostKey, todayKey)
                    if (!blockedByDay) {
                        val target = CloneAutoMacroPolicy.findCustomClickTarget(nodes, terms)
                        if (target != null) {
                            val method = clickUiNodeWithMethod(service, captured.rawNodes, target, preferTap = true)
                            if (method.isNotEmpty()) {
                                customDone = true
                                lastDecision = "CLICK:custom_click"
                                lastActionMethod = method
                                lastRejectReason = "ok:custom_click"
                                if (cfg.customClickOncePerDay) {
                                    CloneAutoMacroStatsFile.markCustomClickedOnDay(filesDir, hostKey, todayKey, nowMs)
                                } else {
                                    CloneAutoMacroStatsFile.recordHit(filesDir, "custom", nowMs)
                                }
                                ToolboxCrashLog.append(appCtx, "INFO", "host_auto_macro custom_click pkg=$expectedPkg method=$method")
                                return
                            }
                        }
                    }
                }
            }
            if (!(cfg.autoSkipHongguoAds && CloneAutoMacroPolicy.isHongguoDramaPackage(expectedPkg))) {
                lastDecision = "NONE"
                lastRejectReason = "no_rule_matched"
            }
        } finally {
            if (!keepOpen) {
                recycleAll(captured.rawNodes)
            }
        }
    }

    private data class ClickOutcome(
        val method: String,
        val interrupted: Boolean,
    )

    private fun tryRunHongguoAdAction(
        service: ToolboxAccessibilityService,
        cfg: CloneAutoMacroPolicy.Config,
        pkg: String,
        captured: CapturedTree,
    ): Boolean {
        val nowUptime = SystemClock.uptimeMillis()
        if (ourGestureActive || nowUptime < userInteractionPauseUntilMs) {
            lastRejectReason = "user_interacting"
            return false
        }
        if (nowUptime < postSwipeLockUntilMs) {
            lastRejectReason = "swipe_settling"
            return false
        }

        lastEvalNodes = captured.uiNodes.size
        lastEvalAct = activeActivity
        val action = CloneAutoMacroPolicy.decideHongguoAdAction(activeActivity, captured.uiNodes)
        if (action.type == CloneAutoMacroPolicy.HongguoAdActionType.NONE) {
            val remSec = CloneAutoMacroPolicy.parseHongguoCountdownSeconds(captured.uiNodes)
            val countdown = remSec > 0
            val nowMs = System.currentTimeMillis()
            synchronized(lock) {
                if (countdown) {
                    scheduleCountdownWakeLocked(pkg, remSec, nowMs)
                } else {
                    clearCountdownStateLocked()
                    lastSwipedCardFp = ""
                    sameCardSwipeCount = 0
                }
            }
            lastDecision = "NONE"
            lastRejectReason = if (countdown) "countdown_waiting" else "no_rule_matched"
            if (!HostAutoMacroPolicy.shouldThrottle(nowMs, lastHongguoDiagLogAtMs, 8_000L)) {
                lastHongguoDiagLogAtMs = nowMs
                val editableCnt = captured.uiNodes.count { it.editable }
                ToolboxCrashLog.append(
                    service.applicationContext,
                    "INFO",
                    "host_auto_macro hongguo_diag pkg=$pkg act=$activeActivity nodes=${captured.uiNodes.size} visited=$lastVisitedNodes probe=$lastProbeHits editable=$editableCnt captureMs=$lastCaptureDurationMs countdown=$countdown countdownSec=$lastCountdownSec gestures=${service.canPerformGestures()}",
                )
            }
            return false
        }

        synchronized(lock) {
            clearCountdownStateLocked()
        }
        val nowMs = System.currentTimeMillis()
        val cardFp = if (action.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP) {
            HostAutoMacroPolicy.buildHongguoAdFingerprint(captured.uiNodes)
        } else {
            ""
        }
        if (action.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP) {
            val canSwipe = HostAutoMacroPolicy.canExecuteHongguoSwipe(
                nowUptime,
                userInteractionPauseUntilMs,
                postSwipeLockUntilMs,
                cardFp,
                lastSwipedCardFp,
                sameCardSwipeCount,
                nowMs,
                lastHongguoActionAtMs,
            )
            if (!canSwipe) {
                lastRejectReason = if (cardFp.isNotEmpty() && cardFp == lastSwipedCardFp) {
                    "same_card_cooldown"
                } else {
                    "swipe_cooldown"
                }
                return false
            }
        }
        val sig = "${action.type.name}:${action.reason}:${action.target?.viewId ?: ""}:${action.target?.text ?: ""}"
        if (action.type != CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP &&
            HostAutoMacroPolicy.isDuplicateAction(sig, lastActionSig, nowMs, lastHongguoActionAtMs, 2200L)
        ) {
            return false
        }

        lastDecision = "${action.type.name}:${action.reason}"
        var method = ""
        var ok = false
        when (action.type) {
            CloneAutoMacroPolicy.HongguoAdActionType.CLICK -> {
                val target = action.target
                if (target != null) {
                    val res = executeUiClick(service, captured.rawNodes, target, preferTap = true)
                    if (res.interrupted) {
                        lastActionMethod = ""
                        lastRejectReason = "user_interrupted"
                        return false
                    }
                    method = res.method
                    ok = method.isNotEmpty()
                }
            }
            CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP -> {
                synchronized(lock) {
                    ourGestureActive = true
                    cancelTrailingEvalLocked()
                    clearCountdownStateLocked()
                }
                val outcome = try {
                    service.dispatchSwipeUpOutcome()
                } finally {
                    val finishedUptime = SystemClock.uptimeMillis()
                    synchronized(lock) {
                        ourGestureActive = false
                        ourSwipeIgnoreScrollUntilMs = maxOf(
                            ourSwipeIgnoreScrollUntilMs,
                            finishedUptime + OUR_SWIPE_IGNORE_SCROLL_MS,
                        )
                    }
                }
                when (outcome) {
                    ToolboxAccessibilityService.GestureOutcome.COMPLETED -> {
                        method = "gesture_swipe"
                        ok = true
                    }
                    ToolboxAccessibilityService.GestureOutcome.CANCELLED -> {
                        val pauseUntil = SystemClock.uptimeMillis() + USER_INTERRUPTED_BACKOFF_MS
                        synchronized(lock) {
                            userInteractionPauseUntilMs = maxOf(userInteractionPauseUntilMs, pauseUntil)
                        }
                        lastActionMethod = ""
                        lastRejectReason = "user_interrupted"
                        return false
                    }
                    ToolboxAccessibilityService.GestureOutcome.TIMEOUT -> {
                        val doneWall = System.currentTimeMillis()
                        val doneUptime = SystemClock.uptimeMillis()
                        synchronized(lock) {
                            postSwipeLockUntilMs = maxOf(postSwipeLockUntilMs, doneUptime + 1400L)
                            lastHongguoActionAtMs = doneWall
                        }
                        lastActionMethod = ""
                        lastRejectReason = "gesture_timeout"
                        return false
                    }
                    ToolboxAccessibilityService.GestureOutcome.UNAVAILABLE -> {
                        if (performScrollForwardFallback(captured)) {
                            method = "scroll_forward"
                            ok = true
                        }
                    }
                }
            }
            CloneAutoMacroPolicy.HongguoAdActionType.NONE -> {
            }
        }
        val doneWall = System.currentTimeMillis()
        val doneUptime = SystemClock.uptimeMillis()
        if (ok) {
            lastHongguoActionAtMs = doneWall
            lastActionSig = sig
            lastActionMethod = method
            lastRejectReason = "ok:${action.reason}"
            if (action.type == CloneAutoMacroPolicy.HongguoAdActionType.SWIPE_UP) {
                synchronized(lock) {
                    ourSwipeIgnoreScrollUntilMs = maxOf(
                        ourSwipeIgnoreScrollUntilMs,
                        doneUptime + OUR_SWIPE_IGNORE_SCROLL_MS,
                    )
                    postSwipeLockUntilMs = maxOf(
                        postSwipeLockUntilMs,
                        doneUptime + POST_SWIPE_SETTLE_LOCK_MS,
                    )
                    if (cardFp.isNotEmpty() && cardFp == lastSwipedCardFp) {
                        sameCardSwipeCount++
                    } else {
                        lastSwipedCardFp = cardFp
                        sameCardSwipeCount = 1
                    }
                    scheduleTrailingEvalLocked(
                        pkg,
                        POST_SWIPE_SETTLE_LOCK_MS + 60L,
                        reschedule = true,
                    )
                }
            } else {
                synchronized(lock) {
                    ourClickIgnoreUntilMs = maxOf(
                        ourClickIgnoreUntilMs,
                        doneUptime + OUR_CLICK_IGNORE_MS,
                    )
                }
            }
            CloneAutoMacroStatsFile.recordHit(service.applicationContext.filesDir, "hongguo_ad", doneWall)
            ToolboxCrashLog.append(
                service.applicationContext,
                "INFO",
                "host_auto_macro hongguo_${action.reason} pkg=$pkg method=$method",
            )
        } else {
            lastActionMethod = ""
            lastRejectReason = "action_failed"
            if (!HostAutoMacroPolicy.shouldThrottle(doneWall, lastHongguoFailWarnAtMs, 5_000L)) {
                lastHongguoFailWarnAtMs = doneWall
                ToolboxCrashLog.append(
                    service.applicationContext,
                    "WARN",
                    "host_auto_macro hongguo_${action.reason}_failed pkg=$pkg gestures=${service.canPerformGestures()} nodes=${captured.uiNodes.size} act=$activeActivity",
                )
            }
        }
        return ok
    }

    private fun performScrollForwardFallback(captured: CapturedTree): Boolean {
        val minH = (captured.screenH * 0.40f).toInt().coerceAtLeast(1)
        val minW = (captured.screenW * 0.35f).toInt().coerceAtLeast(1)
        val ranked = captured.scrollableCandidates
            .asSequence()
            .filter { c ->
                c.height >= minH &&
                    c.width >= minW &&
                    !c.className.contains("HorizontalScrollView", ignoreCase = true)
            }
            .sortedByDescending { c ->
                val pagerBonus = if (
                    c.className.contains("ViewPager", ignoreCase = true) ||
                    c.className.contains("RecyclerView", ignoreCase = true)
                ) {
                    1_000_000
                } else {
                    0
                }
                pagerBonus + c.height
            }
        for (candidate in ranked) {
            val node = captured.rawNodes.getOrNull(candidate.rawIndex) ?: continue
            val scrolled = try {
                node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            } catch (_: Throwable) {
                false
            }
            if (scrolled) return true
        }
        return false
    }

    private fun pickHostVaultEntry(
        ctx: android.content.Context,
        pkg: String,
    ): CloneAutoMacroPolicy.VaultCandidate? {
        val candidates = VaultStore.list(ctx).map { e ->
            CloneAutoMacroPolicy.VaultCandidate(e.id, e.pkg, e.cloneUid, e.username, e.password, e.totp)
        }
        return CloneAutoMacroPolicy.pickVaultEntry(pkg, 0, candidates)
    }

    private fun clickUiNode(
        service: ToolboxAccessibilityService,
        rawNodes: List<AccessibilityNodeInfo>,
        target: CloneViewActionPolicy.UiNode,
        preferTap: Boolean = false,
    ): Boolean = clickUiNodeWithMethod(service, rawNodes, target, preferTap).isNotEmpty()

    private fun clickUiNodeWithMethod(
        service: ToolboxAccessibilityService,
        rawNodes: List<AccessibilityNodeInfo>,
        target: CloneViewActionPolicy.UiNode,
        preferTap: Boolean = false,
    ): String = executeUiClick(service, rawNodes, target, preferTap).method

    private fun executeUiClick(
        service: ToolboxAccessibilityService,
        rawNodes: List<AccessibilityNodeInfo>,
        target: CloneViewActionPolicy.UiNode,
        preferTap: Boolean = false,
    ): ClickOutcome {
        val w = target.right - target.left
        val h = target.bottom - target.top
        val cx = (target.left + target.right) * 0.5f
        val cy = (target.top + target.bottom) * 0.5f
        val (screenW, screenH) = service.screenBounds()
        val hasTapBounds = w > 4 && h > 4 &&
            target.left >= 0 && target.top >= 0 &&
            cx < screenW && cy < screenH

        var triedTap = false
        if (preferTap && service.canPerformGestures() && hasTapBounds) {
            triedTap = true
            synchronized(lock) { ourGestureActive = true }
            val outcome = try {
                service.dispatchTapOutcome(cx, cy)
            } finally {
                val doneUptime = SystemClock.uptimeMillis()
                synchronized(lock) {
                    ourGestureActive = false
                    ourClickIgnoreUntilMs = maxOf(ourClickIgnoreUntilMs, doneUptime + OUR_CLICK_IGNORE_MS)
                }
            }
            when (outcome) {
                ToolboxAccessibilityService.GestureOutcome.COMPLETED -> {
                    return ClickOutcome("gesture_tap", interrupted = false)
                }
                ToolboxAccessibilityService.GestureOutcome.CANCELLED -> {
                    val pauseUntil = SystemClock.uptimeMillis() + USER_INTERRUPTED_BACKOFF_MS
                    synchronized(lock) {
                        userInteractionPauseUntilMs = maxOf(userInteractionPauseUntilMs, pauseUntil)
                    }
                    return ClickOutcome("", interrupted = true)
                }
                ToolboxAccessibilityService.GestureOutcome.TIMEOUT,
                ToolboxAccessibilityService.GestureOutcome.UNAVAILABLE -> {
                }
            }
        }

        val node = rawNodes.getOrNull(target.index)
        if (node != null) {
            var cur: AccessibilityNodeInfo? = node
            var hops = 0
            while (cur != null && hops <= 4) {
                val clickable = try {
                    cur.isClickable && cur.isEnabled
                } catch (_: Throwable) {
                    false
                }
                if (clickable) {
                    synchronized(lock) { ourGestureActive = true }
                    val acted = try {
                        cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    } catch (_: Throwable) {
                        false
                    } finally {
                        val doneUptime = SystemClock.uptimeMillis()
                        synchronized(lock) {
                            ourGestureActive = false
                            ourClickIgnoreUntilMs = maxOf(ourClickIgnoreUntilMs, doneUptime + OUR_CLICK_IGNORE_MS)
                        }
                    }
                    if (cur !== node) {
                        try {
                            cur.recycle()
                        } catch (_: Throwable) {
                        }
                    }
                    if (acted) return ClickOutcome("action_click", interrupted = false)
                    break
                }
                val parent = try {
                    cur.parent
                } catch (_: Throwable) {
                    null
                }
                if (cur !== node) {
                    try {
                        cur.recycle()
                    } catch (_: Throwable) {
                    }
                }
                cur = parent
                hops++
            }
            if (cur != null && cur !== node) {
                try {
                    cur.recycle()
                } catch (_: Throwable) {
                }
            }
        }
        if (!triedTap && hasTapBounds) {
            synchronized(lock) { ourGestureActive = true }
            val outcome = try {
                service.dispatchTapOutcome(cx, cy)
            } finally {
                val doneUptime = SystemClock.uptimeMillis()
                synchronized(lock) {
                    ourGestureActive = false
                    ourClickIgnoreUntilMs = maxOf(ourClickIgnoreUntilMs, doneUptime + OUR_CLICK_IGNORE_MS)
                }
            }
            when (outcome) {
                ToolboxAccessibilityService.GestureOutcome.COMPLETED -> {
                    return ClickOutcome("gesture_tap", interrupted = false)
                }
                ToolboxAccessibilityService.GestureOutcome.CANCELLED -> {
                    val pauseUntil = SystemClock.uptimeMillis() + USER_INTERRUPTED_BACKOFF_MS
                    synchronized(lock) {
                        userInteractionPauseUntilMs = maxOf(userInteractionPauseUntilMs, pauseUntil)
                    }
                    return ClickOutcome("", interrupted = true)
                }
                ToolboxAccessibilityService.GestureOutcome.TIMEOUT,
                ToolboxAccessibilityService.GestureOutcome.UNAVAILABLE -> {
                }
            }
        }
        return ClickOutcome("", interrupted = false)
    }

    private fun isPackageStillForeground(
        service: ToolboxAccessibilityService,
        expectedPkg: String,
    ): Boolean {
        if (expectedPkg.isEmpty()) return false
        return foregroundAppPackage(service) == expectedPkg
    }

    private fun foregroundAppPackage(service: ToolboxAccessibilityService): String {
        var bestPkg = ""
        var bestPrio = Int.MIN_VALUE
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                for (w in service.windows.orEmpty()) {
                    val wType = try { w.type } catch (_: Throwable) { -1 }
                    if (wType != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val r = try { w.root } catch (_: Throwable) { null } ?: continue
                    val rPkg = try { r.packageName?.toString()?.trim().orEmpty() } catch (_: Throwable) { "" }
                    try { r.recycle() } catch (_: Throwable) {}
                    if (rPkg.isEmpty() || HostAutoMacroPolicy.isTransientOverlayEvent(rPkg, "")) continue
                    val layer = try { w.layer } catch (_: Throwable) { 0 }
                    val prio = (if (try { w.isActive } catch (_: Throwable) { false }) 2000 else 0) +
                        (if (try { w.isFocused } catch (_: Throwable) { false }) 1000 else 0) +
                        layer
                    if (prio > bestPrio) {
                        bestPrio = prio
                        bestPkg = rPkg
                    }
                }
            } catch (_: Throwable) {
            }
        }
        if (bestPkg.isNotEmpty()) return bestPkg
        try {
            val active = service.rootInActiveWindow
            if (active != null) {
                val pkg = try { active.packageName?.toString()?.trim().orEmpty() } catch (_: Throwable) { "" }
                try { active.recycle() } catch (_: Throwable) {}
                if (pkg.isNotEmpty() &&
                    !HostAutoMacroPolicy.isTransientOverlayEvent(pkg, "") &&
                    pkg != service.packageName
                ) {
                    return pkg
                }
            }
        } catch (_: Throwable) {
        }
        return ""
    }

    private val hongguoProbeQueries = listOf(
        "上滑",
        "直播",
        "跳过",
        "广告",
        "秒",
        "剩余",
    )

    private fun captureUiTree(
        service: ToolboxAccessibilityService,
        expectedPkg: String,
    ): CapturedTree? {
        val startUptime = SystemClock.uptimeMillis()
        val (screenW, screenH) = service.screenBounds()
        val roots = pickTargetRoots(service, expectedPkg, screenW, screenH)
        if (roots.isEmpty()) return null
        val uiNodes = ArrayList<CloneViewActionPolicy.UiNode>(96)
        val rawNodes = ArrayList<AccessibilityNodeInfo>(96)
        val scrollableCandidates = ArrayList<ScrollCandidate>(8)
        val seenKeys = HashSet<String>(128)
        var visited = 0
        var probeHits = 0
        try {
            visited = collectBfs(
                roots = roots,
                screenW = screenW,
                screenH = screenH,
                uiNodes = uiNodes,
                rawNodes = rawNodes,
                scrollableCandidates = scrollableCandidates,
                seenKeys = seenKeys,
            )
            if (CloneAutoMacroPolicy.isHongguoDramaPackage(expectedPkg) &&
                (visited >= MAX_VISITED || rawNodes.size >= MAX_KEPT_NODES)
            ) {
                probeHits = probeHongguoTextNodes(
                    roots = roots,
                    screenW = screenW,
                    screenH = screenH,
                    uiNodes = uiNodes,
                    rawNodes = rawNodes,
                    seenKeys = seenKeys,
                )
            }
        } finally {
            for (r in roots) {
                if (rawNodes.none { it === r }) {
                    try { r.recycle() } catch (_: Throwable) {}
                }
            }
        }
        lastVisitedNodes = visited
        lastProbeHits = probeHits
        lastCaptureDurationMs = (SystemClock.uptimeMillis() - startUptime).coerceAtLeast(0L)
        if (rawNodes.isEmpty()) {
            return null
        }
        return CapturedTree(uiNodes, rawNodes, scrollableCandidates, screenW, screenH)
    }

    private fun nodeDedupKey(
        text: String,
        desc: String,
        viewId: String,
        bounds: Rect,
    ): String = "$text|$desc|$viewId|${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}"

    private fun probeHongguoTextNodes(
        roots: List<AccessibilityNodeInfo>,
        screenW: Int,
        screenH: Int,
        uiNodes: MutableList<CloneViewActionPolicy.UiNode>,
        rawNodes: MutableList<AccessibilityNodeInfo>,
        seenKeys: MutableSet<String>,
    ): Int {
        var hits = 0
        val maxProbeKeep = 36
        val maxTotalNodes = MAX_KEPT_NODES + maxProbeKeep
        for (root in roots) {
            for (query in hongguoProbeQueries) {
                if (hits >= maxProbeKeep || rawNodes.size >= maxTotalNodes) break
                val matches = try {
                    root.findAccessibilityNodeInfosByText(query)
                } catch (_: Throwable) {
                    null
                } ?: continue
                for (m in matches) {
                    var kept = false
                    try {
                        if (hits >= maxProbeKeep || rawNodes.size >= maxTotalNodes) {
                            continue
                        }
                        val bounds = Rect()
                        try { m.getBoundsInScreen(bounds) } catch (_: Throwable) {}
                        val hasValidBounds = bounds.right > bounds.left && bounds.bottom > bounds.top
                        val visible = try { m.isVisibleToUser } catch (_: Throwable) { true }
                        if (!visible ||
                            !hasValidBounds ||
                            !HostAutoMacroPolicy.isSubstantiallyOnScreen(
                                bounds.left,
                                bounds.top,
                                bounds.right,
                                bounds.bottom,
                                screenW,
                                screenH,
                            )
                        ) {
                            continue
                        }
                        val cls = try { m.className?.toString().orEmpty() } catch (_: Throwable) { "" }
                        val text = try { m.text?.toString().orEmpty() } catch (_: Throwable) { "" }
                        val desc = try { m.contentDescription?.toString().orEmpty() } catch (_: Throwable) { "" }
                        val hint = if (Build.VERSION.SDK_INT >= 26) {
                            try { m.hintText?.toString().orEmpty() } catch (_: Throwable) { "" }
                        } else {
                            ""
                        }
                        val viewId = try { m.viewIdResourceName.orEmpty() } catch (_: Throwable) { "" }
                        val key = nodeDedupKey(text, desc, viewId, bounds)
                        if (!seenKeys.add(key)) {
                            continue
                        }
                        val clickable = try { m.isClickable } catch (_: Throwable) { false }
                        val rawEditable = try { m.isEditable } catch (_: Throwable) { false }
                        val editable = rawEditable
                        val checkable = try { m.isCheckable } catch (_: Throwable) { false }
                        val checked = try { m.isChecked } catch (_: Throwable) { false }
                        val idx = rawNodes.size
                        rawNodes.add(m)
                        kept = true
                        hits++
                        uiNodes.add(
                            CloneViewActionPolicy.UiNode(
                                idx,
                                cls,
                                text,
                                desc,
                                hint,
                                viewId,
                                clickable,
                                editable,
                                checkable,
                                checked,
                                bounds.left,
                                bounds.top,
                                bounds.right,
                                bounds.bottom,
                            ),
                        )
                    } finally {
                        if (!kept) {
                            try { m.recycle() } catch (_: Throwable) {}
                        }
                    }
                }
            }
        }
        return hits
    }

    private fun pickTargetRoots(
        service: ToolboxAccessibilityService,
        expectedPkg: String,
        screenW: Int,
        screenH: Int,
    ): List<AccessibilityNodeInfo> {
        val candidates = ArrayList<Triple<Int, Boolean, AccessibilityNodeInfo>>(4)
        if (Build.VERSION.SDK_INT >= 21) {
            val rect = Rect()
            try {
                for (w in service.windows.orEmpty()) {
                    val wType = try { w.type } catch (_: Throwable) { -1 }
                    if (wType != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val r = try { w.root } catch (_: Throwable) { null } ?: continue
                    val rPkg = try { r.packageName?.toString()?.trim().orEmpty() } catch (_: Throwable) { "" }
                    if (rPkg != expectedPkg) {
                        try { r.recycle() } catch (_: Throwable) {}
                        continue
                    }
                    rect.setEmpty()
                    try { w.getBoundsInScreen(rect) } catch (_: Throwable) {}
                    val full = HostAutoMacroPolicy.isWindowFullScreen(
                        rect.left,
                        rect.top,
                        rect.right,
                        rect.bottom,
                        screenW,
                        screenH,
                    )
                    val layer = try { w.layer } catch (_: Throwable) { 0 }
                    val prio = (if (try { w.isActive } catch (_: Throwable) { false }) 2000 else 0) +
                        (if (try { w.isFocused } catch (_: Throwable) { false }) 1000 else 0) +
                        layer
                    candidates.add(Triple(prio, full, r))
                }
            } catch (_: Throwable) {
            }
        }
        if (candidates.isNotEmpty()) {
            candidates.sortByDescending { it.first }
            val maxKeep = if (candidates[0].second) 1 else minOf(2, candidates.size)
            val chosen = ArrayList<AccessibilityNodeInfo>(maxKeep)
            for (i in candidates.indices) {
                val r = candidates[i].third
                if (i < maxKeep) {
                    chosen.add(r)
                } else {
                    try { r.recycle() } catch (_: Throwable) {}
                }
            }
            return chosen
        }
        return try {
            val active = service.rootInActiveWindow
            if (active != null && active.packageName?.toString()?.trim() == expectedPkg) {
                listOf(active)
            } else {
                try { active?.recycle() } catch (_: Throwable) {}
                emptyList()
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun looksLikeSplashOrCloseControl(
        text: String,
        desc: String,
        viewId: String,
    ): Boolean {
        val idLower = viewId.lowercase(Locale.US)
        if (idLower.contains("close") ||
            idLower.contains("skip") ||
            idLower.contains("dismiss")
        ) {
            return true
        }
        val combined = "$text $desc".lowercase(Locale.US)
        if (combined.isBlank()) return false
        return combined.contains("跳过") ||
            combined.contains("关闭") ||
            combined.contains("skip") ||
            combined.contains("close") ||
            combined.contains("dismiss") ||
            combined.contains("×") ||
            combined.contains("✕") ||
            combined.contains("✖")
    }

    private fun looksLikeUsefulViewId(viewId: String): Boolean {
        if (viewId.isEmpty()) return false
        val lower = viewId.lowercase(Locale.US)
        return lower.contains("close") ||
            lower.contains("skip") ||
            lower.contains("dismiss") ||
            lower.contains("ad_") ||
            lower.contains("_ad") ||
            lower.contains("tt_") ||
            lower.contains("splash") ||
            lower.contains("agree") ||
            lower.contains("login") ||
            lower.contains("btn") ||
            lower.contains("live")
    }

    private fun collectBfs(
        roots: List<AccessibilityNodeInfo>,
        screenW: Int,
        screenH: Int,
        uiNodes: MutableList<CloneViewActionPolicy.UiNode>,
        rawNodes: MutableList<AccessibilityNodeInfo>,
        scrollableCandidates: MutableList<ScrollCandidate>,
        seenKeys: MutableSet<String>,
    ): Int {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>(64)
        for (root in roots) {
            queue.addLast(root to 0)
        }
        var visited = 0
        try {
            while (!queue.isEmpty()) {
                val (node, depth) = queue.removeFirst()
                var kept = false
                try {
                    if (depth > MAX_DEPTH || visited >= MAX_VISITED || rawNodes.size >= MAX_KEPT_NODES) {
                        continue
                    }
                    visited++

                    val bounds = Rect()
                    try { node.getBoundsInScreen(bounds) } catch (_: Throwable) {}
                    val hasValidBounds = bounds.right > bounds.left && bounds.bottom > bounds.top
                    if (depth > 0 && hasValidBounds &&
                        (bounds.right <= 0 || bounds.left >= screenW || bounds.bottom <= 0 || bounds.top >= screenH)
                    ) {
                        continue
                    }

                    val visible = try { node.isVisibleToUser } catch (_: Throwable) { true }
                    if (depth > 0 && !visible && !hasValidBounds) {
                        continue
                    }

                    val cls = try { node.className?.toString().orEmpty() } catch (_: Throwable) { "" }
                    val text = try { node.text?.toString().orEmpty() } catch (_: Throwable) { "" }
                    val desc = try { node.contentDescription?.toString().orEmpty() } catch (_: Throwable) { "" }
                    val hint = if (Build.VERSION.SDK_INT >= 26) {
                        try { node.hintText?.toString().orEmpty() } catch (_: Throwable) { "" }
                    } else {
                        ""
                    }
                    val viewId = try { node.viewIdResourceName.orEmpty() } catch (_: Throwable) { "" }
                    val clickable = try { node.isClickable } catch (_: Throwable) { false }
                    val rawEditable = try { node.isEditable } catch (_: Throwable) { false }
                    val onScreen = hasValidBounds && HostAutoMacroPolicy.isSubstantiallyOnScreen(
                        bounds.left,
                        bounds.top,
                        bounds.right,
                        bounds.bottom,
                        screenW,
                        screenH,
                    )
                    val editable = visible && rawEditable && onScreen
                    val checkable = try { node.isCheckable } catch (_: Throwable) { false }
                    val checked = try { node.isChecked } catch (_: Throwable) { false }
                    val scrollable = try { node.isScrollable } catch (_: Throwable) { false }

                    val keep = if (visible) {
                        onScreen && (
                            text.isNotEmpty() ||
                                desc.isNotEmpty() ||
                                hint.isNotEmpty() ||
                                clickable ||
                                editable ||
                                checkable ||
                                scrollable ||
                                looksLikeUsefulViewId(viewId)
                            )
                    } else {
                        onScreen && clickable && looksLikeSplashOrCloseControl(text, desc, viewId)
                    }

                    if (keep) {
                        val key = nodeDedupKey(text, desc, viewId, bounds)
                        if (seenKeys.add(key)) {
                            val idx = rawNodes.size
                            rawNodes.add(node)
                            kept = true
                            uiNodes.add(
                                CloneViewActionPolicy.UiNode(
                                    idx,
                                    cls,
                                    text,
                                    desc,
                                    hint,
                                    viewId,
                                    clickable,
                                    editable,
                                    checkable,
                                    checked,
                                    bounds.left,
                                    bounds.top,
                                    bounds.right,
                                    bounds.bottom,
                                ),
                            )
                            if (visible && scrollable && onScreen) {
                                scrollableCandidates.add(
                                    ScrollCandidate(idx, cls, bounds.width(), bounds.height()),
                                )
                            }
                        }
                    }

                    if (visited + queue.size < MAX_VISITED * 2 && rawNodes.size < MAX_KEPT_NODES) {
                        val childCount = try { node.childCount } catch (_: Throwable) { 0 }
                        for (i in 0 until childCount) {
                            if (visited + queue.size >= MAX_VISITED * 2) break
                            val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
                            queue.addLast(child to (depth + 1))
                        }
                    }
                } finally {
                    if (!kept && depth > 0) {
                        try { node.recycle() } catch (_: Throwable) {}
                    }
                }
            }
        } finally {
            while (!queue.isEmpty()) {
                val (leftover, leftoverDepth) = queue.removeFirst()
                if (leftoverDepth > 0) {
                    try { leftover.recycle() } catch (_: Throwable) {}
                }
            }
        }
        return visited
    }

    private fun recycleAll(rawNodes: List<AccessibilityNodeInfo>) {
        for (n in rawNodes) {
            try {
                n.recycle()
            } catch (_: Throwable) {
            }
        }
    }
}
