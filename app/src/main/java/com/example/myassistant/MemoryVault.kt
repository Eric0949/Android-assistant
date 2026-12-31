package com.example.myassistant

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

// Personal Memory Vault: local SQLite memory with keyword scoring.
// Zero extra Gradle dependencies. Sensitive entries are marked STEALTH and are
// hidden from prompts, popups, and speech when previews are hidden.
object MemoryVault {
    const val CATEGORY_PREFERENCE = "PREFERENCE"
    const val CATEGORY_WORK = "WORK"
    const val CATEGORY_ASSET = "ASSET"
    const val CATEGORY_CONTACT = "CONTACT"
    const val CATEGORY_SAFETY = "SAFETY"
    const val CATEGORY_GENERAL = "GENERAL"

    data class VaultMemory(
        val id: Long,
        val category: String,
        val content: String,
        val keywords: List<String>,
        val createdAt: Long,
        val pinned: Boolean,
        val sensitive: Boolean
    )

    private const val DB_NAME = "maple_memory.db"
    private const val DB_VERSION = 1
    private const val TABLE = "memories"

    private class VaultDb(context: Context) : SQLiteOpenHelper(
        context.applicationContext, DB_NAME, null, DB_VERSION
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS $TABLE (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "category TEXT NOT NULL, " +
                    "content TEXT NOT NULL, " +
                    "keywords TEXT NOT NULL DEFAULT '', " +
                    "created_at INTEGER NOT NULL, " +
                    "pinned INTEGER NOT NULL DEFAULT 0, " +
                    "sensitive INTEGER NOT NULL DEFAULT 0)"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_memories_created ON $TABLE(created_at)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Additive migrations only. Never drop saved memories.
            if (oldVersion < 1) onCreate(db)
        }
    }

    private fun db(context: Context): SQLiteDatabase? = try {
        VaultDb(context.applicationContext).writableDatabase
    } catch (ignored: Exception) {
        null
    }

    fun normalizeCategory(raw: String): String {
        val c = raw.trim().uppercase().replace('-', '_').replace(' ', '_')
        return when {
            c.contains("PREF") || c.contains("LIK") || c.contains("FAVORITE") -> CATEGORY_PREFERENCE
            c.contains("WORK") || c.contains("JOB") || c.contains("PROJECT") || c.contains("TRABAHO") ->
                CATEGORY_WORK
            c.contains("ASSET") || c.contains("TOOL") || c.contains("EQUIP") || c.contains("GAMIT") ->
                CATEGORY_ASSET
            c.contains("CONTACT") || c.contains("PERSON") || c.contains("PEOPLE") -> CATEGORY_CONTACT
            c.contains("SAFETY") || c.contains("HAZARD") || c.contains("PPE") -> CATEGORY_SAFETY
            else -> CATEGORY_GENERAL
        }
    }

    private fun guessCategory(content: String): String {
        val lower = content.lowercase()
        return when {
            Regex("\\b(safety|hazard|ppe|helmet|harness|unsafe|osh|dole)\\b").containsMatchIn(lower) ->
                CATEGORY_SAFETY
            Regex("\\b(work|office|shift|boss|project|meeting|client|deadline|trabaho)\\b").containsMatchIn(lower) ->
                CATEGORY_WORK
            Regex("\\b(asset|equipment|serial|device|machine|tool|inventory|gamit)\\b").containsMatchIn(lower) ->
                CATEGORY_ASSET
            Regex("\\b(contact|number|phone|email|address|contact person)\\b").containsMatchIn(lower) ->
                CATEGORY_CONTACT
            Regex("\\b(prefer|favorite|favourite|gusto|ayaw|always|never)\\b").containsMatchIn(lower) ->
                CATEGORY_PREFERENCE
            else -> CATEGORY_GENERAL
        }
    }

    private val STOP_WORDS = setOf(
        "the", "a", "an", "and", "or", "but", "to", "of", "in", "on", "at", "for", "with",
        "my", "me", "i", "is", "am", "are", "was", "were", "be", "it", "this", "that",
        "you", "your", "we", "our", "about", "from", "as", "by", "so", "if", "then",
        "na", "ang", "mga", "sa", "ko", "mo", "ka", "ito", "iyan", "ito", "yung", "ung"
    )

    fun tokenize(text: String): List<String> {
        return Regex("[a-z0-9]+")
            .findAll(text.lowercase())
            .map { it.value }
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .distinct()
            .toList()
    }

    private fun extractKeywords(content: String): List<String> = tokenize(content).take(10)

    @Synchronized
    fun save(
        context: Context,
        content: String,
        category: String = "",
        keywords: List<String> = emptyList(),
        pinned: Boolean = false,
        sensitive: Boolean = false
    ): VaultMemory? {
        val clean = content.trim().take(500)
        if (clean.length < 2) return null
        val cat = if (category.isBlank()) guessCategory(clean) else normalizeCategory(category)
        val tags = (keywords + extractKeywords(clean))
            .map { it.trim().lowercase() }
            .filter { it.length >= 2 }
            .distinct()
            .take(12)
        val now = System.currentTimeMillis()
        // Save inside STEALTH mode is marked sensitive by default.
        val secret = sensitive || MaplePersonaStore.getActiveModeBehavior().hideMessagePreviews
        return try {
            val database = db(context) ?: return null
            val values = ContentValues().apply {
                put("category", cat)
                put("content", clean)
                put("keywords", tags.joinToString(","))
                put("created_at", now)
                put("pinned", if (pinned) 1 else 0)
                put("sensitive", if (secret) 1 else 0)
            }
            val id = database.insert(TABLE, null, values)
            if (id <= 0L) null
            else VaultMemory(id, cat, clean, tags, now, pinned, secret)
        } catch (ignored: Exception) {
            null
        }
    }

    @Synchronized
    fun all(context: Context): List<VaultMemory> {
        val out = ArrayList<VaultMemory>()
        return try {
            val database = db(context) ?: return emptyList()
            database.query(
                TABLE,
                arrayOf("id", "category", "content", "keywords", "created_at", "pinned", "sensitive"),
                null, null, null, null, "pinned DESC, created_at DESC"
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        VaultMemory(
                            id = c.getLong(0),
                            category = normalizeCategory(c.getString(1)),
                            content = c.getString(2),
                            keywords = c.getString(3).split(",").map { it.trim() }.filter { it.isNotEmpty() },
                            createdAt = c.getLong(4),
                            pinned = c.getInt(5) != 0,
                            sensitive = c.getInt(6) != 0
                        )
                    )
                }
            }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    // Fast keyword scoring. Returns the most relevant memories first.
    @Synchronized
    fun searchRelevant(context: Context, query: String, limit: Int = 3): List<VaultMemory> {
        val items = all(context)
        if (items.isEmpty()) return emptyList()
        val tokens = tokenize(query)
        if (tokens.isEmpty()) {
            return items.sortedWith(
                compareByDescending<VaultMemory> { it.pinned }.thenByDescending { it.createdAt }
            ).take(limit)
        }
        val lowerQuery = query.lowercase()
        val scored = items.map { memory ->
            var score = 0
            val haystack = memory.content.lowercase()
            val keywordSet = memory.keywords.toSet()
            for (tok in tokens) {
                if (tok in keywordSet) score += 4
                if (haystack.contains(tok)) score += 2
                if (memory.category.equals(tok, ignoreCase = true)) score += 2
            }
            if (memory.pinned) score += 1
            memory to score
        }.filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<VaultMemory, Int>> { it.second }
                    .thenByDescending { it.first.createdAt }
            )
        return scored.take(limit).map { it.first }
    }

    @Synchronized
    fun forget(context: Context, query: String): Int {
        val clean = query.trim().lowercase()
        if (clean.length < 2) return 0
        val tokens = tokenize(clean)
        val matches = all(context).filter { memory ->
            val haystack = (memory.content + " " + memory.keywords.joinToString(" ")).lowercase()
            haystack.contains(clean) || (tokens.isNotEmpty() && tokens.all { haystack.contains(it) })
        }
        if (matches.isEmpty()) return 0
        return try {
            val database = db(context) ?: return 0
            var removed = 0
            for (m in matches) {
                removed += database.delete(TABLE, "id = ?", arrayOf(m.id.toString()))
            }
            removed
        } catch (ignored: Exception) {
            0
        }
    }

    // Builds a compact prompt block with the top 2-3 relevant memories.
    // Sensitive STEALTH memories are skipped when previews are hidden.
    fun buildPromptBlock(context: Context, query: String = "", limit: Int = 3): String {
        val safeLimit = limit.coerceIn(2, 3)
        val hide = try {
            MaplePersonaStore.getActiveModeBehavior().hideMessagePreviews
        } catch (ignored: Exception) {
            false
        }
        val found = searchRelevant(context, query, safeLimit + 3)
            .filter { !(hide && it.sensitive) }
            .take(safeLimit)
        if (found.isEmpty()) return ""
        return buildString {
            append("Personal memory vault (top facts):\n")
            for (m in found) {
                append("- [").append(m.category).append("] ").append(m.content.take(160)).append('\n')
            }
        }.trim()
    }

    // --- Voice helpers ---

    fun parseRememberCommand(text: String): Pair<String, String>? {
        val q = text.trim()
        val lower = q.lowercase()
        val prefixes = listOf(
            "remember that ", "remember that, ", "remember ", "please remember ",
            "tandaan mo na ", "tandaan mo na, ", "tandaan mo ", "tandaan ",
            "i-save mo na ", "i-save mo ", "isave mo ", "save this note ", "save note ",
            "save this ", "note this ", "note that "
        )
        for (prefix in prefixes) {
            if (lower.startsWith(prefix) && q.length > prefix.length) {
                val content = q.substring(prefix.length).trim().trimEnd('.', '!', ',')
                if (content.length >= 2) return content to guessCategory(content)
            }
        }
        return null
    }

    fun parseRecallQuery(text: String): String? {
        val q = text.trim()
        val lower = q.lowercase()
        val patterns = listOf(
            Regex("^(?:what did i save|what have i saved|what do you remember|what did i tell you) (?:about|on|regarding) (.+?)\\??$"),
            Regex("^(?:ano ang na-?save ko|ano ang natatandaan mo|ano ang alam mo) (?:tungkol sa |tungkol kay |about )?(.+?)\\??$"),
            Regex("^(?:recall|search memory|search my memory|memory search) (?:for |about )?(.+?)\\??$"),
            Regex("^(?:hanapin sa memory|hanapin mo sa memory) (.+?)\\??$")
        )
        for (p in patterns) {
            val m = p.find(lower) ?: continue
            val topic = m.groupValues[1].trim().trimEnd('.', '!', '?', ',')
            if (topic.isNotBlank()) return topic
        }
        if (lower.startsWith("what did i save") || lower.startsWith("what do you remember")) {
            return ""
        }
        return null
    }

    fun parseForgetQuery(text: String): String? {
        val q = text.trim()
        val lower = q.lowercase()
        val prefixes = listOf(
            "forget about ", "forget that ", "forget ", "kalimutan mo na ang ", "kalimutan mo ang ",
            "kalimutan mo ", "burahin mo ang ", "burahin mo ", "delete memory ", "delete from memory ",
            "remove memory "
        )
        for (p in prefixes) {
            if (lower.startsWith(p) && q.length > p.length) {
                val topic = q.substring(p.length).trim().trimEnd('.', '!', '?', ',')
                if (topic.length >= 2) return topic
            }
        }
        return null
    }

    fun isMemoryCommand(text: String): Boolean {
        return parseRememberCommand(text) != null ||
            parseRecallQuery(text) != null ||
            parseForgetQuery(text) != null
    }

    // Handles memory voice commands. Returns null when the text is not a memory command.
    fun handleVoiceCommand(context: Context, rawQuery: String): String? {
        val query = VoiceGlossary.apply(context, rawQuery).trim()
        if (query.isEmpty()) return null

        parseRememberCommand(query)?.let { (content, category) ->
            val saved = save(context, content, category)
            if (saved == null) return "I could not save that note."
            // Keep the existing fact stores in sync so old prompts still see the fact.
            try {
                MemoryStore.addFact(context, content)
                LongTermMemoryStore.upsert(context, "preferences", content)
            } catch (ignored: Exception) {
            }
            val behavior = MaplePersonaStore.getActiveModeBehavior()
            return if (behavior.hideMessagePreviews) "Saved to memory." else "Saved to memory: ${saved.content.take(80)}"
        }

        parseRecallQuery(query)?.let { topic ->
            val found = if (topic.isBlank()) {
                all(context).filter { !(MaplePersonaStore.getActiveModeBehavior().hideMessagePreviews && it.sensitive) }
                    .take(3)
            } else {
                searchRelevant(context, topic, 3).filter {
                    !(MaplePersonaStore.getActiveModeBehavior().hideMessagePreviews && it.sensitive)
                }
            }
            if (found.isEmpty()) return "I have nothing saved about that."
            return "From memory: " + found.joinToString("; ") { it.content.take(120) }
        }

        parseForgetQuery(query)?.let { topic ->
            val removed = forget(context, topic)
            return if (removed > 0) "Forgot $removed memory item${if (removed == 1) "" else "s"}."
            else "I have nothing saved about that."
        }
        return null
    }
}
