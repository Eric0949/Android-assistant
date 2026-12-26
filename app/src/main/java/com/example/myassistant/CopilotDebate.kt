package com.example.myassistant

import android.content.Context

// Shadow Mode / Co-Pilot Debate: two contrasting voices plus one personal verdict.
object CopilotDebate {
    data class Script(val forCase: String, val againstCase: String, val verdict: String) {
        val fullText: String
            get() = "FOR (Commander): $forCase\n\nAGAINST (Sage): $againstCase\n\nVERDICT: $verdict"
    }

    fun isDebateCommand(raw: String): Boolean {
        val t = raw.lowercase().trim().trim('.', '!', '?', ',')
        return t == "debate" || t == "debate this" || t == "debate it" || t == "maple debate this" ||
            t == "cast a debate" || t.contains("debate this") || t.contains("co-pilot debate") ||
            t.contains("copilot debate") || t.contains("shadow mode") || t.contains("argue both sides")
    }

    fun extractSubject(raw: String): String {
        val regex = Regex(
            "(?i)\\b(maple|please|debate this|debate it|debate|co-?pilot debate|shadow mode|argue both sides|cast a debate)\\b"
        )
        return regex.replace(raw, " ").replace(Regex("\\s+"), " ").trim(' ', ',', '.', ':', '-')
    }

    suspend fun buildScript(context: Context, subjectRaw: String): Script {
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(40).orEmpty()
        val subject = subjectRaw.ifBlank {
            "the situation on my screen: ${screen.take(400)}"
        }
        val memory = LongTermMemoryStore.buildPromptBlock(context, subjectRaw.ifBlank { screen.take(120) }, 8)
        val graph = EchoMemoryGraph.buildPromptBlock(context)
        val prompt = buildString {
            append("You are running Maple Shadow Mode (Co-Pilot Debate). Argue both sides about: ").append(subject).append(".\n")
            append("Voice A (COMMANDER): the logical case FOR it (benefits, opportunity, numbers).\n")
            append("Voice B (SAGE): the devil's advocate AGAINST it (hidden costs, past regrets from memory, risks).\n")
            append("Then give one clear personal VERDICT tied to the user's actual goals.\n")
            append("Reply ONLY in this exact format, each part 1-2 short spoken sentences:\n")
            append("FOR: <text>\nAGAINST: <text>\nVERDICT: <text>\n")
            if (memory.isNotBlank()) append("\n").append(memory).append("\n")
            if (graph.isNotBlank()) append("\n").append(graph).append("\n")
        }
        val raw = try {
            LlmClient.loadFromPrefs(context).chatWithTools(
                context,
                prompt,
                screen,
                { _, _ -> "Tool not available in debate." }
            )
        } catch (e: Exception) {
            ""
        }
        return parse(raw, subject)
    }

    private fun parse(raw: String, subject: String): Script {
        var forText = ""
        var againstText = ""
        var verdict = ""
        for (line in raw.lines()) {
            val l = line.trim()
            when {
                l.startsWith("FOR:", ignoreCase = true) && forText.isEmpty() ->
                    forText = l.substringAfter(":").trim()
                l.startsWith("AGAINST:", ignoreCase = true) && againstText.isEmpty() ->
                    againstText = l.substringAfter(":").trim()
                l.startsWith("VERDICT:", ignoreCase = true) && verdict.isEmpty() ->
                    verdict = l.substringAfter(":").trim()
                forText.isNotEmpty() && againstText.isEmpty() && l.isNotEmpty() ->
                    forText = "$forText $l".trim()
                againstText.isNotEmpty() && verdict.isEmpty() && l.isNotEmpty() &&
                    !l.startsWith("VERDICT:", ignoreCase = true) ->
                    againstText = "$againstText $l".trim()
                verdict.isNotEmpty() && l.isNotEmpty() ->
                    verdict = "$verdict $l".trim()
            }
        }
        val fallbackFor = "There is a clear upside if the numbers and timing fit your goal."
        val fallbackAgainst = "Watch the hidden costs. If this adds pressure before payday, past regrets say wait."
        val fallbackVerdict = "Wait 48 hours. If it still fits your goals, go ahead."
        return Script(
            forCase = forText.ifBlank { fallbackFor },
            againstCase = againstText.ifBlank { fallbackAgainst },
            verdict = verdict.ifBlank { fallbackVerdict }
        )
    }

    // Voice A = Commander (bold/firm), Voice B = Sage (deep/calm), verdict = user's own voice.
    fun speakScript(context: Context, script: Script) {
        if (AIAvatar.silentMode || AIAvatar.hudMode == MapleHudMode.SILENT) return
        AIAvatar.init(context)
        AIAvatar.speak("Commander. ${script.forCase}", context, styleOverride = MapleVoiceStyle.BOLD)
        AIAvatar.speak("Sage. ${script.againstCase}", context, styleOverride = MapleVoiceStyle.MAN, enqueue = true)
        AIAvatar.speak(
            "My verdict. ${script.verdict}",
            context,
            styleOverride = MaplePersonaStore.getVoice(context),
            enqueue = true
        )
    }
}
