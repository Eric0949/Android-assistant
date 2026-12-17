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
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/openai"
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

        private val conversationHistory = mutableListOf<JSONObject>()

        fun clearHistory() {
            conversationHistory.clear()
        }

        fun loadFromPrefs(context: Context): LlmClient {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val url = prefs.getString("base_url", DEFAULT_BASE_URL)?.trim().orEmpty()
                .ifEmpty { DEFAULT_BASE_URL }
            val key = prefs.getString("api_key", "")?.trim().orEmpty()
            val mdl = prefs.getString("model", DEFAULT_MODEL)?.trim().orEmpty()
                .ifEmpty { DEFAULT_MODEL }
            return LlmClient(url, key, mdl)
        }

        fun saveToPrefs(context: Context, baseUrl: String, apiKey: String, model: String) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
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
        if (apiKey.isBlank()) {
            return@withContext "Please add your API key in API Settings first."
        }

        val systemMsg = JSONObject()
            .put("role", "system")
            .put(
                "content",
                "You are a fast, helpful Siri-style Android voice assistant. " +
                    "Understand English, Tagalog, and Taglish naturally. " +
                    "Keep spoken replies short, natural, and conversational (1-2 sentences, no markdown or code symbols). " +
                    "Use tools to open apps (Maps: com.google.android.apps.maps, Messenger: com.facebook.orca, TikTok: com.zhiliaoapp.musically), " +
                    "navigate, set alarms, tap elements, type text, swipe, or update the user's wake word. " +
                    "Current screen state: $screenContext"
            )

        val userMsg = JSONObject()
            .put("role", "user")
            .put("content", userPrompt)

        conversationHistory.add(userMsg)
        while (conversationHistory.size > 10) {
            conversationHistory.removeAt(0)
        }

        val messages = JSONArray().apply {
            put(systemMsg)
            conversationHistory.forEach { put(it) }
        }

        val tools = buildToolsSchema()

        for (step in 0 until 8) {
            val response = postChatCompletionWithRetry(messages, tools)
                ?: return@withContext "Sorry, the AI server is busy right now. Please try again."

            if (response.has("error_message")) {
                return@withContext response.getString("error_message")
            }

            val choices = response.optJSONArray("choices")
            if (choices == null || choices.length() == 0) {
                return@withContext "I didn't get a response from the model."
            }

            val message = choices.getJSONObject(0).getJSONObject("message")
            messages.put(message)

            val toolCalls = message.optJSONArray("tool_calls")
            if (toolCalls != null && toolCalls.length() > 0) {
                for (i in 0 until toolCalls.length()) {
                    val call = toolCalls.getJSONObject(i)
                    val callId = call.getString("id")
                    val fn = call.getJSONObject("function")
                    val fnName = fn.getString("name")
                    val fnArgs = fn.optString("arguments", "{}")

                    val toolResult = onToolCall(fnName, fnArgs)
                    val toolMsg = JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", callId)
                        .put("content", toolResult)
                    messages.put(toolMsg)
                }
            } else {
                val reply = message.optString("content", "Done.").trim()
                val assistantHistoryMsg = JSONObject()
                    .put("role", "assistant")
                    .put("content", reply)
                conversationHistory.add(assistantHistoryMsg)
                return@withContext sanitizeForSpeech(reply)
            }
        }

        return@withContext "Completed the steps."
    }

    private suspend fun postChatCompletionWithRetry(
        messages: JSONArray,
        tools: JSONArray
    ): JSONObject? {
        val cleanBase = baseUrl.trimEnd('/')
        val endpoint = if (cleanBase.endsWith("/chat/completions")) cleanBase else "$cleanBase/chat/completions"

        val payload = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("tools", tools)
            .put("tool_choice", "auto")

        var lastError = "Network error"
        for (attempt in 0 until 3) {
            try {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer $apiKey")
                    connectTimeout = 20000
                    readTimeout = 30000
                    doOutput = true
                }

                conn.outputStream.use { os ->
                    os.write(payload.toString().toByteArray(Charsets.UTF_8))
                }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()

                if (code in 200..299) {
                    return JSONObject(body)
                } else if (code == 503 || code == 429) {
                    lastError = "Server is busy ($code). Retrying..."
                    delay(1500L * (attempt + 1))
                } else {
                    val cleanErr = extractCleanApiError(code, body)
                    return JSONObject().put("error_message", cleanErr)
                }
            } catch (e: Exception) {
                lastError = e.message ?: "Connection failed"
                delay(1000L * (attempt + 1))
            }
        }
        return JSONObject().put("error_message", "Could not reach AI service: $lastError")
    }

    private fun extractCleanApiError(code: Int, rawBody: String): String {
        if (rawBody.trimStart().startsWith("<")) {
            return "API error $code. Please check your Base URL in API Settings."
        }
        return try {
            val obj = JSONObject(rawBody)
            val msg = obj.optJSONObject("error")?.optString("message")
                ?: obj.optString("message")
            if (!msg.isNullOrBlank()) {
                "API error $code: ${msg.take(140)}"
            } else {
                "API error $code."
            }
        } catch (e: Exception) {
            "API error $code."
        }
    }

    private fun sanitizeForSpeech(text: String): String {
        return text
            .replace(Regex("```[\s\(\S\)]*?```"), "")
            .replace("*", "")
            .replace("#", "")
            .trim()
            .ifEmpty { "Done." }
    }

    private fun buildToolsSchema(): JSONArray {
        fun tool(name: String, desc: String, props: JSONObject, required: List<String>): JSONObject {
            val params = JSONObject()
                .put("type", "object")
                .put("properties", props)
            if (required.isNotEmpty()) {
                params.put("required", JSONArray(required))
            }
            val fn = JSONObject()
                .put("name", name)
                .put("description", desc)
                .put("parameters", params)
            return JSONObject()
                .put("type", "function")
                .put("function", fn)
        }

        fun strProp(desc: String) = JSONObject().put("type", "string").put("description", desc)
        fun intProp(desc: String) = JSONObject().put("type", "integer").put("description", desc)

        return JSONArray().apply {
            put(
                tool(
                    "navigate_google_maps",
                    "Start turn-by-turn navigation in Google Maps to a destination.",
                    JSONObject().put("destination", strProp("Destination address or place name")),
                    listOf("destination")
                )
            )
            put(
                tool(
                    "open_app",
                    "Open an Android app by package name (e.g. com.facebook.orca, com.zhiliaoapp.musically, com.google.android.apps.maps).",
                    JSONObject().put("package_name", strProp("Android package name")),
                    listOf("package_name")
                )
            )
            put(
                tool(
                    "set_alarm",
                    "Set an alarm on the device clock.",
                    JSONObject()
                        .put("hour", intProp("Hour in 24-hour format (0-23)"))
                        .put("minute", intProp("Minute (0-59)"))
                        .put("label", strProp("Alarm label")),
                    listOf("hour", "minute")
                )
            )
            put(
                tool(
                    "click_by_text",
                    "Tap a button or element on the active screen matching visible text.",
                    JSONObject().put("text", strProp("Visible label or text to tap")),
                    listOf("text")
                )
            )
            put(
                tool(
                    "type_text",
                    "Type text into the currently focused input box on screen.",
                    JSONObject().put("text", strProp("Text to type")),
                    listOf("text")
                )
            )
            put(
                tool(
                    "swipe_up",
                    "Scroll down / swipe up on the active screen (such as next TikTok video).",
                    JSONObject().put("direction", strProp("Direction to swipe, default up")),
                    listOf("direction")
                )
            )
            put(
                tool(
                    "wait_and_read_screen",
                    "Wait a few seconds for an app to finish loading and inspect the screen elements.",
                    JSONObject().put("seconds", intProp("Seconds to wait (1 to 5)")),
                    listOf("seconds")
                )
            )
            put(
                tool(
                    "set_wake_word",
                    "Change the assistant's voice activation wake word.",
                    JSONObject().put("wake_word", strProp("New activation wake word or phrase")),
                    listOf("wake_word")
                )
            )
        }
    }
}
