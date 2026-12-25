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

    // Stealth is opt-in: the user must say a stealth word on purpose, e.g.
    // "Maple stealth open camera" or "Maple, go into stealth mode, ...".
    private val stealthOnPrefix = Regex(
        "^(?:go\\s+(?:into\\s+)?|enter\\s+|use\\s+|activate\\s+)?(?:stealth(?:\\s+mode)?|quiet\\s+mode|incognito(?:\\s+mode)?)\\b",
        RegexOption.IGNORE_CASE
    )

    private fun stealthPrefixMatch(text: String): MatchResult? {
        val lead = text.takeWhile { it in ".,:;- " }.length
        return stealthOnPrefix.find(text.substring(lead))
    }

    fun isStealthCommand(spoken: String, wakeWord: String): Boolean {
        if (isStealthOffCommand(spoken, wakeWord)) return false
        val candidates = ArrayList<String>()
        candidates.add(spoken.trim())
        stripLeadingWakeWord(spoken, wakeWord)?.let { candidates.add(it.trim()) }
        for (raw in candidates) {
            if (raw.isEmpty()) continue
            val lead = raw.takeWhile { it in ".,:;- " }.length
            val body = raw.substring(lead)
            val m = stealthOnPrefix.find(body) ?: continue
            val rest = body.substring(m.range.last + 1).trimStart(' ', ',', ':', ';', '-')
            if (rest.startsWith("off", ignoreCase = true) || rest.startsWith("cancel", ignoreCase = true)) continue
            return true
        }
        return false
    }

    // Removes the wake word and the stealth word from the command text.
    fun stripStealthKeyword(spoken: String, wakeWord: String): String {
        val stripped = stripLeadingWakeWord(spoken, wakeWord)
        val raw = (stripped ?: spoken).trim()
        if (raw.isEmpty()) return ""
        val lead = raw.takeWhile { it in ".,:;- " }.length
        val m = stealthOnPrefix.find(raw.substring(lead)) ?: return raw
        return raw.substring(lead + m.range.last + 1).trimStart(' ', ',', ':', ';', '-').trim()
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
        val lower = spoken.lowercase().trim().trim('.', '!', '?', ',')
        return lower in setOf(
            "stop",
            "stop it",
            "stop now",
            "stop command",
            "stop everything",
            "goodbye",
            "bye",
            "cancel",
            "cancel it",
            "cancel command",
            "abort",
            "go to sleep",
            "stop listening",
            "never mind",
            "tigil",
            "tigil na",
            "hinto"
        )
    }

    private val noPrefixes = setOf(
        "maple", "mapel", "maypel", "mabel", "maipel", "hey maple", "ok maple",
        "hey", "ok", "okay"
    )

    private fun normalizeCancelText(spoken: String): String {
        var lower = spoken.lowercase().trim().trim('.', '!', '?', ',', ';', ':')
        for (prefix in noPrefixes) {
            if (lower.startsWith("$prefix ")) {
                lower = lower.removePrefix("$prefix ").trim()
                break
            }
        }
        return lower
    }

    // Words that always mean: stop the current command.
    fun isCancelCommand(spoken: String): Boolean {
        return isStopPhrase(normalizeCancelText(spoken))
    }

    // Words that mean no / cancel only while a command is running.
    fun isNoCancelCommand(spoken: String): Boolean {
        val lower = normalizeCancelText(spoken)
        return lower in setOf(
            "no",
            "no no",
            "nope",
            "no stop",
            "no cancel",
            "don't",
            "dont",
            "do not",
            "do not do it",
            "don't do it",
            "no thanks",
            "no thank you",
            "huwag",
            "huwag na",
            "ayaw ko"
        )
    }
}
