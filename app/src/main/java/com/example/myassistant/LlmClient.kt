name: Build Android Debug APK

on:
  push:
    branches: [ main, master ]
  pull_request:
    branches: [ main, master ]
  workflow_dispatch:

jobs:
  build:
    runs-on: ubuntu-latest

    steps:
      - name: Checkout repository
        uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          java-version: '17'
          distribution: 'temurin'

      - name: Setup Gradle
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.9'

      - name: Ensure clean LlmClient.kt
        run: |
          cat << 'EOF' > app/src/main/java/com/example/myassistant/LlmClient.kt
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
                  const val DEFAULT_BASE_URL = "https://googleapis.com"
                  const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
                  private val conversationHistory = mutableListOf<JSONObject>()

                  fun clearHistory() { conversationHistory.clear() }

                  fun loadFromPrefs(context: Context): LlmClient {
                      val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                      val url = prefs.getString("base_url", DEFAULT_BASE_URL)?.trim().orEmpty().ifEmpty { DEFAULT_BASE_URL }
                      val key = prefs.getString("api_key", "")?.trim().orEmpty()
                      val mdl = prefs.getString("model", DEFAULT_MODEL)?.trim().orEmpty().ifEmpty { DEFAULT_MODEL }
                      return LlmClient(url, key, mdl)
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

                  val systemMsg = JSONObject().put("role", "system").put(
                      "content",
                      "You are a fast, helpful Siri-style Android voice assistant. " +
                          "Understand English, Tagalog, and Taglish naturally. " +
                          "Keep spoken replies short (1-2 sentences, no markdown). " +
                          "Use tools to open apps (Maps: com.google.android.apps.maps, Messenger: com.facebook.orca, TikTok: com.zhiliaoapp.musically), " +
                          "navigate, set alarms, tap elements, type text, swipe, or update the wake word. " +
                          "Current screen: $screenContext"
                  )

                  conversationHistory.add(JSONObject().put("role", "user").put("content", userPrompt))
                  while (conversationHistory.size > 10) conversationHistory.removeAt(0)

                  val messages = JSONArray().apply {
                      put(systemMsg)
                      conversationHistory.forEach { put(it) }
                  }
                  val tools = buildToolsSchema()

                  for (step in 0 until 8) {
                      val response = postChatCompletionWithRetry(messages, tools)
                          ?: return@withContext "Sorry, the AI server is busy right now."
                      if (response.has("error_message")) return@withContext response.getString("error_message")

                      val choices = response.optJSONArray("choices")
                      if (choices == null || choices.length() == 0) return@withContext "No response from model."

                      val message = choices.getJSONObject(0).getJSONObject("message")
                      messages.put(message)

                      val toolCalls = message.optJSONArray("tool_calls")
                      if (toolCalls != null && toolCalls.length() > 0) {
                          for (i in 0 until toolCalls.length()) {
                              val call = toolCalls.getJSONObject(i)
                              val result = onToolCall(
                                  call.getJSONObject("function").getString("name"),
                                  call.getJSONObject("function").optString("arguments", "{}")
                              )
                              messages.put(
                                  JSONObject().put("role", "tool")
                                      .put("tool_call_id", call.getString("id"))
                                      .put("content", result)
                              )
                          }
                      } else {
                          val reply = message.optString("content", "Done.").trim()
                          conversationHistory.add(JSONObject().put("role", "assistant").put("content", reply))
                          return@withContext reply.replace("*", "").replace("#", "").trim().ifEmpty { "Done." }
                      }
                  }
                  "Completed the steps."
              }

              private suspend fun postChatCompletionWithRetry(messages: JSONArray, tools: JSONArray): JSONObject? {
                  val cleanBase = baseUrl.trimEnd('/')
                  val endpoint = if (cleanBase.endsWith("/chat/completions")) cleanBase else "$cleanBase/chat/completions"
                  val payload = JSONObject().put("model", model).put("messages", messages).put("tools", tools).put("tool_choice", "auto")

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
                          conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                          val code = conn.responseCode
                          val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                          if (code in 200..299) return JSONObject(body)
                          if (code == 503 || code == 429) {
                              lastError = "Busy ($code)"
                              delay(1500L * (attempt + 1))
                          } else {
                              return JSONObject().put("error_message", "API error $code. Check Base URL or API key.")
                          }
                      } catch (e: Exception) {
                          lastError = e.message ?: "Connection failed"
                          delay(1000L * (attempt + 1))
                      }
                  }
                  return JSONObject().put("error_message", "Could not reach AI service: $lastError")
              }

              private fun buildToolsSchema(): JSONArray {
                  fun tool(name: String, desc: String, props: JSONObject, req: List<String>) = JSONObject()
                      .put("type", "function")
                      .put("function", JSONObject().put("name", name).put("description", desc)
                          .put("parameters", JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(req))))
                  fun strP(d: String) = JSONObject().put("type", "string").put("description", d)
                  fun intP(d: String) = JSONObject().put("type", "integer").put("description", d)

                  return JSONArray().apply {
                      put(tool("navigate_google_maps", "Navigate in Google Maps", JSONObject().put("destination", strP("Destination")), listOf("destination")))
                      put(tool("open_app", "Open app by package name", JSONObject().put("package_name", strP("Package name")), listOf("package_name")))
                      put(tool("set_alarm", "Set alarm", JSONObject().put("hour", intP("Hour 0-23")).put("minute", intP("Minute 0-59")).put("label", strP("Label")), listOf("hour", "minute")))
                      put(tool("click_by_text", "Tap button by text", JSONObject().put("text", strP("Visible text")), listOf("text")))
                      put(tool("type_text", "Type into focused box", JSONObject().put("text", strP("Text")), listOf("text")))
                      put(tool("swipe_up", "Swipe up on screen", JSONObject().put("direction", strP("up")), listOf("direction")))
                      put(tool("wait_and_read_screen", "Wait and read screen", JSONObject().put("seconds", intP("1-5")), listOf("seconds")))
