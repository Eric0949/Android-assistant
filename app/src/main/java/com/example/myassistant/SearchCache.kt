package com.example.myassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

// Local cache of web answers so Maple can answer the same question later without data.
object SearchCache {
    private const val PREFS = "maple_search_cache"
    private const val KEY_ENTRIES = "search_cache_json"
    private const val MAX_ENTRIES = 60

    private data class Entry(val query: String, val answer: String, val at: Long)

    @Synchronized
    fun put(context: Context, query: String, answer: String) {
        val q = query.trim()
        val a = answer.trim()
        if (q.length < 2 || a.length < 2) return
        val entries = load(context).toMutableList()
        val tokens = LongTermMemoryStore.tokenize(q).toSet()
        val idx = entries.indexOfFirst { entry ->
            val et = LongTermMemoryStore.tokenize(entry.query).toSet()
            if (et.isEmpty() || tokens.isEmpty()) return@indexOfFirst false
            val inter = et.count { it in tokens }
            inter.toFloat() / maxOf(et.size, tokens.size).toFloat() >= 0.75f
        }
        val fresh = Entry(q, a.take(4000), System.currentTimeMillis())
        if (idx >= 0) entries[idx] = fresh else entries.add(fresh)
        val trimmed = entries.sortedByDescending { it.at }.take(MAX_ENTRIES)
        save(context, trimmed)
    }

    fun find(context: Context, query: String): String? {
        val tokens = LongTermMemoryStore.tokenize(query).toSet()
        if (tokens.isEmpty()) return null
        var best: Entry? = null
        var bestScore = 0f
        for (entry in load(context)) {
            val et = LongTermMemoryStore.tokenize(entry.query).toSet()
            if (et.isEmpty()) continue
            val inter = et.count { it in tokens }
            val score = inter.toFloat() / maxOf(et.size, tokens.size).toFloat()
            if (inter >= 2 && score >= 0.6f && score > bestScore) {
                best = entry
                bestScore = score
            }
        }
        return best?.answer
    }

    private fun load(context: Context): List<Entry> {
        return try {
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ENTRIES, "[]").orEmpty()
            val arr = JSONArray(raw)
            val out = ArrayList<Entry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val q = obj.optString("q").trim()
                val a = obj.optString("a").trim()
                if (q.isNotEmpty() && a.isNotEmpty()) {
                    out.add(Entry(q, a, obj.optLong("t", 0L)))
                }
            }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    private fun save(context: Context, entries: List<Entry>) {
        try {
            val arr = JSONArray()
            for (e in entries) {
                arr.put(JSONObject().put("q", e.query).put("a", e.answer).put("t", e.at))
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_ENTRIES, arr.toString())
                .apply()
        } catch (ignored: Exception) {
        }
    }
}
