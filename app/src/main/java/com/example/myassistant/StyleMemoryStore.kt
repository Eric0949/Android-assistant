package com.example.myassistant

import android.content.Context
import org.json.JSONArray

object StyleMemoryStore {
    private const val PREFS = "style_memory_prefs"
    private const val KEY_SAMPLES = "reply_samples_json"
    private const val KEY_AUTO_SEND = "auto_reply_enabled"

    fun isAutoReplyEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_SEND, false)

    fun setAutoReplyEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_SEND, enabled)
            .apply()
    }

    fun recordUserReply(context: Context, rawText: String) {
        val clean = rawText.trim()
        if (clean.length < 2 || clean.length > 160) return
        val arr = loadSamples(context)
        if (arr.length() > 0 && arr.getString(arr.length() - 1).equals(clean, ignoreCase = true)) {
            return
        }
        arr.put(clean)
        val trimmed = JSONArray()
        val start = (arr.length() - 25).coerceAtLeast(0)
        for (i in start until arr.length()) {
            trimmed.put(arr.getString(i))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SAMPLES, trimmed.toString())
            .apply()
    }

    fun recentSamples(context: Context, limit: Int = 8): List<String> {
        val arr = loadSamples(context)
        val out = ArrayList<String>()
        val start = (arr.length() - limit).coerceAtLeast(0)
        for (i in start until arr.length()) {
            val item = arr.optString(i).trim()
            if (item.isNotEmpty()) out.add(item)
        }
        return out
    }

    private fun loadSamples(context: Context): JSONArray {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SAMPLES, "[]") ?: "[]"
        return try {
            JSONArray(raw)
        } catch (ignored: Exception) {
            JSONArray()
        }
    }
}
