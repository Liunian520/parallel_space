package com.parallelspace.parallel_space

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 只在用户点「填入」时，把用户名和密码写入当前窗口的登录表单。
 * 不记录按键，也不持久化窗口内容。
 *
 * 覆盖：普通 EditText、密码框、WebView 内节点；先清空再 SET_TEXT，失败才全选+粘贴；1s 防抖。
 * 虚拟引擎分身跑在宿主进程里，无障碍同样能看到其窗口。
 *
 * 1.3.9：树遍历限深/限节点、异常全吞并写日志；fill 可在后台线程调用，
 * sleep 绝不在主线程；节点 recycle 更保守，避免 stale / double-recycle 崩服务。
 */
class ToolboxAccessibilityService : AccessibilityService() {
    @Volatile private var lastGestureWarnAtMs = 0L

    override fun onServiceConnected() {
        instance = this
        ToolboxCrashLog.installHandler(this, "a11y")
        ensureServiceInfoConfigured()
        val info = try { serviceInfo } catch (_: Throwable) { null }
        ToolboxCrashLog.append(
            this,
            "INFO",
            "a11y connected gestures=${canPerformGestures()} events=0x${Integer.toHexString(info?.eventTypes ?: 0)} flags=0x${Integer.toHexString(info?.flags ?: 0)}",
        )
        ToolboxController.noteAccessibility(this, enabled = true)
        HostAutoMacroRunner.onServiceConnected(this)
    }

    private fun ensureServiceInfoConfigured() {
        try {
            val info = serviceInfo ?: return
            val desiredEvents =
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_SCROLLED or
                    AccessibilityEvent.TYPE_VIEW_CLICKED
            val desiredFlags =
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            val nextEvents = info.eventTypes or desiredEvents
            val nextFlags = info.flags or desiredFlags
            val nextTimeout = if (info.notificationTimeout > 80L) 80L else info.notificationTimeout
            if (nextEvents != info.eventTypes ||
                nextFlags != info.flags ||
                nextTimeout != info.notificationTimeout
            ) {
                info.eventTypes = nextEvents
                info.flags = nextFlags
                info.notificationTimeout = nextTimeout
                serviceInfo = info
            }
        } catch (_: Throwable) {
        }
    }

    fun canPerformGestures(): Boolean {
        if (Build.VERSION.SDK_INT < 24) return false
        return try {
            val caps = serviceInfo?.capabilities ?: 0
            (caps and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
        } catch (_: Throwable) {
            false
        }
    }

    fun screenBounds(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                val bounds = wm?.maximumWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            } catch (_: Throwable) {
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        HostAutoMacroRunner.stop()
        if (instance === this) instance = null
        ToolboxController.noteAccessibility(this, enabled = false)
        ToolboxCrashLog.append(this, "INFO", "a11y unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        HostAutoMacroRunner.stop()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            HostAutoMacroRunner.onAccessibilityEvent(this, event)
        } catch (_: Throwable) {
        }
    }

    enum class GestureOutcome {
        COMPLETED,
        CANCELLED,
        TIMEOUT,
        UNAVAILABLE,
    }

    fun dispatchTap(x: Float, y: Float): Boolean =
        dispatchTapOutcome(x, y) == GestureOutcome.COMPLETED

    fun dispatchTapOutcome(x: Float, y: Float): GestureOutcome {
        if (Build.VERSION.SDK_INT < 24 || x < 0f || y < 0f) return GestureOutcome.UNAVAILABLE
        val path = Path().apply { moveTo(x, y) }
        return dispatchStrokeOutcome(path, 55L, 600L)
    }

    fun dispatchSwipeUp(): Boolean =
        dispatchSwipeUpOutcome() == GestureOutcome.COMPLETED

    fun dispatchSwipeUpOutcome(): GestureOutcome {
        if (Build.VERSION.SDK_INT < 24) return GestureOutcome.UNAVAILABLE
        val (w, h) = screenBounds()
        val cx = w * 0.5f
        val startY = h * 0.78f
        val endY = h * 0.22f
        if (cx <= 0f || startY <= endY) return GestureOutcome.UNAVAILABLE
        val path = Path().apply {
            moveTo(cx, startY)
            lineTo(cx, endY)
        }
        return dispatchStrokeOutcome(path, 180L, 900L)
    }

    private fun logGestureFailure(
        gestures: Boolean,
        posted: Boolean,
        cancelled: Boolean,
        error: Throwable? = null,
    ) {
        val now = SystemClock.uptimeMillis()
        if (now - lastGestureWarnAtMs < 4_000L) return
        lastGestureWarnAtMs = now
        ToolboxCrashLog.append(
            this,
            "WARN",
            "a11y gesture failed gestures=$gestures posted=$posted cancelled=$cancelled",
            error,
        )
    }

    private fun dispatchStrokeOutcome(
        path: Path,
        durationMs: Long,
        waitMs: Long,
    ): GestureOutcome {
        if (Build.VERSION.SDK_INT < 24) return GestureOutcome.UNAVAILABLE
        val hasGestureCap = canPerformGestures()
        if (!hasGestureCap) {
            logGestureFailure(gestures = false, posted = false, cancelled = false)
            return GestureOutcome.UNAVAILABLE
        }
        return try {
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            if (Looper.myLooper() == Looper.getMainLooper()) {
                val posted = dispatchGesture(gesture, null, null)
                if (!posted) {
                    logGestureFailure(gestures = true, posted = false, cancelled = false)
                    return GestureOutcome.UNAVAILABLE
                }
                return GestureOutcome.COMPLETED
            }
            val latch = CountDownLatch(1)
            val outcome = AtomicInteger(GestureOutcome.TIMEOUT.ordinal)
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    outcome.set(GestureOutcome.COMPLETED.ordinal)
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    outcome.set(GestureOutcome.CANCELLED.ordinal)
                    latch.countDown()
                }
            }
            val posted = dispatchGesture(gesture, callback, Handler(Looper.getMainLooper()))
            if (!posted) {
                logGestureFailure(gestures = true, posted = false, cancelled = false)
                return GestureOutcome.UNAVAILABLE
            }
            val finished = latch.await(waitMs, TimeUnit.MILLISECONDS)
            val resolved = if (!finished) {
                GestureOutcome.TIMEOUT
            } else {
                GestureOutcome.values()[outcome.get()]
            }
            if (resolved != GestureOutcome.COMPLETED) {
                logGestureFailure(
                    gestures = true,
                    posted = true,
                    cancelled = (resolved == GestureOutcome.CANCELLED) || !finished,
                )
            }
            resolved
        } catch (t: Throwable) {
            logGestureFailure(gestures = hasGestureCap, posted = false, cancelled = false, error = t)
            GestureOutcome.UNAVAILABLE
        }
    }

    override fun onInterrupt() {}

    // 1.3.27：被系统回收时尽量自救；拿到 WRITE_SECURE_SETTINGS 时会自动重新开启
    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        try { A11yKeeper.ensure(this, "taskRemoved") } catch (_: Throwable) {}
    }

    /**
     * @return true 表示至少成功写入了一个字段并校验通过。
     */
    fun fill(username: String, password: String): Boolean = try {
        val roots = collectRoots()
        if (roots.isEmpty()) {
            ToolboxCrashLog.append(this, "WARN", "fill: no roots")
            return false
        }
        var ok = false
        try {
            for (root in roots) {
                if (fillRoot(root, username, password, this)) {
                    ok = true
                    break
                }
            }
        } finally {
            for (r in roots) {
                try {
                    r.recycle()
                } catch (_: Throwable) {
                }
            }
        }
        ToolboxCrashLog.append(this, "INFO", "fill result=$ok")
        ok
    } catch (t: Throwable) {
        ToolboxCrashLog.append(this, "ERROR", "fill crashed", t)
        false
    }

    fun fillOtp(code: String): Boolean = try {
        if (code.isEmpty()) return false
        val roots = collectRoots()
        if (roots.isEmpty()) {
            ToolboxCrashLog.append(this, "WARN", "fillOtp: no roots")
            return false
        }
        var ok = false
        try {
            for (root in roots) {
                if (fillOtpRoot(root, code, this)) {
                    ok = true
                    break
                }
            }
        } finally {
            for (r in roots) {
                try {
                    r.recycle()
                } catch (_: Throwable) {
                }
            }
        }
        ToolboxCrashLog.append(this, "INFO", "fillOtp result=$ok")
        ok
    } catch (t: Throwable) {
        ToolboxCrashLog.append(this, "ERROR", "fillOtp crashed", t)
        false
    }

    /**
     * 优先取 TYPE_APPLICATION（分身登录页），跳过输入法 / 无障碍覆盖层 / 系统层。
     * 展开的悬浮窗常抢到 rootInActiveWindow，必须排到后面或丢弃无 EditText 的层。
     */
    private fun collectRoots(): List<AccessibilityNodeInfo> {
        val app = ArrayList<AccessibilityNodeInfo>()
        val other = ArrayList<AccessibilityNodeInfo>()
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                for (w in windows.orEmpty()) {
                    val r = try {
                        w.root
                    } catch (_: Throwable) {
                        null
                    } ?: continue
                    val type = try {
                        w.type
                    } catch (_: Throwable) {
                        -1
                    }
                    // 输入法 / 无障碍层几乎不可能是登录表单
                    if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
                        type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                    ) {
                        try {
                            r.recycle()
                        } catch (_: Throwable) {
                        }
                        continue
                    }
                    // 跳过本应用的系统层悬浮窗（TYPE_SYSTEM），避免填到工具箱自己
                    if (type == AccessibilityWindowInfo.TYPE_SYSTEM) {
                        val rPkg = try {
                            r.packageName?.toString()
                        } catch (_: Throwable) {
                            null
                        }
                        if (rPkg != null && rPkg == packageName) {
                            try {
                                r.recycle()
                            } catch (_: Throwable) {
                            }
                            continue
                        }
                    }
                    val bucket = if (type == AccessibilityWindowInfo.TYPE_APPLICATION) app else other
                    if (bucket.none { sameNode(it, r) } && app.none { sameNode(it, r) } && other.none { sameNode(it, r) }) {
                        bucket += r
                    } else {
                        try {
                            r.recycle()
                        } catch (_: Throwable) {
                        }
                    }
                }
            } catch (t: Throwable) {
                ToolboxCrashLog.append(this, "WARN", "collectRoots windows", t)
            }
        }
        // rootInActiveWindow 兜底（可能是悬浮窗，放最后）
        try {
            val active = rootInActiveWindow
            if (active != null) {
                val known = app + other
                if (known.none { sameNode(it, active) }) other += active
                else try {
                    active.recycle()
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
        ToolboxCrashLog.append(this, "INFO", "collectRoots app=${app.size} other=${other.size}")
        return app + other
    }

    private fun sameNode(a: AccessibilityNodeInfo, b: AccessibilityNodeInfo): Boolean = try {
        a == b || (a.windowId == b.windowId && a.viewIdResourceName == b.viewIdResourceName &&
            a.className == b.className && a.text == b.text)
    } catch (_: Throwable) {
        false
    }

    companion object {
        @Volatile
        var instance: ToolboxAccessibilityService? = null

        fun canPerformGesturesNow(): Boolean = instance?.canPerformGestures() ?: false

        private val fillExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "toolbox-a11y-fill").apply { isDaemon = true }
        }
        @Volatile private var lastCredFillAt = 0L
        @Volatile private var lastOtpFillAt = 0L
        private const val FILL_DEBOUNCE_MS = 1000L

        /**
         * 若当前在主线程，把填入挪到后台，避免 sleep / 深树遍历 ANR。
         * 1 秒内重复调用直接丢弃，防止双击 / 面板重建触发两次叠字。
         */
        fun fillOffMain(svc: ToolboxAccessibilityService, username: String, password: String): Boolean {
            val now = SystemClock.elapsedRealtime()
            val prev = lastCredFillAt
            if (now - prev < FILL_DEBOUNCE_MS) {
                ToolboxCrashLog.append(svc, "INFO", "fill debounce skip gap=${now - prev}ms")
                return true // 当作成功，避免上层再走「复制」退路把剪贴板搞乱
            }
            lastCredFillAt = now
            if (Looper.myLooper() != Looper.getMainLooper()) {
                return svc.fill(username, password)
            }
            val box = BooleanArray(1)
            val latch = java.util.concurrent.CountDownLatch(1)
            fillExecutor.execute {
                try {
                    box[0] = svc.fill(username, password)
                } catch (_: Throwable) {
                    box[0] = false
                } finally {
                    latch.countDown()
                }
            }
            return try {
                latch.await(4, java.util.concurrent.TimeUnit.SECONDS)
                box[0]
            } catch (_: Throwable) {
                false
            }
        }

        fun fillOtpOffMain(svc: ToolboxAccessibilityService, code: String): Boolean {
            if (code.isEmpty()) return false
            val now = SystemClock.elapsedRealtime()
            val prev = lastOtpFillAt
            if (now - prev < FILL_DEBOUNCE_MS) {
                ToolboxCrashLog.append(svc, "INFO", "fillOtp debounce skip gap=${now - prev}ms")
                return true
            }
            lastOtpFillAt = now
            if (Looper.myLooper() != Looper.getMainLooper()) {
                return svc.fillOtp(code)
            }
            val box = BooleanArray(1)
            val latch = java.util.concurrent.CountDownLatch(1)
            fillExecutor.execute {
                try {
                    box[0] = svc.fillOtp(code)
                } catch (_: Throwable) {
                    box[0] = false
                } finally {
                    latch.countDown()
                }
            }
            return try {
                latch.await(4, java.util.concurrent.TimeUnit.SECONDS)
                box[0]
            } catch (_: Throwable) {
                false
            }
        }
    }
}

private val USER_HINTS = listOf(
    "user", "email", "phone", "account", "login", "name", "mobile", "id",
    "用户", "账号", "帐号", "手机", "邮箱", "学号", "工号", "电话", "号码",
)
private val PASS_HINTS = listOf(
    "pass", "pwd", "password", "密码", "口令",
)

private const val MAX_DEPTH = 48
private const val MAX_NODES = 250

private fun fillRoot(
    root: AccessibilityNodeInfo,
    username: String,
    password: String,
    svc: ToolboxAccessibilityService,
): Boolean {
    val edits = ArrayList<AccessibilityNodeInfo>()
    val counter = AtomicInteger(0)
    try {
        collectEdits(root, edits, 0, counter)
    } catch (t: Throwable) {
        ToolboxCrashLog.append(svc, "ERROR", "collectEdits", t)
    }
    if (edits.isEmpty()) return false

    val passwordNode = edits.firstOrNull { looksLikePassword(it) }
    val userNode = when {
        username.isEmpty() -> null
        else -> {
            edits.firstOrNull { !looksLikePassword(it) && looksLikeUser(it) }
                ?: passwordNode?.let { pwd ->
                    val idx = edits.indexOf(pwd)
                    if (idx > 0) edits.subList(0, idx).asReversed().firstOrNull { !looksLikePassword(it) } else null
                }
                ?: edits.firstOrNull { !looksLikePassword(it) }
        }
    }
    val focused = edits.firstOrNull { try { it.isFocused } catch (_: Throwable) { false } }

    val written = HashSet<String>()
    fun writeOnce(n: AccessibilityNodeInfo?, value: String): Boolean {
        if (n == null || value.isEmpty()) return false
        val key = nodeKey(n)
        if (!written.add(key)) {
            ToolboxCrashLog.append(svc, "INFO", "write skip duplicate-node key=$key")
            return false
        }
        return writeText(n, value, svc)
    }
    var ok = false
    try {
        ToolboxCrashLog.append(
            svc, "INFO",
            "fillRoot edits=${edits.size} user=${userNode?.let(::fieldLabel)} pass=${passwordNode?.let(::fieldLabel)} focused=${focused?.let(::fieldLabel)}",
        )
        when {
            passwordNode != null && userNode != null && username.isNotEmpty() && password.isNotEmpty() -> {
                val u = writeOnce(userNode, username)
                val p = writeOnce(passwordNode, password)
                ok = u || p
            }
            focused != null && looksLikePassword(focused) && password.isNotEmpty() -> {
                ok = writeOnce(focused, password)
                if (username.isNotEmpty()) ok = writeOnce(userNode, username) || ok
            }
            focused != null && try { focused.isEditable } catch (_: Throwable) { false } -> {
                if (username.isNotEmpty() && !looksLikePassword(focused)) ok = writeOnce(focused, username)
                if (password.isNotEmpty() && passwordNode != null) ok = writeOnce(passwordNode, password) || ok
                else if (password.isNotEmpty() && looksLikePassword(focused)) ok = writeOnce(focused, password) || ok
            }
            passwordNode != null && password.isNotEmpty() -> ok = writeOnce(passwordNode, password)
            userNode != null && username.isNotEmpty() -> ok = writeOnce(userNode, username)
        }
    } finally {
        for (n in edits) {
            try {
                n.recycle()
            } catch (_: Throwable) {
            }
        }
    }
    return ok
}

private fun fillOtpRoot(
    root: AccessibilityNodeInfo,
    code: String,
    svc: ToolboxAccessibilityService,
): Boolean {
    val edits = ArrayList<AccessibilityNodeInfo>()
    val counter = AtomicInteger(0)
    try {
        collectEdits(root, edits, 0, counter)
    } catch (t: Throwable) {
        ToolboxCrashLog.append(svc, "ERROR", "fillOtp collectEdits", t)
    }
    if (edits.isEmpty()) return false
    return try {
        val infos = edits.mapIndexed { idx, node ->
            val hint = meta(node)
            val inputType = try { node.inputType } catch (_: Throwable) { 0 }
            val numeric = (inputType and android.text.InputType.TYPE_MASK_CLASS).let {
                it == android.text.InputType.TYPE_CLASS_NUMBER || it == android.text.InputType.TYPE_CLASS_PHONE
            }
            val maxLen = try { node.maxTextLength } catch (_: Throwable) { -1 }
            val focused = try { node.isFocused } catch (_: Throwable) { false }
            val editable = try { node.isEditable } catch (_: Throwable) { true }
            val visible = try { node.isVisibleToUser } catch (_: Throwable) { true }
            val isPwd = safeIsPassword(node)
            val isOtp = CloneViewFillPolicy.looksLikeOtp(hint, numeric, maxLen)
            val isUser = CloneViewFillPolicy.looksLikeUser(hint)
            CloneViewFillPolicy.FieldInfo(idx, isPwd, isOtp, isUser, focused, editable, visible, numeric, maxLen, hint)
        }
        val plan = CloneViewFillPolicy.planOtpFill(infos, code)
        if (!plan.any()) return false
        if (plan.splitPerBox) {
            var count = 0
            val targets = ArrayList<Pair<AccessibilityNodeInfo, String>>(plan.indices.size)
            for (pos in plan.indices.indices) {
                val idx = plan.indices[pos]
                if (idx in edits.indices && pos < code.length) {
                    val digit = code[pos].toString()
                    val node = edits[idx]
                    targets += node to digit
                    if (writeText(node, digit, svc, skipClearIfEmpty = true)) count++
                }
            }
            for ((node, digit) in targets) {
                refresh(node)
                if (currentText(node) != digit) {
                    if (writeText(node, digit, svc, skipClearIfEmpty = true)) count++
                }
            }
            count > 0
        } else {
            val idx = plan.indices[0]
            idx in edits.indices && writeText(edits[idx], code, svc)
        }
    } finally {
        for (n in edits) {
            try {
                n.recycle()
            } catch (_: Throwable) {
            }
        }
    }
}

private fun collectEdits(
    node: AccessibilityNodeInfo?,
    out: MutableList<AccessibilityNodeInfo>,
    depth: Int,
    counter: AtomicInteger,
) {
    if (node == null) return
    if (depth > MAX_DEPTH) return
    if (counter.get() >= MAX_NODES) return
    counter.incrementAndGet()
    try {
        val cls = node.className?.toString().orEmpty()
        val isWeb = cls.contains("WebView", true) || cls.contains("chromium", true)
        val edit = try {
            node.isEditable ||
                cls.contains("EditText", true) ||
                cls.contains("TextInputEditText", true) ||
                cls.contains("TextField", true) ||
                (cls.contains("AutoComplete", true) && node.isFocusable)
        } catch (_: Throwable) {
            false
        }
        val webInput = try {
            !isWeb && node.isFocusable && node.isClickable &&
                (looksLikePassword(node) || looksLikeUser(node)) &&
                (node.text?.isNotEmpty() == true || (Build.VERSION.SDK_INT >= 26 && node.hintText != null))
        } catch (_: Throwable) {
            false
        }
        if (edit || webInput) {
            val copy = try {
                AccessibilityNodeInfo.obtain(node)
            } catch (_: Throwable) {
                null
            }
            if (copy != null) out += copy
        }
        val childCount = try {
            node.childCount
        } catch (_: Throwable) {
            0
        }
        for (i in 0 until childCount) {
            if (counter.get() >= MAX_NODES) break
            val child = try {
                node.getChild(i)
            } catch (_: Throwable) {
                null
            } ?: continue
            try {
                collectEdits(child, out, depth + 1, counter)
            } finally {
                try {
                    child.recycle()
                } catch (_: Throwable) {
                }
            }
        }
    } catch (_: Throwable) {
    }
}

private fun meta(n: AccessibilityNodeInfo): String = try {
    val id = n.viewIdResourceName.orEmpty()
    val hint = if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString().orEmpty() else ""
    val desc = n.contentDescription?.toString().orEmpty()
    val text = n.text?.toString().orEmpty()
    "$id $hint $desc $text".lowercase()
} catch (_: Throwable) {
    ""
}

private fun looksLikeUser(n: AccessibilityNodeInfo): Boolean {
    val s = meta(n)
    return USER_HINTS.any { s.contains(it) }
}

private fun looksLikePassword(n: AccessibilityNodeInfo): Boolean {
    try {
        if (n.isPassword) return true
    } catch (_: Throwable) {
    }
    val s = meta(n)
    return PASS_HINTS.any { s.contains(it) }
}

/**
 * 写入策略（针对 HyperOS / 部分 App 的「SET_TEXT 追加」与「node.text 未刷新」）：
 * 1. 已是目标值 → 跳过（避免二次写入叠字）
 * 2. 先清空（SET_TEXT ""），再 SET_TEXT 完整值一次
 * 3. 刷新节点后做**精确**相等校验（禁止 endsWith 宽松匹配，那会把叠字当成成功）
 * 4. SET_TEXT 失败才：焦点 → 全选 → 粘贴一次
 * 禁止在主线程 sleep。
 */
private fun writeText(
    node: AccessibilityNodeInfo,
    text: String,
    svc: ToolboxAccessibilityService,
    skipClearIfEmpty: Boolean = false,
): Boolean {
    if (text.isEmpty()) return false
    val hint = fieldLabel(node)
    val before = currentText(node)
    val beforeLen = before.length
    ToolboxCrashLog.append(
        svc, "INFO",
        "write begin hint=$hint cls=${safeClass(node)} beforeLen=$beforeLen wantLen=${text.length} pwd=${safeIsPassword(node)}",
    )
    // 已正确：不要再写，否则 HyperOS 上 SET_TEXT 会追加成两份
    if (!safeIsPassword(node) && before == text) {
        ToolboxCrashLog.append(svc, "INFO", "write skip already-correct hint=$hint")
        return true
    }

    try {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    } catch (_: Throwable) {
    }
    pauseBriefly()

    // 分格验证码若本来为空，不发送多余的空串清空指令（部分分格控件收到空串会自动跳回上一格）；其余场景先清再写
    if (!CloneLoginCompatPolicy.shouldSkipClearForSplitBox(skipClearIfEmpty, before)) {
        clearField(node)
        pauseBriefly()
    }

    val setOk = setTextAction(node, text)
    pauseBriefly()
    refresh(node)
    val afterSet = currentText(node)
    ToolboxCrashLog.append(
        svc, "INFO",
        "write SET_TEXT ok=$setOk afterLen=${afterSet.length} exact=${afterSet == text} hint=$hint",
    )
    if (exactOrPasswordOk(node, text, afterSet) || (safeIsPassword(node) && setOk)) {
        ToolboxCrashLog.append(svc, "INFO", "write done method=SET_TEXT hint=$hint afterLen=${afterSet.length}")
        return true
    }

    // SET_TEXT 未精确落地：全选后粘贴一次（禁止不清空就粘贴）
    val pasted = pasteOnce(node, text, svc)
    pauseBriefly()
    refresh(node)
    val afterPaste = currentText(node)
    ToolboxCrashLog.append(
        svc, "INFO",
        "write PASTE ok=$pasted afterLen=${afterPaste.length} exact=${afterPaste == text} hint=$hint",
    )
    if (exactOrPasswordOk(node, text, afterPaste)) {
        ToolboxCrashLog.append(svc, "INFO", "write done method=PASTE hint=$hint afterLen=${afterPaste.length}")
        return true
    }

    // 密码框往往读不到 text；SET_TEXT 或 PASTE 任一返回 true 就算成功，但我们已经先清空，不会叠字
    if (safeIsPassword(node) && (setOk || pasted)) {
        ToolboxCrashLog.append(svc, "INFO", "write done method=password-trust set=$setOk paste=$pasted hint=$hint")
        return true
    }
    ToolboxCrashLog.append(svc, "WARN", "write failed hint=$hint beforeLen=$beforeLen afterLen=${afterPaste.length}")
    return false
}

private fun setTextAction(node: AccessibilityNodeInfo, text: String): Boolean = try {
    val args = Bundle()
    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
    node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
} catch (_: Throwable) {
    false
}

private fun clearField(node: AccessibilityNodeInfo) {
    try {
        setTextAction(node, "")
    } catch (_: Throwable) {
    }
    try {
        val len = currentText(node).length
        if (len > 0) {
            val args = Bundle()
            args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
            setTextAction(node, "")
        }
    } catch (_: Throwable) {
    }
}

private fun pasteOnce(node: AccessibilityNodeInfo, text: String, svc: ToolboxAccessibilityService): Boolean = try {
    // 再清一次 + 全选，确保粘贴是替换而不是追加
    clearField(node)
    pauseBriefly()
    refresh(node)
    if (!ToolboxController.copyText(svc, text, sensitive = true)) {
        return false
    }
    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    pauseBriefly()
    val len = currentText(node).length
    if (len > 0) {
        val args = Bundle()
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len.coerceAtLeast(1))
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
    }
    node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
} catch (_: Throwable) {
    false
}

private fun exactOrPasswordOk(node: AccessibilityNodeInfo, expected: String, cur: String): Boolean {
    if (safeIsPassword(node)) return false // 密码交给调用方用 setOk/pasted 判断，这里不做「宽松成功」
    return cur == expected
}

private fun currentText(node: AccessibilityNodeInfo): String = try {
    node.text?.toString().orEmpty()
} catch (_: Throwable) {
    ""
}

private fun safeIsPassword(node: AccessibilityNodeInfo): Boolean = try {
    node.isPassword
} catch (_: Throwable) {
    false
}

private fun safeClass(node: AccessibilityNodeInfo): String = try {
    node.className?.toString().orEmpty().substringAfterLast('.')
} catch (_: Throwable) {
    "?"
}

private fun fieldLabel(node: AccessibilityNodeInfo): String = try {
    val id = node.viewIdResourceName?.substringAfterLast('/') ?: ""
    val hint = if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString().orEmpty() else ""
    val desc = node.contentDescription?.toString().orEmpty()
    listOf(id, hint, desc).firstOrNull { it.isNotBlank() } ?: safeClass(node)
} catch (_: Throwable) {
    "?"
}

private fun refresh(node: AccessibilityNodeInfo) {
    try {
        node.refresh()
    } catch (_: Throwable) {
    }
}

private fun pauseBriefly() {
    if (Looper.myLooper() == Looper.getMainLooper()) return
    try {
        SystemClock.sleep(50)
    } catch (_: Throwable) {
    }
}

/** 节点身份：同一填入过程中同一字段只写一次。 */
private fun nodeKey(n: AccessibilityNodeInfo): String = try {
    "${n.windowId}|${n.viewIdResourceName}|${n.className}|${n.hashCode()}"
} catch (_: Throwable) {
    n.hashCode().toString()
}
