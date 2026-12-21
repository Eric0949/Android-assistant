package com.example.myassistant

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UiAgentConfig(
    val enabled: Boolean,
    val label: String,
    val baseUrl: String,
    val apiKey: String,
    val modelId: String,
    val systemPrompt: String
)

object UiAgentStore {
    private const val PREFS = "maple_ui_agent_prefs"
    private const val KEY_ENABLED = "ui_agent_enabled"
    private const val KEY_LABEL = "ui_agent_label"
    private const val KEY_BASE_URL = "ui_agent_base_url"
    private const val KEY_API_KEY = "ui_agent_api_key"
    private const val KEY_MODEL_ID = "ui_agent_model_id"
    private const val KEY_SYSTEM_PROMPT = "ui_agent_system_prompt"

    private val GEMINI_HOST = "generativelanguage" + ".googleapis.com"
    const val DEFAULT_LABEL = "Gemini Decision 1"
    const val DEFAULT_MODEL_ID = "gemini-decision-1"
    const val DEFAULT_SYSTEM_PROMPT =
        "You are Maple's UI decision agent. Compare trade-offs clearly, state assumptions, and end with one concrete recommendation."

    fun load(context: Context): UiAgentConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return UiAgentConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            label = prefs.getString(KEY_LABEL, DEFAULT_LABEL).orEmpty().ifBlank { DEFAULT_LABEL },
            baseUrl = prefs.getString(KEY_BASE_URL, "").orEmpty().trim(),
            apiKey = prefs.getString(KEY_API_KEY, "").orEmpty().trim(),
            modelId = prefs.getString(KEY_MODEL_ID, DEFAULT_MODEL_ID).orEmpty().ifBlank { DEFAULT_MODEL_ID },
            systemPrompt = prefs.getString(KEY_SYSTEM_PROMPT, DEFAULT_SYSTEM_PROMPT)
                .orEmpty()
                .ifBlank { DEFAULT_SYSTEM_PROMPT }
        )
    }

    fun save(context: Context, config: UiAgentConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_LABEL, config.label.trim().ifBlank { DEFAULT_LABEL })
            .putString(KEY_BASE_URL, config.baseUrl.trim().trimEnd('/'))
            .putString(KEY_API_KEY, config.apiKey.trim())
            .putString(
                KEY_MODEL_ID,
                config.modelId.trim().removePrefix("models/").ifBlank { DEFAULT_MODEL_ID }
            )
            .putString(
                KEY_SYSTEM_PROMPT,
                config.systemPrompt.trim().ifBlank { DEFAULT_SYSTEM_PROMPT }
            )
            .apply()
    }

    suspend fun runUiAgent(
        context: Context,
        userText: String,
        screenContext: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cfg = load(context)
        val memoryBlock = MemoryStore.buildPromptMemoryBlock(context)
        val fullSystem = buildString {
            append(cfg.systemPrompt)
            if (memoryBlock.isNotBlank()) {
                append("\n\n").append(memoryBlock)
            }
            if (screenContext.isNotBlank()) {
                append("\n\nContext: ").append(screenContext)
            }
        }

        val useOpenAiEndpoint =
            cfg.baseUrl.isNotBlank() && !cfg.baseUrl.contains("googleapis", ignoreCase = true)

        if (useOpenAiEndpoint) {
            val key = cfg.apiKey.ifBlank { LlmClient.resolveGeminiKey(context) }
            if (key.isBlank()) {
                return@withContext false to "UI Agent (${cfg.label}) has no API key set."
            }
            val endpoint = "${cfg.baseUrl.removeSuffix("/chat/completions")}/chat/completions"
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", fullSystem))
                .put(JSONObject().put("role", "user").put("content", userText))
            val body = JSONObject()
                .put("model", cfg.modelId)
                .put("messages", messages)
                .toString()
            val (code, raw) = postJson(endpoint, body, "Bearer $key")
            if (code in 200..299) {
                val reply = try {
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
                if (reply.isNotBlank()) return@withContext true to reply
            }
            return@withContext false to "UI Agent HTTP $code (${cfg.modelId}): ${extractError(raw)}"
        }

        val geminiKey = cfg.apiKey.ifBlank { LlmClient.resolveGeminiKey(context) }
        if (geminiKey.isBlank()) {
            return@withContext false to "No Gemini API key configured for ${cfg.label}."
        }
        val cleanModel = cfg.modelId.trim().removePrefix("models/")
        val body = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", fullSystem)))
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", userText)))
                )
            )
            .toString()
        val endpoint = "https://$GEMINI_HOST/v1beta/models/$cleanModel:generateContent?key=$geminiKey"
        val (code, raw) = postJson(endpoint, body, null)
        if (code in 200..299) {
            val parts = try {
                JSONObject(raw)
                    .optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
            } catch (ignored: Exception) {
                null
            }
            val text = buildString {
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        append(parts.optJSONObject(i)?.optString("text").orEmpty())
                    }
                }
            }.trim()
            if (text.isNotBlank()) return@withContext true to text
        }
        false to "UI Agent HTTP $code ($cleanModel): ${extractError(raw)}"
    }

    private fun postJson(url: String, payload: String, authHeader: String?): Pair<Int, String> {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                if (!authHeader.isNullOrBlank()) {
                    setRequestProperty("Authorization", authHeader)
                }
                connectTimeout = 10000
                readTimeout = 30000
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

    private fun extractError(raw: String): String {
        return try {
            JSONObject(raw)
                .optJSONObject("error")
                ?.optString("message")
                .orEmpty()
                .ifBlank { raw.take(160) }
        } catch (ignored: Exception) {
            raw.take(160)
        }
    }
}
