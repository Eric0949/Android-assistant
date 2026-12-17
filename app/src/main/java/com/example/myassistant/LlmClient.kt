package com.example.myassistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ToolCall(
    val id: String,
    val name: String,
    val arguments: JSONObject
)

data class LlmResponse(
    val textReply: String?,
    val toolCalls: List<ToolCall>
)

class LlmClient(
    var baseUrl: String = "https://api.openai.com/v1",
    var apiKey: String = "",
    var model: String = "gpt-4o-mini"
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val systemPrompt = """
        You are an autonomous Android voice assistant (like Siri) capable of multi-step UI automation.
        Keep spoken responses short (1-2 sentences) and natural for text-to-speech.
        
        MULTI-STEP WORKFLOW RULES:
        - Every UI tool (`open_app`, `click_by_text`, `type_text`, `wait_and_read_screen`) returns the updated screen elements after the action completes.
        - Inspect the returned screen elements to decide your next tap or text input.
        - For example, to message someone on Messenger:
          1. Call `open_app("com.facebook.orca")` (which waits and returns Messenger's visible elements).
          2. Tap the Search bar (`click_by_text("Search")`), then type the contact's name (`type_text("Juan")`).
          3. Tap the matching contact from the results (`click_by_text("Juan")`).
          4. Tap the message input box (`click_by_text("Message")` or `"Aa"`), then call `type_text("...")`.
          5. Tap `"Send"` (`click_by_text("Send")`) — the device will automatically prompt the user for confirmation.
        - If an app or screen is still loading, call `wait_and_read_screen(1200)`.
        - If the user cancels a sensitive confirmation prompt, stop immediately and inform the user.

        Common Android package names:
        - Google Maps: com.google.android.apps.maps
        - Messenger: com.facebook.orca
        - TikTok: com.zhiliaoapp.musically
    """.trimIndent()

    suspend fun chatWithTools(
        userPrompt: String,
        initialScreenSnapshot: String = "",
        toolExecutor: suspend (ToolCall) -> String
    ): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext "Please set your API key in API Settings first."
        }

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            val fullUserContent = if (initialScreenSnapshot.isNotBlank()) {
                "User request: $userPrompt\nInitial screen state: $initialScreenSnapshot"
            } else {
                userPrompt
            }
            put(JSONObject().apply {
                put("role", "user")
                put("content", fullUserContent)
            })
        }

        for (step in 0 until 8) {
            val response = sendCompletionRequest(messages)
            if (response.toolCalls.isEmpty()) {
                return@withContext response.textReply ?: "Done."
            }

            val assistantMsg = JSONObject().apply {
                put("role", "assistant")
                if (response.textReply != null) put("content", response.textReply)
                val callsArray = JSONArray()
                for (call in response.toolCalls) {
                    callsArray.put(JSONObject().apply {
                        put("id", call.id)
                        put("type", "function")
                        put("function", JSONObject().apply {
                            put("name", call.name)
                            put("arguments", call.arguments.toString())
                        })
                    })
                }
                put("tool_calls", callsArray)
            }
            messages.put(assistantMsg)

            for (call in response.toolCalls) {
                val result = toolExecutor(call)
                messages.put(JSONObject().apply {
                    put("role", "tool")
                    put("tool_call_id", call.id)
                    put("content", result)
                })
            }
        }

        return@withContext "Finished multi-step task."
    }

    private fun sendCompletionRequest(messages: JSONArray): LlmResponse {
        val cleanBase = baseUrl.trimEnd('/')
        val bodyJson = JSONObject().apply {
            put("model", model)
            put("messages", messages)
            put("tools", buildToolsSchema())
            put("tool_choice", "auto")
        }

        val request = Request.Builder()
            .url("$cleanBase/chat/completions")
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return LlmResponse("API error ${response.code}: ${rawBody.take(140)}", emptyList())
            }

            val root = JSONObject(rawBody)
            val message = root.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")

            val content = if (message.isNull("content")) null else message.optString("content", null)
            val parsedCalls = mutableListOf<ToolCall>()

            if (message.has("tool_calls") && !message.isNull("tool_calls")) {
                val arr = message.getJSONArray("tool_calls")
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val fn = item.getJSONObject("function")
                    val argsStr = fn.optString("arguments", "{}")
                    val argsObj = try {
                        JSONObject(argsStr)
                    } catch (_: Exception) {
                        JSONObject()
                    }
                    parsedCalls.add(
                        ToolCall(
                            id = item.optString("id", "call_$i"),
                            name = fn.getString("name"),
                            arguments = argsObj
                        )
                    )
                }
            }

            return LlmResponse(textReply = content, toolCalls = parsedCalls)
        }
    }

    private fun buildToolsSchema(): JSONArray {
        return JSONArray().apply {
            put(toolDef(
                name = "navigate_google_maps",
                description = "Start turn-by-turn navigation in Google Maps to a destination.",
                properties = JSONObject().apply {
                    put("destination", prop("string", "Address, landmark, or place name"))
                },
                required = listOf("destination")
            ))
            put(toolDef(
                name = "open_app",
                description = "Open an installed Android app by package name, wait for it to load, and return its visible UI elements.",
                properties = JSONObject().apply {
                    put("package_name", prop("string", "Android package name (e.g., com.facebook.orca, com.zhiliaoapp.musically)"))
                },
                required = listOf("package_name")
            ))
            put(toolDef(
                name = "wait_and_read_screen",
                description = "Wait for a screen transition or loading spinner to finish and return the current visible UI elements.",
                properties = JSONObject().apply {
                    put("wait_ms", prop("integer", "Milliseconds to wait before reading screen (300 to 5000)"))
                },
                required = listOf("wait_ms")
            ))
            put(toolDef(
                name = "set_alarm",
                description = "Set an alarm on the Android clock.",
                properties = JSONObject().apply {
                    put("hour", prop("integer", "Hour in 24-hour format (0-23)"))
                    put("minutes", prop("integer", "Minutes (0-59)"))
                    put("message", prop("string", "Label for the alarm"))
                },
                required = listOf("hour", "minutes")
            ))
            put(toolDef(
                name = "click_by_text",
                description = "Tap a visible button or UI item matching the given text and return the updated screen elements.",
                properties = JSONObject().apply {
                    put("text", prop("string", "Visible text or button label to tap"))
                },
                required = listOf("text")
            ))
            put(toolDef(
                name = "type_text",
                description = "Type text into the focused or editable input field on screen and return updated screen elements.",
                properties = JSONObject().apply {
                    put("text", prop("string", "Text to type"))
                },
                required = listOf("text")
            ))
            put(toolDef(
                name = "swipe_up",
                description = "Swipe up on the screen (e.g., next video on TikTok) and return updated screen elements.",
                properties = JSONObject(),
                required = emptyList()
            ))
        }
    }

    private fun toolDef(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String>
    ): JSONObject {
        return JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", name)
                put("description", description)
                put("parameters", JSONObject().apply {
                    put("type", "object")
                    put("properties", properties)
                    put("required", JSONArray(required))
                })
            })
        }
    }

    private fun prop(type: String, description: String): JSONObject {
        return JSONObject().apply {
            put("type", type)
            put("description", description)
        }
    }
}
