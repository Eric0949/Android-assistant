package com.example.myassistant

import android.content.Context

object ConversationManager {

    private const val PREFS_NAME = "assistant_voice_prefs"
    private const val KEY_WAKE_WORD = "wake_word"
    private const val KEY_ALWAYS_LISTENING = "always_listening"
    private const val KEY_LOCALE = "speech_locale"

    const val DEFAULT_WAKE_WORD = "maple"
    const val DEFAULT_LOCALE = "en-PH"

    private val STOP_PHRASES = listOf(
        "stop", "bye", "goodbye", "good bye", "thank you", "thanks",
        "that's all", "thats all", "that is all", "salamat", "tama na"
    )

    private val WAKE_SETUP_PATTERNS = listOf(
        Regex("please activate when i say (.+)", RegexOption.IGNORE_CASE),
        Regex("activate when i say (.+)", RegexOption.IGNORE_CASE),
        Regex("wake up when i say (.+)", RegexOption.IGNORE_CASE),
        Regex("change wake word to (.+)", RegexOption.IGNORE_CASE),
        Regex("set wake word to (.+)", RegexOption.IGNORE_CASE),
        Regex("set activation word to (.+)", RegexOption.IGNORE_CASE)
    )

    fun getWakeWord(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_WAKE_WORD, DEFAULT_WAKE_WORD)?.trim()?.lowercase()
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_WAKE_WORD
    }

    fun setWakeWord(context: Context, word: String) {
        val cleaned = word.trim().lowercase().replace(Regex("[^a-z0-9 ]"), "").trim()
        if (cleaned.isNotEmpty()) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_WAKE_WORD, cleaned)
                .apply()
        }
    }

    fun isAlwaysListening(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ALWAYS_LISTENING, true)
    }

    fun setAlwaysListening(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ALWAYS_LISTENING, enabled)
            .apply()
    }

    fun getSpeechLocale(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_LOCALE, DEFAULT_LOCALE) ?: DEFAULT_LOCALE
    }

    fun setSpeechLocale(context: Context, locale: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LOCALE, locale)
            .apply()
    }

    fun extractNewWakeWordCommand(transcript: String): String? {
        val trimmed = transcript.trim()
        for (regex in WAKE_SETUP_PATTERNS) {
            val match = regex.find(trimmed)
            if (match != null && match.groupValues.size > 1) {
                val candidate = match.groupValues[1]
                    .replace(Regex("[^a-zA-Z0-9 ]"), "")
                    .trim()
                    .lowercase()
                if (candidate.isNotEmpty()) {
                    return candidate
                }
            }
        }
        return null
    }

    fun isStopCommand(transcript: String): Boolean {
        val lower = transcript.trim().lowercase().replace(Regex("[^a-z0-9' ]"), "")
        return STOP_PHRASES.any { phrase ->
            lower == phrase || lower.endsWith(" $phrase") || lower.startsWith("$phrase ")
        }
    }

    fun containsWakeWord(transcript: String, wakeWord: String): Boolean {
        val lower = transcript.trim().lowercase()
        val target = wakeWord.trim().lowercase()
        return lower.contains(target)
    }

    fun stripWakeWord(transcript: String, wakeWord: String): String {
        val idx = transcript.lowercase().indexOf(wakeWord.lowercase())
        if (idx == -1) return transcript.trim()
        return transcript.substring(idx + wakeWord.length)
            .trimStart(',', '.', '!', '?', ' ')
            .trim()
    }
}
