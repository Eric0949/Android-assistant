package com.example.myassistant

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class LlmClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String
) {
    companion object {
        private const val PREFS_NAME = "llm_prefs"
        val DEFAULT_BASE_URL = "https://" + "https://googleapis.com"
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        private val history = mutableListOf<JSONObject>()

        fun clearHistory() = history.clear()

        fun loadFromPrefs(context: Context): LlmClient {
            val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val u = p.getString("base_url", DEFAULT_BASE_URL)?.trim().orEmpty().ifEmpty { DEFAULT_BASE_URL }
            val k = p.getString("api_key", "")?.trim().orEmpty()
            val m = p.getString("model", DEFAULT_MODEL)?.trim().orEmpty().ifEmpty { DEFAULT_MODEL }
            return LlmClient(u, k, m)
        }

        fun saveToPrefs(context: Context, baseUrl: String, apiKey: String, model: String) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString("base_url", baseUrl.trim().trimEnd('/'))
                .putString("api_key", apiKey.trim())
                .putString("model", model.trim())
                .apply()
        }
    }

    suspend fun chatWithTools(
        userPrompt: String,
        screenContext: String,
        onToolCall: suspend (name: String, argsJson: String) -> String
    ): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext "Please add your API key in API Settings first."

        val sysPrompt = "You are a Siri-style Android voice assistant. Understand English, Tagalog, and Taglish. " +
            "Keep spoken replies short (1-2 sentences, no markdown). Use tools to open/close any installed app, " +
            "search Netflix, YouTube, Facebook, TikTok, Lazada, or Shopee, control media playback, navigate or pan Maps pins, " +
            "tap text or coordinates, type fluidly, submit search, go back, or update the wake word. State: $screenContext"

        history.add(JSONObject().put("role", "user").put("content", userPrompt))
        while (history.size > 10) history.removeAt(0)

        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", sysPrompt))
            history.forEach { put(it) }
        }
        val tools = buildToolsSchema()

        for (step in 0 until 12) {
            val res = postWithRetry(messages, tools) ?: return@withContext "AI server is busy right now."
            if (res.has("err")) return@withContext res.getString("err")

            val choices = res.optJSONArray("choices") ?: return@withContext "No response from model."
            if (choices.length() == 0) return@withContext "No response from model."

            val msg = choices.getJSONObject(0).getJSONObject("message")
            messages.put(msg)

            val calls = msg.optJSONArray("tool_calls")
            if (calls != null && calls.length() > 0) {
                for (i in 0 until calls.length()) {
                    val c = calls.getJSONObject(i)
                    val fn = c.getJSONObject("function")
                    val out = onToolCall(fn.getString("name"), fn.optString("arguments", "{}"))
                    messages.put(JSONObject().put("role", "tool").put("tool_call_id", c.getString("id")).put("content", out))
                }
            } else {
                val reply = msg.optString("content", "Done.").trim()
                history.add(JSONObject().put("role", "assistant").put("content", reply))
                return@withContext reply.replace("*", "").replace("#", "").trim().ifEmpty { "Done." }
            }
        }
        "Completed the steps."
    }

    private suspend fun postWithRetry(messages: JSONArray, tools: JSONArray): JSONObject? {
        val clean = baseUrl.trimEnd('/')
        val url = if (clean.endsWith("/chat/completions")) clean else "$clean/chat/completions"
        val bodyJson = JSONObject().put("model", model).put("messages", messages).put("tools", tools).put("tool_choice", "auto")

        var lastErr = "Network error"
        for (attempt in 0 until 3) {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer $apiKey")
                    connectTimeout = 20000
                    readTimeout = 30000
                    doOutput = true
                }
                conn.outputStream.use { it.write(bodyJson.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code in 200..299) return JSONObject(text)
                if (code == 503 || code == 429) {
                    lastErr = "Busy ($code)"
                    delay(1500L * (attempt + 1))
                } else {
                    return JSONObject().put("err", "API error $code. Check Base URL or API key.")
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "Connection failed"
                delay(1000L * (attempt + 1))
            }
        }
        return JSONObject().put("err", "Could not reach AI service: $lastErr")
    }

    private fun buildToolsSchema(): JSONArray {
        fun t(n: String, d: String, p: JSONObject, r: List<String>) = JSONObject()
            .put("type", "function")
            .put("function", JSONObject().put("name", n).put("description", d)
                .put("parameters", JSONObject().put("type", "object").put("properties", p).put("required", JSONArray(r))))
        fun s(d: String) = JSONObject().put("type", "string").put("description", d)
        fun i(d: String) = JSONObject().put("type", "integer").put("description", d)

        return JSONArray().apply {
            put(t("navigate_google_maps", "Navigate in Google Maps", JSONObject().put("destination", s("Place")), listOf("destination")))
            put(t("open_app", "Open any installed app by name or package", JSONObject().put("package_name", s("App name")), listOf("package_name")))
            put(t("search_in_app", "Search movie/video/item inside Netflix, YouTube, Facebook, TikTok, Lazada, Shopee", JSONObject().put("app", s("App name")).put("query", s("Search query")), listOf("app", "query")))
            put(t("close_app", "Close active or named app", JSONObject().put("app_name", s("App name or empty")), listOf("app_name")))
            put(t("media_control", "Control playback/volume: play, pause, toggle, next, previous, volume_up, volume_down, mute", JSONObject().put("action", s("Action")), listOf("action")))
            put(t("set_alarm", "Set alarm", JSONObject().put("hour", i("0-23")).put("minute", i("0-59")).put("label", s("Label")), listOf("hour", "minute")))
            put(t("click_by_text", "Tap button by visible text", JSONObject().put("text", s("Text")), listOf("text")))
            put(t("tap_xy", "Tap screen coordinates (x, y)", JSONObject().put("x", i("X")).put("y", i("Y")), listOf("x", "y")))
            put(t("drag_map_pin", "Pan map to move center pin", JSONObject().put("dx", i("dx")).put("dy", i("dy")), listOf("dx", "dy")))
            put(t("type_text", "Type character-by-character into focused box", JSONObject().put("text", s("Text")), listOf("text")))
            put(t("submit_search", "Press keyboard Enter/Search", JSONObject().put("confirm", s("true")), listOf("confirm")))
            put(t("go_back", "Press Android Back button", JSONObject().put("confirm", s("true")), listOf("confirm")))
            put(t("swipe_up", "Swipe up on screen", JSONObject().put("direction", s("up")), listOf("direction")))
            put(t("wait_and_read_screen", "Wait and read screen elements", JSONObject().put("seconds", i("1-5")), listOf("seconds")))
            put(t("set_wake_word", "Change voice wake word", JSONObject().put("wake_word", s("Wake word")), listOf("wake_word")))
        }
    }
}
