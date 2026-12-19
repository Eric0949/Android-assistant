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

class LlmClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String
) {
    companion object {
        const val DEFAULT_BASE_URL = "https://googleapis.com"
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        private val chatHistory = mutableListOf<Pair<String, String>>()
        @Volatile
        private var cachedWorkingModel: String? = null

        // History & connectivity

        fun clearHistory() {
            chatHistory.clear()
        }

        fun isOnline(context: Context): Boolean {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } catch (ignored: Exception) {
                true
            }
        }

        // Preferences & model discovery

        fun loadFromPrefs(context: Context): LlmClient {
            val prefs = context.getSharedPreferences("llm_prefs", Context.MODE_PRIVATE)
            val url = prefs.getString("base_url", DEFAULT_BASE_URL).orEmpty().ifBlank { DEFAULT_BASE_URL }
            val key = prefs.getString("api_key", "").orEmpty().trim()
            val mod = prefs.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }
            return LlmClient(url, key, mod)
        }

        fun saveToPrefs(context: Context, baseUrl: String, apiKey: String, model: String) {
            cachedWorkingModel = null
            context.getSharedPreferences("llm_prefs", Context.MODE_PRIVATE).edit()
                .putString("base_url", baseUrl.trim().trimEnd('/'))
                .putString("api_key", apiKey.trim())
                .putString("model", model.trim().removePrefix("models/"))
                .apply()
        }

        fun findWorkingGenerateContentModel(apiKey: String): String? {
            cachedWorkingModel?.let { return it }
            return try {
                val host = "generativelanguage" + ".googleapis.com"
                val conn = (URL("https://$host/v1beta/models?key=$apiKey").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 12000
                }
                if (conn.responseCode !in 200..299) return null
                val raw = conn.inputStream.bufferedReader().use { it.readText() }
                val arr = JSONObject(raw).optJSONArray("models") ?: return null
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name").removePrefix("models/")
                    val lower = name.lowercase()
                    if (!lower.startsWith("gemini-")) continue
                    if (
                        lower.contains("native-audio") ||
                        lower.contains("tts") ||
                        lower.contains("embedding") ||
                        lower.contains("image")
                    ) continue
                    val methods = obj.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                    if (methods.contains("generateContent")) {
                        cachedWorkingModel = name
                        return name
                    }
                }
                null
            } catch (ignored: Exception) {
                null
            }
        }
    }

    // Chat orchestration

    suspend fun chatWithTools(
        context: Context,
        userText: String,
        screenContext: String,
        onToolCall: suspend (String, String) -> String
    ): String = withContext(Dispatchers.IO) {
        val pool = ApiPoolManager.getAllEndpoints(context)
            .map { Triple(it.baseUrl, it.apiKey, it.model) }
            .ifEmpty { listOf(Triple(baseUrl, apiKey, model)) }
        var lastError = "No API key configured. Open Settings > API Pool."

        for ((epUrl, epKey, epModel) in pool) {
            val key = epKey.trim()
            if (key.isBlank()) continue
            val cleanModel = epModel.trim().removePrefix("models/").ifBlank { DEFAULT_MODEL }
            val result = if (epUrl.contains("googleapis", ignoreCase = true) || epUrl.isBlank()) {
                callGeminiNative(key, cleanModel, userText, screenContext)
            } else {
                callOpenAiCompatible(epUrl, key, cleanModel, userText, screenContext)
            }
            if (result.first) {
                chatHistory.add("user" to userText)
                chatHistory.add("model" to result.second)
                while (chatHistory.size > 12) chatHistory.removeAt(0)
                return@withContext result.second
            }
            lastError = result.second
        }
        lastError
    }

    // Provider calls

    private fun callGeminiNative(
        key: String,
        cleanModel: String,
        userText: String,
        screenContext: String
    ): Pair<Boolean, String> {
        val host = "generativelanguage" + ".googleapis.com"
        val queue = mutableListOf<String>()
        cachedWorkingModel?.let { queue.add(it) }
        queue.add(cleanModel)
        queue.add("gemini-2.5-flash")
        queue.add("gemini-2.5-flash-lite")
        queue.add("gemini-2.0-flash")

        val tried = mutableSetOf<String>()
        var discoveredAdded = false
        var lastErr = "API error 404"

        while (queue.isNotEmpty()) {
            val candidateModel = queue.removeAt(0).trim().removePrefix("models/")
            if (candidateModel.isEmpty() || !tried.add(candidateModel)) continue

            val endpoint = "https://$host/v1beta/models/$candidateModel:generateContent?key=$key"
            val contents = JSONArray()
            val sysText = "You are Maple, a concise Android assistant in the Philippines. " +
                "Answer clearly in English, Tagalog, or Taglish. " +
                "Screen snapshot: $screenContext"

            for ((role, msg) in chatHistory.takeLast(6)) {
                contents.put(
                    JSONObject()
                        .put("role", if (role == "user") "user" else "model")
                        .put("parts", JSONArray().put(JSONObject().put("text", msg)))
                )
            }
            contents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", userText)))
            )

            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
                .put("contents", contents)
                .put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))

            val (code, raw) = postJson(endpoint, body.toString(), null)
            if (code in 200..299) {
                cachedWorkingModel = candidateModel
                val reply = extractGeminiTextAndSources(raw)
                if (reply.isNotBlank()) return true to reply
            }
            val msg = parseApiErrorMessage(raw)
            lastErr = "API error $code ($candidateModel)${if (msg.isNotBlank()) ": $msg" else ""}"
            if (code == 404 && !discoveredAdded) {
                discoveredAdded = true
                findWorkingGenerateContentModel(key)?.let { found ->
                    if (!tried.contains(found)) queue.add(0, found)
                }
            } else if (code != 404) {
                return false to lastErr
            }
        }
        return false to lastErr
    }

    private fun callOpenAiCompatible(
        rawBaseUrl: String,
        key: String,
        cleanModel: String,
        userText: String,
        screenContext: String
    ): Pair<Boolean, String> {
        val trimmed = rawBaseUrl.trim().trimEnd('/').removeSuffix("/chat/completions")
        val endpoint = "$trimmed/chat/completions"
        val msgs = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "You are Maple. Screen: $screenContext"))
            .put(JSONObject().put("role", "user").put("content", userText))
        val body = JSONObject()
            .put("model", cleanModel)
            .put("messages", msgs)
        val (code, raw) = postJson(endpoint, body.toString(), "Bearer $key")
        if (code in 200..299) {
            val text = try {
                JSONObject(raw)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                    .trim()
            } catch (ignored: Exception) {
                ""
            }
            if (text.isNotBlank()) return true to text
        }
        val msg = parseApiErrorMessage(raw)
        return false to "API error $code ($endpoint)${if (msg.isNotBlank()) ": $msg" else ""}"
    }

    // HTTP & response parsing

    private fun postJson(url: String, payload: String, authHeader: String?): Pair<Int, String> {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                if (!authHeader.isNullOrBlank()) {
                    setRequestProperty("Authorization", authHeader)
                }
                connectTimeout = 10000
                readTimeout = 25000
                doOutput = true
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to raw
        } catch (e: Exception) {
            0 to (e.message ?: "network error")
        }
    }

    private fun extractGeminiTextAndSources(raw: String): String {
        return try {
            val candidate = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0) ?: return ""
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
            val text = buildString {
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        append(parts.optJSONObject(i)?.optString("text").orEmpty())
                    }
                }
            }.trim()
            val chunks = candidate.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
            val urls = mutableListOf<String>()
            if (chunks != null) {
                for (i in 0 until chunks.length()) {
                    val uri = chunks.optJSONObject(i)?.optJSONObject("web")?.optString("uri").orEmpty()
                    if (uri.isNotBlank() && !urls.contains(uri) && urls.size < 4) urls.add(uri)
                }
            }
            if (urls.isEmpty()) text else "$text\nSources: ${urls.joinToString(" ")}"
        } catch (ignored: Exception) {
            ""
        }
    }

    private fun parseApiErrorMessage(raw: String): String {
        return try {
            val root = JSONObject(raw)
            root.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: root.optJSONArray("error")?.optJSONObject(0)?.optJSONObject("error")?.optString("message").orEmpty()
        } catch (ignored: Exception) {
            raw.take(140)
        }
    }
}
