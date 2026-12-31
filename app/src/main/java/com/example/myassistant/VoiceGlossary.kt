package com.example.myassistant

import android.content.Context
import org.json.JSONObject

// Smart Router glossary: maps common SpeechRecognizer mishears and site jargon
// or acronyms to the corrected term. Applied before command matching.
object VoiceGlossary {
    private const val PREFS = "maple_voice_glossary"
    private const val KEY_ENTRIES = "glossary_json"
    private const val KEY_SEEDED = "glossary_seeded"

    // Small built-in seed for frequent mishears. The user can edit or remove entries.
    private val DEFAULTS = linkedMapOf(
        "mapel" to "maple",
        "may pole" to "maple",
        "maple leaf" to "maple",
        "shop pee" to "shopee",
        "shop pe" to "shopee",
        "sopee" to "shopee",
        "gee cash" to "gcash",
        "j and t" to "J&T",
        "l b c" to "LBC",
        "lazadaa" to "Lazada",
        "tiktok shopee" to "TikTok Shop"
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun all(context: Context): Map<String, String> {
        val p = prefs(context)
        if (!p.getBoolean(KEY_SEEDED, false)) {
            val merged = LinkedHashMap<String, String>(DEFAULTS)
            merged.putAll(loadStored(context))
            saveStored(context, merged)
            p.edit().putBoolean(KEY_SEEDED, true).apply()
            return merged
        }
        return loadStored(context)
    }

    private fun loadStored(context: Context): Map<String, String> {
        val raw = prefs(context).getString(KEY_ENTRIES, null) ?: return LinkedHashMap()
        return try {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = obj.optString(k)
            }
            out
        } catch (ignored: Exception) {
            LinkedHashMap()
        }
    }

    private fun saveStored(context: Context, entries: Map<String, String>) {
        try {
            val obj = JSONObject()
            for ((k, v) in entries) obj.put(k, v)
            prefs(context).edit().putString(KEY_ENTRIES, obj.toString()).apply()
        } catch (ignored: Exception) {
        }
    }

    // Adds or replaces one glossary entry. Both sides are trimmed and lowercased.
    @Synchronized
    fun add(context: Context, from: String, to: String): Boolean {
        val cleanFrom = from.trim().lowercase()
        val cleanTo = to.trim()
        if (cleanFrom.isEmpty() || cleanTo.isEmpty()) return false
        val entries = LinkedHashMap(all(context))
        entries[cleanFrom] = cleanTo
        saveStored(context, entries)
        return true
    }

    @Synchronized
    fun remove(context: Context, from: String): Boolean {
        val cleanFrom = from.trim().lowercase()
        if (cleanFrom.isEmpty()) return false
        val entries = LinkedHashMap(all(context))
        val removed = entries.remove(cleanFrom) != null
        if (removed) saveStored(context, entries)
        return removed
    }

    @Synchronized
    fun clearCustom(context: Context) {
        prefs(context).edit().remove(KEY_ENTRIES).putBoolean(KEY_SEEDED, false).apply()
    }

    // Applies every glossary entry. Longer phrases run first so multi-word
    // mishears win over shorter ones. Matching is case-insensitive, whole-word.
    fun apply(context: Context, text: String): String {
        var out = text
        if (out.isBlank()) return out
        val entries = all(context).entries
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
            .sortedByDescending { it.key.length }
        for ((from, to) in entries) {
            val pattern = Regex(
                "(?i)(?<![A-Za-z0-9])" + Regex.escape(from) + "(?![A-Za-z0-9])"
            )
            out = pattern.replace(out, Regex.escapeReplacement(to))
        }
        return out
    }
}
