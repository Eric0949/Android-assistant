package com.example.myassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class AiEndpoint(val label: String, val baseUrl: String, val apiKey: String, val model: String)

object ApiPoolManager {
    private const val PREFS = "api_pool_prefs"

    fun getAllEndpoints(context: Context): List<AiEndpoint> {
        val list = mutableListOf<AiEndpoint>()
        val p = context.getSharedPreferences("llm_prefs", Context.MODE_PRIVATE)
        val primaryUrl = p.getString("base_url", LlmClient.DEFAULT_BASE_URL)?.trim().orEmpty()
        val primaryKey = p.getString("api_key", "")?.trim().orEmpty()
        val primaryModel = p.getString("model", LlmClient.DEFAULT_MODEL)?.trim().orEmpty()
        if (primaryUrl.isNotBlank() && primaryKey.isNotBlank()) {
            list.add(AiEndpoint("Primary ($primaryModel)", primaryUrl, primaryKey, primaryModel))
        }

        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("backups_json", "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val u = o.optString("url").trim()
                val k = o.optString("key").trim()
                val m = o.optString("model").trim()
                if (u.isNotBlank() && k.isNotBlank() && m.isNotBlank()) {
                    list.add(AiEndpoint("Backup ${i + 1} ($m)", u, k, m))
                }
            }
        } catch (_: Exception) {}
        return list.distinctBy { "${it.baseUrl}|${it.apiKey}|${it.model}" }
    }

    fun addBackup(context: Context, baseUrl: String, apiKey: String, model: String) {
        val u = baseUrl.trim().trimEnd('/')
        val k = apiKey.trim()
        val m = model.trim()
        if (u.isEmpty() || k.isEmpty() || m.isEmpty()) return

        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("backups_json", "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        arr.put(JSONObject().put("url", u).put("key", k).put("model", m))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("backups_json", arr.toString()).apply()
    }

    fun removeBackupAt(context: Context, index: Int) {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("backups_json", "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            val updated = JSONArray()
            for (i in 0 until arr.length()) {
                if (i != index) updated.put(arr.getJSONObject(i))
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("backups_json", updated.toString()).apply()
        } catch (_: Exception) {}
    }
}
