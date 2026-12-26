package com.example.myassistant

import android.content.Context

// Speculative Pre-Warming: detects likely intent from partial speech and warms context.
object SpeculativeWarmer {
    @Volatile
    var lastHint: String = ""
        private set

    private val keywords = listOf(
        "weather" to "weather", "rain" to "weather", "ulan" to "weather", "forecast" to "weather",
        "message" to "message", "chat" to "message", "text" to "message",
        "timer" to "timer", "remind" to "timer", "alarm" to "timer",
        "search" to "web", "price" to "web", "magkano" to "web", "news" to "web", "translate" to "web",
        "open" to "app", "launch" to "app"
    )

    fun onPartial(context: Context, partial: String): String? {
        val lower = partial.lowercase()
        val intent = keywords.firstOrNull { lower.contains(it.first) }?.second ?: return null
        lastHint = intent
        // Cheap local pre-work only: no blocking network calls on the main thread.
        try {
            when (intent) {
                "message" -> AssistantAccessibilityService.instance?.dumpScreenSnapshot(10)
                "app" -> AppIntents.listInstalledAppNames(context)
                "weather", "web" -> AssistantAccessibilityService.instance?.currentForegroundPackage()
            }
        } catch (ignored: Exception) {
        }
        return intent
    }

    fun promptPrefix(): String = when (lastHint) {
        "weather" -> "Speculative hint: the user likely asks about weather. Answer fast and very briefly. "
        "web" -> "Speculative hint: the user likely wants a quick web fact. Answer fast and very briefly. "
        "timer" -> "Speculative hint: the user likely wants a timer or reminder. Act fast. "
        "message" -> "Speculative hint: the user likely asks about a chat message. Keep it short. "
        else -> ""
    }

    fun clear() {
        lastHint = ""
    }
}
