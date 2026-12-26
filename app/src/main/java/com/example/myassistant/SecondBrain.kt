package com.example.myassistant

import android.content.Context
import kotlinx.coroutines.withTimeoutOrNull

// Proactive "Second Brain" flow:
// 1. Read the chat snippet.
// 2. Pull what Maple already knows about this person, the user's goals, and open loops.
// 3. Auto web search anything external mentioned in the chat.
// 4. Ask for a 2-sentence opinion in the user's voice, then ask about drafting a reply.
object SecondBrain {

    suspend fun buildIncomingPrompt(
        context: Context,
        appName: String,
        sender: String,
        message: String,
        onStatus: (String) -> Unit = {}
    ): String {
        val cleanSender = sender.trim().ifEmpty { "Unknown" }
        val cleanMessage = message.trim().take(600)
        val svc = AssistantAccessibilityService.instance
        val rawThread = try {
            svc?.readChatThread(12).orEmpty()
        } catch (_: Exception) {
            ""
        }
        val visibleThread = if (rawThread.isBlank() ||
            rawThread == "Chat screen unavailable." ||
            rawThread == "No visible chat messages found."
        ) "" else rawThread
        val thread = buildString {
            if (visibleThread.isNotBlank()) append(visibleThread)
            if (visibleThread.isBlank() || !visibleThread.contains(cleanMessage) &&
                !cleanMessage.isBlank()
            ) {
                if (isNotEmpty()) append('\n')
                append("Them: ").append(cleanMessage)
            }
        }.trim()

        val peopleBlock = LongTermMemoryStore.matchPerson(context, cleanSender)
            .joinToString("\n") { "- [people] ${it.text}" }
        val structured = LongTermMemoryStore.buildPromptBlock(
            context,
            "$cleanSender $cleanMessage $thread",
            8
        )
        val styleSamples = StyleMemoryStore.recentSamples(context, 6)
        val situation = "Foreground app: ${appName}. Visible chat (bottom = newest):\n$thread"

        var webFindings = ""
        val external = OpinionContext.detectExternalMention(thread)
        if (external != null &&
            LlmClient.isOnline(context) &&
            !GeminiLiveClient.isStealthActive()
        ) {
            onStatus("Checking that for you...")
            val found = try {
                withTimeoutOrNull(30_000L) {
                    WebAiBridge.askWebsiteAgent(
                        context = context,
                        prompt = "Quick current facts for this chat message. Use Philippines context and PHP prices. Short, specific answer:\n\"$external\"",
                        onProgress = { msg -> onStatus(msg) },
                        showPopup = false,
                        popupTitle = "Checking the chat"
                    )
                }
            } catch (_: Exception) {
                null
            }
            if (found != null && found.ok && found.reply.isNotBlank()) {
                webFindings = found.reply.trim()
            }
        }

        val packet = OpinionContext.buildPacket(
            context = context,
            userText = "$cleanSender: $cleanMessage",
            thread = "",
            liveSituation = buildString {
                append(situation)
                if (peopleBlock.isNotBlank()) {
                    append("\nKnown about ").append(cleanSender).append(":\n").append(peopleBlock)
                }
            },
            webFindings = webFindings
        )
        val memoryText = structured + " " + peopleBlock
        val sensitive = OpinionContext.isSensitiveTopic(
            "$cleanMessage $thread $memoryText $webFindings"
        )
        val styleBlock = if (styleSamples.isNotEmpty()) {
            "User reply style samples (sound like the user): " +
                styleSamples.joinToString(" | ") { s -> "\"$s\"" } + ". "
        } else {
            ""
        }

        return buildString {
            append("PROACTIVE SECOND BRAIN FLOW. New ").append(appName)
                .append(" message from ").append(cleanSender).append(": ").append(cleanMessage).append("\n\n")
            if (packet.isNotBlank()) append(packet).append("\n\n")
            append(styleBlock)
            append("Give a 2-sentence opinion in the user's voice and style. ")
            if (sensitive) {
                append("This is a sensitive topic (money, legal, medical, or a heated argument): use balanced guidance, do not push one option, and do not draft or send anything yet. ")
            } else {
                append("State the recommendation first, tie it to the remembered context, and give 1 risk and 1 next move. ")
            }
            append("Do not send or type any message. ")
            append("End by asking if the user wants you to draft the reply.")
        }
    }
}
