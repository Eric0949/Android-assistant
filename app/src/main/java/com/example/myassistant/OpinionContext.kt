package com.example.myassistant

import android.content.Context

// Builds a small Opinion Context Packet right before Maple replies or gives advice.
object OpinionContext {

    private val opinionRegex = Regex(
        "(?i)\\b(" +
            "what do you think|what's your opinion|whats your opinion|your opinion|your take|" +
            "do you think|would you|should i|should we|is it worth|worth it|what would you do|" +
            "help me decide|which should i|which one should i|advice|advise me|recommend|" +
            "ano sa tingin mo|ano masasabi mo|dapat ba|ipapayo|payo|sang ayon ka|" +
            "is it a good idea|good idea ba" +
            ")\\b"
    )

    private val sensitiveRegex = Regex(
        "(?i)\\b(" +
            "money|pera|budget|loan|utang|debt|borrow|hiram|salary|sahod|invest|investments|" +
            "buy|bili|bibilhin|afford|price|presyo|cost|gastos|spend|gastusin|savings|saving|ipon|" +
            "legal|lawyer|abogado|contract|kontrata|lawsuit|demand|police|pulis|barangay|" +
            "medical|sakit| sakit|doctor|doktor|medicine|gamot|dose|dosage|diagnos|hospital|" +
            "surgery|operasyon|pregnant|buntis|" +
            "angry|galit|fight|away|argument|awayan|breakup|hiwalay|confront|confrontation|" +
            "insult|sinigawan|threat|banta" +
            ")\\b"
    )

    private val externalRegex = Regex(
        "(?i)\\b(" +
            "price|presyo|magkano|how much|cost|sale|discount|promo|shop|store|shopee|lazada|" +
            "tiktok shop|mall|open|closes|closing|hours|oras|schedule|event|concert|" +
            "release|launch|version|update|news|weather|panahon|stock|available|warranty|" +
            "review|reviews|vs|compare|compare|buy|order|delivery|ship|shipping|" +
            "https?://|www\\.|when is|what time|where is|saan|kailan|anong oras" +
            ")\\b"
    )

    fun isOpinionRequest(text: String): Boolean {
        return opinionRegex.containsMatchIn(text.trim())
    }

    fun isSensitiveTopic(text: String): Boolean {
        return sensitiveRegex.containsMatchIn(text.trim())
    }

    // Returns a short search query when the text mentions something external.
    fun detectExternalMention(text: String): String? {
        val clean = text
            .replace(Regex("(?m)^(Me|Them|You|User|Assistant|Maple)\\s*:\\s*"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.length < 8) return null
        if (!externalRegex.containsMatchIn(clean)) return null
        return clean.take(160)
    }

    fun compactSituation(context: Context): String {
        val pkg = AssistantAccessibilityService.lastForegroundPackage
        val appLabel = pkg.ifBlank { "unknown app" }
        val svc = AssistantAccessibilityService.instance
        val thread = try {
            svc?.readChatThread(6).orEmpty()
        } catch (_: Exception) {
            ""
        }
        val validThread = if (thread.isBlank() ||
            thread == "Chat screen unavailable." ||
            thread == "No visible chat messages found."
        ) "" else thread
        return if (validThread.isNotBlank()) {
            "Foreground app: $appLabel. Visible chat (bottom = newest):\n$validThread"
        } else {
            "Foreground app: $appLabel."
        }
    }

    fun buildPacket(
        context: Context,
        userText: String,
        thread: String = "",
        liveSituation: String = "",
        webFindings: String = ""
    ): String {
        val memoryQuery = listOf(userText, thread, liveSituation)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        val structured = LongTermMemoryStore.buildPromptBlock(context, memoryQuery, 8)
        val flatFacts = MemoryStore.getFacts(context)
            .let { facts ->
                if (facts.isEmpty()) emptyList()
                else if (memoryQuery.isBlank()) facts.takeLast(5)
                else {
                    val tokens = LongTermMemoryStore.tokenize(memoryQuery).toSet()
                    val matched = facts.filter { f ->
                        val ft = LongTermMemoryStore.tokenize(f).toSet()
                        ft.any { it in tokens }
                    }
                    if (matched.isNotEmpty()) matched.take(5) else facts.takeLast(3)
                }
            }
        val currentThread = thread.ifBlank { LlmClient.recentThreadText(4) }
        val situation = liveSituation.ifBlank { compactSituation(context) }
        if (currentThread.isBlank() && structured.isBlank() && flatFacts.isEmpty() &&
            situation.isBlank() && webFindings.isBlank()
        ) return ""
        return buildString {
            append("OPINION CONTEXT PACKET\n")
            if (currentThread.isNotBlank()) {
                append("Current thread:\n").append(currentThread.take(1200)).append('\n')
            }
            if (structured.isNotBlank()) {
                append("Relevant remembered facts:\n").append(structured).append('\n')
            }
            if (flatFacts.isNotEmpty()) {
                append("Other saved facts:\n")
                for (fact in flatFacts) append("- ").append(fact).append('\n')
            }
            if (situation.isNotBlank()) {
                append("Live situation:\n").append(situation.take(1000)).append('\n')
            }
            if (webFindings.isNotBlank()) {
                append("Live web findings:\n").append(webFindings.take(1200)).append('\n')
            }
        }.trim()
    }

    // Prompt rules for opinions and sensitive topics.
    fun buildRuleBlock(context: Context, userText: String): String {
        if (userText.isBlank()) return ""
        val opinion = isOpinionRequest(userText)
        val sensitive = isSensitiveTopic(
            userText + " " + LongTermMemoryStore.search(context, userText, 3).joinToString(" ") { it.text }
        )
        if (!opinion && !sensitive) return ""
        return buildString {
            if (opinion) {
                append(
                    "When the user asks for an opinion or advice (\"what do you think?\", \"should I...?\"): " +
                        "State the recommendation FIRST in one clear sentence (for example \"I'd wait on buying it until...\"). " +
                        "Tie it directly to the user's remembered context above (budget, past experience, relationship with the person texting, schedule). " +
                        "Give 1 concrete risk or trade-off and 1 next move. " +
                        "Do not hedge with \"on the other hand\" or \"it depends\". " +
                        "If the chat or thread mentions something external (price, product, store hours, event, news, software version), call web_search or the built-in Google Search first to fact-check before giving the opinion. "
                )
            }
            if (sensitive) {
                append(
                    "Sensitive topic (money, legal, medical, or a heated argument): switch to balanced guidance. " +
                        "Do not push one option; briefly give both sides. " +
                        "Pause before drafting or sending anything and ask the user first. "
                )
            }
        }.trim()
    }

    // Rules kept for the live voice session (no single user line yet).
    fun liveRuleBlock(context: Context): String {
        val sample = LongTermMemoryStore.getAll(context).take(4).joinToString(" ") { it.text }
        val sensitiveHint = if (sensitiveRegex.containsMatchIn(sample)) {
            " Some remembered topics are sensitive: use balanced guidance and ask before drafting or sending. "
        } else ""
        return "When the user asks \"what do you think?\" or for advice: state a clear recommendation first, " +
            "tie it to the remembered facts (budget, past experience, people, schedule), give 1 concrete risk or trade-off and 1 next move, " +
            "and never hedge with \"on the other hand\" or \"it depends\". " +
            "For money, legal, medical, or heated argument topics, use balanced guidance and pause before drafting or sending anything." +
            sensitiveHint
    }
}
