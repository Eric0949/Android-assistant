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
