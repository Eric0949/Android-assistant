package com.example.myassistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Models

data class WebLinkCard(
    val title: String,
    val url: String,
    val isVideo: Boolean = false
)

data class ChatMessageItem(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val imageBitmap: Bitmap? = null,
    val links: List<WebLinkCard> = emptyList(),
    val extraImages: List<Bitmap> = emptyList(),
    val safetyBatchId: String = ""
)

// Rich media helper

object RichMediaHelper {
    private val GEMINI_HOST = "generativelanguage" + ".googleapis.com"

    @Volatile
    var pendingPhotoBitmap: Bitmap? = null

    // Prompt detection

    fun isImageGenerationPrompt(text: String): Boolean {
        val lower = text.trim().lowercase()
        return Regex("\\b(generate|create|draw|make|render)\\s+(an?\\s+)?(image|picture|photo|art|illustration|wallpaper|logo)\\b")
            .containsMatchIn(lower)
    }

    fun isPhotoEditPrompt(text: String): Boolean {
        val lower = text.trim().lowercase()
        val hasEditVerb = Regex("\\b(edit|retouch|recolor|remove|replace|change|enhance|blur|add)\\b")
            .containsMatchIn(lower)
        val hasPhotoWord = Regex("\\b(photo|picture|image|background|sky|color|lighting|selfie|shot)\\b")
            .containsMatchIn(lower)
        return pendingPhotoBitmap != null && (hasEditVerb || hasPhotoWord)
    }

    fun isVideoGenerationPrompt(text: String): Boolean {
        val lower = text.trim().lowercase()
        return Regex("\\b(generate|create|make|render)\\s+(a\\s+)?(short\\s+)?(video|clip|animation|reel)\\b")
            .containsMatchIn(lower)
    }

    // Vision analysis

    suspend fun analyzeImageJpeg(
        context: Context,
        jpegBytes: ByteArray,
        prompt: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val key = LlmClient.resolveGeminiKey(context)
        if (key.isBlank()) {
            return@withContext false to "No Gemini API key configured. Open Settings > API Pool."
        }
        val savedModel = LlmClient.normalizeModel(
            SecurePrefs.get(context, "llm_prefs")
                .getString("model", LlmClient.DEFAULT_MODEL)
                .orEmpty()
        )

        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", b64)
                )
            )
        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .toString()

        val candidates = listOf(savedModel, LlmClient.DEFAULT_MODEL, "gemini-3.5-flash-lite", "gemini-3.8-flash").distinct()
        var lastError = "Photo analysis failed."
        for (modelName in candidates) {
            try {
                val url = "https://$GEMINI_HOST/v1beta/models/$modelName:generateContent?key=$key"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 12000
                    readTimeout = 30000
                    doOutput = true
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code in 200..299) {
                    val respParts = JSONObject(raw)
                        .optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                    val text = buildString {
                        if (respParts != null) {
                            for (i in 0 until respParts.length()) {
                                append(respParts.optJSONObject(i)?.optString("text").orEmpty())
                            }
                        }
                    }.trim()
                    if (text.isNotBlank()) return@withContext true to text
                } else {
                    val serverMsg = try {
                        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                    } catch (ignored: Exception) {
                        raw.take(140)
                    }
                    lastError = "Vision HTTP $code ($modelName)${if (serverMsg.isNotBlank()) ": $serverMsg" else ""}"
                }
            } catch (e: Exception) {
                lastError = "Vision error: ${e.message ?: "network issue"}"
            }
        }
        false to lastError
    }

    // Image generation & editing

    fun buildWebImagePrompt(prompt: String): String {
        val clean = prompt.trim()
        val lower = clean.lowercase()
        val asksToGenerate = Regex("\\b(generate|create|draw|make|render)\\b").containsMatchIn(lower)
        return if (asksToGenerate) {
            "$clean. Show the finished image directly in your reply."
        } else {
            "Generate an image of: $clean. Show the finished image directly in your reply."
        }
    }

    suspend fun generateImageBitmap(context: Context, prompt: String): Pair<Bitmap?, String> =
        withContext(Dispatchers.IO) {
            if (WebAiBridge.loadConfig(context).enabled) {
                val web = WebAiBridge.askWebsiteAgent(
                    context,
                    buildWebImagePrompt(prompt),
                    showPopup = false
                )
                val bmp = web.images.firstOrNull()
                if (web.ok && bmp != null) {
                    pendingPhotoBitmap = bmp
                    val caption = web.reply.ifBlank { "Generated image: $prompt" }
                    return@withContext bmp to caption
                }
            }
            runGeminiImageRequest(context, prompt, sourceBitmap = null)
        }

    suspend fun editPhotoBitmap(
        context: Context,
        prompt: String,
        sourceBitmap: Bitmap? = pendingPhotoBitmap
    ): Pair<Bitmap?, String> = withContext(Dispatchers.IO) {
        val target = sourceBitmap
            ?: return@withContext null to "Capture a photo with Cam or pick one with Pic first."
        runGeminiImageRequest(context, prompt, sourceBitmap = target)
    }

    private fun findImageCapableModel(apiKey: String): String? {
        return try {
            val conn = (URL("https://$GEMINI_HOST/v1beta/models?key=$apiKey").openConnection() as HttpURLConnection).apply {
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
                val methods = obj.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                if (lower.startsWith("gemini-") && lower.contains("image") && methods.contains("generateContent")) {
                    return name
                }
            }
            null
        } catch (ignored: Exception) {
            null
        }
    }

    private fun runGeminiImageRequest(
        context: Context,
        prompt: String,
        sourceBitmap: Bitmap?
    ): Pair<Bitmap?, String> {
        val key = LlmClient.resolveGeminiKey(context)
        if (key.isBlank()) {
            return null to "No Gemini API key configured. Open Settings > API Pool."
        }

        val models = ArrayList<String>()
        findImageCapableModel(key)?.let { models.add(it) }
        models.add("gemini-2.5-flash-image")
        models.add("gemini-2.0-flash-preview-image-generation")

        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (sourceBitmap != null) {
            val jpegStream = ByteArrayOutputStream()
            sourceBitmap.compress(Bitmap.CompressFormat.JPEG, 88, jpegStream)
            val b64 = Base64.encodeToString(jpegStream.toByteArray(), Base64.NO_WRAP)
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", b64)
                )
            )
        }

        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put(
                "generationConfig",
                JSONObject().put(
                    "responseModalities",
                    JSONArray().put("TEXT").put("IMAGE")
                )
            )
            .toString()

        var lastError = "Image request failed."
        for (modelName in models.distinct()) {
            try {
                val url = "https://$GEMINI_HOST/v1beta/models/$modelName:generateContent?key=$key"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 12000
                    readTimeout = 45000
                    doOutput = true
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val serverMsg = try {
                        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                    } catch (ignored: Exception) {
                        raw.take(140)
                    }
                    lastError = "Image HTTP $code ($modelName)${if (serverMsg.isNotBlank()) ": $serverMsg" else ""}"
                    continue
                }

                val respParts = JSONObject(raw)
                    .optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                var caption = if (sourceBitmap != null) "Edited photo: $prompt" else "Generated image: $prompt"
                var decoded: Bitmap? = null
                if (respParts != null) {
                    for (i in 0 until respParts.length()) {
                        val p = respParts.optJSONObject(i) ?: continue
                        p.optString("text").takeIf { it.isNotBlank() }?.let { caption = it.trim() }
                        val inline = p.optJSONObject("inlineData")
                        if (inline != null && inline.optString("mimeType").startsWith("image/")) {
                            val bytes = Base64.decode(inline.optString("data"), Base64.DEFAULT)
                            decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }
                    }
                }
                if (decoded != null) {
                    pendingPhotoBitmap = decoded
                    return decoded to caption
                }
            } catch (e: Exception) {
                lastError = "Image error: ${e.message ?: "network issue"}"
            }
        }
        return null to lastError
    }

    // Video generation

    private fun findVideoCapableModel(apiKey: String): String? {
        return try {
            val conn = (URL("https://$GEMINI_HOST/v1beta/models?key=$apiKey").openConnection() as HttpURLConnection).apply {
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
                val methods = obj.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                if (lower.contains("veo") && methods.contains("predictLongRunning")) {
                    return name
                }
            }
            null
        } catch (ignored: Exception) {
            null
        }
    }

    suspend fun generateShortVideo(context: Context, prompt: String): Pair<String?, String> =
        withContext(Dispatchers.IO) {
            val key = LlmClient.resolveGeminiKey(context)
            if (key.isBlank()) {
                return@withContext null to "No Gemini API key configured. Open Settings > API Pool."
            }

            val candidates = ArrayList<String>()
            findVideoCapableModel(key)?.let { candidates.add(it) }
            candidates.add("veo-3.0-fast-generate-001")
            candidates.add("veo-2.0-generate-001")

            val body = JSONObject()
                .put("instances", JSONArray().put(JSONObject().put("prompt", prompt)))
                .put("parameters", JSONObject().put("aspectRatio", "9:16"))
                .toString()

            var opName = ""
            var lastError = "Video generation unavailable on this API key."
            for (modelName in candidates.distinct()) {
                try {
                    val startUrl = "https://$GEMINI_HOST/v1beta/models/$modelName:predictLongRunning?key=$key"
                    val conn = (URL(startUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json")
                        connectTimeout = 12000
                        readTimeout = 30000
                        doOutput = true
                    }
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (code in 200..299) {
                        opName = JSONObject(raw).optString("name").trim()
                        if (opName.isNotEmpty()) break
                    } else {
                        val serverMsg = try {
                            JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                        } catch (ignored: Exception) {
                            raw.take(140)
                        }
                        lastError = "Video HTTP $code ($modelName)${if (serverMsg.isNotBlank()) ": $serverMsg" else ""}"
                    }
                } catch (e: Exception) {
                    lastError = "Video error: ${e.message ?: "network issue"}"
                }
            }
            if (opName.isEmpty()) {
                return@withContext null to lastError
            }
            repeat(24) {
                delay(5000L)
                try {
                    val pollUrl = "https://$GEMINI_HOST/v1beta/$opName?key=$key"
                    val pollConn = (URL(pollUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 10000
                        readTimeout = 20000
                    }
                    if (pollConn.responseCode !in 200..299) return@repeat
                    val pollRaw = pollConn.inputStream.bufferedReader().use { it.readText() }
                    val root = JSONObject(pollRaw)
                    if (!root.optBoolean("done", false)) return@repeat
                    root.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }?.let { err ->
                        return@withContext null to "Video error: $err"
                    }
                    val uri = root.optJSONObject("response")
                        ?.optJSONObject("generateVideoResponse")
                        ?.optJSONArray("generatedSamples")
                        ?.optJSONObject(0)
                        ?.optJSONObject("video")
                        ?.optString("uri")
                        .orEmpty()
                    if (uri.isBlank()) {
                        return@withContext null to "Video job finished without a downloadable clip."
                    }
                    val dlUrl = if (uri.contains("key=")) uri else "$uri${if (uri.contains("?")) "&" else "?"}key=$key"
                    val outFile = File(context.cacheDir, "maple_clip_${System.currentTimeMillis()}.mp4")
                    val dlConn = (URL(dlUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        instanceFollowRedirects = true
                        connectTimeout = 15000
                        readTimeout = 45000
                    }
                    dlConn.inputStream.use { input ->
                        outFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                    val fileUri = "file://${outFile.absolutePath}"
                    return@withContext fileUri to "Generated short clip: $prompt"
                } catch (e: Exception) {
                    return@withContext null to "Video download error: ${e.message ?: "network issue"}"
                }
            }
            null to "Video generation timed out. Try a shorter prompt."
        }

    // Link extraction

    fun extractLinksFromReply(query: String, reply: String): List<WebLinkCard> {
        val urlRegex = Regex("""https?://[^\s)"']+""")
        val cards = ArrayList<WebLinkCard>()
        val seen = HashSet<String>()
        for (match in urlRegex.findAll(reply)) {
            val clean = match.value.trimEnd('.', ',', ';')
            if (!seen.add(clean)) continue
            val isVid = clean.contains("youtube.com", ignoreCase = true) ||
                clean.contains("youtu.be", ignoreCase = true) ||
                clean.contains("tiktok.com", ignoreCase = true) ||
                clean.lowercase().endsWith(".mp4")
            val host = try {
                URL(clean).host.removePrefix("www.")
            } catch (ignored: Exception) {
                "Source"
            }
            val title = if (query.isNotBlank() && cards.isEmpty()) "$host — ${query.take(36)}" else host
            cards.add(WebLinkCard(title = title, url = clean, isVideo = isVid))
            if (cards.size >= 4) break
        }
        return cards
    }
}
