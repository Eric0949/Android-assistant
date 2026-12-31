package com.example.myassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Searchable action history: a small local timeline of what Maple did.
object ActionHistoryStore {
    data class Entry(
        val timestamp: Long,
        val title: String,
        val detail: String
    )

    private const val PREFS = "maple_action_history"
    private const val KEY_ENTRIES = "entries_json"
    private const val MAX_ENTRIES = 100

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun log(context: Context, title: String, detail: String = "") {
        val cleanTitle = title.trim().take(60)
        if (cleanTitle.isEmpty()) return
        val list = load(context).toMutableList()
        list.add(
            Entry(
                timestamp = System.currentTimeMillis(),
                title = cleanTitle,
                detail = detail.trim().take(300)
            )
        )
        while (list.size > MAX_ENTRIES) list.removeAt(0)
        save(context, list)
    }

    @Synchronized
    fun recent(context: Context, limit: Int = 30): List<Entry> =
        load(context).takeLast(limit).reversed()

    @Synchronized
    fun search(context: Context, query: String, limit: Int = 30): List<Entry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return recent(context, limit)
        return load(context)
            .filter { it.title.lowercase().contains(q) || it.detail.lowercase().contains(q) }
            .takeLast(limit)
            .reversed()
    }

    @Synchronized
    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_ENTRIES).apply()
    }

    fun formatLine(entry: Entry): String {
        val stamp = SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(entry.timestamp))
        val detail = if (entry.detail.isBlank()) "" else " - ${entry.detail}"
        return "$stamp  ${entry.title}$detail"
    }

    private fun load(context: Context): List<Entry> {
        return try {
            val raw = prefs(context).getString(KEY_ENTRIES, null) ?: return emptyList()
            val arr = JSONArray(raw)
            val out = ArrayList<Entry>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val title = obj.optString("t").trim()
                if (title.isEmpty()) continue
                out.add(
                    Entry(
                        timestamp = obj.optLong("ts", 0L),
                        title = title,
                        detail = obj.optString("d")
                    )
                )
            }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    private fun save(context: Context, list: List<Entry>) {
        try {
            val arr = JSONArray()
            for (e in list) {
                arr.put(
                    JSONObject()
                        .put("ts", e.timestamp)
                        .put("t", e.title)
                        .put("d", e.detail)
                )
            }
            prefs(context).edit().putString(KEY_ENTRIES, arr.toString()).apply()
        } catch (ignored: Exception) {
        }
    }
}
