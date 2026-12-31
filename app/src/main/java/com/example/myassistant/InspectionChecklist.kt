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

// Voice-to-inspection checklist. Speak items during a site walk, snap photos,
// then export everything into one PDF report.
object InspectionChecklist {
    data class Item(
        val index: Int,
        val finding: String,
        val severity: String,
        val photoPath: String?
    )

    private const val PREFS = "maple_inspection_checklist"
    private const val KEY_ITEMS = "items_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun items(context: Context): List<Item> {
        return try {
            val raw = prefs(context).getString(KEY_ITEMS, null) ?: return emptyList()
            val arr = JSONArray(raw)
            val out = ArrayList<Item>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val finding = obj.optString("f").trim()
                if (finding.isEmpty()) continue
                out.add(
                    Item(
                        index = obj.optInt("i", out.size + 1),
                        finding = finding,
                        severity = obj.optString("s", SafetyReportManager.SEVERITY_MEDIUM),
                        photoPath = obj.optString("p").takeIf { it.isNotBlank() }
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
    fun add(context: Context, index: Int?, finding: String, severity: String = ""): Item {
        val list = items(context).toMutableList()
        val nextIndex = index ?: ((list.maxOfOrNull { it.index } ?: 0) + 1)
        val sev = severity.ifBlank { detectSeverity(finding) }
        val item = Item(nextIndex, finding.trim().take(300), sev, null)
        val existing = list.indexOfFirst { it.index == nextIndex }
        if (existing >= 0) list[existing] = item else list.add(item)
        list.sortBy { it.index }
        save(context, list)
        return item
    }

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

    fun summarize(context: Context): String {
        val list = items(context)
        if (list.isEmpty()) return "The inspection checklist is empty. Say item 1, loose guardrail near stairs, high risk."
        val sb = StringBuilder("Inspection checklist (${list.size} items):\n")
        for (item in list) {
            val photo = if (item.photoPath.isNullOrBlank()) "no photo" else "photo attached"
            sb.append("${item.index}. ${item.finding} - ${item.severity} ($photo)\n")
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
        if (lower.contains("export") || lower.contains("finish") ||
            lower.contains("report") || lower.contains("pdf")
        ) {
            val (_, msg) = exportPdf(context)
            return msg
        }
        if (lower.startsWith("add checklist ")) {
            val text = q.substring("add checklist ".length).trim()
            if (text.isEmpty()) return "Say the finding after add checklist."
            val item = add(context, null, text)
            return "Checklist item ${item.index} saved: ${item.finding} (${item.severity})."
        }
        Regex("(?i)^(?:checklist\\s+)?item\\s*(\\d+)?[\\s,:.-]+(.+)$").find(q)?.let { m ->
            val num = m.groupValues[1].toIntOrNull()
            val text = m.groupValues[2].trim()
            if (text.isNotEmpty()) {
                val item = add(context, num, text)
                return "Checklist item ${item.index} saved: ${item.finding} (${item.severity})."
            }
        }
        return null
    }

    // Builds a simple A4 PDF of all checklist items with their photos.
    fun exportPdf(context: Context): Pair<File?, String> {
        val list = items(context)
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

                canvas.drawText("MAPLE INSPECTION CHECKLIST", margin, y + 18f, titlePaint)
                y += 34f
                val date = SafetyReportManager.todayKey()
                val location = SafetyReportManager.DEFAULT_LOCATION
                canvas.drawText("Date: $date    Location: $location    Items: ${list.size}", margin, y, headPaint)
                y += 16f
                canvas.drawLine(margin, y, pageW - margin, y, linePaint)
                y += 16f

                for (item in list) {
                    val findingLines = wrap(item.finding, bodyPaint, contentW - 8f)
                    val hasPhoto = !item.photoPath.isNullOrBlank() && File(item.photoPath).isFile
                    val textH = 16f + findingLines.size * 15f + if (hasPhoto) 140f else 0f
                    if (y + textH + 14f > pageH - margin) newPage()
                    canvas.drawText("${item.index}. ${item.severity}", margin, y, labelPaint)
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
                val file = File(SafetyReportManager.reportsDir(context), "inspection_checklist_$date.pdf")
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
