package com.example.myassistant

import android.content.Context

// Offline, zero-token decision layer. Runs before any AI call.
// Target cost: under 2 ms per prompt on the phone CPU.
object FastDecisionRouter {

    enum class Route {
        EMERGENCY_STOP,
        CONFIRM_YES,
        CONFIRM_NO,
        OFFLINE_CMD,
        PHOTO_SAFETY,
        PHOTO_GENERAL,
        SHOP_PRICE,
        WEB_AI,
        OFFLINE_CACHE,
        IGNORE
    }

    enum class YesNo { YES, NO, UNKNOWN }

    private val STOP_PHRASES = setOf(
        "stop", "cancel", "abort", "never mind", "nevermind", "pause",
        "tama na", "tigil", "hinto", "wag na", "huwag na",
        "stop it", "stop that", "cancel that", "cancel it", "stop everything",
        "emergency stop", "hinto na", "tigil na", "tumigil ka", "ayoko na"
    )

    private val YES_WORDS = setOf(
        "yes", "confirm", "proceed", "ok", "okay", "oo", "opo", "sige", "tuloy",
        "ituloy", "go ahead", "continue", "allow", "approve", "confirmed", "yes confirm"
    )

    private val NO_WORDS = setOf(
        "no", "cancel", "stop", "don't", "dont", "do not", "hindi", "huwag", "wag",
        "ayoko", "deny", "abort", "never mind", "nevermind", "not now"
    )

    private val FILLER_WORDS = setOf(
        "uh", "um", "hmm", "mm", "ah", "oh", "ok", "okay", "the", "a", "an", "and",
        "so", "wait", "huh", "nothing", "silence", "background noise", "noise"
    )

    private val SHOP_CUES = listOf(
        "price of", "how much is", "how much are", "magkano", "tagpila",
        "shopee", "lazada", "tiktok shop"
    )

    private val OFFLINE_PREFIXES = listOf(
        "open ", "launch ", "buksan ", "buksan ang ", "volume ", "set volume",
        "change volume", "turn volume", "flashlight", "torch", "ilaw ",
        "timer", "set timer", "set alarm", "alarm ", "remember ", "remember that ",
        "tandaan ", "tandaan mo na ", "undo", "revert", "pause", "play", "resume",
        "next", "previous", "skip", "mute", "unmute", "louder", "quieter",
        "lakasan", "hinaan", "navigate to ", "directions to ", "route to ",
        "go to ", "pumunta sa ", "papunta sa ", "search ", "find ", "hanapin ",
        "close app", "close this app", "exit app", "isara", "recall ", "forget ",
        "save note", "my notes", "what do you remember", "scan this link",
        "is this a scam", "check this link", "safety report", "export report",
        "daily report", "anong oras", "anong araw",
        "item ", "checklist", "finish inspection", "finish checklist",
        "add checklist", "clear checklist", "export checklist",
        "add bill ", "new bill ", "bills", "due bills", "list bills", "my bills",
        "paid bill ", "mark bill ", "delete bill ", "remove bill ", "clear bills",
        "queued questions", "pending questions", "offline questions", "clear queued",
        "quiet mode ", "battery quiet mode", "auto quiet mode", "smart quiet mode"
    )

    private val OFFLINE_EXACT = setOf(
        "what time is it", "what time", "what's the time", "time now",
        "what is the date", "what's the date", "what day is it", "today's date",
        "date today", "battery", "battery level", "battery percent",
        "pause video", "pause movie", "pause music", "play video", "play music",
        "next video", "previous video", "volume up", "volume down", "tigil", "tuloy",
        "susunod", "balik"
    )

    private fun normalize(text: String): String =
        text.lowercase().trim().trim('.', '!', '?', ',', ';', ':', '"', '\'').trim()

    private fun hasWord(text: String, word: String): Boolean =
        Regex("(?i)(?<![a-z0-9])" + Regex.escape(word) + "(?![a-z0-9])").containsMatchIn(text)

    fun isStopCommand(text: String): Boolean {
        val clean = normalize(text)
        if (clean.isEmpty()) return false
        if (clean in STOP_PHRASES) return true
        return hasWord(clean, "emergency stop") || hasWord(clean, "stop everything") ||
            hasWord(clean, "tama na") || hasWord(clean, "huwag na") ||
            hasWord(clean, "wag na") || hasWord(clean, "tigil na")
    }

    fun parseConfirmation(text: String): YesNo {
        val clean = normalize(text)
        if (clean.isEmpty()) return YesNo.UNKNOWN
        if (clean in YES_WORDS) return YesNo.YES
        if (clean in NO_WORDS) return YesNo.NO
        val words = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val first = words.firstOrNull().orEmpty()
        if (first in YES_WORDS) return YesNo.YES
        if (first in NO_WORDS) return YesNo.NO
        // Natural replies such as "i allow it", "yes please send it", "go ahead".
        if (Regex("(?<![a-z])(no|not|never|huwag|ayaw|hindi)(?![a-z])").containsMatchIn(clean)) {
            return YesNo.NO
        }
        if (clean.contains("go ahead") || clean.contains("allow it") ||
            clean.contains("do it") || clean.contains("send it")
        ) return YesNo.YES
        if (Regex("(?<![a-z])(yes|yeah|yep|yup|confirm|confirmed|allow|approve|approved|proceed|sige|tuloy|ituloy)(?![a-z])")
                .containsMatchIn(clean)
        ) return YesNo.YES
        return YesNo.UNKNOWN
    }

    fun isSpeechForMaple(transcript: String, sessionActive: Boolean): Boolean {
        val clean = normalize(transcript)
        if (clean.isEmpty()) return false
        if (clean in FILLER_WORDS) return false
        if (clean.none { it.isLetterOrDigit() }) return false
        val words = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.all { it in FILLER_WORDS } && clean.length < 8) return false
        val minLength = if (sessionActive) 2 else 3
        return clean.length >= minLength
    }

    fun shouldSuppressScreenShare(foregroundPackage: String?, context: Context? = null): Boolean {
        if (ActionSafetyGate.isBlockedApp(foregroundPackage)) return true
        return context != null && AppPrivacyRules.isScreenshotBlocked(context, foregroundPackage)
    }

    private fun isOfflineCommand(clean: String): Boolean {
        if (clean in OFFLINE_EXACT) return true
        if (OFFLINE_PREFIXES.any { clean.startsWith(it) }) return true
        if (clean.contains("battery") && (clean.startsWith("what") || clean.startsWith("how") ||
                clean.startsWith("show") || clean.startsWith("check"))
        ) return true
        if (Regex("(?i)^(?:anong oras|anong araw)\\b").containsMatchIn(clean)) return true
        return false
    }

    private fun isShopQuery(clean: String): Boolean =
        SHOP_CUES.any { clean.contains(it) }

    fun classifyRoute(
        context: Context,
        rawPrompt: String,
        hasPendingPhoto: Boolean,
        isOnline: Boolean
    ): Route {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return Route.IGNORE
        val clean = VoiceGlossary.apply(context, prompt).trim().lowercase()
            .trim('.', '!', '?', ',', ';', ':')
        if (clean.isEmpty()) return Route.IGNORE

        // 1. Emergency stop always wins.
        if (isStopCommand(clean)) return Route.EMERGENCY_STOP

        // 2. Pending confirmation: yes / no.
        if (ActionSafetyGate.hasPendingConfirmation()) {
            when (parseConfirmation(clean)) {
                YesNo.YES -> return Route.CONFIRM_YES
                YesNo.NO -> return Route.CONFIRM_NO
                YesNo.UNKNOWN -> {
                }
            }
        }

        // 3. Photo analysis routes.
        if (hasPendingPhoto && PhotoAnalyzer.isSafetyQuestion(clean)) return Route.PHOTO_SAFETY
        if (hasPendingPhoto && PhotoAnalyzer.isPhotoQuestion(clean)) return Route.PHOTO_GENERAL

        // 4. Instant offline device commands.
        if (isOfflineCommand(clean)) return Route.OFFLINE_CMD

        // 5. Shop price queries.
        if (isShopQuery(clean)) return Route.SHOP_PRICE

        // 6. Web AI when online, offline cache otherwise.
        return if (isOnline) Route.WEB_AI else Route.OFFLINE_CACHE
    }
}
