package com.example.myassistant

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

// Runs after a conversation turn ends, off the main thread, with zero voice lag.
// Extracts compact structured facts as JSON, then dedupes and overwrites old facts.
object MemoryExtractor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastRunAt = AtomicLong(0L)
    private const val MIN_INTERVAL_MS = 2500L

    fun scheduleExtract(context: Context, userText: String, assistantReply: String) {
        val cleanUser = userText.trim()
        if (cleanUser.length < 3) return
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val prev = lastRunAt.get()
        if (now - prev < MIN_INTERVAL_MS && !lastRunAt.compareAndSet(prev, now)) return
        lastRunAt.set(now)
        scope.launch {
            try {
                extractNow(app, cleanUser, assistantReply.trim())
            } catch (_: Exception) {
            }
        }
    }

    suspend fun extractNow(context: Context, userText: String, assistantReply: String) {
        for ((category, text) in heuristicFacts(userText)) {
            LongTermMemoryStore.upsert(context, category, text)
        }
        if (!LlmClient.isOnline(context)) return
        val key = LlmClient.resolveGeminiKey(context)
        if (key.isBlank()) return
        val extracted = extractWithGemini(context, key, userText, assistantReply)
        for (item in extracted) {
            LongTermMemoryStore.upsert(
                context,
                item.optString("category"),
                item.optString("text"),
                optKeywords(item),
                item.optString("subject")
            )
        }
        // Open loops can be resolved by a later turn ("I decided on B").
        val lower = userText.lowercase()
        if (lower.contains("decided") || lower.contains("picked") || lower.contains("chose") ||
            lower.contains("no longer") || lower.contains("cancelled") || lower.contains("canceled")
        ) {
            val loops = LongTermMemoryStore.getAll(context)
                .filter { it.category == LongTermMemoryStore.CATEGORY_OPEN_LOOPS }
            for (loop in loops) {
                val loopTokens = LongTermMemoryStore.tokenize(loop.text).toSet()
                val userTokens = LongTermMemoryStore.tokenize(userText).toSet()
                if (loopTokens.any { it in userTokens }) {
                    LongTermMemoryStore.upsert(
                        context,
                        LongTermMemoryStore.CATEGORY_OPEN_LOOPS,
                        "Resolved: ${loop.text.removePrefix("Deciding: ").removePrefix("Waiting on: ")}",
                        loop.keywords,
                        loop.subject
                    )
                }
            }
        }
    }

    private fun optKeywords(obj: JSONObject): List<String> {
        val arr = obj.optJSONArray("keywords") ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val k = arr.optString(i).trim()
            if (k.isNotEmpty()) out.add(k)
        }
        return out
    }

    private fun heuristicFacts(userText: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        fun grab(category: String, regex: String, format: (MatchGroupCollection) -> String) {
            val m = Regex(regex, RegexOption.IGNORE_CASE).find(userText) ?: return
            val text = format(m.groups).trim().trimEnd('.', ',', '!', '?', ';')
            if (text.length >= 3) out.add(category to text)
        }
        grab("preferences", "\\bmy name is\\s+([A-Za-z][A-Za-z .'-]{1,40})") {
            "Name: ${it[1]?.value?.trim()}"
        }
        grab("preferences", "\\b(?:i prefer|i like|i love|i hate|i dislike)\\s+([^.!?;\\n]{3,120})") {
            val phrase = it[0]?.value?.trim().orEmpty()
            phrase.replaceFirstChar { c -> c.uppercaseChar() }
        }
        grab("goals", "\\b(?:i(?:'m| am)? saving(?: up)? for|i(?:'m| am)? saving to buy)\\s+([^.!?;\\n]{2,100})") {
            "Saving for ${it[1]?.value?.trim()}"
        }
        grab("goals", "\\b(?:i want to|i plan to|i need to|i aim to)\\s+([^.!?;\\n]{3,120})") {
            "Wants to ${it[1]?.value?.trim()}"
        }
        Regex("\\b([A-Z][a-z]{1,20})\\s+is\\s+my\\s+(coworker|boss|friend|best friend|brother|sister|mom|mother|dad|father|girlfriend|boyfriend|wife|husband|classmate|neighbor|neighbour|manager)",
            RegexOption.IGNORE_CASE).findAll(userText).forEach { m ->
            val name = m.groupValues[1].trim()
            val rel = m.groupValues[2].lowercase()
            out.add("people" to "$name - $rel")
        }
        grab("open_loops", "\\b(?:i(?:'m| am)?\\s+)?(?:deciding|choosing|thinking)\\s+between\\s+([^.!?;\\n]{3,120})") {
            "Deciding between ${it[1]?.value?.trim()}"
        }
        grab("open_loops", "\\b(?:i(?:'m| am)?\\s+)?waiting\\s+(?:on|for)\\s+([^.!?;\\n]{3,120})") {
            "Waiting on ${it[1]?.value?.trim()}"
        }
        return out.distinctBy { it.first + "|" + it.second.lowercase() }.take(6)
    }

    private suspend fun extractWithGemini(
        context: Context,
        key: String,
        userText: String,
        assistantReply: String
    ): List<JSONObject> {
        val prefs = context.getSharedPreferences("llm_prefs", Context.MODE_PRIVATE)
        val model = LlmClient.normalizeModel(prefs.getString("model", LlmClient.DEFAULT_MODEL).orEmpty())
        val prompt = buildString {
            append("Read this short conversation and extract NEW compact long-term memories about the USER only.\n")
            append("Return ONLY a JSON array. Each item: {\"category\":\"people|goals|preferences|open_loops\",\"text\":\"short fact\",\"keywords\":[\"tag\"],\"subject\":\"person name or empty\"}.\n")
            append("Rules: people = contacts and relationships (example: \"Alex - coworker, tends to ask for last-minute shifts\"); ")
            append("goals = goals and constraints (example: \"Saving for a new laptop; keep weekend spends low\"); ")
            append("preferences = reply style, language, tone, likes; ")
            append("open_loops = decisions or follow-ups to check later (example: \"Deciding between Job Offer A and B - waiting on schedule\").\n")
            append("Skip small talk, one-time commands, and anything already generic. Max 4 items. Return [] if nothing new.\n\n")
            append("User: ").append(userText.take(1200)).append('\n')
            append("Maple: ").append(assistantReply.take(800)).append('\n')
        }
        val host = "generativelanguage" + ".googleapis.com"
        val endpoint = "https://$host/v1beta/models/${model.removePrefix("models/")}:generateContent?key=$key"
        val body = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
            )
            .put(
                "generationConfig",
                JSONObject().put("temperature", 0.1).put("maxOutputTokens", 500)
            )
        val text = try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 8000
                readTimeout = 15000
                doOutput = true
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) return emptyList()
            val raw = conn.inputStream.bufferedReader().use { it.readText() }
            val parts = JSONObject(raw)
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
            buildString {
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        append(parts.optJSONObject(i)?.optString("text").orEmpty())
                    }
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        return try {
            val arr = JSONArray(text.substring(start, end + 1))
            val out = ArrayList<JSONObject>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optString("text").trim().length >= 3) out.add(obj)
                if (out.size >= 4) break
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }
}
