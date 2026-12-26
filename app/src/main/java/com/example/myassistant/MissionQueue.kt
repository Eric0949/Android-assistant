package com.example.myassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

// Multi-Step Mission Queue + 1-word Macros.
object MissionQueue {
    private const val PREFS = "maple_macro_prefs"
    private const val KEY_MACROS = "macros_json"

    private val actionVerbs = listOf(
        "open ", "turn ", "switch ", "set ", "volume", "check", "send ", "search ", "play ",
        "pause ", "navigate", "remind", "timer", "flashlight", "weather", "rain", "mute",
        "stealth", "autopilot", "silent", "standard", "call ", "message ", "save ", "translate"
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isMission(raw: String): Boolean {
        val t = raw.trim()
        if (t.length < 12) return false
        val lower = t.lowercase()
        if (lower.contains(" and ") && actionVerbs.any { lower.contains(it) }) return true
        if (lower.count { it == ',' || it == ';' } >= 2 && actionVerbs.any { lower.contains(it) }) return true
        return false
    }

    fun splitSteps(raw: String): List<String> {
        var t = raw.replace(Regex("(?i)^\\s*maple[,\\s]+"), "").trim()
        t = t.replace(Regex("(?i)^(i'?m heading out|im heading out|i am heading out)[\\s,\u2014-]*"), "")
        val actionLook = "(?:switch|turn|set|open|check|play|send|search|navigate|remind|mute|pause|volume|flashlight|stealth|autopilot|silent|standard|call|message|save|translate)"
        val regex = Regex(
            "(?i)\\s*(?:,\\s*and\\s+|;\\s*|\\s+then\\s+|,\\s*(?=$actionLook)|\\s+and\\s+(?=$actionLook)|\\s+and\\s+check\\b|\\s+and\\s+turn\\b|\\s+and\\s+open\\b)"
        )
        val parts = t.split(regex).map { it.trim().trim('.', ',', ';') }.filter { it.isNotEmpty() }
        return if (parts.size > 1) parts else listOf(t)
    }

    fun handleSaveMacro(context: Context, raw: String): String? {
        val m = Regex("(?i)^(?:save|remember)\\s+macro\\s+([a-z0-9 ]{2,20}?)(?:\\s+as|\\s*:|\\s*=)\\s*(.+)$").find(raw.trim())
            ?: return null
        val name = m.groupValues[1].trim().lowercase()
        val steps = splitSteps(m.groupValues[2])
        if (name.isEmpty() || steps.isEmpty()) return null
        val macros = getMacros(context).toMutableMap()
        macros[name] = steps
        saveMacros(context, macros)
        return "Saved macro \"$name\" with ${steps.size} steps."
    }

    fun getMacros(context: Context): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        try {
            val raw = prefs(context).getString(KEY_MACROS, "").orEmpty()
            if (raw.isNotBlank()) {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val arr = obj.optJSONArray(k) ?: continue
                    val steps = ArrayList<String>()
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { steps.add(it) }
                    if (steps.isNotEmpty()) out[k] = steps
                }
            }
        } catch (ignored: Exception) {
        }
        if (out.isEmpty()) {
            // Built-in default 1-word macros.
            out["commute"] = listOf("switch to autopilot mode", "turn volume to 70%", "open Google Maps")
            out["focus"] = listOf("stealth mode", "turn volume to 20%")
            out["bedtime"] = listOf("silent mode", "turn volume to 10%")
        }
        return out
    }

    private fun saveMacros(context: Context, macros: Map<String, List<String>>) {
        val obj = JSONObject()
        for ((k, steps) in macros) {
            val arr = JSONArray()
            steps.forEach { arr.put(it) }
            obj.put(k, arr)
        }
        prefs(context).edit().putString(KEY_MACROS, obj.toString()).apply()
    }

    // "commute", "run commute", "commute macro", or "maple, commute".
    fun findMacro(context: Context, raw: String): Pair<String, List<String>>? {
        val macros = getMacros(context)
        val t = raw.lowercase().trim().trim('.', '!', '?', ',')
        val candidate = when {
            macros.containsKey(t) -> t
            t.startsWith("run ") && macros.containsKey(t.removePrefix("run ").trim()) -> t.removePrefix("run ").trim()
            t.startsWith("macro ") && macros.containsKey(t.removePrefix("macro ").trim()) -> t.removePrefix("macro ").trim()
            t.endsWith(" macro") && macros.containsKey(t.removeSuffix(" macro").trim()) -> t.removeSuffix(" macro").trim()
            else -> null
        } ?: return null
        return candidate to (macros[candidate] ?: return null)
    }
}
