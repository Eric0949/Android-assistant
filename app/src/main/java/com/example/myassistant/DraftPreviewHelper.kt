package com.example.myassistant

// Simple local wording changes for the draft preview card.
// No network call and no AI key are needed.
object DraftPreviewHelper {

    fun shorter(text: String): String {
        val clean = text.trim()
        if (clean.isEmpty()) return clean
        val first = clean.split(Regex("(?<=[.!?])\\s+")).firstOrNull()?.trim().orEmpty()
        val base = first.ifEmpty { clean }
        return if (base.length <= 140) base else base.take(137).trimEnd() + "..."
    }

    fun morePolite(text: String): String {
        var t = text.trim()
        if (t.isEmpty()) return t
        val politeStart = Regex("(?i)^(hi|hello|good (morning|afternoon|evening)|dear|po|salamat|pasensya)\\b")
        if (!politeStart.containsMatchIn(t)) t = "Hi! $t"
        val politeEnd = Regex("(?i)(thank you|thanks|salamat|ingat)\\s*[.!]?$")
        if (!politeEnd.containsMatchIn(t)) t = t.trimEnd('.', '!', ' ') + ". Thank you!"
        return t
    }

    fun taglish(text: String): String {
        var t = text.trim()
        if (t.isEmpty()) return t
        val swaps = listOf(
            "\\bhow much\\b" to "magkano",
            "\\bthank you\\b" to "salamat",
            "\\bthanks\\b" to "salamat",
            "\\byes\\b" to "oo",
            "\\bno\\b" to "hindi",
            "\\blater\\b" to "mamaya",
            "\\btomorrow\\b" to "bukas",
            "\\bplease\\b" to "po",
            "\\bsorry\\b" to "pasensya na",
            "\\bI will\\b" to "gagawa ako",
            "\\bI'll\\b" to "gagawa ako",
            "\\bI am\\b" to "ako ay",
            "\\bI'm\\b" to "ako ay",
            "\\bwhere\\b" to "saan",
            "\\bwhat\\b" to "ano",
            "\\bwhen\\b" to "kailan"
        )
        for ((pattern, replacement) in swaps) {
            t = Regex(pattern, RegexOption.IGNORE_CASE).replace(t, replacement)
        }
        return t
    }
}
