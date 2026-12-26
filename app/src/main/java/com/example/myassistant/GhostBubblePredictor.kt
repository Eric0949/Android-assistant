package com.example.myassistant

// Predictive Ghost Bubble: predicts one useful action from the current screen.
object GhostBubblePredictor {
    enum class Action { TRANSLATE, SAVE, SET, COMPARE }

    data class Prediction(val action: Action, val label: String, val hint: String)

    @Volatile
    var current: Prediction? = null

    private val addressRegex = Regex(
        "(?i)\\b(\\d+\\s+[A-Za-z0-9 .'-]+\\s+" +
            "(street|st\\.?|avenue|ave\\.?|road|rd\\.?|lane|drive|blvd|barangay|brgy|village|" +
            "subdivision|condo|building|floor|unit)\\b[^\\n]{0,60})"
    )
    private val timeRegex = Regex(
        "(?i)\\b((?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\s+\\d{1,2}|" +
            "\\d{1,2}:\\d{2}\\s*(?:am|pm)?|\\d{1,2}\\s*(?:am|pm)|" +
            "tomorrow(?:\\s+at\\s+\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)?)?|" +
            "today\\s+at\\s+\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)?)\\b"
    )
    private val foreignRegex = Regex("[\\u3040-\\u30FF\\u4E00-\\u9FFF\\u0400-\\u04FF\\u0600-\\u06FF\\u0E00-\\u0E7F]")
    private val shopPackages = listOf("shopee", "lazada", "tiktok", "temu", "amazon", "zalora", "shein")

    fun predict(screenText: String, pkg: String): Prediction? {
        val text = screenText.trim()
        if (text.length < 8 || text.contains("Screen unavailable")) return null
        val lower = text.lowercase()
        val p = pkg.lowercase()
        val shopping = shopPackages.any { p.contains(it) } ||
            ((lower.contains("add to cart") || lower.contains("buy now")) &&
                (text.contains("\u20B1") || text.contains("$") || lower.contains("price")))
        if (shopping) {
            return Prediction(Action.COMPARE, "COMPARE", "Compare prices and reviews for this product.")
        }
        if (foreignRegex.containsMatchIn(text)) {
            return Prediction(Action.TRANSLATE, "TRANSLATE", "Translate the foreign text on screen.")
        }
        val addr = addressRegex.find(text)?.value
        if (addr != null) {
            return Prediction(Action.SAVE, "SAVE", "Save this address: ${addr.trim()}")
        }
        val time = timeRegex.find(text)?.value
        if (time != null) {
            return Prediction(Action.SET, "SET", "Set a reminder for ${time.trim()}")
        }
        return null
    }

    // One tap on the bubble runs this exact predicted action.
    fun buildPrompt(pred: Prediction): String = when (pred.action) {
        Action.COMPARE ->
            "The user tapped the ghost bubble COMPARE badge while looking at a shopping page. " +
                "Use the current screen to identify the product, then call web_search_and_compare or check_shop_price " +
                "for cheaper prices and reviews. Give a 1-2 sentence answer."
        Action.TRANSLATE ->
            "The user tapped the ghost bubble TRANSLATE badge. Read the foreign text on the current screen, " +
                "translate it to English in one short sentence."
        Action.SAVE ->
            "The user tapped the ghost bubble SAVE badge. ${pred.hint}. Read the current screen, confirm the address, " +
                "and remember it with remember_fact in one short sentence."
        Action.SET ->
            "The user tapped the ghost bubble SET badge. ${pred.hint}. Read the current screen for the exact date " +
                "or time and set a reminder in one short sentence."
    }
}
