package com.example.myassistant

import android.content.Context
import org.json.JSONArray

// Echo Memory: a local, editable, pinnable relationship and context graph.
// Links people -> projects -> promises -> dates on the phone only.
object EchoMemoryGraph {
    private const val PREFS = "maple_echo_prefs"
    private const val KEY_PINS = "pinned_node_ids"

    enum class NodeType(val label: String) {
        PERSON("Person"),
        PROJECT("Project"),
        PROMISE("Promise"),
        DATE("Date")
    }

    data class Node(
        val id: String,
        val memoryId: String,
        val type: NodeType,
        val label: String,
        val detail: String,
        val pinned: Boolean,
        val updatedAt: Long
    )

    private val dateRegex = Regex(
        "(?i)\\b(by|on|before|until|this|next)\\s+" +
            "(monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|month|" +
            "jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\b|" +
            "(?i)\\b(tomorrow|today|tonight)\\b|(?i)\\b\\d{1,2}/\\d{1,2}(?:/\\d{2,4})?\\b"
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun pinnedIds(context: Context): Set<String> {
        return try {
            val arr = JSONArray(prefs(context).getString(KEY_PINS, "[]").orEmpty())
            val out = HashSet<String>()
            for (i in 0 until arr.length()) out.add(arr.optString(i))
            out
        } catch (ignored: Exception) {
            emptySet()
        }
    }

    private fun savePins(context: Context, ids: Set<String>) {
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY_PINS, arr.toString()).apply()
    }

    fun pin(context: Context, nodeId: String) {
        val ids = pinnedIds(context).toMutableSet()
        ids.add(nodeId)
        savePins(context, ids)
    }

    fun unpin(context: Context, nodeId: String) {
        val ids = pinnedIds(context).toMutableSet()
        ids.remove(nodeId)
        savePins(context, ids)
    }

    fun buildGraph(context: Context): List<Node> {
        val pins = pinnedIds(context)
        val out = ArrayList<Node>()
        for (item in LongTermMemoryStore.getAll(context)) {
            val type = when (item.category) {
                LongTermMemoryStore.CATEGORY_PEOPLE -> NodeType.PERSON
                LongTermMemoryStore.CATEGORY_OPEN_LOOPS -> NodeType.PROMISE
                LongTermMemoryStore.CATEGORY_GOALS -> NodeType.PROJECT
                else -> NodeType.PROJECT
            }
            val label = item.subject.ifBlank {
                when (type) {
                    NodeType.PERSON -> extractPerson(item.text) ?: "Person"
                    NodeType.PROMISE -> "Promise"
                    NodeType.PROJECT -> "Note"
                    NodeType.DATE -> "Date"
                }
            }.replaceFirstChar { it.uppercase() }
            out.add(
                Node(
                    id = item.id,
                    memoryId = item.id,
                    type = type,
                    label = label,
                    detail = item.text,
                    pinned = pins.contains(item.id),
                    updatedAt = item.updatedAt
                )
            )
            dateRegex.find(item.text)?.value?.let { dateText ->
                out.add(
                    Node(
                        id = "date_${item.id}",
                        memoryId = item.id,
                        type = NodeType.DATE,
                        label = dateText,
                        detail = "Linked to: ${item.text.take(80)}",
                        pinned = pins.contains("date_${item.id}"),
                        updatedAt = item.updatedAt
                    )
                )
            }
        }
        return out.sortedWith(compareByDescending<Node> { it.pinned }.thenByDescending { it.updatedAt })
    }

    private fun extractPerson(text: String): String? {
        val m = Regex("^\\s*([A-Z][a-zA-Z]{1,20})\\b").find(text) ?: return null
        return m.groupValues[1]
    }

    // Editable: replace the text of one graph node and keep its pin.
    fun updateNode(context: Context, memoryId: String, newText: String): Boolean {
        val clean = newText.trim()
        if (clean.length < 2) return false
        val old = LongTermMemoryStore.getAll(context).firstOrNull { it.id == memoryId } ?: return false
        val wasPinned = pinnedIds(context).contains(memoryId)
        // Save the new node first so the old one is never lost on failure.
        val updated = LongTermMemoryStore.upsert(context, old.category, clean, old.keywords, old.subject)
            ?: return false
        if (updated.id != memoryId) {
            LongTermMemoryStore.removeById(context, memoryId)
        }
        if (wasPinned) {
            if (updated.id != memoryId) unpin(context, memoryId)
            pin(context, updated.id)
        }
        return true
    }

    // Editable: add a new note to the graph.
    fun addNode(context: Context, type: NodeType, text: String): Node? {
        val clean = text.trim()
        if (clean.length < 2) return null
        val category = when (type) {
            NodeType.PERSON -> LongTermMemoryStore.CATEGORY_PEOPLE
            NodeType.PROMISE -> LongTermMemoryStore.CATEGORY_OPEN_LOOPS
            NodeType.PROJECT -> LongTermMemoryStore.CATEGORY_GOALS
            NodeType.DATE -> LongTermMemoryStore.CATEGORY_OPEN_LOOPS
        }
        val item = LongTermMemoryStore.upsert(context, category, clean) ?: return null
        return Node(item.id, item.id, type, type.label, item.text, false, item.updatedAt)
    }

    fun deleteNode(context: Context, memoryId: String) {
        unpin(context, memoryId)
        unpin(context, "date_$memoryId")
        LongTermMemoryStore.removeById(context, memoryId)
    }

    // Proactive local suggestions: open loops, past regrets, repeat senders.
    fun suggestions(context: Context): List<String> {
        val out = ArrayList<String>()
        val all = LongTermMemoryStore.getAll(context)
        val loops = all.filter {
            it.category == LongTermMemoryStore.CATEGORY_OPEN_LOOPS &&
                !it.text.startsWith("Resolved:", ignoreCase = true)
        }
        for (loop in loops.take(2)) {
            out.add("You mentioned \"${loop.text.take(90)}\" — want me to draft it or set a reminder?")
        }
        val regret = all.firstOrNull {
            val t = it.text.lowercase()
            (t.contains("regret") && (t.contains("buy") || t.contains("tech") || t.contains("spend") || t.contains("payday")))
        }
        if (regret != null) {
            out.add("Reminder: you usually regret buying tech right before payday. Wait 48 hours?")
        } else {
            val paydayRegret = all.firstOrNull { it.text.lowercase().contains("regret") }
            if (paydayRegret != null) out.add("Reminder: ${paydayRegret.text.take(100)}")
        }
        val messages = ContextBriefingManager.recentMessages(context, 20)
            .filter { it.sender != "Battery" && it.sender != "Briefing" && it.sender != "Morning briefing" }
        val topSender = messages.groupingBy { it.sender }.eachCount().maxByOrNull { it.value }
        if (topSender != null && topSender.value >= 3 && topSender.key.isNotBlank()) {
            out.add("Last ${topSender.value} saved messages were from ${topSender.key} — switch Autopilot to VIP-only?")
        }
        return out
    }

    fun buildPromptBlock(context: Context): String {
        val nodes = buildGraph(context)
        if (nodes.isEmpty()) return ""
        val lines = nodes.take(10).joinToString("; ") { n ->
            "${n.type.label}: ${n.label} - ${n.detail.take(80)}"
        }
        val hints = suggestions(context).take(2)
        val sb = StringBuilder("Echo Memory Graph (local, editable by the user): $lines. ")
        if (hints.isNotEmpty()) {
            sb.append("Open context hints: ").append(hints.joinToString(" ")).append(" ")
        }
        return sb.toString()
    }
}
