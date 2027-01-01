package com.example.myassistant

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections

// Client

class LlmClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String
) {
    // Public API

    suspend fun chatWithTools(
        context: Context,
        userText: String,
        screenContext: String,
        onToolCall: suspend (String, String) -> String
    ): String = withContext(Dispatchers.IO) {
        val detectedCompare = extractComparisonItems(userText)
        val wantsCompare = detectedCompare.size >= 2 && (
            userText.contains("compare", ignoreCase = true) ||
                userText.contains("vs", ignoreCase = true) ||
                userText.contains("versus", ignoreCase = true) ||
                userText.contains("kumpara", ignoreCase = true) ||
                userText.contains("spec", ignoreCase = true) ||
                userText.contains("price", ignoreCase = true) ||
                userText.contains("presyo", ignoreCase = true)
            )
        if (wantsCompare) {
            val (ok, compared) = runMultiAgentCompare(context, userText, detectedCompare)
            if (ok) {
                recordHistory(userText, compared)
                MemoryExtractor.scheduleExtract(context, userText, compared)
                return@withContext compared
            }
        }

        val pool = ApiPoolManager.getAllEndpoints(context)
            .map { Triple(it.baseUrl, it.apiKey, it.model) }
            .ifEmpty { listOf(Triple(baseUrl, apiKey, model)) }

        val agentRole = AgentRouter.selectAgentForQuery(userText)
        var lastError = "No API key configured. Open Settings > API Pool."
        for ((epUrl, epKey, epModel) in pool) {
            val key = epKey.trim()
            if (key.isBlank()) continue
            val cleanModel = normalizeModel(epModel)
            val result = if (epUrl.contains("googleapis", ignoreCase = true) || epUrl.isBlank()) {
                // Do not turn a failed device action into a web answer.
                runAgentWithTools(context, key, cleanModel, userText, screenContext, agentRole, onToolCall)
            } else {
                callOpenAiCompatible(context, epUrl, key, cleanModel, userText, screenContext, agentRole)
            }
            if (result.first) {
                recordHistory(userText, result.second)
                MemoryExtractor.scheduleExtract(context, userText, result.second)
                return@withContext result.second
            }
            lastError = result.second
        }
        lastError
    }

    // Provider calls

    private fun callOpenAiCompatible(
        context: Context,
        rawBaseUrl: String,
        key: String,
        cleanModel: String,
        userText: String,
        screenContext: String,
        role: AgentRole = AgentRole.GENERAL
    ): Pair<Boolean, String> {
        val trimmed = rawBaseUrl.trim().trimEnd('/').removeSuffix("/chat/completions")
        val endpoint = "$trimmed/chat/completions"
        val msgs = JSONArray()
            .put(
                JSONObject().put("role", "system").put(
                    "content",
                    buildString {
                        append("You are Maple. ").append(AgentRouter.systemExtra(role)).append(' ')
                        append(EhsKnowledge.EHS_SYSTEM_PROMPT_SUMMARY).append(' ')
                        append(SelfUpgradeStore.buildPromptBlock(context)).append(' ')
                        val mem = LongTermMemoryStore.buildPromptBlock(context, userText, 6)
                        if (mem.isNotBlank()) append(mem).append(' ')
                        val packet = OpinionContext.buildPacket(context, userText, liveSituation = screenContext)
                        if (packet.isNotBlank()) append(packet).append(' ')
                        val rules = OpinionContext.buildRuleBlock(context, userText)
                        if (rules.isNotBlank()) append(rules).append(' ')
                        append("Screen: ").append(screenContext)
                    }
                )
            )
            .put(JSONObject().put("role", "user").put("content", userText))
        val body = JSONObject()
            .put("model", cleanModel)
            .put("messages", msgs)
        val (code, raw) = postJsonStatic(endpoint, body.toString(), "Bearer $key")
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
        val msg = parseApiErrorMessageStatic(raw)
        return false to "API error $code ($endpoint)${if (msg.isNotBlank()) ": $msg" else ""}"
    }

    companion object {
        private val GEMINI_HOST = "generativelanguage" + ".googleapis.com"
        val DEFAULT_BASE_URL = "https://$GEMINI_HOST/v1beta/openai"
        const val DEFAULT_MODEL = "gemini-2.5-flash-lite"
        private val FALLBACK_MODELS = listOf("gemini-2.5-flash-lite", "gemini-2.5-flash")
        private const val MAX_AGENT_TOOL_ROUNDS = 6

        // Use gemini-2.5-flash-lite again for fast replies. Keep newer names for fallback.
        fun normalizeModel(raw: String): String {
            val name = raw.trim().removePrefix("models/")
            return name.ifBlank { DEFAULT_MODEL }
        }

        private val chatHistory = Collections.synchronizedList(ArrayList<Pair<String, String>>())

        @Volatile
        private var cachedWorkingModel: String? = null

        // History & prefs

        fun clearHistory() {
            synchronized(chatHistory) { chatHistory.clear() }
        }

        fun recentThreadText(maxEntries: Int = 4): String {
            val snapshot = synchronized(chatHistory) { chatHistory.takeLast(maxEntries * 2) }
            if (snapshot.isEmpty()) return ""
            return snapshot.joinToString("\n") { (role, msg) ->
                val who = if (role == "user") "User" else "Maple"
                "$who: ${msg.take(500)}"
            }
        }

        private fun recordHistory(userText: String, reply: String) {
            synchronized(chatHistory) {
                chatHistory.add("user" to userText)
                chatHistory.add("model" to reply)
                while (chatHistory.size > 12) chatHistory.removeAt(0)
            }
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

        fun loadFromPrefs(context: Context): LlmClient {
            val prefs = SecurePrefs.get(context, "llm_prefs")
            val url = prefs.getString("base_url", DEFAULT_BASE_URL).orEmpty().ifBlank { DEFAULT_BASE_URL }
            val key = prefs.getString("api_key", "").orEmpty().trim()
            val mod = normalizeModel(prefs.getString("model", DEFAULT_MODEL).orEmpty())
            return LlmClient(url, key, mod)
        }

        fun saveToPrefs(context: Context, baseUrl: String, apiKey: String, model: String) {
            cachedWorkingModel = null
            val cleanedUrl = baseUrl.trim().trimEnd('/').ifBlank { DEFAULT_BASE_URL }
            SecurePrefs.get(context, "llm_prefs").edit()
                .putString("base_url", cleanedUrl)
                .putString("api_key", apiKey.trim())
                .putString("model", normalizeModel(model))
                .apply()
        }

        // Model discovery

        fun resolveGeminiKey(context: Context): String {
            val prefs = SecurePrefs.get(context, "llm_prefs")
            val primaryUrl = prefs.getString("base_url", "").orEmpty()
            val primaryKey = prefs.getString("api_key", "").orEmpty().trim()
            if (primaryKey.isNotBlank() && (primaryUrl.isBlank() || primaryUrl.contains("googleapis", ignoreCase = true))) {
                return primaryKey
            }
            val poolMatch = ApiPoolManager.getAllEndpoints(context)
                .firstOrNull { it.baseUrl.contains("googleapis", ignoreCase = true) && it.apiKey.isNotBlank() }
            return poolMatch?.apiKey?.trim().orEmpty().ifBlank { primaryKey }
        }

        fun findWorkingGenerateContentModel(apiKey: String): String? {
            cachedWorkingModel?.let { return it }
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

        // Multi-agent tool loop (text chat)

        private fun buildAgentSystemPrompt(context: Context, role: AgentRole, screenContext: String, userText: String): String = buildString {
            append("You are Maple, a concise Android assistant in San Rafael, Bulacan, Philippines. ")
            append(EhsKnowledge.EHS_SYSTEM_PROMPT_SUMMARY).append(' ')
            val upgrades = SelfUpgradeStore.buildPromptBlock(context)
            if (upgrades.isNotBlank()) append(upgrades)
            if (Autopilot.isEnabled(context)) {
                append("Autopilot mode is ON. Make a short plan of steps first, then run the tools one by one until the task is done. ")
                append("The user does not need a wake word in autopilot mode. Listen and respond to spoken commands at any time, even while another app such as Lazada, Shopee, or Google Maps is open on screen. ")
                append("The app itself asks the user for a spoken yes before any risky step (send, pay, delete, risky tap) and asks keep going after every ${Autopilot.STEPS_PER_CHECKPOINT} steps. ")
                append("Do not ask for confirmation in words; the gate handles it. If a gate or checkpoint cancels a step, stop and tell the user. ")
                append("Never type passwords, PINs, or card numbers. ")
            }
            append("Maple is a team of specialist agents. Active agent: ${role.title}. ${role.focusPrompt} ")
            append("Use the tools of this agent. For multi-step tasks, call tools one after another until the task is done. ")
            if (role == AgentRole.SHOPPING) {
                append("For product price questions (how much is X, magkano ang X), call check_shop_price first: it browses Shopee, Lazada, and TikTok Shop and returns the price and the product link. Give the price and the link in your answer. For other shopping facts or comparisons, call web_search or web_search_and_compare. ")
            } else if (role == AgentRole.WEB_SEARCH) {
                append("Always call web_search (or web_search_and_compare for two or more products) before you answer. ")
            }
            append("Use PHP prices when relevant. Answer in English, Tagalog, or Taglish in 1-3 short sentences. ")
            val longMem = LongTermMemoryStore.buildPromptBlock(context, userText, 6)
            if (longMem.isNotBlank()) append(longMem).append(' ')
            val packet = OpinionContext.buildPacket(context, userText, liveSituation = screenContext)
            if (packet.isNotBlank()) append(packet).append(' ')
            val opinionRules = OpinionContext.buildRuleBlock(context, userText)
            if (opinionRules.isNotBlank()) append(opinionRules).append(' ')
            if (screenContext.isNotBlank()) {
                append("Screen snapshot: ").append(screenContext)
            }
        }

        private suspend fun runAgentWithTools(
            context: Context,
            key: String,
            preferredModel: String,
            userText: String,
            screenContext: String,
            role: AgentRole,
            onToolCall: suspend (String, String) -> String
        ): Pair<Boolean, String> {
            val modelQueue = ArrayList<String>()
            cachedWorkingModel?.let { modelQueue.add(it.trim().removePrefix("models/")) }
            modelQueue.add(normalizeModel(preferredModel))
            modelQueue.addAll(FALLBACK_MODELS)

            val declarations = ToolSchema.declarations(AgentRouter.exposedTools(role) - "assign_agent")
            val tools = JSONArray().put(JSONObject().put("functionDeclarations", declarations))
            val systemText = buildAgentSystemPrompt(context, role, screenContext, userText)
            val history = synchronized(chatHistory) { chatHistory.takeLast(6) }
            val tried = HashSet<String>()
            var lastErr = "Agent request failed."

            for (model in modelQueue) {
                val candidateModel = model.trim().removePrefix("models/")
                if (candidateModel.isEmpty() || !tried.add(candidateModel)) continue
                val contents = JSONArray()
                for ((hRole, msg) in history) {
                    contents.put(
                        JSONObject()
                            .put("role", if (hRole == "user") "user" else "model")
                            .put("parts", JSONArray().put(JSONObject().put("text", msg)))
                    )
                }
                contents.put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", userText)))
                )
                val endpoint = "https://$GEMINI_HOST/v1beta/models/$candidateModel:generateContent?key=$key"
                for (round in 0 until MAX_AGENT_TOOL_ROUNDS) {
                    val body = JSONObject()
                        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemText))))
                        .put("contents", contents)
                        .put("tools", tools)
                    val (code, raw) = postJsonStatic(endpoint, body.toString(), null)
                    if (code !in 200..299) {
                        val msg = parseApiErrorMessageStatic(raw)
                        lastErr = "HTTP $code ($candidateModel)${if (msg.isNotBlank()) ": $msg" else ""}"
                        break
                    }
                    cachedWorkingModel = candidateModel
                    val candidate = try {
                        JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                    } catch (ignored: Exception) {
                        null
                    }
                    val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
                    val textOut = StringBuilder()
                    val calls = ArrayList<Pair<String, JSONObject>>()
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val p = parts.optJSONObject(i) ?: continue
                            val t = p.optString("text")
                            if (t.isNotBlank()) textOut.append(t)
                            val fc = p.optJSONObject("functionCall")
                            if (fc != null) {
                                calls.add(fc.optString("name") to (fc.optJSONObject("args") ?: JSONObject()))
                            }
                        }
                    }
                    if (calls.isEmpty()) {
                        val reply = textOut.toString().trim()
                        if (reply.isNotBlank()) return true to reply
                        lastErr = "Empty reply from $candidateModel."
                        break
                    }
                    val modelParts = JSONArray()
                    if (textOut.isNotBlank()) modelParts.put(JSONObject().put("text", textOut.toString()))
                    for ((name, args) in calls) {
                        modelParts.put(
                            JSONObject().put("functionCall", JSONObject().put("name", name).put("args", args))
                        )
                    }
                    contents.put(JSONObject().put("role", "model").put("parts", modelParts))
                    val responseParts = JSONArray()
                    for ((name, args) in calls) {
                        val result = try {
                            onToolCall(name, args.toString())
                        } catch (e: Exception) {
                            "Tool error: ${e.message ?: "failed"}"
                        }
                        responseParts.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject().put("name", name).put("response", JSONObject().put("result", result))
                            )
                        )
                    }
                    contents.put(JSONObject().put("role", "user").put("parts", responseParts))
                }
            }
            return false to lastErr
        }

        // Multi-agent comparison

        fun extractComparisonItems(query: String): List<String> {
            val cleaned = query
                .replace(Regex("(?i)^\\s*(compare|ikumpara|pagkumparahin|difference between|which is better)\\s+"), "")
                .replace(Regex("(?i)\\b(specs?|prices?|presyo|reviews?|pros|cons|features?|details?|philippines|php|in)\\b"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            val parts = cleaned
                .split(Regex("(?i)\\s+(?:vs\\.?|versus|compared to|or|and|at)\\s+|\\s*,\\s*"))
                .map { it.trim().trim('?', '.', ':', ';') }
                .filter { it.length >= 2 }
                .distinctBy { it.lowercase() }
            return if (parts.size >= 2) parts.take(4) else emptyList()
        }

        suspend fun runMultiAgentCompare(
            context: Context,
            query: String,
            explicitItems: List<String> = emptyList()
        ): Pair<Boolean, String> = coroutineScope {
            val bridged = WebAiBridge.trySearch(context, query)
            if (bridged != null) return@coroutineScope true to bridged.reply
            val isLyricQuery = Regex("(?i)\\b(song|lyrics?|kanta|awit|title of|who sings|kumanta)\\b")
                .containsMatchIn(query)
            if (isLyricQuery) {
                return@coroutineScope runGroundedSearch(
                    context,
                    "Identify the exact song title, artist, release year, and matching lyric line for: $query",
                    tryBridge = false
                )
            }

            val items = (if (explicitItems.size >= 2) explicitItems else extractComparisonItems(query))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(4)

            if (items.size < 2) {
                return@coroutineScope runGroundedSearch(context, query, tryBridge = false)
            }

            val agentReports = items.mapIndexed { idx, item ->
                async(Dispatchers.IO) {
                    val researchPrompt = "Research Agent ${idx + 1}: Find accurate current details for \"$item\" in the Philippines. " +
                        "Include: (1) current price range in PHP (SRP and street price), (2) key specifications, " +
                        "(3) top 3 strengths, (4) top 3 weaknesses, and (5) availability/warranty notes."
                    val (ok, data) = runGroundedSearch(context, researchPrompt, tryBridge = false)
                    item to (if (ok) data else "Lookup note: $data")
                }
            }.awaitAll()

            val mergedEvidence = buildString {
                append("Original request: ").append(query).append("\n\n")
                for ((name, report) in agentReports) {
                    append("=== AGENT FINDINGS: ").append(name).append(" ===\n")
                    append(report).append("\n\n")
                }
                append("Synthesize all agent reports into a crisp comparison:\n")
                append("1. Markdown side-by-side table comparing Price (PHP), Key Specs, Strengths, and Weaknesses.\n")
                append("2. Notable extras (maintenance, warranty, resale, or ecosystem).\n")
                append("3. Best pick by priority (budget, daily use, top performance).")
            }

            runGroundedSearch(context, mergedEvidence, tryBridge = false)
        }

        // Grounded search

        suspend fun runGroundedSearch(
            context: Context,
            query: String,
            screenContext: String = "",
            includeHistory: Boolean = false,
            extraSystem: String = "",
            tryBridge: Boolean = true
        ): Pair<Boolean, String> {
            // All searches go to the Web AI bridge first.
            if (!isOnline(context)) {
                val cached = SearchCache.find(context, query)
                if (cached != null) return true to cached
                return false to "You are offline and no saved answer was found for that search."
            }
            if (tryBridge) {
                val bridged = WebAiBridge.trySearch(context, query)
                if (bridged != null) {
                    SearchCache.put(context, query, bridged.reply)
                    return true to bridged.reply
                }
            }
            val key = resolveGeminiKey(context)
            if (key.isBlank()) {
                return false to "No Gemini API key found. Open Settings > API Pool and tap Save."
            }
            val savedModel = normalizeModel(
                SecurePrefs.get(context, "llm_prefs")
                    .getString("model", DEFAULT_MODEL)
                    .orEmpty()
            )

            val queue = ArrayList<String>()
            cachedWorkingModel?.let { queue.add(it.trim().removePrefix("models/")) }
            queue.add(savedModel)
            queue.addAll(FALLBACK_MODELS)

            val tried = HashSet<String>()
            var discoveredAdded = false
            var lastErr = "Web search failed."

            val sysText = buildString {
                append("You are Maple, a concise Android assistant in San Rafael, Bulacan, Philippines. ")
                append(EhsKnowledge.EHS_SYSTEM_PROMPT_SUMMARY).append(' ')
                val upgrades = SelfUpgradeStore.buildPromptBlock(context)
                if (upgrades.isNotBlank()) append(upgrades).append(" ")
                val longMem = LongTermMemoryStore.buildPromptBlock(context, query, 6)
                if (longMem.isNotBlank()) append(longMem).append(" ")
                val opinionRule = OpinionContext.buildRuleBlock(context, query)
                if (opinionRule.isNotBlank()) append(opinionRule).append(" ")
                val packet = OpinionContext.buildPacket(context, query, liveSituation = screenContext)
                if (packet.isNotBlank()) append(packet).append(" ")
                append("Use PHP prices when relevant. Answer in English, Tagalog, or Taglish. ")
                if (extraSystem.isNotBlank()) {
                    append(extraSystem).append(" ")
                }
                append("If comparing 2 or more items, include a clear side-by-side table of PHP prices, specs, pros, cons, and best pick.")
                if (screenContext.isNotBlank()) {
                    append(" Screen snapshot: ")
                    append(screenContext)
                }
            }

            while (queue.isNotEmpty()) {
                val candidateModel = queue.removeAt(0).trim().removePrefix("models/")
                if (candidateModel.isEmpty() || !tried.add(candidateModel)) continue

                for (withSearchTool in listOf(true, false)) {
                    val contents = JSONArray()
                    if (includeHistory) {
                        val historySnapshot = synchronized(chatHistory) { chatHistory.takeLast(6) }
                        for ((role, msg) in historySnapshot) {
                            contents.put(
                                JSONObject()
                                    .put("role", if (role == "user") "user" else "model")
                                    .put("parts", JSONArray().put(JSONObject().put("text", msg)))
                            )
                        }
                    }
                    contents.put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", query)))
                    )
                    val body = JSONObject()
                        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
                        .put("contents", contents)
                    if (withSearchTool) {
                        body.put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))
                    }
                    val endpoint = "https://$GEMINI_HOST/v1beta/models/$candidateModel:generateContent?key=$key"
                    val (code, raw) = postJsonStatic(endpoint, body.toString(), null)
                    if (code in 200..299) {
                        cachedWorkingModel = candidateModel
                        val reply = extractGeminiTextAndSourcesStatic(raw)
                        if (reply.isNotBlank()) {
                            SearchCache.put(context, query, reply)
                            return true to reply
                        }
                    }
                    val msg = parseApiErrorMessageStatic(raw)
                    lastErr = "HTTP $code ($candidateModel${if (withSearchTool) "+search" else ""})${if (msg.isNotBlank()) ": $msg" else ""}"
                    if (code == 404) break
                }
                if (!discoveredAdded) {
                    discoveredAdded = true
                    findWorkingGenerateContentModel(key)?.let { found ->
                        val cleanFound = found.trim().removePrefix("models/")
                        if (cleanFound.isNotBlank() && !tried.contains(cleanFound)) queue.add(0, cleanFound)
                    }
                }
            }
            return false to lastErr
        }

        // HTTP & parsing helpers

        private fun postJsonStatic(url: String, payload: String, authHeader: String?): Pair<Int, String> {
            var conn: HttpURLConnection? = null
            return try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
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
            } finally {
                try {
                    conn?.disconnect()
                } catch (ignored: Exception) {
                }
            }
        }

        private fun extractGeminiTextAndSourcesStatic(raw: String): String {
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
                val urls = ArrayList<String>()
                if (chunks != null) {
                    for (i in 0 until chunks.length()) {
                        val uri = chunks.optJSONObject(i)?.optJSONObject("web")?.optString("uri").orEmpty()
                        if (uri.isNotBlank() && !urls.contains(uri) && urls.size < 4) {
                            urls.add(uri)
                        }
                    }
                }
                if (urls.isEmpty()) text else "$text\nSources: ${urls.joinToString(" ")}"
            } catch (ignored: Exception) {
                ""
            }
        }

        private fun parseApiErrorMessageStatic(raw: String): String {
            return try {
                val root = JSONObject(raw)
                root.optJSONObject("error")?.optString("message")
                    ?.takeIf { it.isNotBlank() }
                    ?: root.optJSONArray("error")?.optJSONObject(0)?.optJSONObject("error")?.optString("message").orEmpty()
            } catch (ignored: Exception) {
                raw.take(160)
            }
        }
    }
}
