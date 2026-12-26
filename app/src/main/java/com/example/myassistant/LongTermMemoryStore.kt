package com.example.myassistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Persistent long-term memory: compact, structured, tagged entries.
// Stored as one encrypted JSON blob (AES/GCM, Android Keystore).
object LongTermMemoryStore {
    private const val PREFS = "maple_long_term_memory"
    private const val KEY_DATA = "encrypted_memory_json"
    private const val KEY_IV = "encrypted_memory_iv"
    private const val KEYSTORE_ALIAS = "maple_long_term_memory_key"
    private const val MAX_ITEMS = 150

    const val CATEGORY_PEOPLE = "people"
    const val CATEGORY_GOALS = "goals"
    const val CATEGORY_PREFERENCES = "preferences"
    const val CATEGORY_OPEN_LOOPS = "open_loops"

    data class MemoryItem(
        val id: String,
        val category: String,
        val text: String,
        val keywords: List<String>,
        val subject: String = "",
        val updatedAt: Long = 0L
    )

    @Volatile
    private var cached: List<MemoryItem>? = null

    private val stopWords = setOf(
        "the", "a", "an", "and", "or", "but", "to", "of", "in", "on", "for", "with",
        "my", "me", "i", "is", "am", "are", "was", "were", "be", "been", "it", "this",
        "that", "at", "by", "from", "as", "about", "so", "if", "then", "than", "too",
        "very", "just", "not", "no", "yes", "do", "does", "did", "have", "has", "had",
        "will", "would", "can", "could", "should", "user", "users", "prefers", "prefer",
        "like", "likes", "wants", "want", "his", "her", "their", "they", "he", "she", "you"
    )

    fun normalizeCategory(raw: String): String {
        val lower = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
        return when {
            lower.contains("people") || lower.contains("person") || lower.contains("contact") ||
                lower.contains("relationship") -> CATEGORY_PEOPLE
            lower.contains("goal") || lower.contains("constraint") || lower.contains("plan") ->
                CATEGORY_GOALS
            lower.contains("open") || lower.contains("loop") || lower.contains("decision") ||
                lower.contains("pending") -> CATEGORY_OPEN_LOOPS
            else -> CATEGORY_PREFERENCES
        }
    }

    fun tokenize(text: String): List<String> {
        return Regex("[a-z0-9]+")
            .findAll(text.lowercase())
            .map { it.value }
            .filter { it.length >= 3 && it !in stopWords }
            .distinct()
            .toList()
    }

    fun extractKeywords(text: String): List<String> = tokenize(text).take(8)

    private fun jaccard(a: List<String>, b: List<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val sa = a.toSet()
        val sb = b.toSet()
        val inter = sa.count { it in sb }
        val union = sa.size + sb.size - inter
        return if (union <= 0) 0f else inter.toFloat() / union.toFloat()
    }

    @Synchronized
    fun getAll(context: Context): List<MemoryItem> {
        cached?.let { return it }
        val loaded = loadItems(context)
        cached = loaded
        return loaded
    }

    @Synchronized
    fun upsert(
        context: Context,
        category: String,
        text: String,
        keywords: List<String> = emptyList(),
        subject: String = ""
    ): MemoryItem? {
        val cleanText = text.trim().take(240)
        if (cleanText.length < 2) return null
        val cat = normalizeCategory(category)
        val cleanSubject = subject.trim().lowercase().take(60)
        val tags = (keywords + extractKeywords(cleanText))
            .map { it.trim().lowercase() }
            .filter { it.length >= 2 }
            .distinct()
            .take(10)
        val current = getAll(context).toMutableList()
        val newTokens = tokenize(cleanText)
        val matchIndex = current.indexOfFirst { item ->
            if (item.category != cat) return@indexOfFirst false
            val subjMatch = cleanSubject.isNotEmpty() &&
                item.subject.isNotBlank() &&
                item.subject.equals(cleanSubject, ignoreCase = true)
            val textSame = item.text.equals(cleanText, ignoreCase = true)
            val overlap = jaccard(newTokens, tokenize(item.text))
            val contains = item.text.contains(cleanText, ignoreCase = true) ||
                cleanText.contains(item.text, ignoreCase = true)
            subjMatch || textSame || (overlap >= 0.55f && (newTokens.size >= 3 || contains)) ||
                (contains && minOf(item.text.length, cleanText.length) >= 12)
        }
        val now = System.currentTimeMillis()
        val item = if (matchIndex >= 0) {
            val old = current[matchIndex]
            val mergedKeywords = (tags + old.keywords).distinct().take(10)
            val mergedSubject = if (cleanSubject.isNotEmpty()) cleanSubject else old.subject
            current[matchIndex] = MemoryItem(
                id = old.id,
                category = cat,
                text = cleanText,
                keywords = mergedKeywords,
                subject = mergedSubject,
                updatedAt = now
            )
            current[matchIndex]
        } else {
            val fresh = MemoryItem(
                id = UUID.randomUUID().toString(),
                category = cat,
                text = cleanText,
                keywords = tags,
                subject = cleanSubject,
                updatedAt = now
            )
            current.add(fresh)
            fresh
        }
        val trimmed = current
            .sortedByDescending { it.updatedAt }
            .take(MAX_ITEMS)
        saveItems(context, trimmed)
        cached = trimmed
        return item
    }

    @Synchronized
    fun removeById(context: Context, id: String): Boolean {
        val current = getAll(context).toMutableList()
        val removed = current.removeAll { it.id == id }
        if (removed) {
            saveItems(context, current)
            cached = current
        }
        return removed
    }

    @Synchronized
    fun removeMatching(context: Context, query: String): Int {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return 0
        val current = getAll(context).toMutableList()
        val before = current.size
        current.removeAll { item ->
            item.text.lowercase().contains(q) || item.keywords.any { it == q }
        }
        val count = before - current.size
        if (count > 0) {
            saveItems(context, current)
            cached = current
        }
        return count
    }

    fun search(context: Context, query: String, limit: Int = 8): List<MemoryItem> {
        val items = getAll(context)
        if (items.isEmpty()) return emptyList()
        val tokens = tokenize(query)
        if (tokens.isEmpty()) {
            return items.sortedByDescending { it.updatedAt }.take(limit)
        }
        val lowerQuery = query.lowercase()
        val scored = items.map { item ->
            var score = 0
            val haystack = (item.text + " " + item.subject + " " + item.keywords.joinToString(" ")).lowercase()
            for (tok in tokens) {
                if (item.keywords.contains(tok)) score += 3
                if (item.subject.isNotBlank() && item.subject.contains(tok)) score += 3
                if (haystack.contains(tok)) score += 2
            }
            if (item.subject.isNotBlank() && lowerQuery.contains(item.subject.lowercase())) score += 4
            item to score
        }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<MemoryItem, Int>> { it.second }.thenByDescending { it.first.updatedAt })
        return scored.take(limit).map { it.first }
    }

    fun matchPerson(context: Context, name: String): List<MemoryItem> {
        val clean = name.trim().lowercase()
        if (clean.length < 2) return emptyList()
        val parts = clean.split(Regex("\\s+")).filter { it.length >= 2 }
        return getAll(context).filter { item ->
            if (item.category != CATEGORY_PEOPLE) return@filter false
            val haystack = (item.subject + " " + item.text + " " + item.keywords.joinToString(" ")).lowercase()
            haystack.contains(clean) || parts.any { haystack.contains(it) }
        }.take(5)
    }

    fun buildPromptBlock(context: Context, query: String = "", limit: Int = 8): String {
        val items = getAll(context)
        if (items.isEmpty()) return ""
        val chosen = if (query.isBlank()) {
            items.sortedByDescending { it.updatedAt }.take(limit)
        } else {
            val found = search(context, query, limit)
            if (found.size >= limit) found
            else (found + items.sortedByDescending { it.updatedAt }).distinctBy { it.id }.take(limit)
        }
        if (chosen.isEmpty()) return ""
        return buildString {
            append("Structured long-term memory (compact facts):\n")
            for (item in chosen) {
                append("- [").append(item.category).append("] ").append(item.text)
                if (item.subject.isNotBlank() && !item.text.lowercase().contains(item.subject.lowercase())) {
                    append(" (").append(item.subject).append(")")
                }
                append('\n')
            }
        }.trim()
    }

    @Synchronized
    fun clear(context: Context) {
        cached = emptyList()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_DATA)
            .remove(KEY_IV)
            .apply()
    }

    private fun loadItems(context: Context): List<MemoryItem> {
        return try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val cipherB64 = prefs.getString(KEY_DATA, null) ?: return emptyList()
            val ivB64 = prefs.getString(KEY_IV, null) ?: return emptyList()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP))
            )
            val plain = cipher.doFinal(Base64.decode(cipherB64, Base64.NO_WRAP))
            val root = JSONObject(String(plain, Charsets.UTF_8))
            val arr = root.optJSONArray("items") ?: return emptyList()
            val out = ArrayList<MemoryItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val text = obj.optString("text").trim()
                if (text.isEmpty()) continue
                val kwArr = obj.optJSONArray("keywords")
                val keywords = ArrayList<String>()
                if (kwArr != null) {
                    for (j in 0 until kwArr.length()) {
                        val k = kwArr.optString(j).trim()
                        if (k.isNotEmpty()) keywords.add(k)
                    }
                }
                out.add(
                    MemoryItem(
                        id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                        category = normalizeCategory(obj.optString("category")),
                        text = text,
                        keywords = keywords,
                        subject = obj.optString("subject").trim(),
                        updatedAt = obj.optLong("updatedAt", 0L)
                    )
                )
            }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    private fun saveItems(context: Context, items: List<MemoryItem>) {
        try {
            val arr = JSONArray()
            for (item in items) {
                val kwArr = JSONArray()
                for (k in item.keywords) kwArr.put(k)
                arr.put(
                    JSONObject()
                        .put("id", item.id)
                        .put("category", item.category)
                        .put("text", item.text)
                        .put("keywords", kwArr)
                        .put("subject", item.subject)
                        .put("updatedAt", item.updatedAt)
                )
            }
            val jsonText = JSONObject()
                .put("version", 1)
                .put("items", arr)
                .toString()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val encrypted = cipher.doFinal(jsonText.toByteArray(Charsets.UTF_8))
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_DATA, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .apply()
        } catch (ignored: Exception) {
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(KEYSTORE_ALIAS, null)?.let { return it as SecretKey }
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }
}
