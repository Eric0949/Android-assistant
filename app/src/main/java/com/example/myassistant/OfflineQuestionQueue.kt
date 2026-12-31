package com.example.myassistant

import android.content.Context
import org.json.JSONArray

// Offline question queue. Saves questions asked while offline and answers them later.
object OfflineQuestionQueue {
    private const val PREFS = "maple_offline_queue"
    private const val KEY_QUESTIONS = "questions_json"
    private const val MAX_ITEMS = 20

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(context: Context): List<String> {
        return try {
            val arr = JSONArray(prefs(context).getString(KEY_QUESTIONS, "[]").orEmpty())
            val out = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val q = arr.optString(i).trim()
                if (q.isNotEmpty()) out.add(q)
            }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    private fun save(context: Context, list: List<String>) {
        try {
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            prefs(context).edit().putString(KEY_QUESTIONS, arr.toString()).apply()
        } catch (ignored: Exception) {
        }
    }

    @Synchronized
    fun enqueue(context: Context, question: String): Boolean {
        val clean = question.trim().take(300)
        if (clean.length < 3) return false
        val items = list(context).toMutableList()
        if (items.any { it.equals(clean, ignoreCase = true) }) return true
        if (items.size >= MAX_ITEMS) items.removeAt(0)
        items.add(clean)
        save(context, items)
        return true
    }

    @Synchronized
    fun popNext(context: Context): String? {
        val items = list(context).toMutableList()
        if (items.isEmpty()) return null
        val first = items.removeAt(0)
        save(context, items)
        return first
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_QUESTIONS).apply()
    }

    // Voice and typed commands. Returns null when the text is not a queue command.
    fun handleCommand(context: Context, rawQuery: String): String? {
        val q = rawQuery.trim()
        val lower = q.lowercase().trim('.', '!', '?', ',')
        val isQueue = lower == "pending questions" || lower == "queued questions" ||
            lower == "offline questions" || lower == "my queued questions" ||
            lower == "clear queued questions" || lower == "clear pending questions" ||
            lower == "clear offline questions"
        if (!isQueue) return null
        if (lower.startsWith("clear")) {
            clear(context)
            return "Offline question queue cleared."
        }
        val items = list(context)
        if (items.isEmpty()) return "No queued questions."
        return "Queued questions (${items.size}): " + items.joinToString("; ") { it.take(80) } +
            ". I will answer them when online."
    }
}
