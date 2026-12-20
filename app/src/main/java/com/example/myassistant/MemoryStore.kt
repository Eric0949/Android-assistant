package com.example.myassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object MemoryStore {
    private const val PREFS = "maple_memory_prefs"
    private const val KEY_FACTS = "saved_facts_json"
    private const val KEY_ROUTINES = "saved_routines_json"
    private const val BACKUP_FILE = "maple_memory_backup.json"

    private fun backupFile(context: Context): File? {
        val dir = context.getExternalFilesDir(null) ?: return null
        if (!dir.exists()) dir.mkdirs()
        return File(dir, BACKUP_FILE)
    }

    private fun ensureRestored(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_FACTS) || prefs.contains(KEY_ROUTINES)) return
        val file = backupFile(context) ?: return
        if (!file.exists()) return
        try {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val factsArr = root.optJSONArray("facts") ?: JSONArray()
            val routinesObj = root.optJSONObject("routines") ?: JSONObject()
            prefs.edit()
                .putString(KEY_FACTS, factsArr.toString())
                .putString(KEY_ROUTINES, routinesObj.toString())
                .apply()
        } catch (ignored: Exception) {
        }
    }

    private fun persistAndMirror(
        context: Context,
        facts: List<String>,
        routines: Map<String, String>
    ) {
        val factsArr = JSONArray()
        facts.forEach { factsArr.put(it) }
        val routinesObj = JSONObject()
        routines.forEach { (k, v) -> routinesObj.put(k, v) }

        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_FACTS, factsArr.toString())
            .putString(KEY_ROUTINES, routinesObj.toString())
            .apply()

        try {
            val payload = JSONObject()
                .put("facts", factsArr)
                .put("routines", routinesObj)
                .toString()
            backupFile(context)?.writeText(payload, Charsets.UTF_8)
        } catch (ignored: Exception) {
        }
    }

    fun getFacts(context: Context): List<String> {
        ensureRestored(context)
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_FACTS, "[]")
            .orEmpty()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optString(i).trim()
                if (item.isNotEmpty()) list.add(item)
            }
            list
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    fun addFact(context: Context, fact: String) {
        val clean = fact.trim()
        if (clean.isEmpty()) return
        val current = getFacts(context).toMutableList()
        if (current.none { it.equals(clean, ignoreCase = true) }) {
            current.add(clean)
            persistAndMirror(context, current, getRoutines(context))
        }
    }

    fun removeFact(context: Context, fact: String) {
        val updated = getFacts(context).filterNot { it == fact }
        persistAndMirror(context, updated, getRoutines(context))
    }

    fun getRoutines(context: Context): Map<String, String> {
        ensureRestored(context)
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ROUTINES, "{}")
            .orEmpty()
        return try {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k).trim()
                if (k.isNotBlank() && v.isNotBlank()) {
                    map[k] = v
                }
            }
            map
        } catch (ignored: Exception) {
            emptyMap()
        }
    }

    fun saveRoutine(context: Context, triggerPhrase: String, steps: String) {
        val trig = triggerPhrase.trim()
        val body = steps.trim()
        if (trig.isEmpty() || body.isEmpty()) return
        val current = LinkedHashMap(getRoutines(context))
        current[trig] = body
        persistAndMirror(context, getFacts(context), current)
    }

    fun removeRoutine(context: Context, triggerPhrase: String) {
        val current = LinkedHashMap(getRoutines(context))
        current.remove(triggerPhrase)
        persistAndMirror(context, getFacts(context), current)
    }

    fun buildPromptMemoryBlock(context: Context): String {
        val facts = getFacts(context)
        val routines = getRoutines(context)
        if (facts.isEmpty() && routines.isEmpty()) return ""
        return buildString {
            if (facts.isNotEmpty()) {
                append("Saved user facts:\n")
                for (fact in facts) {
                    append("- ").append(fact).append('\n')
                }
            }
            if (routines.isNotEmpty()) {
                append("Saved custom routines:\n")
                for ((trigger, steps) in routines) {
                    append("- When user says \"").append(trigger).append("\": ").append(steps).append('\n')
                }
            }
        }.trim()
    }
}
