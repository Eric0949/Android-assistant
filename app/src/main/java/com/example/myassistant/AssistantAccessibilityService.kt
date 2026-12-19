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
        @Volatile
        var cancelCurrentAction = false
        private val recentUserActions = mutableListOf<String>()

        fun getLearnedActionsSummary(): String =
            if (recentUserActions.isEmpty()) "None yet" else recentUserActions.joinToString(" -> ")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName || pkg == "com.android.systemui") return

        if (WatchHistoryStore.detectCategory(pkg) != null) {
            val candidate = event.text?.joinToString(" ")?.trim()?.takeIf { it.isNotEmpty() }
                ?: event.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (candidate != null) {
                WatchHistoryStore.recordCandidate(this, pkg, candidate)
            }
        }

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
            while (recentUserActions.size > 15) recentUserActions.removeAt(0)
        }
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
        cancelCurrentAction = false
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditableNode(root) ?: return false

        val rect = Rect()
        target.getBoundsInScreen(rect)
        TouchRippleOverlay.showTapRipple(this, rect.exactCenterX(), rect.exactCenterY())

        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        delay(150)

        val currentTyped = StringBuilder()
        for (ch in text) {
            if (cancelCurrentAction) return false
            currentTyped.append(ch)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, currentTyped.toString())
            }
            if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
            delay(45L)
        }
        return true
    }

    private fun findFirstEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            findFirstEditableNode(node.getChild(i))?.let { return it }
        }
        return null
    }

    fun submitSearchAction(): Boolean {
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } else false
    }

    fun navigateBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun tapAtCoordinates(x: Float, y: Float): Boolean {
        TouchRippleOverlay.showTapRipple(this, x, y)
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 80)).build()
        return dispatchGesture(gesture, null, null)
    }

    fun dragOnScreen(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long = 500): Boolean {
        TouchRippleOverlay.showTapRipple(this, startX, startY)
        val path = Path().apply { moveTo(startX, startY); lineTo(endX, endY) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build()
        return dispatchGesture(gesture, null, null)
    }

    fun swipeUp() {
        val m = resources.displayMetrics
        val x = m.widthPixels / 2f
        dragOnScreen(x, m.heightPixels * 0.8f, x, m.heightPixels * 0.2f, 260)
    }

    suspend fun closeCurrentApp(forceSwipeRecents: Boolean = true): Boolean {
        if (!forceSwipeRecents) return performGlobalAction(GLOBAL_ACTION_HOME)
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) return performGlobalAction(GLOBAL_ACTION_HOME)
        delay(650)
        val m = resources.displayMetrics
        val cx = m.widthPixels / 2f
        dragOnScreen(cx, m.heightPixels * 0.55f, cx, m.heightPixels * 0.12f, 240)
        delay(500)
        return performGlobalAction(GLOBAL_ACTION_HOME)
    }

    fun readChatThread(maxLines: Int = 20): String {
        val root = rootInActiveWindow ?: return "Chat screen unavailable."
        val skip = setOf(
            "message", "aa", "send", "like", "audio call", "video call",
            "back", "more", "camera", "gallery", "voice clip", "emoji", "sticker"
        )
        val lines = mutableListOf<String>()
        val rect = Rect()

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || lines.size >= maxLines) return
            val txt = node.text?.toString()?.trim().orEmpty()
            if (txt.length >= 2 && txt.lowercase() !in skip) {
                node.getBoundsInScreen(rect)
                val side = if (rect.centerX() > resources.displayMetrics.widthPixels / 2) {
                    "Me"
                } else {
                    "Them"
                }
                val entry = "$side: $txt"
                if (lines.lastOrNull() != entry) {
                    lines.add(entry)
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i))
            }
        }

        walk(root)
        return if (lines.isEmpty()) "No visible chat messages found." else lines.joinToString("\n")
    }

    fun dumpScreenSnapshot(maxItems: Int = 55): String {
        val root = rootInActiveWindow ?: return "Screen unavailable (Accessibility Service disconnected)."
        val pkg = root.packageName?.toString() ?: "unknown"
        val m = resources.displayMetrics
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
            for (i in 0 until node.childCount) traverse(node.getChild(i))
        }
        traverse(root)
        return "Screen: ${m.widthPixels}x${m.heightPixels} | ActiveApp: $pkg | RecentUserActions: [${getLearnedActionsSummary()}] | Elements: ${items.joinToString(", ")}"
    }
}
