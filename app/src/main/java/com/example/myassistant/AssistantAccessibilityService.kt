package com.example.myassistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

class AssistantAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AssistantAccessibilityService? = null
        @Volatile
        var lastForegroundPackage: String = ""
        @Volatile
        var lastScreenshotWidth: Int = 0
        @Volatile
        var lastScreenshotHeight: Int = 0
        @Volatile
        var cancelCurrentAction = false
        private val recentUserActions = Collections.synchronizedList(mutableListOf<String>())
        @Volatile
        private var lastChatPushAt = 0L
        @Volatile
        private var lastChatDigest = ""

        fun getLearnedActionsSummary(): String = synchronized(recentUserActions) {
            if (recentUserActions.isEmpty()) "None yet" else recentUserActions.joinToString(" -> ")
        }
    }

    // Service lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        GeminiLiveClient.onScreenRotated()
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    // Event monitoring

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            pkg.isNotBlank() && pkg != "com.android.systemui" &&
            lastForegroundPackage != pkg
        ) {
            lastForegroundPackage = pkg
            FloatingAssistantService.onForegroundAppChanged()
        }
        // New screen or app reported by Android: ask Maple to send a fresh frame.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            pkg.isNotBlank() && pkg != packageName && pkg != "com.android.systemui"
        ) {
            GeminiLiveClient.onScreenChanged()
        }
        if (pkg.isBlank() || pkg == packageName || pkg == "com.android.systemui") return

        val lowerPkg = pkg.lowercase()
        val isChatApp = lowerPkg.contains("orca") ||
            lowerPkg.contains("viber") ||
            lowerPkg.contains("messaging") ||
            lowerPkg.contains("mms")
        if (isChatApp && (
                event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                    event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                )
        ) {
            val now = System.currentTimeMillis()
            if (now - lastChatPushAt >= 600L) {
                lastChatPushAt = now
                val latest = readChatThread(8)
                if (latest.isNotBlank() && latest != "No visible chat messages found." && latest != lastChatDigest) {
                    lastChatDigest = latest
                    GeminiLiveClient.pushLiveChatUpdate(latest)
                }
            }
        }

        if (WatchHistoryStore.detectCategory(pkg) != null) {
            val candidate = event.text?.joinToString(" ")?.trim()?.takeIf { it.isNotEmpty() }
                ?: event.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (candidate != null) WatchHistoryStore.recordCandidate(this, pkg, candidate)
        }
        val entry = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "Opened screen in $pkg"
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val label = event.text?.joinToString(" ")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: event.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                if (label != null) "Tapped $label in $pkg" else null
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val typed = event.text?.joinToString(" ")?.trim()?.takeIf { it.isNotEmpty() }
                if (typed != null) "Typed $typed in $pkg" else null
            }
            else -> null
        }
        if (entry != null) synchronized(recentUserActions) {
            if (recentUserActions.lastOrNull() != entry) {
                recentUserActions.add(entry)
                while (recentUserActions.size > 15) recentUserActions.removeAt(0)
            }
        }
    }

    // Screen metrics & window queries

    fun getLiveScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width().coerceAtLeast(1) to b.height().coerceAtLeast(1)
        } else {
            val pt = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(pt)
            pt.x.coerceAtLeast(1) to pt.y.coerceAtLeast(1)
        }
        val dm = resources.displayMetrics
        Log.d("MapleCoords", "getLiveScreenSize: ${result.first}x${result.second} density=${dm.density} densityDpi=${dm.densityDpi} scaledDensity=${dm.scaledDensity}")
        return result
    }

    fun getOrientationLabel(): String {
        val (w, h) = getLiveScreenSize()
        return if (w > h) "landscape" else "portrait"
    }

    fun normalizeTapCoordinates(rawX: Float, rawY: Float): Pair<Float, Float> {
        val (w, h) = getLiveScreenSize()
        Log.d("MapleCoords", "normalizeTapCoordinates raw=($rawX,$rawY) screen=${w}x${h}")
        // No guessing/heuristic: treat input as real screen pixels and clamp only.
        val x = rawX.coerceIn(0f, (w - 1).toFloat())
        val y = rawY.coerceIn(0f, (h - 1).toFloat())
        Log.d("MapleCoords", "normalizeTapCoordinates result=($x,$y)")
        return x to y
    }

    private fun getAllWindowRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            val winList = windows
            if (!winList.isNullOrEmpty()) {
                for (win in winList) {
                    val r = win?.root ?: continue
                    val pkg = r.packageName?.toString().orEmpty()
                    if (pkg.isNotEmpty() && pkg != packageName) {
                        roots.add(r)
                    }
                }
            }
        } catch (ignored: Exception) {
        }
        val active = rootInActiveWindow
        val activePkg = active?.packageName?.toString().orEmpty()
        if (active != null && activePkg.isNotEmpty() && activePkg != packageName && roots.none { it == active }) {
            roots.add(0, active)
        }
        return roots
    }

    private fun findFirstEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) findFirstEditableNode(node.getChild(i))?.let { return it }
        return null
    }

    // Node actions & text input

    fun clickByText(targetText: String): Boolean = clickByTextOrDesc(targetText)

    fun clickByTextOrDesc(vararg targets: String): Boolean {
        val roots = getAllWindowRoots()
        Log.d("MapleDecision", "clickByTextOrDesc targets=${targets.toList()} roots=${roots.size}")
        if (roots.isEmpty()) {
            Log.d("MapleDecision", "clickByTextOrDesc: no window roots")
            return false
        }
        val wanted = targets.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val rect = Rect()
        var bestMatch: AccessibilityNodeInfo? = null
        var exactHit = false

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || exactHit) return
            val txt = node.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val isExact = wanted.any { w -> txt == w || desc == w }
            val isPartial = !isExact && wanted.any { w -> txt.contains(w) || desc.contains(w) }
            if (isExact || (isPartial && bestMatch == null)) {
                var clickable: AccessibilityNodeInfo? = node
                while (clickable != null && !clickable.isClickable) clickable = clickable.parent
                bestMatch = clickable ?: node
                if (isExact) {
                    exactHit = true
                    return
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }

        for (r in roots) {
            if (!exactHit) walk(r)
        }
        val hit = bestMatch ?: run {
            Log.d("MapleDecision", "clickByTextOrDesc: no matching element for ${targets.toList()}")
            return false
        }
        hit.getBoundsInScreen(rect)
        Log.d("MapleDecision", "clickByTextOrDesc: matched bounds=$rect center=(${rect.exactCenterX()},${rect.exactCenterY()}) clickable=${hit.isClickable}")
        TouchRippleOverlay.showTapRipple(this, rect.exactCenterX(), rect.exactCenterY())
        return if (hit.isClickable) hit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        else tapAtRealCoordinates(rect.exactCenterX(), rect.exactCenterY())
    }

    // Returns the smallest visible label under a tap point. Used by the autopilot gate.
    fun labelAtCoordinates(rawX: Float, rawY: Float): String {
        val roots = getAllWindowRoots()
        Log.d("MapleDecision", "labelAtCoordinates raw=($rawX,$rawY) roots=${roots.size}")
        if (roots.isEmpty()) return ""
        val (liveW, liveH) = getLiveScreenSize()
        val sw = lastScreenshotWidth
        val sh = lastScreenshotHeight
        var lx = rawX
        var ly = rawY
        if (sw > 0 && sh > 0) {
            lx = rawX * (liveW.toFloat() / sw.toFloat())
            ly = rawY * (liveH.toFloat() / sh.toFloat())
        }
        val (px, py) = normalizeTapCoordinates(lx, ly)
        Log.d("MapleDecision", "labelAtCoordinates normalized=($px,$py)")
        val x = px.toInt()
        val y = py.toInt()
        val rect = Rect()
        var best = ""
        var bestArea = Long.MAX_VALUE
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            node.getBoundsInScreen(rect)
            if (rect.contains(x, y)) {
                val label = ((node.text?.toString().orEmpty()) + " " +
                    (node.contentDescription?.toString().orEmpty())).trim()
                if (label.isNotEmpty()) {
                    val area = rect.width().toLong() * rect.height().toLong()
                    if (area in 1 until bestArea) {
                        best = label
                        bestArea = area
                    }
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        for (r in roots) walk(r)
        Log.d("MapleDecision", "labelAtCoordinates result=\"$best\"")
        return best
    }

    fun focusChatInputBox(): Boolean {
        val roots = getAllWindowRoots()
        if (roots.isEmpty()) return false
        val (_, liveH) = getLiveScreenSize()
        val minBottomY = liveH * 0.45f
        val rect = Rect()
        var best: AccessibilityNodeInfo? = null
        var bestBottom = -1
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            if (node.isEditable) {
                node.getBoundsInScreen(rect)
                if (rect.centerY() >= minBottomY && rect.bottom > bestBottom) {
                    best = node
                    bestBottom = rect.bottom
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        for (r in roots) walk(r)
        val target = best ?: roots.firstNotNullOfOrNull { findFirstEditableNode(it) } ?: return false
        target.getBoundsInScreen(rect)
        TouchRippleOverlay.showTapRipple(this, rect.exactCenterX(), rect.exactCenterY())
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    }

    fun readChatInputText(): String {
        val roots = getAllWindowRoots()
        val input = roots.firstNotNullOfOrNull {
            it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditableNode(it)
        } ?: return ""
        return input.text?.toString().orEmpty()
    }

    suspend fun tapSendButtonSmart(expectedDraft: String? = null): Boolean {
        val draft = expectedDraft?.trim().orEmpty()
        val textHit = clickByTextOrDesc("Send message", "Send SMS", "Send MMS", "Send", "SMS", "Send chat", "Send button", "Ipadala")
        if (textHit) {
            if (draft.isNotEmpty()) {
                delay(700)
                val remaining = readChatInputText()
                if (remaining.contains(draft, ignoreCase = true) || remaining.trim() == draft) {
                    return false
                }
            }
            return true
        }
        val roots = getAllWindowRoots()
        val input = roots.firstNotNullOfOrNull {
            it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditableNode(it)
        }
        if (input != null) {
            val rect = Rect()
            input.getBoundsInScreen(rect)
            val (liveW, _) = getLiveScreenSize()
            tapAtRealCoordinates((liveW.toFloat() - 68f).coerceAtLeast(rect.right + 24f), rect.exactCenterY())
            if (draft.isNotEmpty()) {
                delay(700)
                val remaining = readChatInputText()
                if (remaining.contains(draft, ignoreCase = true) || remaining.trim() == draft) {
                    return false
                }
            }
            return true
        }
        val submitted = submitSearchAction()
        if (submitted && draft.isNotEmpty()) {
            delay(700)
            val remaining = readChatInputText()
            if (remaining.contains(draft, ignoreCase = true) || remaining.trim() == draft) {
                return false
            }
        }
        return submitted
    }

    suspend fun typeTextFluidly(text: String): Boolean {
        cancelCurrentAction = false
        val roots = getAllWindowRoots()
        val target = roots.firstNotNullOfOrNull {
            it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditableNode(it)
        } ?: return false
        val rect = Rect()
        target.getBoundsInScreen(rect)
        TouchRippleOverlay.showTapRipple(this, rect.exactCenterX(), rect.exactCenterY())
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        delay(150)
        val currentTyped = StringBuilder()
        var setTextOk = true
        for (ch in text) {
            if (cancelCurrentAction) return false
            currentTyped.append(ch)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, currentTyped.toString())
            }
            if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                setTextOk = false
                break
            }
            delay(45L)
        }
        if (setTextOk) return true
        // Fallback: paste via clipboard for inputs that reject ACTION_SET_TEXT.
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("maple", text))
            delay(120)
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            delay(120)
            target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (e: Exception) {
            false
        }
    }

    fun submitSearchAction(): Boolean {
        val focused = getAllWindowRoots().firstNotNullOfOrNull {
            it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } else false
    }

    // Human-like gesture helpers

    private val humanRng = java.util.Random()

    private fun humanOffset(maxPx: Float = 3f): Float = (humanRng.nextFloat() * 2f - 1f) * maxPx

    private fun humanMs(baseMs: Long, spread: Float = 0.22f): Long {
        val factor = 1f + (humanRng.nextFloat() * 2f - 1f) * spread
        return (baseMs * factor).toLong().coerceAtLeast(40L)
    }

    private fun humanTapMs(): Long = 70L + humanRng.nextInt(45).toLong()

    private fun clampToScreen(x: Float, y: Float): Pair<Float, Float> {
        val (liveW, liveH) = getLiveScreenSize()
        return x.coerceIn(0f, (liveW - 1).toFloat()) to y.coerceIn(0f, (liveH - 1).toFloat())
    }

    private fun jitteredPoint(x: Float, y: Float, maxPx: Float = 3f): Pair<Float, Float> {
        val (nx, ny) = normalizeTapCoordinates(x, y)
        return clampToScreen(nx + humanOffset(maxPx), ny + humanOffset(maxPx))
    }

    // Curved swipe path, like a real thumb moving on glass.
    private fun humanSwipePath(sx: Float, sy: Float, ex: Float, ey: Float): Path {
        val dx = ex - sx
        val dy = ey - sy
        val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val bendMag = (len * (0.025f + humanRng.nextFloat() * 0.05f)).coerceAtMost(60f)
        val side = if (humanRng.nextBoolean()) 1f else -1f
        val nx = -dy / len
        val ny = dx / len
        val (ctrlX, ctrlY) = clampToScreen(
            (sx + ex) / 2f + nx * bendMag * side,
            (sy + ey) / 2f + ny * bendMag * side
        )
        return Path().apply {
            moveTo(sx, sy)
            quadTo(ctrlX, ctrlY, ex, ey)
        }
    }

    // Gestures & system actions

    fun navigateBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun tapAtCoordinates(x: Float, y: Float): Boolean {
        val (liveW, liveH) = getLiveScreenSize()
        Log.d("MapleCoords", "tapAtCoordinates input=($x,$y) screen=${liveW}x${liveH} screenshot=${lastScreenshotWidth}x${lastScreenshotHeight} density=${resources.displayMetrics.density}")
        // Scale from screenshot space to real screen space.
        var rx = x
        var ry = y
        val sw = lastScreenshotWidth
        val sh = lastScreenshotHeight
        if (sw > 0 && sh > 0) {
            rx = x * (liveW.toFloat() / sw.toFloat())
            ry = y * (liveH.toFloat() / sh.toFloat())
            Log.d("MapleCoords", "tapAtCoordinates scaledFromScreenshot=($rx,$ry) ratio=${liveW.toFloat()/sw}x${liveH.toFloat()/sh}")
        } else {
            Log.d("MapleCoords", "tapAtCoordinates noScreenshotDims, using input as-is")
        }
        val tx = rx.coerceIn(0f, (liveW - 1).toFloat())
        val ty = ry.coerceIn(0f, (liveH - 1).toFloat())
        // No jitter: use exact scaled coordinate.
        Log.d("MapleCoords", "tapAtCoordinates final=($tx,$ty)")
        TouchRippleOverlay.showTapRipple(this, tx, ty)
        val path = Path().apply { moveTo(tx, ty) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, humanTapMs())).build()
        val ok = dispatchGesture(gesture, null, null)
        Log.d("MapleCoords", "tapAtCoordinates dispatchGesture=$ok at ($tx,$ty)")
        return ok
    }

    // Real-screen coordinate path for internal callers (no screenshot scaling).
    fun tapAtRealCoordinates(x: Float, y: Float): Boolean {
        val (liveW, liveH) = getLiveScreenSize()
        Log.d("MapleCoords", "tapAtRealCoordinates input=($x,$y) screen=${liveW}x${liveH}")
        val (tx, ty) = jitteredPoint(x, y, 2.5f)
        Log.d("MapleCoords", "tapAtRealCoordinates finalJittered=($tx,$ty)")
        TouchRippleOverlay.showTapRipple(this, tx, ty)
        val path = Path().apply { moveTo(tx, ty) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, humanTapMs())).build()
        val ok = dispatchGesture(gesture, null, null)
        Log.d("MapleCoords", "tapAtRealCoordinates dispatchGesture=$ok at ($tx,$ty)")
        return ok
    }

    fun longPressAt(x: Float, y: Float, holdMs: Long = 650L): Boolean {
        val (tx, ty) = jitteredPoint(x, y, 2.5f)
        val hold = holdMs + humanRng.nextInt(60).toLong()
        TouchRippleOverlay.showHold(this, tx, ty, hold)
        val path = Path().apply { moveTo(tx, ty) }
        val stroke = GestureDescription.StrokeDescription(path, 0, hold)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun dragOnScreen(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long = 500): Boolean {
        val (sx, sy) = jitteredPoint(startX, startY, 3f)
        val (ex, ey) = jitteredPoint(endX, endY, 4f)
        val ms = humanMs(durationMs)
        val path = humanSwipePath(sx, sy, ex, ey)
        TouchRippleOverlay.showSwipe(this, path, ms)
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        return dispatchGesture(gesture, null, null)
    }

    data class MultiFingerStroke(
        val fromX: Float,
        val fromY: Float,
        val toX: Float,
        val toY: Float,
        val startMs: Long = 0L,
        val durationMs: Long = 400L
    )

    fun doubleTapAt(x: Float, y: Float): Boolean {
        val (tx1, ty1) = jitteredPoint(x, y, 2.5f)
        val (tx2, ty2) = clampToScreen(tx1 + humanOffset(4f), ty1 + humanOffset(4f))
        val gap = 160L + humanRng.nextInt(50).toLong()
        TouchRippleOverlay.showDoubleTap(this, tx1, ty1, tx2, ty2, gap)
        val firstPath = Path().apply { moveTo(tx1, ty1) }
        val secondPath = Path().apply { moveTo(tx2, ty2) }
        val first = GestureDescription.StrokeDescription(firstPath, 0, humanTapMs())
        val second = GestureDescription.StrokeDescription(secondPath, gap, humanTapMs())
        val gesture = GestureDescription.Builder()
            .addStroke(first)
            .addStroke(second)
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun swipeBetween(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long = 350L): Boolean {
        val ms = humanMs(durationMs.coerceIn(80L, 10000L))
        val (sx, sy) = jitteredPoint(startX, startY, 3f)
        val (ex, ey) = jitteredPoint(endX, endY, 4f)
        val path = humanSwipePath(sx, sy, ex, ey)
        TouchRippleOverlay.showSwipe(this, path, ms)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, ms))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun holdAndDrag(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        holdMs: Long = 600L,
        dragMs: Long = 500L
    ): Boolean {
        val hold = (holdMs + humanRng.nextInt(60).toLong()).coerceIn(100L, 5000L)
        val drag = humanMs(dragMs.coerceIn(80L, 10000L))
        val (sx, sy) = jitteredPoint(startX, startY, 2.5f)
        val (ex, ey) = jitteredPoint(endX, endY, 4f)
        val holdPath = Path().apply { moveTo(sx, sy) }
        val dragPath = humanSwipePath(sx, sy, ex, ey)
        TouchRippleOverlay.showSwipe(this, dragPath, drag, hold)
        val holdStroke = GestureDescription.StrokeDescription(holdPath, 0, hold, true)
        val dragStroke = holdStroke.continueStroke(dragPath, 0, drag, false)
        val gesture = GestureDescription.Builder()
            .addStroke(holdStroke)
            .addStroke(dragStroke)
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun pinchAt(
        centerX: Float,
        centerY: Float,
        scale: Float,
        rotationDeg: Float = 0f,
        durationMs: Long = 450L
    ): Boolean {
        val ms = durationMs.coerceIn(100L, 5000L)
        val (liveW, liveH) = getLiveScreenSize()
        val (cx, cy) = jitteredPoint(centerX, centerY, 3f)
        val minSide = minOf(liveW, liveH).toFloat()
        val startOff = minSide * 0.10f
        val endOff = (startOff * scale.coerceIn(0.2f, 4f)).coerceIn(minSide * 0.02f, minSide * 0.42f)
        val rad = Math.toRadians(rotationDeg.toDouble())
        val dx = (Math.cos(rad) * endOff).toFloat()
        val dy = (Math.sin(rad) * endOff).toFloat()
        fun clampX(v: Float) = v.coerceIn(1f, (liveW - 1).toFloat())
        fun clampY(v: Float) = v.coerceIn(1f, (liveH - 1).toFloat())
        val firstPath = Path().apply {
            moveTo(clampX(cx - startOff), clampY(cy))
            lineTo(clampX(cx - dx), clampY(cy - dy))
        }
        val secondPath = Path().apply {
            moveTo(clampX(cx + startOff), clampY(cy))
            lineTo(clampX(cx + dx), clampY(cy + dy))
        }
        TouchRippleOverlay.showTouch(this, cx, cy)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(firstPath, 0, ms))
            .addStroke(GestureDescription.StrokeDescription(secondPath, 0, ms))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun multiTouch(fingers: List<MultiFingerStroke>): Boolean {
        if (fingers.isEmpty()) return false
        val builder = GestureDescription.Builder()
        var added = 0
        var firstX = 0f
        var firstY = 0f
        for (finger in fingers.take(5)) {
            val start = finger.startMs.coerceIn(0L, 30000L)
            val dur = finger.durationMs.coerceIn(40L, 10000L)
            val (sx, sy) = normalizeTapCoordinates(finger.fromX, finger.fromY)
            val (ex, ey) = normalizeTapCoordinates(finger.toX, finger.toY)
            if (added == 0) {
                firstX = sx
                firstY = sy
            }
            val path = Path().apply { moveTo(sx, sy); lineTo(ex, ey) }
            builder.addStroke(GestureDescription.StrokeDescription(path, start, dur))
            added++
        }
        if (added == 0) return false
        TouchRippleOverlay.showTouch(this, firstX, firstY)
        return dispatchGesture(builder.build(), null, null)
    }

    fun swipeUp() { swipeDirection("up") }

    fun swipeDirection(direction: String): Boolean {
        val (liveW, liveH) = getLiveScreenSize()
        val w = liveW.toFloat()
        val h = liveH.toFloat()
        return when (direction.lowercase().trim()) {
            "up" -> dragOnScreen(w * 0.5f, h * 0.78f, w * 0.5f, h * 0.22f, 260)
            "down" -> dragOnScreen(w * 0.5f, h * 0.25f, w * 0.5f, h * 0.78f, 260)
            "left" -> dragOnScreen(w * 0.85f, h * 0.5f, w * 0.15f, h * 0.5f, 260)
            "right" -> dragOnScreen(w * 0.15f, h * 0.5f, w * 0.85f, h * 0.5f, 260)
            else -> false
        }
    }

    fun performSystemAction(action: String): Boolean = when (action.lowercase().trim()) {
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        else -> false
    }

    suspend fun closeCurrentApp(forceSwipeRecents: Boolean = true): Boolean {
        if (!forceSwipeRecents) return performGlobalAction(GLOBAL_ACTION_HOME)
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) return performGlobalAction(GLOBAL_ACTION_HOME)
        delay(650)
        val (liveW, liveH) = getLiveScreenSize()
        dragOnScreen(liveW / 2f, liveH * 0.55f, liveW / 2f, liveH * 0.12f, 240)
        delay(500)
        return performGlobalAction(GLOBAL_ACTION_HOME)
    }

    // Screenshot & screen inspection

    fun captureScreenJpegBase64(onResult: (String?) -> Unit) {
        captureScreenJpegBase64(onResult, 0)
    }

    private fun captureScreenJpegBase64(onResult: (String?) -> Unit, attempt: Int) {
        val captureStart = System.currentTimeMillis()
        Log.d("MapleScreenRead", "screenshot capture start attempt=$attempt")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Log.d("MapleScreenRead", "screenshot capture: SDK < R, returning null")
            onResult(null)
            return
        }
        // Never capture a banking, e-wallet, or password screen.
        val fgPkg = lastForegroundPackage.ifEmpty { currentForegroundPackage() }
        if (FastDecisionRouter.shouldSuppressScreenShare(fgPkg, this)) {
            Log.d("MapleScreenRead", "screenshot blocked for protected app: $fgPkg")
            onResult(null)
            return
        }
        val handler = Handler(Looper.getMainLooper())
        val completed = AtomicBoolean(false)
        var timeoutRunnable: Runnable? = null
        val deliver: (String?) -> Unit = { res ->
            if (completed.compareAndSet(false, true)) {
                timeoutRunnable?.let { handler.removeCallbacks(it) }
                onResult(res)
            }
        }
        timeoutRunnable = Runnable { deliver(null) }
        // Abandon a capture that takes more than 3 seconds.
        handler.postDelayed(timeoutRunnable!!, 3000L)
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val hwBuffer = screenshot.hardwareBuffer
                        val space = screenshot.colorSpace
                        Thread {
                            try {
                                val hw = Bitmap.wrapHardwareBuffer(hwBuffer, space)
                                hwBuffer.close()
                                if (hw == null) { deliver(null); return@Thread }
                                val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                                val scale = 720f / maxOf(soft.width, soft.height).toFloat()
                                val targetW = (soft.width * scale).toInt().coerceAtLeast(1)
                                val targetH = (soft.height * scale).toInt().coerceAtLeast(1)
                                lastScreenshotWidth = targetW
                                lastScreenshotHeight = targetH
                                val origW = soft.width
                                val origH = soft.height
                                val scaled = Bitmap.createScaledBitmap(soft, targetW, targetH, true)
                                soft.recycle()
                                val out = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, 50, out)
                                scaled.recycle()
                                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                Log.d("MapleScreenRead", "screenshot captured: original=${origW}x${origH} (pre-scale) scaled=${targetW}x${targetH} jpegBytes=${out.size()} b64Len=${b64.length} durationMs=${System.currentTimeMillis()-captureStart}")
                                deliver(b64)
                            } catch (ignored: Exception) {
                                Log.d("MapleScreenRead", "screenshot capture exception: ${ignored.message}")
                                try { hwBuffer.close() } catch (closeIgnored: Exception) {}
                                deliver(null)
                            }
                        }.start()
                    }
                    override fun onFailure(errorCode: Int) {
                        Log.d("MapleScreenRead", "screenshot capture failed errorCode=$errorCode attempt=$attempt durationMs=${System.currentTimeMillis()-captureStart}")
                        // If Android rejected the capture because it was requested too soon, retry once after 400 ms.
                        if (attempt == 0 && errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                            timeoutRunnable?.let { handler.removeCallbacks(it) }
                            handler.postDelayed({ captureScreenJpegBase64(onResult, 1) }, 400L)
                        } else {
                            deliver(null)
                        }
                    }
                }
            )
        } catch (ignored: Exception) {
            deliver(null)
        }
    }

    fun readChatThread(maxLines: Int = 20): String {
        val roots = getAllWindowRoots()
        if (roots.isEmpty()) return "Chat screen unavailable."
        val skip = setOf(
            "message", "aa", "send", "like", "audio call", "video call",
            "back", "more", "camera", "gallery", "voice clip", "emoji", "sticker",
            "active now", "type a message"
        )
        val (liveW, liveH) = getLiveScreenSize()
        val collected = mutableListOf<Pair<Int, String>>()
        val rect = Rect()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val txt = node.text?.toString()?.trim().orEmpty()
            if (txt.isNotEmpty() && txt.lowercase() !in skip) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 && rect.bottom > 0 && rect.top < liveH) {
                    val side = if (rect.centerX() > liveW / 2) "Me" else "Them"
                    val entry = "$side: $txt"
                    if (collected.lastOrNull()?.second != entry) {
                        collected.add(rect.bottom to entry)
                    }
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        for (r in roots) walk(r)
        val latest = collected
            .sortedBy { it.first }
            .map { it.second }
            .takeLast(maxLines)
        return if (latest.isEmpty()) "No visible chat messages found." else latest.joinToString("\n")
    }

    fun readActiveGoogleMapsRoutes(): String {
        val root = rootInActiveWindow ?: return "Accessibility inactive."
        val pkg = root.packageName?.toString().orEmpty()
        if (!pkg.contains("maps", ignoreCase = true)) return "Google Maps is not currently on screen (active: $pkg)."
        val (liveW, liveH) = getLiveScreenSize()
        val rect = Rect()
        val routeHints = mutableListOf<String>()
        val controlHints = mutableListOf<String>()
        val routeKeywords = listOf("min", "hr", "km", "via ", "faster", "slower", "similar eta", "avoid", "toll", "traffic", "route", "steps", "re-center")
        val controlKeywords = listOf(
            "search box", "search here", "search along route", "directions", "start", "resume", "exit",
            "cancel", "two-wheeler", "motorcycle", "motorbike", "avoid tolls", "route options", "trip options",
            "add stop", "recenter", "re-center", "mute", "unmute", "speaker", "layers", "save", "share",
            "explore", "nearby", "go", "done", "overview"
        )
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || (routeHints.size >= 40 && controlHints.size >= 30)) return
            val label = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (label != null) {
                node.getBoundsInScreen(rect)
                val entry = "$label@(${rect.centerX()},${rect.centerY()})"
                val lower = label.lowercase()
                if (routeHints.size < 40 && routeKeywords.any { lower.contains(it) }) {
                    if (!routeHints.contains(entry)) routeHints.add(entry)
                } else if (controlHints.size < 30 && controlKeywords.any { lower.contains(it) }) {
                    if (!controlHints.contains(entry)) controlHints.add(entry)
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        for (r in getAllWindowRoots()) walk(r)
        return "Maps ${liveW}x${liveH} (${getOrientationLabel()}) | Route items: ${routeHints.joinToString(" | ")} | Maps controls: ${controlHints.joinToString(" | ")}"
    }

    fun selectGoogleMapsRouteInPlace(routeHint: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (!root.packageName?.toString().orEmpty().contains("maps", ignoreCase = true)) return false
        val clean = routeHint.trim()
        if (clean.isNotEmpty() && clickByTextOrDesc(clean)) return true
        return clickByTextOrDesc("Similar ETA", "faster", "via ", "Alternate")
    }

    suspend fun selectMotorcycleRouteInPlace(avoidTolls: Boolean = true): Boolean {
        val root = rootInActiveWindow ?: return false
        if (!root.packageName?.toString().orEmpty().contains("maps", ignoreCase = true)) return false
        val pickedMode = clickByTextOrDesc("Two-wheeler", "Motorcycle", "Motorbike")
        if (pickedMode) delay(500)
        if (avoidTolls && clickByTextOrDesc("Route options", "Options", "Trip options")) {
            delay(450)
            clickByTextOrDesc("Avoid tolls")
            delay(250)
            clickByTextOrDesc("Done", "Save", "OK")
            delay(450)
        }
        return pickedMode
    }

    fun readScreenText(): String {
        val roots = getAllWindowRoots()
        Log.d("MapleScreenRead", "readScreenText node-tree roots=${roots.size}")
        if (roots.isEmpty()) return ""
        val out = linkedSetOf<String>()
        val rect = android.graphics.Rect()
        val (liveW, liveH) = getLiveScreenSize()
        fun traverse(n: android.view.accessibility.AccessibilityNodeInfo?) {
            if (n == null) return
            val label = n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (label != null) {
                out.add(label)
            } else if (n.isClickable) {
                n.getBoundsInScreen(rect)
                val cls = n.className?.toString()?.substringAfterLast('.')?.takeIf { it.isNotEmpty() } ?: "Clickable"
                out.add("$cls at bounds ($rect)")
            }
            for (i in 0 until n.childCount) traverse(n.getChild(i))
        }
        for (r in roots) traverse(r)
        Log.d("MapleScreenRead", "readScreenText result lines=${out.size}")
        return out.joinToString("\n")
    }

    fun currentForegroundPackage(): String = try {
        rootInActiveWindow?.packageName?.toString().orEmpty()
    } catch (ignored: Exception) {
        ""
    }

    fun dumpScreenSnapshot(maxItems: Int = 60): String {
        val roots = getAllWindowRoots()
        if (roots.isEmpty()) return "Screen unavailable (Accessibility Service disconnected)."
        val pkg = rootInActiveWindow?.packageName?.toString() ?: "unknown"
        val (liveW, liveH) = getLiveScreenSize()
        val halfY = liveH / 2
        val upperItems = mutableListOf<String>()
        val lowerItems = mutableListOf<String>()
        val allElements = mutableListOf<String>()
        val rect = Rect()
        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val label = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val className = node.className?.toString()?.substringAfterLast('.')?.takeIf { it.isNotEmpty() }
            val iconOnly = label == null && node.isClickable
            val effectiveLabel = label ?: if (iconOnly) (className ?: "Clickable") else if (node.isEditable) "InputBox" else null
            if (effectiveLabel != null || node.isEditable) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 && rect.bottom > 0 && rect.top <= liveH) {
                    val tags = mutableListOf<String>()
                    if (node.isClickable) tags.add("clickable")
                    if (node.isEditable) tags.add("editable")
                    val name = effectiveLabel ?: "InputBox"
                    val suffix = if (tags.isNotEmpty()) " [${tags.joinToString(",")}]" else ""
                    val entry = "$name@(${rect.centerX()},${rect.centerY()})$suffix"
                    allElements.add("$name bounds=(${rect.left},${rect.top},${rect.right},${rect.bottom}) clickable=${node.isClickable} editable=${node.isEditable}")
                    val bucket = if (rect.centerY() >= halfY) lowerItems else upperItems
                    if (!bucket.contains(entry)) {
                        bucket.add(entry)
                    }
                }
            }
            for (i in 0 until node.childCount) traverse(node.getChild(i))
        }
        for (r in roots) traverse(r)
        val halfQuota = (maxItems / 2).coerceAtLeast(15)
        val topSlice = upperItems.take(halfQuota)
        val bottomSlice = lowerItems.takeLast(maxItems - topSlice.size)
        Log.d("MapleScreenRead", "node-tree read: screen=${liveW}x${liveH} app=$pkg elements=${allElements.size}")
        Log.d("MapleScreenRead", "node-tree full list: ${allElements.joinToString(" || ")}")
        return "Screen: ${liveW}x${liveH} (${getOrientationLabel()}) | ActiveApp: $pkg | " +
            "RecentUserActions: [${getLearnedActionsSummary()}] | " +
            "TopElements: ${topSlice.joinToString(", ")} | " +
            "BottomElements: ${bottomSlice.joinToString(", ")}"
    }
}
