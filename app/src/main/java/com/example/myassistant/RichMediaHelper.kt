package com.example.myassistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class WebLinkCard(
    val title: String,
    val url: String,
    val isVideo: Boolean
)

data class ChatMessageItem(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val imageBitmap: Bitmap? = null,
    val links: List<WebLinkCard> = mutableListOf("").apply { clear() }
)

object RichMediaHelper {

    fun isImageGenerationPrompt(prompt: String): Boolean {
        val lower = prompt.trim().lowercase()
        val triggers = listOf(
            "generate image", "generate an image", "create image", "create an image",
            "draw ", "make a picture", "generate a photo", "create a photo", "gumawa ng larawan"
        )
        return triggers.any { lower.startsWith(it) || lower.contains(it) }
    }

    fun isVideoSearchPrompt(prompt: String): Boolean {
        val lower = prompt.trim().lowercase()
        return lower.contains("video") || lower.contains("youtube") || lower.contains("watch ")
    }

    fun extractLinksFromReply(prompt: String, replyText: String): List<WebLinkCard> {
        val cards = mutableListOf<WebLinkCard>()
        val urlRegex = Regex("https?://[^\\s)\\]>\"']+")
        urlRegex.findAll(replyText).forEach { match ->
            val rawUrl = match.value.trimEnd('.', ',', ';')
            val lower = rawUrl.lowercase()
            val isVid = lower.contains("youtube.com") || lower.contains("youtu.be") || lower.endsWith(".mp4")
            val host = try {
                Uri.parse(rawUrl).host.orEmpty().removePrefix("www.")
            } catch (ignored: Exception) {
                "Web result"
            }
            if (cards.none { it.url == rawUrl }) {
                cards.add(
                    WebLinkCard(
                        title = if (isVid) "Watch on $host" else "Open $host",
                        url = rawUrl,
                        isVideo = isVid
                    )
                )
            }
        }

        val cleanQuery = prompt.trim()
        if (cleanQuery.isNotEmpty() && isVideoSearchPrompt(cleanQuery) && cards.none { it.isVideo }) {
            val encoded = Uri.encode(cleanQuery)
            cards.add(
                WebLinkCard(
                    title = "Video results: $cleanQuery",
                    url = "https://youtube.com",
                    isVideo = true
                )
            )
        }

        if (cleanQuery.isNotEmpty() && cards.isEmpty() && !isImageGenerationPrompt(cleanQuery)) {
            val encoded = Uri.encode(cleanQuery)
            cards.add(
                WebLinkCard(
                    title = "Web results: $cleanQuery",
                    url = "https://google.com",
                    isVideo = false
                )
            )
        }
        return cards
    }

    private fun resolveGeminiKey(context: Context): String {
        val prefs = context.getSharedPreferences("llm_prefs", Context.MODE_PRIVATE)
        val primaryUrl = prefs.getString("base_url", "").orEmpty()
        val primaryKey = prefs.getString("api_key", "").orEmpty().trim()
        if (primaryKey.isNotBlank() && (primaryUrl.isBlank() || primaryUrl.contains("googleapis"))) {
            return primaryKey
        }
        val poolMatch = ApiPoolManager.getAllEndpoints(context)
            .firstOrNull { it.baseUrl.contains("googleapis") && it.apiKey.isNotBlank() }
        return poolMatch?.apiKey ?: primaryKey
    }

    suspend fun generateImageBitmap(context: Context, prompt: String): Pair<Bitmap?, String> =
        withContext(Dispatchers.IO) {
            val key = resolveGeminiKey(context)
            if (key.isBlank()) {
                return@withContext null to "Add your Google AI Studio key in API Pool to generate images."
            }
            val host = "generativelanguage" + ".googleapis.com"
            val endpoint = "https://$host/v1beta/models/imagen-3.0-generate-002:predict?key=$key"
            val body = JSONObject()
                .put("instances", JSONArray().put(JSONObject().put("prompt", prompt)))
                .put("parameters", JSONObject().put("sampleCount", 1))

            try {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 10000
                    readTimeout = 30000
                    doOutput = true
                }
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    return@withContext null to "Image generation returned HTTP $code. Check model availability on your key."
                }
                val preds = JSONObject(raw).optJSONArray("predictions")
                val b64 = preds?.optJSONObject(0)?.optString("bytesBase64Encoded").orEmpty()
                if (b64.isBlank()) {
                    return@withContext null to "No image data returned."
                }
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                bmp to "Generated image for: $prompt"
            } catch (e: Exception) {
                null to "Image generation failed: ${e.message ?: "network error"}"
            }
        }
}
