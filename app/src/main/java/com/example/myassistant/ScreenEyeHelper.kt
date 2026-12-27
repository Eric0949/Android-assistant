package com.example.myassistant

import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast

// Screen-Eye context reader hook. Works with screen text from the accessibility
// service and an optional screenshot bitmap passed into PhotoAnalyzer.analyzeBitmap.
// Honors the active HUD mode for delivery (spoken, whisper/toast, or preview-safe).
object ScreenEyeHelper {
    enum class Action { SUMMARIZE_THREAD, DRAFT_REPLY, SCAM_CHECK, READ_TOTAL }

    data class Result(
        val ok: Boolean,
        val reply: String,
        val action: Action,
        val assessment: ScamShield.ScamAssessment? = null
    )

    fun detectAction(text: String): Action? {
        val t = text.lowercase().trim()
        if (t.isEmpty()) return null
        return when {
            t.contains("summarize this thread") || t.contains("summarise this thread") ||
                t.contains("summarize the thread") || t.contains("summarize this chat") ||
                t.contains("i-summarize ang thread") || t.contains("i-summarize ang chat") ||
                t.contains("summarize this conversation") || t.contains("what is this thread about") ->
                Action.SUMMARIZE_THREAD
            t.contains("draft a polite reply") || t.contains("draft polite reply") ||
                t.contains("draft a reply") || t.contains("gawan mo ng polite reply") ||
                t.contains("gawan mo ng reply") || t.contains("draft a polite response") ->
                Action.DRAFT_REPLY
            t.contains("is this message a scam") || t.contains("is this message scam") ||
                t.contains("scam ba ang message na ito") || t.contains("scam ba ang mensahe") ->
                Action.SCAM_CHECK
            t.contains("read the total on screen") || t.contains("read the total") ||
                t.contains("what is the total on screen") || t.contains("basahin mo ang total") ||
                t.contains("magkano ang total sa screen") || t.contains("total on screen") ->
                Action.READ_TOTAL
            else -> null
        }
    }

    fun isCommand(text: String): Boolean = detectAction(text) != null

    // Live screen text when the accessibility service is connected.
    fun currentScreenContext(action: Action): String {
        val svc = AssistantAccessibilityService.instance ?: return ""
        return try {
            when (action) {
                Action.SUMMARIZE_THREAD, Action.DRAFT_REPLY -> svc.readChatThread(20)
                Action.SCAM_CHECK, Action.READ_TOTAL -> svc.dumpScreenSnapshot(60)
            }
        } catch (ignored: Exception) {
            ""
        }
    }

    private fun buildPrompt(action: Action, command: String, screenContext: String): String {
        val screen = screenContext.trim().take(1800)
        return when (action) {
            Action.SUMMARIZE_THREAD ->
                "Summarize this chat thread in 2 short sentences. Name who said what and the main point. " +
                    "Use only the text below. Do not guess.\n\nThread:\n$screen"
            Action.DRAFT_REPLY ->
                "Draft one short, polite reply to the last message in this chat thread. " +
                    "Do not send it. Give only the reply text in 1-2 sentences.\n\nThread:\n$screen"
            Action.SCAM_CHECK ->
                "Check the screen text below for scam signs. Answer in 2 short sentences: is it likely a scam, " +
                    "and what should the user do? Never tell the user to open a link.\n\nScreen text:\n$screen"
            Action.READ_TOTAL ->
                "Read the total amount on this screen. Reply in one short sentence with the exact total and currency. " +
                    "If no total is visible, say so honestly.\n\nScreen text:\n$screen"
        }
    }

    // Runs the screen-eye request. Zero API key: routes through LocalAiBridge or ScamShield.
    suspend fun handle(
        context: Context,
        command: String,
        screenContext: String = "",
        screenshot: Bitmap? = null,
        onlineAvailable: Boolean = LlmClient.isOnline(context),
        onStatusUpdate: (String) -> Unit = {}
    ): Result {
        val action = detectAction(command) ?: return Result(false, "I did not catch that screen command.", Action.SUMMARIZE_THREAD)
        var screen = screenContext.trim()
        if (screen.isBlank()) screen = currentScreenContext(action)
        onStatusUpdate("Reading screen...")

        // Scam check is fully offline and instant when screen text is present.
        if (action == Action.SCAM_CHECK && screen.isNotBlank()) {
            val assessment = ScamShield.scanText(screen)
            return Result(true, ScamShield.format(assessment), action, assessment)
        }

        // No screen text: use the optional screenshot through the vision analyzer.
        if (screen.isBlank() && screenshot != null && !screenshot.isRecycled) {
            val question = when (action) {
                Action.SUMMARIZE_THREAD -> "Summarize the conversation shown in this screenshot in 2 short sentences."
                Action.DRAFT_REPLY -> "Draft one short, polite reply to the last message in this screenshot. Give only the reply text."
                Action.SCAM_CHECK -> "Check this message for scam signs. Is it likely a scam? What should the user do? Never open any link."
                Action.READ_TOTAL -> "Read the total amount on this screen. Reply with the exact total and currency. If none, say so."
            }
            val res = PhotoAnalyzer.analyzeBitmap(
                context = context,
                bitmap = screenshot,
                question = question,
                onlineAvailable = onlineAvailable,
                onStatusUpdate = onStatusUpdate
            )
            if (!res.ok && action == Action.SCAM_CHECK && res.reply.isNotBlank()) {
                return Result(true, res.reply, action)
            }
            return Result(res.ok, res.reply, action)
        }

        if (screen.isBlank()) {
            val msg = "I cannot see the screen. Turn on the Maple accessibility service, then try again."
            return Result(false, msg, action)
        }

        if (action == Action.SCAM_CHECK) {
            val assessment = ScamShield.scanText(screen)
            return Result(true, ScamShield.format(assessment), action, assessment)
        }

        val prompt = buildPrompt(action, command, screen)
        val res = LocalAiBridge.ask(
            context = context,
            userPrompt = prompt,
            onlineAvailable = onlineAvailable,
            jpegBytes = null,
            screenContext = screen,
            onStatusUpdate = onStatusUpdate
        )
        return Result(res.ok && res.reply.isNotBlank(), res.reply, action)
    }

    // Delivers the result by HUD mode:
    // STANDARD / AUTOPILOT -> spoken summary. STEALTH -> short discreet toast.
    // SILENT -> preview-safe visual status only.
    fun deliver(context: Context, result: Result) {
        val text = result.reply.trim()
        if (text.isEmpty()) return
        val behavior = MaplePersonaStore.getActiveModeBehavior()
        val app = context.applicationContext
        try {
            when {
                behavior.muteVoice -> {
                    Toast.makeText(app, "Reply ready", Toast.LENGTH_SHORT).show()
                }
                behavior.hideMessagePreviews -> {
                    Toast.makeText(app, text.take(70), Toast.LENGTH_SHORT).show()
                }
                else -> {
                    OfflineCommandEngine.speak(app, text)
                }
            }
        } catch (ignored: Exception) {
        }
    }
}
