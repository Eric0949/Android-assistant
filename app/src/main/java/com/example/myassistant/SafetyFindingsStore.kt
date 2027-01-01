package com.example.myassistant

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicLong

// Holds detected SAFETY and ENVIRONMENTAL findings for inline cards and the
// scrollable pop-up. Each card has a unique ID, and each save inserts a new
// report row and checklist item so batch saves never overwrite each other.
object SafetyFindingsStore {
    data class Card(
        val id: String,
        val batchId: String,
        val number: Int,
        val total: Int,
        val category: String,
        val finding: String,
        val severity: String,
        val regulation: String,
        val impact: String,
        val correctiveAction: String,
        val saved: Boolean = false,
        val savedLabel: String = ""
    ) {
        fun toEnvFinding(): SafetyEnvAnalyzer.EnvFinding = SafetyEnvAnalyzer.EnvFinding(
            category = category,
            finding = finding,
            severity = severity,
            regulation = regulation,
            impact = impact,
            correctiveAction = correctiveAction
        )
    }

    val batches = mutableStateMapOf<String, List<Card>>()

    var activeBatchId by mutableStateOf("")
        private set
    var latestDetectionBatchId by mutableStateOf("")
        private set
    var popupVisible by mutableStateOf(false)
        private set
    var popupFilter by mutableStateOf("ALL")
        private set
    var revision by mutableStateOf(0)
        private set

    private val seq = AtomicLong(0L)

    fun newBatchId(prefix: String = "SE"): String =
        "$prefix-${System.currentTimeMillis()}-${seq.incrementAndGet()}"

    // Publishes a detected batch. The first finding can already be saved by the
    // analyzer; other cards stay open for individual or batch saving.
    fun publish(
        findings: List<SafetyEnvAnalyzer.EnvFinding>,
        savedReportIds: List<Long?> = emptyList(),
        savedChecklistIndexes: List<Int?> = emptyList()
    ): String {
        if (findings.isEmpty()) return ""
        val batchId = newBatchId()
        val total = findings.size
        val cards = findings.mapIndexed { index, finding ->
            val reportId = savedReportIds.getOrNull(index)
            val checklistIndex = savedChecklistIndexes.getOrNull(index)
            val saved = reportId != null || checklistIndex != null
            val label = when {
                reportId != null -> "Saved #$reportId"
                checklistIndex != null -> "Saved checklist #$checklistIndex"
                else -> ""
            }
            Card(
                id = "$batchId-${index + 1}",
                batchId = batchId,
                number = index + 1,
                total = total,
                category = finding.category,
                finding = finding.finding,
                severity = finding.severity,
                regulation = finding.regulation,
                impact = finding.impact,
                correctiveAction = finding.correctiveAction,
                saved = saved,
                savedLabel = label
            )
        }
        batches[batchId] = cards
        activeBatchId = batchId
        latestDetectionBatchId = batchId
        revision += 1
        return batchId
    }

    fun cardsFor(batchId: String): List<Card> = batches[batchId].orEmpty()

    fun openPopup(batchId: String) {
        if (batchId.isBlank() || batches[batchId].isNullOrEmpty()) return
        activeBatchId = batchId
        popupFilter = "ALL"
        popupVisible = true
    }

    // Shows existing checklist items in the same numbered pop-up.
    fun openChecklistPopup(context: Context): Boolean {
        val items = InspectionChecklist.items(context)
        if (items.isEmpty()) return false
        val batchId = newBatchId("CHK")
        val total = items.size
        val cards = items.mapIndexed { pos, item ->
            Card(
                id = "$batchId-${pos + 1}",
                batchId = batchId,
                number = pos + 1,
                total = total,
                category = item.category,
                finding = item.finding,
                severity = item.severity,
                regulation = item.regulation,
                impact = item.impact,
                correctiveAction = item.correctiveAction,
                saved = true,
                savedLabel = "Checklist #${item.index}"
            )
        }
        batches[batchId] = cards
        activeBatchId = batchId
        popupFilter = "ALL"
        popupVisible = true
        revision += 1
        return true
    }

    fun closePopup() {
        popupVisible = false
    }

    fun setFilter(category: String) {
        popupFilter = category
    }

    private fun findBatchForCard(cardId: String): String? {
        for ((batchId, cards) in batches) {
            if (cards.any { it.id == cardId }) return batchId
        }
        return null
    }

    // Saves one card as a new report row and checklist item. The unique card ID
    // keeps the saved state separate for every finding in the batch.
    fun saveCard(context: Context, cardId: String): String {
        val batchId = findBatchForCard(cardId) ?: return "Finding not found."
        val card = batches[batchId]?.firstOrNull { it.id == cardId } ?: return "Finding not found."
        if (card.saved) return card.savedLabel.ifBlank { "Already saved." }
        val outcome = SafetyEnvAnalyzer.saveFinding(context, card.toEnvFinding())
        val reportId = outcome.reportId
        val checklistIndex = outcome.checklistIndex
        val saved = reportId != null || checklistIndex != null
        val label = when {
            reportId != null -> "Saved #$reportId"
            checklistIndex != null -> "Saved checklist #$checklistIndex"
            else -> "Could not save this finding."
        }
        batches[batchId] = batches[batchId].orEmpty().map { existing ->
            if (existing.id == cardId) {
                existing.copy(saved = saved, savedLabel = if (saved) label else "")
            } else existing
        }
        if (saved) revision += 1
        return label
    }

    // Saves every unsaved card in the batch. Each card gets its own unique row.
    fun saveAll(context: Context, batchId: String): String {
        val cards = batches[batchId].orEmpty()
        val pending = cards.filter { !it.saved }
        if (pending.isEmpty()) return "All findings are already saved."
        var savedCount = 0
        var failed = 0
        for (card in pending) {
            val label = saveCard(context, card.id)
            if (label.startsWith("Saved")) savedCount++ else failed++
        }
        return when {
            failed == 0 -> "Saved $savedCount findings to the report."
            savedCount == 0 -> "Could not save the findings. Try again."
            else -> "Saved $savedCount findings. $failed failed."
        }
    }
}
