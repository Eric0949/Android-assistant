package com.example.myassistant

/**
 * Shared stop/cancel state for running commands.
 * When the user says "stop" or "no", every running tool, typing action and
 * pending gesture step checks this flag and stops.
 */
object CommandCancel {

    @Volatile
    var cancelled: Boolean = false
        private set

    @Volatile
    private var activeTools: Int = 0

    @Volatile
    private var lastToolFinishedAt: Long = 0L

    fun isCancelled(): Boolean = cancelled

    fun isBusy(): Boolean {
        if (activeTools > 0) return true
        return lastToolFinishedAt > 0L && System.currentTimeMillis() - lastToolFinishedAt < 2000L
    }

    fun beginTool() {
        activeTools += 1
    }

    fun endTool() {
        if (activeTools > 0) activeTools -= 1
        lastToolFinishedAt = System.currentTimeMillis()
    }

    fun reset() {
        cancelled = false
        AssistantAccessibilityService.cancelCurrentAction = false
    }

    fun requestCancel() {
        cancelled = true
        lastToolFinishedAt = 0L
        AssistantAccessibilityService.cancelCurrentAction = true
    }
}
