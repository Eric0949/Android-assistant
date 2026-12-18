package com.example.myassistant

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class LlmClient(private val baseUrl: String, private val apiKey: String, private val model: String) {
    companion object {
        private const val PREFS_NAME = "llm_prefs"
        val DEFAULT_BASE_URL = "https://" + "https://googleapis.com"
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        private val history = mutableListOf<JSONObject>()

        fun clearHistory() = history.clear()

        fun isOnline(context: Context): Boolean {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } catch (_: Exception) {
                true
            }
        }

        fun loadFromPrefs(context: Context): LlmClient {
            val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            var u = p.getString("base_url", DEFAULT_BASE_URL)?.trim().orEmpty().ifEmpty { DEFAULT_BASE_URL }
            var k = p.getString("api_key", "")?.trim().orEmpty()
            var m = p.getString("model", DEFAULT_MODEL)?.trim().orEmpty().ifEmpty { DEFAULT_MODEL }

            if (u.contains("127.0.0.1") || u.contains("localhost") || u == "https://googleapis.com") {
                u = DEFAULT_BASE_URL
                m = DEFAULT_MODEL
                if (k == "ollama") k = ""
            }
            return LlmClient(u, k, m)
        }

        fun saveToPrefs(context: Context, baseUrl: String, apiKey: String, model: String) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString("base_url", baseUrl.trim().trimEnd('/'))
                .putString("api_key", apiKey.trim())
                .putString("model", model.trim().ifEmpty { DEFAULT_MODEL })
                .apply()
        }
    }

    suspend fun chatWithTools(
        context: Context,
        userPrompt: String,
        screenContext: String,
        onToolCall: suspend (name: String, argsJson: String) -> String
    ): String = withContext(Dispatchers.IO) {
        if (!isOnline(context)) {
            return@withContext "You are offline."
        }

        val localResult = LocalCommandEngine.tryExecuteLocally(context, userPrompt)
        if (localResult != null) return@withContext localResult

        if (apiKey.isBlank()) {
            return@withContext "Please add your API key in API Settings first."
        }

        val agent = AgentRouter.selectAgentForQuery(userPrompt)
        val memBlock = MemoryStore.buildPromptMemoryBlock(context)
        val sysPrompt = "${agent.focusPrompt} Understand English, Tagalog, and Taglish. " +
            "Reply in 1-2 short spoken sentences (no markdown). $memBlock Context: $screenContext"

        history.add(JSONObject().put("role", "user").put("content", userPrompt))
        while (history.size > 4) history.removeAt(0)

        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", sysPrompt))
            history.forEach { put(it) }
        }

        val needsTools = agent != AgentRole.GENERAL
        val tools = if (needsTools) buildToolsSchema(agent.allowedTools) else null

        for (step in 0 until 5) {
            val res = postToModel(messages, tools)
                ?: return@withContext "Could not reach AI server."
            if (res.has("err")) return@withContext res.getString("err")

            val choices = res.optJSONArray("choices") ?: return@withContext "No response."
            if (choices.length() == 0) return@withContext "No response."

            val msg = choices.getJSONObject(0).getJSONObject("message")
            messages.put(msg)

            val calls = msg.optJSONArray("tool_calls")
            if (calls != null && calls.length() > 0) {
                for (i in 0 until calls.length()) {
                    val c = calls.getJSONObject(i)
                    val fn = c.getJSONObject("function")
                    val fnName = fn.getString("name")
                    val out = onToolCall(fnName, fn.optString("arguments", "{}"))
                    messages.put(
                        JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", c.getString("id"))
                            .put("name", fnName)
                            .put("content", out)
                    )
                }
            } else {
                val reply = msg.optString("content", "Done.").trim()
                history.add(JSONObject().put("role", "assistant").put("content", reply))
                return@withContext reply.replace("*", "").replace("#", "").trim().ifEmpty { "Done." }
            }
        }
        "Done."
    }

    private fun postToModel(messages: JSONArray, tools: JSONArray?): JSONObject? {
        val clean = baseUrl.trimEnd('/')
        val url = if (clean.endsWith("/chat/completions")) clean else "$clean/chat/completions"
        val bodyJson = JSONObject()
            .put("model", model)
            .put("messages", messages)
        if (tools != null && tools.length() > 0) {
            bodyJson.put("tools", tools).put("tool_choice", "auto")
        }

        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $apiKey")
                connectTimeout = 8000
                readTimeout = 20000
                doOutput = true
            }
            conn.outputStream.use { it.write(bodyJson.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 200..299) {
                JSONObject(text)
            } else {
                val detail = try {
                    JSONObject(text).optJSONObject("error")?.optString("message").orEmpty().take(80)
                } catch (_: Exception) { "" }
                JSONObject().put("err", "API error $code. $detail".trim())
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildToolsSchema(allowedTools: Set<String>): JSONArray {
        fun t(n: String, d: String, p: JSONObject, r: List<String>) = JSONObject().put("type", "function")
            .put("function", JSONObject().put("name", n).put("description", d)
                .put("parameters", JSONObject().put("type", "object").put("properties", p).put("required", JSONArray(r))))
        fun s(d: String) = JSONObject().put("type", "string").put("description", d)
        fun i(d: String) = JSONObject().put("type", "integer").put("description", d)

        val allTools = JSONArray().apply {
            put(t("navigate_google_maps", "Navigate in Google Maps", JSONObject().put("destination", s("Place")), listOf("destination")))
            put(t("open_app", "Open installed app", JSONObject().put("package_name", s("App name")), listOf("package_name")))
            put(t("search_in_app", "Search in Netflix, YouTube, Facebook, TikTok, Lazada, Shopee", JSONObject().put("app", s("App")).put("query", s("Query")), listOf("app", "query")))
            put(t("close_app", "Close active or named app", JSONObject().put("app_name", s("App or empty")), listOf("app_name")))
            put(t("media_control", "Media: play, pause, toggle, next, previous, volume_up, volume_down, mute", JSONObject().put("action", s("Action")), listOf("action")))
            put(t("set_alarm", "Set alarm", JSONObject().put("hour", i("0-23")).put("minute", i("0-59")).put("label", s("Label")), listOf("hour", "minute")))
            put(t("click_by_text", "Tap text on screen", JSONObject().put("text", s("Text")), listOf("text")))
            put(t("tap_xy", "Tap (x, y)", JSONObject().put("x", i("X")).put("y", i("Y")), listOf("x", "y")))
            put(t("drag_map_pin", "Pan map pin", JSONObject().put("dx", i("dx")).put("dy", i("dy")), listOf("dx", "dy")))
            put(t("type_text", "Type text", JSONObject().put("text", s("Text")), listOf("text")))
            put(t("submit_search", "Press Enter/Search", JSONObject().put("confirm", s("true")), listOf("confirm")))
            put(t("go_back", "Press Back", JSONObject().put("confirm", s("true")), listOf("confirm")))
            put(t("swipe_up", "Swipe up", JSONObject().put("direction", s("up")), listOf("direction")))
            put(t("wait_and_read_screen", "Wait & read screen", JSONObject().put("seconds", i("1-5")), listOf("seconds")))
            put(t("set_wake_word", "Set wake word", JSONObject().put("wake_word", s("Word")), listOf("wake_word")))
            put(t("remember_fact", "Save user fact/habit", JSONObject().put("fact", s("Fact")), listOf("fact")))
            put(t("save_custom_routine", "Save routine", JSONObject().put("trigger_phrase", s("Trigger")).put("steps", s("Steps")), listOf("trigger_phrase", "steps")))
        }

        if (allowedTools.isEmpty()) return allTools
        val filtered = JSONArray()
        for (idx in 0 until allTools.length()) {
            val item = allTools.getJSONObject(idx)
            if (allowedTools.contains(item.getJSONObject("function").getString("name"))) filtered.put(item)
        }
        return filtered
    }
}
