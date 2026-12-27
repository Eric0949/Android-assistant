package com.example.myassistant

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Dual-Brain routing: Reflex Brain (on-device, fast) vs Deep Brain (cloud + web).
object DualBrainRouter {
    enum class Brain { REFLEX, DEEP }

    private val deepRegex = Regex(
        "(?i)\\b(should i|should we|do you think|what do you think|opinion|why|how (do|can|should|to)|" +
            "explain|compare|versus|vs|plan|research|best|recommend|worth|offer|debate|write|summar|" +
            "translate|price|magkano|news|weather|search|find out|what is|who is|when is|where is|" +
            "pros and cons|analy[sz]e|predict|advice|suggest)\\b"
    )

    const val DEEP_FILLER = "Let me think."

    // Deep Brain wakes for opinions, reasoning, planning, research and questions.
    fun route(text: String): Brain {
        val t = text.trim()
        if (t.isEmpty()) return Brain.DEEP
        return if (deepRegex.containsMatchIn(t)) Brain.DEEP else Brain.REFLEX
    }

    // Reflex Brain: instant local device actions, mode switches and quick facts.
    // Returns null when the request needs the Deep Brain.
    suspend fun tryReflex(context: Context, rawQuery: String): String? {
        val q = VoiceGlossary.apply(context, rawQuery).trim()
        if (q.isEmpty()) return null
        val lower = q.lowercase().trim('.', '!', '?', ',')
        quickFact(context, lower)?.let { return it }
        return LocalCommandEngine.tryExecuteLocally(context, q)
    }

    private fun quickFact(context: Context, lower: String): String? {
        return when {
            lower == "what time is it" || lower == "what time" || lower == "what's the time" ||
                lower == "time now" || lower.contains("anong oras") ->
                "It is " + SimpleDateFormat("h:mm a", Locale.US).format(Date()) + "."
            lower == "what is the date" || lower == "what's the date" || lower == "what day is it" ||
                lower == "today's date" || lower == "date today" || lower.contains("anong araw") ->
                "Today is " + SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Date()) + "."
            lower == "battery" || lower == "battery level" || lower == "battery percent" ||
                (lower.contains("battery") && (lower.startsWith("what") || lower.startsWith("how") ||
                    lower.startsWith("show") || lower.startsWith("check"))) -> batteryText(context)
            else -> null
        }
    }

    private fun batteryText(context: Context): String {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level < 0 || scale <= 0) "Battery status is not available."
            else "Battery is at ${level * 100 / scale} percent."
        } catch (ignored: Exception) {
            "Battery status is not available."
        }
    }
}
