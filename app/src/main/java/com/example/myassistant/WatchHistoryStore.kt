package com.example.myassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

object WatchHistoryStore {
    private const val PREFS = "watch_history_prefs"
    private const val KEY_ITEMS = "items_json"

    private val BROWSER_HINTS = listOf(
        "chrome", "firefox", "emmx", "sbrowser", "brave", "opera", "googlequicksearchbox", "duckduckgo"
    )

    private val IGNORED_LABELS = setOf(
        "netflix", "youtube", "chrome", "home", "shorts", "subscriptions", "library", "you",
        "search", "downloads", "my netflix", "play", "resume", "pause", "back", "close",
        "skip intro", "skip", "next episode", "episodes", "more like this", "cast",
        "audio", "subtitles", "share", "like", "dislike", "comment", "comments", "subscribe",
        "new tab", "tabs", "menu", "more options", "reload", "refresh", "bookmark", "sign in"
    )

    fun detectCategory(pkg: String): String? {
        val lower = pkg.lowercase()
        return when {
            lower.contains("netflix") -> "netflix"
            lower.contains("youtube") -> "youtube"
            BROWSER_HINTS.any { lower.contains(it) } -> "article"
            else -> null
        }
    }

    fun recordCandidate(context: Context, appPkg: String, rawLabel: String) {
        val category = detectCategory(appPkg) ?: return
        val clean = rawLabel.trim()
        val minLen = if (category == "article") 12 else 3
        if (clean.length < minLen || clean.length > 140) return
        if (clean.lowercase() in IGNORED_LABELS) return
        if (clean.all { it.isDigit() || it == ':' || it == ' ' || it == '.' || it == '/' }) return
        if (category == "article" && !clean.contains(" ")) return
        if (category == "article" && (clean.startsWith("http") || clean.endsWith(".com") || clean.endsWith(".ph"))) return

        val now = System.currentTimeMillis()
        val arr = loadArray(context)
        if (arr.length() > 0) {
            val latest = arr.getJSONObject(arr.length() - 1)
            if (latest.optString("category") == category &&
                latest.optString("title").equals(clean, ignoreCase = true) &&
                now - latest.optLong("ts") < 60_000L
            ) {
                return
            }
        }

        arr.put(
            JSONObject()
                .put("app", appPkg)
                .put("category", category)
                .put("title", clean)
                .put("ts", now)
        )

        val trimmed = JSONArray()
        val start = (arr.length() - 80).coerceAtLeast(0)
        for (i in start until arr.length()) {
            trimmed.put(arr.getJSONObject(i))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ITEMS, trimmed.toString())
            .apply()
    }

    fun findLastItem(
        context: Context,
        category: String = "any",
        dayFilter: String = "any"
    ): Pair<String, String>? {
        val arr = loadArray(context)
        if (arr.length() == 0) return null

        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayStart = cal.timeInMillis
        val yesterdayStart = todayStart - 86_400_000L
        val wantedCat = category.lowercase().trim()
        val wantedDay = dayFilter.lowercase().trim()

        var fallbackMatch: Pair<String, String>? = null
        for (i in arr.length() - 1 downTo 0) {
            val item = arr.getJSONObject(i)
            val cat = item.optString("category", "netflix")
            val title = item.optString("title")
            val pkg = item.optString("app")
            val ts = item.optLong("ts")

            if (wantedCat != "any" && wantedCat.isNotEmpty() && cat != wantedCat) continue
            if (fallbackMatch == null) fallbackMatch = title to pkg

            val dayMatches = when (wantedDay) {
                "yesterday" -> ts in yesterdayStart until todayStart
                "today" -> ts >= todayStart
                else -> true
            }
            if (dayMatches) return title to pkg
        }
        return fallbackMatch
    }

    private fun loadArray(context: Context): JSONArray {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }
}
