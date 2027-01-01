package com.example.myassistant

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

// Voice-to-inspection checklist. Speak items during a site walk, snap photos,
// then export everything into one PDF report.
object InspectionChecklist {
    data class Item(
        val index: Int,
        val finding: String,
        val severity: String,
        val photoPath: String?,
        val category: String = SafetyEnvReference.CATEGORY_SAFETY,
        val regulation: String = "",
        val impact: String = "",
        val correctiveAction: String = "",
        val id: String = "",
        val itemNumber: Int = index,
        val reference: String = regulation
    )

    private const val PREFS = "maple_inspection_checklist"
    private const val KEY_ITEMS = "items_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun items(context: Context, category: String = ""): List<Item> {
        val all = itemsRaw(context)
        val clean = category.trim().uppercase()
        if (clean.isBlank() || clean == "ALL") return all
        return all.filter { it.category.equals(clean, ignoreCase = true) }
    }

    private fun itemsRaw(context: Context): List<Item> {
        return try {
            val raw = prefs(context).getString(KEY_ITEMS, null) ?: return emptyList()
            val arr = JSONArray(raw)
            val out = ArrayList<Item>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val finding = obj.optString("f").trim()
                if (finding.isEmpty()) continue
                val idx = obj.optInt("i", out.size + 1)
                val reg = obj.optString("r").orEmpty()
                out.add(
                    Item(
                        index = idx,
                        finding = finding,
                        severity = obj.optString("s", SafetyReportManager.SEVERITY_MEDIUM),
                        photoPath = obj.optString("p").takeIf { it.isNotBlank() },
                        category = obj.optString("c", SafetyEnvReference.CATEGORY_SAFETY)
                            .ifBlank { SafetyEnvReference.CATEGORY_SAFETY },
                        regulation = reg,
                        impact = obj.optString("imp").orEmpty(),
                        correctiveAction = obj.optString("ca").orEmpty(),
                        id = obj.optString("id").ifBlank { "legacy-$idx-${finding.hashCode()}" },
                        itemNumber = obj.optInt("n", idx),
                        reference = obj.optString("ref").ifBlank { reg }
                    )
                )
            }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    private fun save(context: Context, list: List<Item>) {
        try {
            val arr = JSONArray()
            for (item in list) {
                arr.put(
                    JSONObject()
                        .put("i", item.index)
                        .put("f", item.finding)
                        .put("s", item.severity)
                        .put("p", item.photoPath.orEmpty())
                        .put("c", item.category)
                        .put("r", item.regulation)
                        .put("imp", item.impact)
                        .put("ca", item.correctiveAction)
                        .put("id", item.id)
                        .put("n", item.itemNumber)
                        .put("ref", item.reference)
                )
            }
            prefs(context).edit().putString(KEY_ITEMS, arr.toString()).apply()
        } catch (ignored: Exception) {
        }
    }

    private fun detectSeverity(text: String): String {
        val lower = text.lowercase()
        return when {
            lower.contains("critical") -> SafetyReportManager.SEVERITY_CRITICAL
            lower.contains("high risk") || lower.contains("high") -> SafetyReportManager.SEVERITY_HIGH
            lower.contains("medium") -> SafetyReportManager.SEVERITY_MEDIUM
            lower.contains("low risk") || lower.contains("low") -> SafetyReportManager.SEVERITY_LOW
            else -> SafetyReportManager.SEVERITY_MEDIUM
        }
    }

    @Synchronized
    fun add(
        context: Context,
        index: Int?,
        finding: String,
        severity: String = "",
        category: String = "",
        regulation: String = "",
        impact: String = "",
        correctiveAction: String = "",
        reference: String = ""
    ): Item {
        val list = itemsRaw(context).toMutableList()
        val nextIndex = index ?: ((list.maxOfOrNull { it.index } ?: 0) + 1)
        val auto = SafetyEnvAnalyzer.analyze(finding).primary
        val cleanFinding = finding.trim().take(500)
        val sev = severity.ifBlank { auto?.severity ?: detectSeverity(finding) }
        val cat = category.ifBlank { auto?.category ?: SafetyEnvReference.CATEGORY_SAFETY }
        val resolvedRef = reference.ifBlank { regulation.ifBlank { auto?.regulation.orEmpty() } }
        val uniqueId = "EHS-${System.currentTimeMillis()}-$nextIndex-${UUID.randomUUID().toString().take(6)}"
        val item = Item(
            index = nextIndex,
            finding = cleanFinding,
            severity = sev,
            photoPath = null,
            category = cat,
            regulation = resolvedRef,
            impact = impact.ifBlank { auto?.impact.orEmpty() },
            correctiveAction = correctiveAction.ifBlank { auto?.correctiveAction.orEmpty() },
            id = uniqueId,
            itemNumber = nextIndex,
            reference = resolvedRef
        )
        val existing = list.indexOfFirst { it.index == nextIndex }
        if (existing >= 0) {
            val old = list[existing]
            val updated = old.copy(
                finding = item.finding,
                severity = item.severity,
                category = item.category,
                regulation = item.regulation,
                impact = item.impact,
                correctiveAction = item.correctiveAction,
                reference = item.reference,
                id = old.id.ifBlank { uniqueId },
                itemNumber = old.itemNumber
            )
            list[existing] = updated
            list.sortBy { it.index }
            save(context, list)
            return updated
        }
        list.add(item)
        list.sortBy { it.index }
        save(context, list)
        return item
    }

    // Adds a detected safety/environmental finding to the checklist.
    @Synchronized
    fun addFromAnalysis(context: Context, finding: SafetyEnvAnalyzer.EnvFinding): Item {
        return add(
            context = context,
            index = null,
            finding = finding.finding,
            severity = finding.severity,
            category = finding.category,
            regulation = finding.regulation,
            impact = finding.impact,
            correctiveAction = finding.correctiveAction,
            reference = finding.regulation
        )
    }

    // Saves a batch in order. Each item gets a unique ID and sequential itemNumber.
    @Synchronized
    fun addAllFromAnalysis(context: Context, findings: List<SafetyEnvAnalyzer.EnvFinding>): List<Item> =
        findings.map { addFromAnalysis(context, it) }

    // Attach the next photo to the newest checklist item that has no photo yet.
    @Synchronized
    fun attachPhoto(context: Context, jpegBytes: ByteArray?): Boolean {
        if (jpegBytes == null || jpegBytes.isEmpty()) return false
        val list = items(context).toMutableList()
        val pos = list.indexOfLast { it.photoPath.isNullOrBlank() }
        if (pos < 0) return false
        val path = SafetyReportManager.saveThumbnail(context, jpegBytes, "checklist") ?: return false
        list[pos] = list[pos].copy(photoPath = path)
        save(context, list)
        return true
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_ITEMS).apply()
    }

    fun summarize(context: Context, category: String = ""): String {
        val list = items(context, category)
        val label = if (category.isBlank() || category.equals("ALL", true)) "" else " [$category]"
        if (list.isEmpty()) return "The inspection checklist$label is empty. Say item 1, loose guardrail near stairs, high risk."
        val sb = StringBuilder("Safety & Env inspection checklist$label (${list.size} items):\n")
        for (item in list) {
            val photo = if (item.photoPath.isNullOrBlank()) "no photo" else "photo attached"
            sb.append("${item.itemNumber}. [${item.category}/${item.severity}] ${item.finding}")
            val ref = item.reference.ifBlank { item.regulation }
            if (ref.isNotBlank()) sb.append(" - $ref")
            sb.append(" ($photo)\n")
        }
        sb.append("Say finish checklist to make the PDF report.")
        return sb.toString().trim()
    }

    // Voice and text commands. Returns null when the text is not a checklist command.
    fun handleCommand(context: Context, rawQuery: String): String? {
        val q = rawQuery.trim()
        val lower = q.lowercase().trim('.', '!', '?', ',')
        val isCheck = lower == "checklist" || lower.startsWith("checklist ") ||
            lower.startsWith("item ") || lower.startsWith("finish inspection") ||
            lower.startsWith("finish checklist") || lower.startsWith("export checklist") ||
            lower.startsWith("clear checklist") || lower.startsWith("add checklist")
        if (!isCheck) return null
        if (lower == "clear checklist" || lower == "checklist clear") {
            clear(context)
            return "Inspection checklist cleared."
        }
        if (lower == "checklist" || lower == "checklist summary" ||
            lower == "show checklist" || lower == "read checklist"
        ) {
            return summarize(context)
        }
        val filterCat = when {
            lower.contains("environmental") || lower.contains(" env") -> SafetyEnvReference.CATEGORY_ENVIRONMENTAL
            lower.contains("safety findings") || lower.contains("safety checklist") -> SafetyEnvReference.CATEGORY_SAFETY
            else -> ""
        }
        if (filterCat.isNotBlank() && (lower.contains("checklist") || lower.contains("findings"))) {
            return summarize(context, filterCat)
        }
        if (lower.contains("export") || lower.contains("finish") ||
            lower.contains("report") || lower.contains("pdf")
        ) {
            val (_, msg) = exportPdf(context)
            return msg
        }
        if (lower.startsWith("add checklist ")) {
            val text = q.substring("add checklist ".length).trim()
            if (text.isEmpty()) return "Say the finding after add checklist."
            val reply = SafetyEnvAnalyzer.recordFinding(context, text, source = "checklist")
            return reply
        }
        Regex("(?i)^(?:checklist\\s+)?item\\s*(\\d+)?[\\s,:.-]+(.+)$").find(q)?.let { m ->
            val num = m.groupValues[1].toIntOrNull()
            val text = m.groupValues[2].trim()
            if (text.isNotEmpty()) {
                val item = add(context, num, text)
                return "Checklist item ${item.index} saved: ${item.finding} (${item.severity}). " +
                    (if (item.category == SafetyEnvReference.CATEGORY_ENVIRONMENTAL) "Category: ENVIRONMENTAL. " else "Category: SAFETY. ") +
                    (if (item.regulation.isNotBlank()) "Regulation: ${item.regulation}. " else "")
            }
        }
        return null
    }

    // Exports checklist findings as CSV, optionally filtered by category.
    fun exportCsv(context: Context, category: String = ""): Pair<File?, String> {
        val cleanCat = category.trim().uppercase()
        val list = items(context, cleanCat)
        if (list.isEmpty()) return null to "The inspection checklist is empty."
        return try {
            val date = SafetyReportManager.todayKey()
            val suffix = if (cleanCat.isBlank() || cleanCat == "ALL") "" else "_${cleanCat.lowercase()}"
            val file = File(SafetyReportManager.reportsDir(context), "maple-ehs-report-${date}${suffix}.csv")
            val sb = StringBuilder()
            sb.append("Item ID,Item Number,Index,Category,Severity,Finding,Reference,Regulation,Hazard/Impact,Corrective Action,Photo Path\n")
            fun q(v: String?): String = "\"" + v.orEmpty().replace("\"", "\"\"") + "\""
            for (item in list) {
                sb.append(q(item.id)).append(',')
                    .append(item.itemNumber).append(',')
                    .append(item.index).append(',')
                    .append(q(item.category)).append(',')
                    .append(q(item.severity)).append(',')
                    .append(q(item.finding)).append(',')
                    .append(q(item.reference.ifBlank { item.regulation })).append(',')
                    .append(q(item.regulation)).append(',')
                    .append(q(item.impact)).append(',')
                    .append(q(item.correctiveAction)).append(',')
                    .append(q(item.photoPath)).append('\n')
            }
            file.writeText(sb.toString(), Charsets.UTF_8)
            file to "EHS CSV saved: ${file.name} (${list.size} items)."
        } catch (ignored: Exception) {
            null to "Could not save the checklist CSV."
        }
    }

    // Builds a simple A4 PDF of all checklist items with their photos.
    fun exportPdf(context: Context, category: String = ""): Pair<File?, String> {
        val cleanCat = category.trim().uppercase()
        val list = items(context, cleanCat)
        if (list.isEmpty()) return null to "The inspection checklist is empty."
        return try {
            val doc = PdfDocument()
            try {
                val pageW = 595
                val pageH = 842
                val margin = 36f
                val contentW = pageW - margin * 2
                val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(20, 24, 33)
                    textSize = 19f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(30, 36, 48)
                    textSize = 11f
                }
                val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(20, 24, 33)
                    textSize = 11f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(35, 40, 50)
                    textSize = 11f
                }
                val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(214, 220, 228)
                    strokeWidth = 1f
                }
                var pageNum = 1
                var page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                var canvas = page.canvas
                var y = margin

                fun wrap(text: String, paint: Paint, maxWidth: Float): List<String> {
                    val out = ArrayList<String>()
                    for (para in text.replace("\r", "").split('\n')) {
                        val words = para.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                        if (words.isEmpty()) continue
                        var line = StringBuilder()
                        for (w in words) {
                            val test = if (line.isEmpty()) w else "$line $w"
                            if (paint.measureText(test) > maxWidth && line.isNotEmpty()) {
                                out.add(line.toString())
                                line = StringBuilder(w)
                            } else {
                                line = if (line.isEmpty()) StringBuilder(w) else line.append(' ').append(w)
                            }
                        }
                        if (line.isNotEmpty()) out.add(line.toString())
                    }
                    return if (out.isEmpty()) listOf("") else out
                }

                fun newPage() {
                    doc.finishPage(page)
                    pageNum++
                    page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                    canvas = page.canvas
                    y = margin
                }

                val title = if (cleanCat.isBlank() || cleanCat == "ALL") "MAPLE SAFETY & ENV INSPECTION CHECKLIST"
                else "MAPLE $cleanCat INSPECTION CHECKLIST"
                canvas.drawText(title, margin, y + 18f, titlePaint)
                y += 34f
                val date = SafetyReportManager.todayKey()
                val location = SafetyReportManager.DEFAULT_LOCATION
                canvas.drawText("Date: $date    Location: $location    Items: ${list.size}", margin, y, headPaint)
                y += 16f
                canvas.drawLine(margin, y, pageW - margin, y, linePaint)
                y += 16f

                for (item in list) {
                    val ref = item.reference.ifBlank { item.regulation }
                    val detail = buildString {
                        append(item.finding)
                        if (ref.isNotBlank()) append("\nReference: $ref")
                        if (item.impact.isNotBlank()) append("\nHazard/Impact: ${item.impact}")
                        if (item.correctiveAction.isNotBlank()) append("\nCorrective Action: ${item.correctiveAction}")
                    }
                    val findingLines = wrap(detail, bodyPaint, contentW - 8f)
                    val hasPhoto = !item.photoPath.isNullOrBlank() && File(item.photoPath).isFile
                    val textH = 16f + findingLines.size * 15f + if (hasPhoto) 140f else 0f
                    if (y + textH + 14f > pageH - margin) newPage()
                    canvas.drawText("${item.itemNumber}. [${item.category}] ${item.severity}", margin, y, labelPaint)
                    y += 15f
                    for (line in findingLines) {
                        canvas.drawText(line, margin + 8f, y, bodyPaint)
                        y += 15f
                    }
                    if (hasPhoto) {
                        val bmp = try {
                            BitmapFactory.decodeFile(item.photoPath)
                        } catch (ignored: Exception) {
                            null
                        }
                        if (bmp != null) {
                            try {
                                val maxW = minOf(contentW - 16f, 220f)
                                val ratio = maxW / bmp.width.toFloat()
                                val maxH = 120f
                                val drawH = (bmp.height * ratio).coerceAtMost(maxH)
                                val drawW = (bmp.width * (drawH / bmp.height.toFloat())).coerceAtMost(maxW)
                                val dest = RectF(margin + 8f, y, margin + 8f + drawW, y + drawH)
                                canvas.drawBitmap(bmp, null, dest, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                                y += drawH + 6f
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }
                    y += 4f
                    canvas.drawLine(margin, y, pageW - margin, y, linePaint)
                    y += 14f
                }
                canvas.drawText("Generated by Maple - Inspector: ______________", margin, pageH - 20f, headPaint)
                doc.finishPage(page)
                val suffix = if (cleanCat.isBlank() || cleanCat == "ALL") "" else "_${cleanCat.lowercase()}"
                val file = File(SafetyReportManager.reportsDir(context), "inspection_checklist_${date}${suffix}.pdf")
                FileOutputStream(file).use { out -> doc.writeTo(out) }
                file to "Checklist PDF saved: ${file.name} (${list.size} items)."
            } finally {
                doc.close()
            }
        } catch (ignored: Exception) {
            null to "Could not make the checklist PDF."
        }
    }
}
