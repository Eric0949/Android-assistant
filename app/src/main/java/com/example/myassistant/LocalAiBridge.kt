package com.example.myassistant

import android.content.Context
import android.graphics.Bitmap
import java.io.File

data class AskResult(
    val ok: Boolean,
    val reply: String,
    val images: List<Bitmap> = emptyList(),
    val videos: List<String> = emptyList(),
    val fromCache: Boolean = false,
    val source: String = ""
)

// Zero-setup hybrid brain: local reflex -> shop price -> Web AI bridge -> optional
// in-app local model -> offline cache. No Termux, no localhost server, no extra apps.
object LocalAiBridge {
    private const val PREFS = "maple_local_ai_prefs"
    private const val KEY_ENABLED = "local_ai_enabled"
    private const val KEY_WEB_ACCESS = "local_ai_web_access"

    @Volatile
    private var localModelHandler: (suspend (systemPrompt: String, userPrompt: String) -> String?)? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Optional setting: OFF by default so the existing Gemini setup stays unchanged.
    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun isWebAccessEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_WEB_ACCESS, true)

    fun setWebAccessEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WEB_ACCESS, enabled).apply()
    }

    // Optional in-app LiteRT-LM hook. Put .litertlm files in filesDir/models/.
    fun registerInAppLocalModel(handler: (suspend (systemPrompt: String, userPrompt: String) -> String?)?) {
        localModelHandler = handler
    }

    fun modelsDir(context: Context): File =
        File(context.applicationContext.filesDir, "models").apply { mkdirs() }

    fun listLocalModels(context: Context): List<File> =
        modelsDir(context).listFiles { f -> f.isFile && f.name.endsWith(".litertlm", true) }
            ?.toList() ?: emptyList()

    suspend fun ask(
        context: Context,
        userPrompt: String,
        onlineAvailable: Boolean,
        jpegBytes: ByteArray? = null,
        screenContext: String = "",
        onStatusUpdate: (String) -> Unit = {}
    ): AskResult {
        val clean = ActionSafetyGate.redactSecrets(VoiceGlossary.apply(context, userPrompt)).trim()
        if (clean.isEmpty()) return AskResult(false, "I did not catch a command.")

        // 1. Instant local device actions, even while online.
        onStatusUpdate("Thinking...")
        OfflineCommandEngine.tryExecute(context, clean)?.let { reply ->
            return AskResult(true, reply, source = "reflex")
        }

        val online = onlineAvailable &&
            isWebAccessEnabled(context) &&
            LlmClient.isOnline(context)

        // Keep the Open-Meteo weather cache fresh for the context header and offline fallback.
        if (ContextBriefingManager.hasWeatherQuery(clean)) {
            onStatusUpdate("Checking weather...")
            ContextBriefingManager.refreshWeather(context)
        }

        // 1b. Nearby food / burger places.
        if (NearbyPlacesManager.hasPlacesQuery(clean)) {
            onStatusUpdate("Finding nearby places...")
            val res = try {
                NearbyPlacesManager.findNearby(context, clean)
            } catch (e: Exception) {
                "Could not find nearby places: ${e.message ?: "unknown error"}"
            }
            if (res.isNotBlank()) {
                return AskResult(true, res, source = "food")
            }
        }

        // 2. Shop price detection.
        val product = detectShopProduct(clean)
        if (online && jpegBytes == null && product != null) {
            onStatusUpdate("Checking shop prices...")
            val res = try {
                WebAiBridge.checkShopPrice(
                    context = context,
                    product = product,
                    store = detectStore(clean),
                    onProgress = { onStatusUpdate(it) }
                )
            } catch (e: Exception) {
                WebAiResult(false, "Price check failed: ${e.message ?: "unknown error"}")
            }
            if (res.ok && res.reply.isNotBlank()) {
                return AskResult(
                    ok = true,
                    reply = res.reply,
                    images = res.images,
                    videos = res.videos,
                    source = "shop"
                )
            }
        }

        // 2b. Fast path: exact reply cache hit avoids the Web AI bridge round trip.
        val cachedExact = WebAiBridge.lookupCachedReplyExact(context, clean)
        if (cachedExact.isNotBlank()) {
            return AskResult(true, cachedExact, fromCache = true, source = "cache")
        }

        // 3. Primary online zero-token brain: Web AI bridge with full context.
        if (online && WebAiBridge.loadConfig(context).enabled) {
            onStatusUpdate("Searching web...")
            val web = try {
                WebAiBridge.askWithContext(
                    context = context,
                    userPrompt = clean,
                    jpegBytes = jpegBytes,
                    screenContext = screenContext,
                    onProgress = { onStatusUpdate(it) },
                    showPopup = !MaplePersonaStore.getActiveModeBehavior().hideMessagePreviews
                )
            } catch (e: Exception) {
                WebAiResult(false, "Web AI bridge error: ${e.message ?: "unknown error"}")
            }
            if (web.ok && web.reply.isNotBlank()) {
                return AskResult(
                    ok = true,
                    reply = web.reply,
                    images = web.images,
                    videos = web.videos,
                    source = "web_ai_bridge"
                )
            }
        }

        // 4. Optional in-app offline LLM (for example LiteRT-LM Gemma 3 1B / Qwen2.5 1.5B).
        val handler = localModelHandler
        if (handler != null) {
            onStatusUpdate("Thinking on-device...")
            val local = try {
                handler(buildCompactLocalPrompt(context, clean, screenContext), clean)
            } catch (e: Exception) {
                null
            }
            if (!local.isNullOrBlank()) {
                return AskResult(true, local.trim(), source = "local_model")
            }
        }

        // 5. Offline cache fallback.
        val cached = WebAiBridge.lookupCachedReply(context, clean)
        if (cached.isNotBlank()) {
            return AskResult(true, cached, fromCache = true, source = "cache")
        }
        if (ContextBriefingManager.hasWeatherQuery(clean)) {
            val wx = ContextBriefingManager.getCachedWeatherSummary(context).ifBlank {
                ContextBriefingManager.refreshWeather(context)
            }
            if (wx.isNotBlank()) {
                return AskResult(true, wx, fromCache = true, source = "weather_cache")
            }
        }

        if (!online) {
            val queued = OfflineQuestionQueue.enqueue(context, clean)
            if (queued) {
                return AskResult(
                    true,
                    "I am offline. I saved your question: ${clean.take(90)}. I will answer it when online. " +
                        "Local commands still work: ${OfflineCommandEngine.offlineHelpMessage()}",
                    source = "offline_queue"
                )
            }
        }
        val message = if (!online) {
            "I am offline. I can still do local commands: ${OfflineCommandEngine.offlineHelpMessage()}"
        } else {
            "Web AI did not reply. Sign in under Settings > Web AI URL Bridge, " +
                "or use local commands: ${OfflineCommandEngine.offlineHelpMessage()}"
        }
        return AskResult(false, message, source = "none")
    }

    private fun detectStore(text: String): String = when {
        text.contains("shopee", ignoreCase = true) -> "Shopee"
        text.contains("lazada", ignoreCase = true) -> "Lazada"
        text.contains("tiktok", ignoreCase = true) -> "TikTok Shop"
        else -> ""
    }

    private fun detectShopProduct(text: String): String? {
        val lower = text.lowercase()
        val hasIntent = lower.contains("price of") || lower.contains("how much is") ||
            lower.contains("how much are") || lower.contains("magkano") ||
            lower.contains("tagpila") || lower.contains("shopee") ||
            lower.contains("lazada") || lower.contains("tiktok shop")
        if (!hasIntent) return null
        val patterns = listOf(
            Regex("(?i)(?:what(?:'s| is) the )?price of (?:a |an |the )?(.+)"),
            Regex("(?i)how much (?:is|are) (?:a |an |the )?(.+)"),
            Regex("(?i)magkano (?:ang |yung |ung )?(.+)"),
            Regex("(?i)tagpila (?:ang |yung |ung )?(.+)"),
            Regex("(?i)(?:sa |on )?(shopee|lazada|tiktok shop) (.+)")
        )
        for (p in patterns) {
            val m = p.find(text) ?: continue
            var q = m.groupValues.last().trim().trim('?', '.', '!', ',')
            q = q.replace(Regex("(?i)\\s+(?:on|sa|in)\\s+(shopee|lazada|tiktok shop).*$"), "").trim()
            q = q.replace(Regex("(?i)^(?:an?|the)\\s+"), "").trim()
            if (q.length >= 2) return q.take(80)
        }
        val cleaned = text.replace(
            Regex("(?i)\\b(price|presyo|magkano|how much|tagpila|shopee|lazada|tiktok shop|what is|what's|the|of|is|are|a|an|sa|on)\\b"),
            " "
        ).replace(Regex("\\s+"), " ").trim().trim('?', '.', '!', ',')
        return cleaned.takeIf { it.length in 2..60 }
    }

    // Compact local prompt: system prompt plus the top 2-3 relevant vault memories.
    fun buildCompactLocalPrompt(context: Context, userPrompt: String, screenContext: String = ""): String {
        val sb = StringBuilder(buildLocalSystemPrompt(context, screenContext))
        // Keep the last assistant reply so follow-up questions keep context.
        val last = ChatUiBridge.lastAssistantText.trim().take(240)
        if (last.isNotBlank()) sb.append(" Last reply: ").append(last).append(". ")
        val vault = MemoryVault.buildPromptBlock(context, userPrompt, 3)
        if (vault.isNotBlank()) sb.append(' ').append(vault)
        return sb.toString().trim()
    }

    // Compact local system prompt: active mode + voice style + up to 3 notes + screen snippet.
    private fun buildLocalSystemPrompt(context: Context, screenContext: String): String {
        val sb = StringBuilder()
        sb.append("You are Maple, a concise offline Android assistant. Reply in 1-2 short sentences. Answer only the user's question. If you do not know, say so. Do not add unrelated facts. ")
        sb.append(EhsKnowledge.EHS_SYSTEM_PROMPT_SUMMARY).append(' ')
        val behavior = MaplePersonaStore.getActiveModeBehavior()
        sb.append("HUD mode: ").append(AIAvatar.hudMode.label).append(". ")
        if (behavior.hideMessagePreviews) sb.append("Stealth: ultra-brief and discreet. ")
        if (behavior.muteVoice) sb.append("Silent: reply in short text only. ")
        sb.append("Voice: ").append(MaplePersonaStore.buildVoiceStylePrompt(context)).append(" ")
        val notes = LongTermMemoryStore.getAll(context)
            .sortedByDescending { it.updatedAt }
            .map { it.text }
            .take(5)
        if (notes.isNotEmpty()) sb.append("Notes: ").append(notes.joinToString("; ")).append(" ")
        if (screenContext.isNotBlank()) {
            sb.append("Screen: ").append(screenContext.trim().take(400))
        }
        return sb.toString().trim()
    }
}
