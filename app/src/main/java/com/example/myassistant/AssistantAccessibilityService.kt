package com.example.myassistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

class AssistantAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AssistantAccessibilityService? = null
        private val recentUserActions = mutableListOf<String>()

        fun getLearnedActionsSummary(): String {
            return if (recentUserActions.isEmpty()) "None yet"
            else recentUserActions.joinToString(" -> ")
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName || pkg == "com.android.systemui") return

        val entry = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "Opened screen in $pkg"
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val label = event.text?.joinToString(" ")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: event.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                if (label != null) "Tapped \"$label\" in $pkg" else null
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val typed = event.text?.joinToString(" ")?.trim()?.takeIf { it.isNotEmpty() }
                if (typed != null) "Typed \"$typed\" in $pkg" else null
            }
            else -> null
        }

        if (entry != null && recentUserActions.lastOrNull() != entry) {
            recentUserActions.add(entry)
            while (recentUserActions.size > 15) {
                recentUserActions.removeAt(0)
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun clickByText(targetText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = root.findAccessibilityNodeInfosByText(targetText)
        val rect = Rect()
        for (node in nodes) {
            var current: AccessibilityNodeInfo? = node
            while (current != null) {
                if (current.isClickable) {
                    current.getBoundsInScreen(rect)
                    TouchRippleOverlay.showTapRipple(this, rect.exactCenterX(), rect.exactCenterY())
                    return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                current = current.parent
            }
        }
        return false
    }

    suspend fun typeTextFluidly(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditableNode(root)
            ?: return false

        val rect = Rect()
        target.getBoundsInScreen(rect)
        TouchRippleOverlay.showTapRipple(this, rect.exactCenterX(), rect.exactCenterY())

        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        delay(150)

        val currentTyped = StringBuilder()
        for (ch in text) {
            currentTyped.append(ch)
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    currentTyped.toString()
                )
            }
            val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!ok) return false
            delay(45L)
        }
        return true
    }

    private fun findFirstEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun submitSearchAction(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } else {
            false
        }
    }

    fun navigateBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun tapAtCoordinates(x: Float, y: Float): Boolean {
        TouchRippleOverlay.showTapRipple(this, x, y)
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun dragOnScreen(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long = 500): Boolean {
        TouchRippleOverlay.showTapRipple(this, startX, startY)
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun swipeUp() {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        dragOnScreen(x, metrics.heightPixels * 0.8f, x, metrics.heightPixels * 0.2f, 260)
    }

    suspend fun closeCurrentApp(forceSwipeRecents: Boolean = true): Boolean {
        if (!forceSwipeRecents) return performGlobalAction(GLOBAL_ACTION_HOME)
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) return performGlobalAction(GLOBAL_ACTION_HOME)
        delay(650)
        val metrics = resources.displayMetrics
        val cx = metrics.widthPixels / 2f
        dragOnScreen(cx, metrics.heightPixels * 0.55f, cx, metrics.heightPixels * 0.12f, 240)
        delay(500)
        return performGlobalAction(GLOBAL_ACTION_HOME)
    }

    fun dumpScreenSnapshot(maxItems: Int = 55): String {
        val root = rootInActiveWindow ?: return "Screen unavailable (Accessibility Service disconnected)."
        val pkg = root.packageName?.toString() ?: "unknown"
        val metrics = resources.displayMetrics
        val items = mutableListOf<String>()
        val rect = Rect()

        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null || items.size >= maxItems) return
            val label = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }

            if (label != null || node.isEditable) {
                node.getBoundsInScreen(rect)
                val tags = mutableListOf<String>()
                if (node.isClickable) tags.add("clickable")
                if (node.isEditable) tags.add("editable")
                val name = label ?: "InputBox"
                val suffix = if (tags.isNotEmpty()) " [${tags.joinToString(",")}]" else ""
                items.add("\"$name\"@(${rect.centerX()},${rect.centerY()})$suffix")
            }
            for (i in 0 until node.childCount) {
                traverse(node.getChild(i))
            }
        }

        traverse(root)
        return "Screen: ${metrics.widthPixels}x${metrics.heightPixels} | ActiveApp: $pkg | " +
            "RecentUserActions: [${getLearnedActionsSummary()}] | Elements: ${items.joinToString(", ")}"
    }
}
