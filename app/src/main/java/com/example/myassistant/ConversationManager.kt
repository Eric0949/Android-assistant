package com.example.myassistant

import android.content.Context

object ConversationManager {

    private const val PREFS_NAME = "assistant_prefs"
    private const val KEY_WAKE_WORD = "wake_word"
    private const val KEY_LOCALE = "locale"

    fun getWakeWord(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_WAKE_WORD, "maple")
            ?.trim()
            ?.lowercase()
            .orEmpty()
            .ifEmpty { "maple" }
    }

    fun setWakeWord(context: Context, word: String) {
        val clean = word.trim().lowercase()
        if (clean.isNotEmpty()) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_WAKE_WORD, clean)
                .apply()
        }
    }

    fun getLocale(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LOCALE, "en-PH")
            ?: "en-PH"
    }

    fun setLocale(context: Context, locale: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LOCALE, locale)
            .apply()
    }

    fun containsWakeWord(spoken: String, wakeWord: String): Boolean {
        val lower = spoken.lowercase()
        val cleanWake = wakeWord.lowercase().trim()
        return lower.contains(cleanWake) || lower.contains("hey $cleanWake")
    }

    fun stripWakeWord(spoken: String, wakeWord: String): String {
        val cleanWake = Regex.escape(wakeWord.lowercase().trim())
        return spoken
            .replace(Regex("(?i)\\b(hey\\s+)?$cleanWake\\b[,.:;!?]*"), "")
            .trim()
    }

    private fun leadingWakeRegex(wakeWord: String): Regex {
        val cleanWake = wakeWord.lowercase().trim()
        val wakePattern = if (cleanWake == "maple") {
            "maple|mapel|maypel|mabel|maipel"
        } else {
            Regex.escape(cleanWake)
        }
        return Regex(
            "^\\s*(?:hey\\s+|ok\\s+|okay\\s+)?(?:$wakePattern)\\b[\\s,.:;!?-]*",
            RegexOption.IGNORE_CASE
        )
    }

    fun hasLeadingWakeWord(spoken: String, wakeWord: String): Boolean {
        if (wakeWord.trim().isEmpty()) return false
        return leadingWakeRegex(wakeWord).containsMatchIn(spoken.trim())
    }

    fun stripLeadingWakeWord(spoken: String, wakeWord: String): String? {
        if (wakeWord.trim().isEmpty()) return null
        val trimmed = spoken.trim()
        val match = leadingWakeRegex(wakeWord).find(trimmed) ?: return null
        return trimmed.substring(match.range.last + 1).trim()
    }

    fun isStealthCommand(spoken: String, wakeWord: String): Boolean {
        val rest = stripLeadingWakeWord(spoken, wakeWord) ?: return false
        return rest.isNotBlank()
    }

    private val stealthOffPhrases = setOf(
        "stealth off",
        "stealth mode off",
        "cancel stealth",
        "cancel stealth mode",
        "disable stealth",
        "disable stealth mode",
        "deactivate stealth",
        "deactivate stealth mode",
        "stop stealth",
        "stop stealth mode",
        "exit stealth",
        "exit stealth mode",
        "turn off stealth",
        "turn off stealth mode"
    )

    fun isStealthOffCommand(spoken: String, wakeWord: String): Boolean {
        val trimChars = charArrayOf('.', '!', '?', ',', ':', ';', '-')
        val normalized = spoken.trim().lowercase().trim(*trimChars)
        if (normalized in stealthOffPhrases) return true
        val rest = stripLeadingWakeWord(spoken, wakeWord)
            ?.lowercase()
            ?.trim(*trimChars)
            ?: return false
        return rest in stealthOffPhrases
    }

    fun extractTrainedWakeWord(spoken: String): String? {
        val lower = spoken.lowercase().trim()
        val prefixes = listOf(
            "please activate when i say ",
            "activate when i say ",
            "change wake word to ",
            "set wake word to "
        )
        for (prefix in prefixes) {
            if (lower.startsWith(prefix)) {
                val candidate = lower.removePrefix(prefix)
                    .trim()
                    .trim('"', '\'', '.', '!', '?')
                if (candidate.isNotEmpty()) return candidate
            }
        }
        return null
    }

    fun isStopPhrase(spoken: String): Boolean {
        val lower = spoken.lowercase().trim().trim('.', '!', '?')
        return lower in setOf(
            "stop",
            "goodbye",
            "bye",
            "cancel",
            "go to sleep",
            "stop listening",
            "never mind"
        )
    }
}
