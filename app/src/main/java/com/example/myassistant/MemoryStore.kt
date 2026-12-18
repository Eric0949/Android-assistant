package com.example.myassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object MemoryStore {
    private const val PREFS = "assistant_memory_prefs"

    fun getFacts(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("facts_json", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }
        } catch (_: Exception) { emptyList() }
    }

    fun addFact(context: Context, fact: String) {
        val clean = fact.trim()
        if (clean.isEmpty()) return
        val list = getFacts(context).toMutableList()
        if (!list.any { it.equals(clean, ignoreCase = true) }) {
            list.add(clean)
            while (list.size > 40) list.removeAt(0)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("facts_json", JSONArray(list).toString()).apply()
        }
    }

    fun removeFact(context: Context, fact: String) {
        val list = getFacts(context).filterNot { it == fact }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("facts_json", JSONArray(list).toString()).apply()
    }

    fun getRoutines(context: Context): Map<String, String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("routines_json", "{}") ?: "{}"
        return try {
            val obj = JSONObject(raw)
            linkedMapOf<String, String>().apply { obj.keys().forEach { put(it, obj.getString(it)) } }
        } catch (_: Exception) { emptyMap() }
    }

    fun saveRoutine(context: Context, trigger: String, steps: String) {
        val k = trigger.trim().lowercase()
        val v = steps.trim()
        if (k.isEmpty() || v.isEmpty()) return
        val map = getRoutines(context).toMutableMap()
        map[k] = v
        val obj = JSONObject().apply { map.forEach { (key, value) -> put(key, value) } }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("routines_json", obj.toString()).apply()
    }

    fun removeRoutine(context: Context, trigger: String) {
        val map = getRoutines(context).toMutableMap().apply { remove(trigger) }
        val obj = JSONObject().apply { map.forEach { (key, value) -> put(key, value) } }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("routines_json", obj.toString()).apply()
    }

    fun buildPromptMemoryBlock(context: Context): String {
        val facts = getFacts(context)
        val routines = getRoutines(context)
        val sb = StringBuilder()
        if (facts.isNotEmpty()) sb.append("Learned user profile & habits: ").append(facts.joinToString("; ")).append(". ")
        if (routines.isNotEmpty()) sb.append("Learned routines: ").append(routines.entries.joinToString("; ") { "\"${it.key}\" => ${it.value}" }).append(". ")
        return sb.toString()
    }
}
