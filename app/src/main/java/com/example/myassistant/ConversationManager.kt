package com.example.myassistant

import android.content.Context

object ConversationManager {

    private const val PREFS_NAME = "assistant_prefs"
    private const val KEY_WAKE_WORD = "wake_word"
    private const val KEY_LOCALE = "locale"
    private const val KEY_STEALTH_MODE = "stealth_mode"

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
            "maple|mapel|maypel|mabel|maipel|maypol|mapol"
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

    // Stealth is opt-in and sticky. The user turns it on with a stealth word,
    // e.g. "Maple stealth mode activate" or "Maple stealth open camera".
    // It stays on until the user says "cancel stealth mode" or "stealth off".
    private const val STEALTH_WORD = "(?:stealth(?:\\s+mode)?|quiet\\s+mode|incognito(?:\\s+mode)?)"

    private val stealthOnToggle = Regex(
        "^(?:please\\s+)?(?:(?:turn\\s+on|switch\\s+on|enable|activate|start|enter|go\\s+(?:into\\s+)?|use)\\s+)?(?:the\\s+)?$STEALTH_WORD(?:\\s+(?:activate|on|enabled|activated|now|please)){0,3}[\\s.!?,;:-]*$",
        RegexOption.IGNORE_CASE
    )

    private val stealthOffToggle = Regex(
        "^(?:please\\s+)?(?:(?:turn\\s+off|switch\\s+off|deactivate|disable|stop|exit|cancel|end)\\s+)?(?:the\\s+)?$STEALTH_WORD(?:\\s+(?:off|cancel|cancelled|canceled|deactivate|deactivated|disabled|now|please)){0,3}[\\s.!?,;:-]*$",
        RegexOption.IGNORE_CASE
    )

    private val stealthOnPrefix = Regex(
        "^(?:please\\s+)?(?:(?:go\\s+(?:into\\s+)?|enter\\s+|use\\s+|activate\\s+|turn\\s+on\\s+|switch\\s+on\\s+|enable\\s+|start\\s+))?(?:the\\s+)?$STEALTH_WORD\\b[\\s,.:;-]*",
        RegexOption.IGNORE_CASE
    )

    private val stealthOnVerb = Regex(
        "^(?:activate|turn\\s+on|switch\\s+on|enable|start)\\b[\\s,.:;-]*",
        RegexOption.IGNORE_CASE
    )

    private fun stealthCandidates(spoken: String, wakeWord: String): List<String> {
        fun norm(s: String) = s.trim().trimStart('.', ',', ':', ';', '-', ' ').trim()
        val list = ArrayList<String>()
        val trimmed = norm(spoken)
        if (trimmed.isNotEmpty()) list.add(trimmed)
        stripLeadingWakeWord(spoken, wakeWord)?.let { rest ->
            val r = norm(rest)
            if (r.isNotEmpty() && r != trimmed) list.add(r)
        }
        return list
    }

    fun isStealthCommand(spoken: String, wakeWord: String): Boolean {
        if (isStealthOffCommand(spoken, wakeWord)) return false
        return stealthCandidates(spoken, wakeWord).any { body ->
            stealthOnToggle.matches(body) || stealthOnPrefix.containsMatchIn(body)
        }
    }

    // Removes the wake word and the stealth words from the command text.
    // Returns "" when the user only toggled stealth mode.
    fun stripStealthKeyword(spoken: String, wakeWord: String): String {
        val candidates = stealthCandidates(spoken, wakeWord)
        for (body in candidates) {
            if (stealthOnToggle.matches(body) || stealthOffToggle.matches(body)) return ""
            val m = stealthOnPrefix.find(body)
            if (m != null && m.range.first == 0) {
                var rest = body.substring(m.range.last + 1)
                rest = rest.replaceFirst(stealthOnVerb, "")
                rest = rest.trimStart(' ', ',', ':', ';', '-')
                rest = rest.replace(Regex("(?i)\\b(?:now|please)[\\s.!?]*$"), "")
                rest = rest.trim().trimEnd('.', '!', '?', ',', ';', ':')
                if (stealthOnToggle.matches(rest) || stealthOffToggle.matches(rest)) return ""
                return rest
            }
        }
        return stripLeadingWakeWord(spoken, wakeWord)?.trim() ?: spoken.trim()
    }

    fun isStealthOffCommand(spoken: String, wakeWord: String): Boolean {
        return stealthCandidates(spoken, wakeWord).any { body -> stealthOffToggle.matches(body) }
    }

    // Sticky stealth mode state. It stays on until the user cancels it.
    fun isStealthModeOn(context: Context): Boolean {
        if (context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_STEALTH_MODE, false)
        ) return true
        // Keep the stealth state in sync with the HUD mode, so switching the HUD
        // to Stealth also enables stealth behavior (wake word + silent tools).
        return try {
            MapleHudModeStore.active(context) == MapleHudMode.STEALTH
        } catch (ignored: Exception) {
            false
        }
    }

    fun setStealthMode(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_STEALTH_MODE, enabled)
            .apply()
        if (enabled) {
            // Stealth mode and pilot mode never run at the same time.
            Autopilot.disableForStealth(context)
            MapleHudModeStore.setActive(context, MapleHudMode.STEALTH)
        } else if (MapleHudModeStore.active(context) == MapleHudMode.STEALTH) {
            MapleHudModeStore.setActive(context, MapleHudMode.STANDARD)
        }
        try {
            ActionHistoryStore.log(context, "Mode", if (enabled) "Stealth ON" else "Stealth OFF")
        } catch (ignored: Exception) {
        }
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

    // Clear yes words for the autopilot spoken gate.
    fun isYesCommand(spoken: String): Boolean {
        val lower = normalizeCancelText(spoken)
        if (lower.isEmpty()) return false
        val exact = setOf(
            "yes",
            "yeah",
            "yep",
            "yup",
            "yes please",
            "yes do it",
            "yes send it",
            "yes send",
            "yes confirm",
            "confirm",
            "confirmed",
            "confirm it",
            "go ahead",
            "go for it",
            "proceed",
            "do it",
            "do it now",
            "send it",
            "send it now",
            "send now",
            "send",
            "ok",
            "okay",
            "sure",
            "allow",
            "allow it",
            "i allow",
            "i allow it",
            "allow it please",
            "yes i allow it",
            "yes allow it",
            "approve",
            "approved",
            "approve it",
            "i approve",
            "permission granted",
            "you can send",
            "send it please",
            "sige",
            "sige send",
            "oo",
            "opo",
            "tuloy",
            "ituloy"
        )
        if (lower in exact) return true
        // Natural replies like "yes please send it" or "i allow you to send".
        if (Regex("(?<![a-z])(no|not|don't|dont|do not|never|huwag|ayaw|hindi)(?![a-z])").containsMatchIn(lower)) {
            return false
        }
        if (lower.contains("go ahead") || lower.contains("do it") ||
            lower.contains("send it") || lower.contains("allow it")
        ) return true
        return Regex("(?<![a-z])(yes|yeah|yep|yup|confirm|confirmed|allow|approve|approved|proceed|sige|tuloy|ituloy)(?![a-z])")
            .containsMatchIn(lower)
    }

    // Words that mean yes to the keep going checkpoint.
    fun isKeepGoingCommand(spoken: String): Boolean {
        val lower = normalizeCancelText(spoken)
        return lower in setOf(
            "keep going",
            "keep on going",
            "keep going please",
            "continue",
            "continue please",
            "go on",
            "go ahead",
            "proceed",
            "resume",
            "yes",
            "yeah",
            "yep",
            "yup",
            "ok",
            "okay",
            "allow",
            "allow it",
            "i allow it",
            "sige",
            "tuloy",
            "ituloy",
            "oo",
            "opo"
        )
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
