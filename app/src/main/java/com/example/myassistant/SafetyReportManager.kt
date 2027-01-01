package com.example.myassistant

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// Live Safety Log and one-tap PDF/CSV inspection report.
// Stored locally in SQLite (maple_safety.db) with thumbnails in filesDir/safety_reports/.
// PDF export uses the built-in android.graphics.pdf.PdfDocument. No extra Gradle deps.
object SafetyReportManager {
    const val DEFAULT_LOCATION = "San Rafael, Bulacan"
    const val SEVERITY_CRITICAL = "CRITICAL"
    const val SEVERITY_HIGH = "HIGH"
    const val SEVERITY_MEDIUM = "MEDIUM"
    const val SEVERITY_LOW = "LOW"
    const val SEVERITY_NONE = "NONE"
    const val STATUS_OPEN = "OPEN"
    const val STATUS_RESOLVED = "RESOLVED"

    private const val DB_NAME = "maple_safety.db"
    private const val DB_VERSION = 3
    private const val TABLE = "safety_reports"
    private const val FOLDER = "safety_reports"
    private const val THUMB_MAX_DIM = 480
    private const val THUMB_QUALITY = 72
    private val MANILA: TimeZone = TimeZone.getTimeZone("Asia/Manila")

    data class SafetyFinding(
        val id: Long,
        val timestamp: Long,
        val locationLabel: String,
        val lat: Double?,
        val lon: Double?,
        val finding: String,
        val severity: String,
        val risk: String,
        val correctiveAction: String,
        val photoPath: String?,
        val status: String,
        val afterPhotoPath: String?,
        val closeoutNote: String?,
        val rawReply: String,
        val category: String = SafetyEnvReference.CATEGORY_SAFETY,
        val regulation: String = "",
        val reference: String = ""
    )

    data class ParsedFinding(
        val finding: String,
        val severity: String,
        val risk: String,
        val correctiveAction: String,
        val category: String = SafetyEnvReference.CATEGORY_SAFETY,
        val regulation: String = "",
        val reference: String = ""
    )

    private class SafetyDb(context: Context) : SQLiteOpenHelper(
        context.applicationContext, DB_NAME, null, DB_VERSION
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS $TABLE (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "timestamp INTEGER NOT NULL, " +
                    "location_label TEXT NOT NULL, " +
                    "lat REAL, " +
                    "lon REAL, " +
                    "finding TEXT NOT NULL, " +
                    "severity TEXT NOT NULL, " +
                    "risk TEXT NOT NULL, " +
                    "corrective_action TEXT NOT NULL, " +
                    "photo_path TEXT, " +
                    "status TEXT NOT NULL, " +
                    "after_photo_path TEXT, " +
                    "closeout_note TEXT, " +
                    "raw_reply TEXT NOT NULL DEFAULT '', " +
                    "category TEXT NOT NULL DEFAULT 'SAFETY', " +
                    "regulation TEXT NOT NULL DEFAULT '', " +
                    "reference TEXT NOT NULL DEFAULT '')"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_safety_ts ON $TABLE(timestamp)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Additive migrations only. Never drop saved safety reports.
            if (oldVersion < 1) onCreate(db)
            if (oldVersion < 2) {
                try { db.execSQL("ALTER TABLE $TABLE ADD COLUMN category TEXT NOT NULL DEFAULT 'SAFETY'") } catch (ignored: Exception) {}
                try { db.execSQL("ALTER TABLE $TABLE ADD COLUMN regulation TEXT NOT NULL DEFAULT ''") } catch (ignored: Exception) {}
            }
            if (oldVersion < 3) {
                try { db.execSQL("ALTER TABLE $TABLE ADD COLUMN reference TEXT NOT NULL DEFAULT ''") } catch (ignored: Exception) {}
                try { db.execSQL("UPDATE $TABLE SET reference = regulation WHERE reference = ''") } catch (ignored: Exception) {}
            }
        }
    }

    private fun db(context: Context): SQLiteDatabase? = try {
        SafetyDb(context.applicationContext).writableDatabase
    } catch (ignored: Exception) {
        null
    }

    fun reportsDir(context: Context): File =
        File(context.applicationContext.filesDir, FOLDER).apply { mkdirs() }

    private fun thumbsDir(context: Context): File =
        File(reportsDir(context), "thumbs").apply { mkdirs() }

    fun todayKey(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = MANILA }.format(Date())

    private fun dayRange(dateKey: String): Pair<Long, Long> {
        return try {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = MANILA
                isLenient = false
            }
            val start = fmt.parse(dateKey)?.time ?: 0L
            val end = start + 24L * 60L * 60L * 1000L
            start to end
        } catch (ignored: Exception) {
            0L to Long.MAX_VALUE
        }
    }

    fun normalizeCategory(raw: String): String {
        val upper = raw.uppercase()
        return when {
            upper.contains("ENV") || upper.contains("POLLUTION") || upper.contains("DENR") -> SafetyEnvReference.CATEGORY_ENVIRONMENTAL
            else -> SafetyEnvReference.CATEGORY_SAFETY
        }
    }

    fun normalizeSeverity(raw: String): String {
        val upper = raw.uppercase()
        return when {
            upper.contains(SEVERITY_CRITICAL) -> SEVERITY_CRITICAL
            upper.contains(SEVERITY_HIGH) -> SEVERITY_HIGH
            upper.contains(SEVERITY_MEDIUM) -> SEVERITY_MEDIUM
            upper.contains(SEVERITY_LOW) -> SEVERITY_LOW
            upper.contains(SEVERITY_NONE) -> SEVERITY_NONE
            else -> ""
        }
    }

    // Parses the structured PhotoAnalyzer reply. Falls back to the raw reply text.
    fun parseFindingReply(reply: String): ParsedFinding {
        val raw = reply.trim()
        var finding = ""
        var severity = ""
        var risk = ""
        var corrective = ""
        var category = ""
        var regulation = ""
        var reference = ""
        var leftover = StringBuilder()

        fun capture(rest: String) {
            if (rest.isNotBlank()) leftover.append(rest.trim()).append(' ')
        }

        for (line in raw.lines()) {
            val clean = line.trim().trimStart('-', '*', '•').trim()
            if (clean.isEmpty()) continue
            val lower = clean.lowercase()
            when {
                lower.startsWith("finding") && clean.contains(':') ->
                    finding = clean.substringAfter(':').trim()
                lower.startsWith("severity") && clean.contains(':') ->
                    severity = normalizeSeverity(clean.substringAfter(':'))
                (lower.startsWith("hazard/impact") || lower.startsWith("impact") ||
                    lower.startsWith("risk")) && clean.contains(':') ->
                    risk = clean.substringAfter(':').trim()
                (lower.startsWith("regulation") || lower.startsWith("law reference") ||
                    lower.startsWith("reference") || lower.startsWith("rules")) && clean.contains(':') -> {
                    val value = clean.substringAfter(':').trim()
                    regulation = value
                    if (reference.isBlank()) reference = value
                }
                lower.startsWith("category") && clean.contains(':') ->
                    category = normalizeCategory(clean.substringAfter(':'))
                (lower.startsWith("corrective action") || lower.startsWith("corrective") ||
                    lower.startsWith("action")) && clean.contains(':') ->
                    corrective = clean.substringAfter(':').trim()
                else -> capture(clean)
            }
        }

        if (severity.isEmpty()) {
            // Look for a severity word anywhere in the reply.
            val any = normalizeSeverity(raw)
            if (any.isNotEmpty()) severity = any
        }
        val lowerRaw = raw.lowercase()
        val noHazard = lowerRaw.contains("no clear hazard") || lowerRaw.contains("no visible hazard") ||
            lowerRaw.contains("no hazard") || lowerRaw.contains("no unsafe") ||
            lowerRaw.contains("walang") || lowerRaw.contains("safe")
        if (severity.isEmpty()) {
            severity = if (noHazard) SEVERITY_NONE else SEVERITY_MEDIUM
        }
        if (finding.isBlank()) {
            finding = leftover.toString().trim().take(300).ifBlank { raw.take(300) }
        }
        if (severity == SEVERITY_NONE && (finding.isBlank() || finding.equals(raw, ignoreCase = true))) {
            finding = "No clear hazard seen"
        }
        if (finding.isBlank()) finding = "Unspecified finding"
        if (risk.isBlank()) risk = "Not stated."
        if (corrective.isBlank()) corrective = "Not stated."
        if (category.isBlank()) {
            val combined = "$raw $finding".lowercase()
            category = if (SafetyEnvAnalyzer.looksLikeFinding(combined) &&
                (combined.contains("environmental") || combined.contains("waste") || combined.contains("spill") ||
                    combined.contains("effluent") || combined.contains("emission") || combined.contains("denr"))
            ) SafetyEnvReference.CATEGORY_ENVIRONMENTAL else SafetyEnvReference.CATEGORY_SAFETY
        }
        return ParsedFinding(finding, severity, risk, corrective, category, regulation, reference.ifBlank { regulation })
    }

    // Extracts a concise closeout statement from a before/after reply.
    fun parseCloseout(reply: String): String {
        val raw = reply.trim()
        for (line in raw.lines()) {
            val clean = line.trim()
            if (clean.lowercase().startsWith("closeout") && clean.contains(':')) {
                val value = clean.substringAfter(':').trim()
                if (value.isNotEmpty()) return value.take(240)
            }
        }
        return raw.lines().firstOrNull { it.isNotBlank() }?.trim()?.take(240) ?: ""
    }

    // Builds the concise earbud reply for field snaps: Severity + Finding + Corrective Action.
    fun buildConciseFieldReply(reply: String): String {
        val parsed = parseFindingReply(reply)
        val severity = if (parsed.severity == SEVERITY_NONE) "No hazard" else parsed.severity
        return "$severity. ${parsed.finding}. ${if (parsed.correctiveAction == "Not stated.") "" else parsed.correctiveAction}"
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    // Saves a small JPEG thumbnail and returns its absolute path.
    fun saveThumbnail(context: Context, jpegBytes: ByteArray?, prefix: String = "thumb"): String? {
        if (jpegBytes == null || jpegBytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null
            var sample = 1
            while (w / sample > THUMB_MAX_DIM || h / sample > THUMB_MAX_DIM) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts) ?: return null
            val maxEdge = maxOf(bmp.width, bmp.height)
            val scaled = if (maxEdge > THUMB_MAX_DIM) {
                val ratio = THUMB_MAX_DIM.toFloat() / maxEdge
                Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * ratio).toInt().coerceAtLeast(1),
                    (bmp.height * ratio).toInt().coerceAtLeast(1),
                    true
                )
            } else bmp
            val file = File(thumbsDir(context), "${prefix}_${System.currentTimeMillis()}.jpg")
            FileOutputStream(file).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, out)
            }
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            file.absolutePath
        } catch (ignored: Exception) {
            null
        }
    }

    // Records one safety scan. Returns the saved finding, or null on failure.
    @Synchronized
    fun recordScan(
        context: Context,
        reply: String,
        photoBytes: ByteArray? = null,
        timestamp: Long = System.currentTimeMillis(),
        locationLabel: String = DEFAULT_LOCATION,
        lat: Double? = null,
        lon: Double? = null
    ): SafetyFinding? {
        val raw = reply.trim()
        if (raw.isEmpty()) return null
        val parsed = parseFindingReply(raw)
        val photoPath = saveThumbnail(context, photoBytes)
        return try {
            val database = db(context) ?: return null
            val values = ContentValues().apply {
                put("timestamp", timestamp)
                put("location_label", locationLabel.ifBlank { DEFAULT_LOCATION })
                if (lat != null) put("lat", lat) else putNull("lat")
                if (lon != null) put("lon", lon) else putNull("lon")
                put("finding", parsed.finding)
                put("severity", parsed.severity)
                put("risk", parsed.risk)
                put("corrective_action", parsed.correctiveAction)
                if (photoPath != null) put("photo_path", photoPath) else putNull("photo_path")
                put("status", STATUS_OPEN)
                putNull("after_photo_path")
                putNull("closeout_note")
                put("raw_reply", raw.take(2000))
                put("category", parsed.category)
                put("regulation", parsed.regulation)
                put("reference", parsed.reference.ifBlank { parsed.regulation })
            }
            val id = database.insert(TABLE, null, values)
            if (id <= 0L) null else getById(context, id)
        } catch (ignored: Exception) {
            null
        }
    }

    @Synchronized
    fun getById(context: Context, id: Long): SafetyFinding? {
        return try {
            val database = db(context) ?: return null
            database.query(
                TABLE, null, "id = ?", arrayOf(id.toString()), null, null, null
            ).use { c -> if (c.moveToFirst()) readRow(c) else null }
        } catch (ignored: Exception) {
            null
        }
    }

    private fun readRow(c: android.database.Cursor): SafetyFinding {
        fun optStr(name: String): String? {
            val idx = c.getColumnIndex(name)
            if (idx < 0 || c.isNull(idx)) return null
            return c.getString(idx)
        }
        fun optDouble(name: String): Double? {
            val idx = c.getColumnIndex(name)
            if (idx < 0 || c.isNull(idx)) return null
            return c.getDouble(idx)
        }
        val rawIdx = c.getColumnIndex("raw_reply")
        return SafetyFinding(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp")),
            locationLabel = optStr("location_label") ?: DEFAULT_LOCATION,
            lat = optDouble("lat"),
            lon = optDouble("lon"),
            finding = optStr("finding").orEmpty(),
            severity = normalizeSeverity(optStr("severity").orEmpty()).ifEmpty { SEVERITY_MEDIUM },
            risk = optStr("risk").orEmpty(),
            correctiveAction = optStr("corrective_action").orEmpty(),
            photoPath = optStr("photo_path"),
            status = optStr("status").orEmpty().ifBlank { STATUS_OPEN },
            afterPhotoPath = optStr("after_photo_path"),
            closeoutNote = optStr("closeout_note"),
            rawReply = if (rawIdx >= 0) c.getString(rawIdx).orEmpty() else "",
            category = normalizeCategory(optStr("category").orEmpty()),
            regulation = optStr("regulation").orEmpty().ifBlank { optStr("reference").orEmpty() },
            reference = optStr("reference").orEmpty().ifBlank { optStr("regulation").orEmpty() }
        )
    }

    @Synchronized
    fun listByDate(context: Context, dateKey: String): List<SafetyFinding> {
        val out = ArrayList<SafetyFinding>()
        val (start, end) = dayRange(dateKey)
        return try {
            val database = db(context) ?: return emptyList()
            database.query(
                TABLE, null, "timestamp >= ? AND timestamp < ?",
                arrayOf(start.toString(), end.toString()), null, null, "timestamp ASC"
            ).use { c ->
                while (c.moveToNext()) out.add(readRow(c))
            }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun listAll(context: Context): List<SafetyFinding> {
        val out = ArrayList<SafetyFinding>()
        return try {
            val database = db(context) ?: return emptyList()
            database.query(TABLE, null, null, null, null, null, "timestamp DESC")
                .use { c -> while (c.moveToNext()) out.add(readRow(c)) }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    fun listByCategory(context: Context, category: String, dateKey: String = ""): List<SafetyFinding> {
        val clean = category.trim().uppercase()
        val base = if (dateKey.isBlank()) listAll(context) else listByDate(context, dateKey)
        if (clean.isBlank() || clean == "ALL") return base
        return base.filter { it.category.equals(clean, ignoreCase = true) }
    }

    fun categoryCounts(context: Context, dateKey: String = ""): Map<String, Int> {
        val base = if (dateKey.isBlank()) listAll(context) else listByDate(context, dateKey)
        return mapOf(
            SafetyEnvReference.CATEGORY_SAFETY to base.count { it.category == SafetyEnvReference.CATEGORY_SAFETY },
            SafetyEnvReference.CATEGORY_ENVIRONMENTAL to base.count { it.category == SafetyEnvReference.CATEGORY_ENVIRONMENTAL }
        )
    }

    // Marks one finding as RESOLVED with its after photo and closeout statement.
    @Synchronized
    fun markFindingResolved(
        context: Context,
        findingId: Long,
        afterPhotoPath: String?,
        closeoutReply: String
    ): Boolean {
        val note = parseCloseout(closeoutReply)
        return try {
            val database = db(context) ?: return false
            val values = ContentValues().apply {
                put("status", STATUS_RESOLVED)
                if (afterPhotoPath != null) put("after_photo_path", afterPhotoPath)
                put("closeout_note", note)
            }
            database.update(TABLE, values, "id = ?", arrayOf(findingId.toString())) > 0
        } catch (ignored: Exception) {
            false
        }
    }

    // Saves the after photo bytes as a thumbnail and marks the finding resolved.
    fun markFindingResolvedWithBytes(
        context: Context,
        findingId: Long,
        afterPhotoBytes: ByteArray?,
        closeoutReply: String
    ): Boolean {
        val path = saveThumbnail(context, afterPhotoBytes, "after")
        return markFindingResolved(context, findingId, path, closeoutReply)
    }

    fun buildSummary(context: Context, dateKey: String = todayKey(), category: String = ""): String {
        val cleanCat = category.trim().uppercase()
        val list = listByDate(context, dateKey).let { all ->
            if (cleanCat.isBlank() || cleanCat == "ALL") all
            else all.filter { it.category.equals(cleanCat, ignoreCase = true) }
        }
        val total = list.size
        val open = list.count { it.status != STATUS_RESOLVED }
        val resolved = total - open
        val crit = list.count { it.severity == SEVERITY_CRITICAL }
        val high = list.count { it.severity == SEVERITY_HIGH }
        val med = list.count { it.severity == SEVERITY_MEDIUM }
        val low = list.count { it.severity == SEVERITY_LOW }
        val safetyCount = list.count { it.category == SafetyEnvReference.CATEGORY_SAFETY }
        val envCount = list.count { it.category == SafetyEnvReference.CATEGORY_ENVIRONMENTAL }
        val label = if (cleanCat.isBlank() || cleanCat == "ALL") "Safety & Env log" else "$cleanCat log"
        return "$label for $dateKey: $total finding${if (total == 1) "" else "s"}, " +
            "$open open, $resolved resolved. Critical $crit, High $high, Medium $med, Low $low. " +
            "Safety $safetyCount, Environmental $envCount."
    }

    // --- Export: CSV ---

    fun exportCsv(context: Context, dateKey: String = todayKey(), category: String = ""): File? {
        val cleanCat = category.trim().uppercase()
        val list = listByDate(context, dateKey).let { all ->
            if (cleanCat.isBlank() || cleanCat == "ALL") all
            else all.filter { it.category.equals(cleanCat, ignoreCase = true) }
        }
        return try {
            val suffix = if (cleanCat.isBlank() || cleanCat == "ALL") "" else "_${cleanCat.lowercase()}"
            val file = File(reportsDir(context), "maple-ehs-report-${dateKey}${suffix}.csv")
            val sb = StringBuilder()
            sb.append("ID,Timestamp,Date,Location,Latitude,Longitude,Category,Reference,Regulation,Finding,Severity,Risk,")
                .append("Corrective Action,Status,Closeout Note,Photo Path,After Photo Path\n")
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = MANILA }
            fun q(value: String?): String {
                val v = value.orEmpty()
                return "\"" + v.replace("\"", "\"\"") + "\""
            }
            for (f in list) {
                val dateText = fmt.format(Date(f.timestamp))
                sb.append(f.id).append(',')
                    .append(f.timestamp).append(',')
                    .append(q(dateText)).append(',')
                    .append(q(f.locationLabel)).append(',')
                    .append(f.lat?.toString().orEmpty()).append(',')
                    .append(f.lon?.toString().orEmpty()).append(',')
                    .append(q(f.category)).append(',')
                    .append(q(f.reference.ifBlank { f.regulation })).append(',')
                    .append(q(f.regulation)).append(',')
                    .append(q(f.finding)).append(',')
                    .append(q(f.severity)).append(',')
                    .append(q(f.risk)).append(',')
                    .append(q(f.correctiveAction)).append(',')
                    .append(q(f.status)).append(',')
                    .append(q(f.closeoutNote)).append(',')
                    .append(q(f.photoPath)).append(',')
                    .append(q(f.afterPhotoPath)).append('\n')
            }
            file.writeText(sb.toString(), Charsets.UTF_8)
            file
        } catch (ignored: Exception) {
            null
        }
    }

    // --- Export: multi-page A4 PDF report ---

    fun exportDailyPdf(context: Context, dateKey: String = todayKey(), category: String = ""): File? {
        val cleanCat = category.trim().uppercase()
        val list = listByDate(context, dateKey).let { all ->
            if (cleanCat.isBlank() || cleanCat == "ALL") all
            else all.filter { it.category.equals(cleanCat, ignoreCase = true) }
        }
        return try {
            val doc = PdfDocument()
            try {
            val pageW = 595
            val pageH = 842
            val margin = 36f
            val contentW = pageW - margin * 2

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(20, 24, 33)
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(30, 36, 48)
                textSize = 11f
            }
            val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(80, 88, 100)
                textSize = 10f
            }
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(20, 24, 33)
                textSize = 10f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(35, 40, 50)
                textSize = 10f
            }
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 9f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1f
                color = Color.rgb(214, 220, 228)
            }
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

            var pageNum = 1
            var page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
            var canvas = page.canvas
            var y = margin
            val generatedText = "Generated by Maple - " +
                SimpleDateFormat("MMM d, yyyy h:mm a", Locale.US).apply { timeZone = MANILA }.format(Date())

            fun drawFooter() {
                canvas.drawText(generatedText, margin, pageH - 20f, subPaint)
                val pageLabel = "Page $pageNum"
                canvas.drawText(pageLabel, pageW - margin - bodyPaint.measureText(pageLabel), pageH - 20f, subPaint)
            }

            fun newPage() {
                drawFooter()
                doc.finishPage(page)
                pageNum++
                page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                canvas = page.canvas
                y = margin
            }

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

            fun drawLabeled(label: String, value: String, x: Float, maxW: Float, valuePaint: Paint) {
                canvas.drawText(label, x, y, labelPaint)
                y += 13f
                for (line in wrap(value, valuePaint, maxW)) {
                    canvas.drawText(line, x, y, valuePaint)
                    y += 13f
                }
                y += 3f
            }

            fun drawBadge(text: String, x: Float, badgeY: Float, color: Int): Float {
                val w = badgePaint.measureText(text) + 16f
                fillPaint.color = color
                canvas.drawRoundRect(RectF(x, badgeY, x + w, badgeY + 18f), 9f, 9f, fillPaint)
                canvas.drawText(text, x + w / 2f, badgeY + 12.5f, badgePaint)
                return x + w + 6f
            }

            fun drawThumb(path: String?, x: Float, top: Float, targetW: Float, label: String?): Float {
                if (path.isNullOrBlank()) return top
                val file = File(path)
                if (!file.isFile) return top
                val bmp = try {
                    BitmapFactory.decodeFile(file.absolutePath)
                } catch (ignored: Exception) {
                    null
                } ?: return top
                var usedH = top
                try {
                    val ratio = targetW / bmp.width.toFloat()
                    val drawH = (bmp.height * ratio).coerceAtMost(150f)
                    if (label != null) {
                        canvas.drawText(label, x, top + 9f, labelPaint)
                        usedH = top + 13f
                    }
                    val dest = RectF(x, usedH, x + targetW, usedH + drawH)
                    canvas.drawBitmap(bmp, null, dest, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    usedH += drawH
                } finally {
                    bmp.recycle()
                }
                return usedH
            }

            // Header block.
            val reportTitle = if (cleanCat.isBlank() || cleanCat == "ALL") "MAPLE SAFETY & ENV INSPECTION REPORT"
            else "MAPLE $cleanCat INSPECTION REPORT"
            canvas.drawText(reportTitle, margin, y + 18f, titlePaint)
            y += 30f
            val total = list.size
            val open = list.count { it.status != STATUS_RESOLVED }
            val resolved = total - open
            val location = list.firstOrNull()?.locationLabel?.ifBlank { DEFAULT_LOCATION } ?: DEFAULT_LOCATION
            canvas.drawText("Date: $dateKey    Location: $location", margin, y, headPaint)
            y += 16f
            canvas.drawText("Total findings: $total    Open: $open    Resolved: $resolved", margin, y, headPaint)
            y += 22f

            // Severity summary badges.
            canvas.drawText("Severity summary:", margin, y + 12f, subPaint)
            var bx = margin + 92f
            val badgeY = y
            val critCount = list.count { it.severity == SEVERITY_CRITICAL }
            val highCount = list.count { it.severity == SEVERITY_HIGH }
            val medCount = list.count { it.severity == SEVERITY_MEDIUM }
            val lowCount = list.count { it.severity == SEVERITY_LOW }
            val noneCount = list.count { it.severity == SEVERITY_NONE }
            bx = drawBadge("CRITICAL $critCount", bx, badgeY, Color.rgb(198, 40, 40))
            bx = drawBadge("HIGH $highCount", bx, badgeY, Color.rgb(230, 81, 0))
            bx = drawBadge("MEDIUM $medCount", bx, badgeY, Color.rgb(249, 168, 37))
            bx = drawBadge("LOW $lowCount", bx, badgeY, Color.rgb(46, 125, 50))
            drawBadge("NONE $noneCount", bx, badgeY, Color.rgb(96, 125, 139))
            y += 30f
            canvas.drawLine(margin, y, pageW - margin, y, cardPaint)
            y += 12f

            if (list.isEmpty()) {
                canvas.drawText("No safety findings recorded for this date.", margin, y + 12f, bodyPaint)
                y += 24f
            }

            fun severityColor(sev: String): Int = when (sev) {
                SEVERITY_CRITICAL -> Color.rgb(198, 40, 40)
                SEVERITY_HIGH -> Color.rgb(230, 81, 0)
                SEVERITY_MEDIUM -> Color.rgb(249, 168, 37)
                SEVERITY_LOW -> Color.rgb(46, 125, 50)
                else -> Color.rgb(96, 125, 139)
            }

            val timeFmt = SimpleDateFormat("h:mm a", Locale.US).apply { timeZone = MANILA }
            for ((index, f) in list.withIndex()) {
                val innerX = margin + 10f
                val innerW = contentW - 20f
                val hasBefore = !f.photoPath.isNullOrBlank() && File(f.photoPath).isFile
                val hasAfter = f.status == STATUS_RESOLVED &&
                    !f.afterPhotoPath.isNullOrBlank() && File(f.afterPhotoPath!!).isFile
                val refText = f.reference.ifBlank { f.regulation }
                val textBlockH = 16f +
                    13f + wrap("${f.category}  $refText", bodyPaint, innerW).size * 13f + 6f +
                    13f + wrap(f.finding, bodyPaint, innerW).size * 13f + 6f +
                    13f + wrap(f.risk, bodyPaint, innerW).size * 13f + 6f +
                    13f + wrap(f.correctiveAction, bodyPaint, innerW).size * 13f + 6f +
                    (if (!f.closeoutNote.isNullOrBlank()) 13f + wrap(f.closeoutNote!!, bodyPaint, innerW).size * 13f + 6f else 0f) +
                    (if (hasBefore || hasAfter) 130f else 0f)
                val cardH = 26f + textBlockH + 8f
                val bottomLimit = pageH - margin - 26f
                if (y + cardH > bottomLimit) newPage()

                val cardTop = y
                canvas.drawRoundRect(
                    RectF(margin, cardTop, pageW - margin, cardTop + cardH), 8f, 8f, cardPaint
                )
                y = cardTop + 18f
                canvas.drawText("#${index + 1}  ${timeFmt.format(Date(f.timestamp))}  ${f.locationLabel}", innerX, y, subPaint)
                val badgeText = "${f.severity}  ${f.status}"
                val badgeW = badgePaint.measureText(badgeText) + 16f
                fillPaint.color = severityColor(f.severity)
                canvas.drawRoundRect(RectF(pageW - margin - 10f - badgeW, y - 11f, pageW - margin - 10f, y + 5f), 8f, 8f, fillPaint)
                canvas.drawText(badgeText, pageW - margin - 10f - badgeW / 2f, y - 1f, badgePaint)
                y += 16f

                drawLabeled("CATEGORY / REFERENCE", "${f.category} - $refText", innerX, innerW, bodyPaint)
                drawLabeled("FINDING", f.finding, innerX, innerW, bodyPaint)
                drawLabeled("HAZARD / IMPACT", f.risk, innerX, innerW, bodyPaint)
                drawLabeled("CORRECTIVE ACTION", f.correctiveAction, innerX, innerW, bodyPaint)
                if (!f.closeoutNote.isNullOrBlank()) {
                    drawLabeled("CLOSEOUT", f.closeoutNote!!, innerX, innerW, bodyPaint)
                }

                if (hasBefore || hasAfter) {
                    val thumbW = (innerW - 24f) / 2f
                    val rowTop = y + 2f
                    var leftUsed = rowTop
                    var rightUsed = rowTop
                    if (hasBefore) {
                        leftUsed = drawThumb(f.photoPath, innerX, rowTop, thumbW, "BEFORE")
                    }
                    if (hasAfter) {
                        rightUsed = drawThumb(f.afterPhotoPath, innerX + thumbW + 24f, rowTop, thumbW, "AFTER")
                    }
                    y = maxOf(leftUsed, rightUsed) + 8f
                }
                y = cardTop + cardH + 10f
            }

            // Footer with page number on the final page too.
            drawFooter()
            doc.finishPage(page)
            val suffixPdf = if (cleanCat.isBlank() || cleanCat == "ALL") "" else "_${cleanCat.lowercase()}"
            val file = File(reportsDir(context), "safety_report_${dateKey}${suffixPdf}.pdf")
            FileOutputStream(file).use { out -> doc.writeTo(out) }
            file
            } finally {
                doc.close()
            }
        } catch (ignored: Exception) {
            null
        }
    }

    // Share intent for Viber, WhatsApp, Messenger, email, and other apps.
    fun shareIntent(context: Context, file: File, mime: String = "application/pdf"): Intent {
        val uri = FileProvider.getUriForFile(
            context.applicationContext,
            context.packageName + ".fileprovider",
            file
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Maple Safety Report ${todayKey()}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Share safety report").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    // --- Voice and intent triggers ---

    fun isReportCommand(text: String): Boolean {
        val t = text.lowercase().trim()
        if (t.isEmpty()) return false
        val phrases = listOf(
            "generate safety report", "generate the safety report", "generate report",
            "export today's report", "export todays report", "export today report",
            "export the report", "export safety report", "export report",
            "safety log summary", "safety report", "safety log", "inspection report",
            "i-save sa report", "i-export ang report", "gawan mo ng report",
            "report ng safety", "safety report ko", "export csv", "safety csv",
            "environmental report", "safety and environmental report", "safety and env report",
            "env report", "export findings", "export environmental findings", "export safety findings"
        )
        return phrases.any { t.contains(it) }
    }

    // Handles report commands for text and Local AI paths. Returns null when it does not apply.
    fun handleVoiceCommand(context: Context, rawQuery: String): String? {
        val query = VoiceGlossary.apply(context, rawQuery).trim()
        if (!isReportCommand(query)) return null
        val lower = query.lowercase()
        val dateKey = todayKey()
        val category = when {
            lower.contains("environmental") || lower.contains("env ") || lower.contains("env report") ||
                lower.contains("pco report") -> SafetyEnvReference.CATEGORY_ENVIRONMENTAL
            lower.contains("safety") && !lower.contains("safety and env") && !lower.contains("safety and environmental") &&
                !lower.contains("environmental") -> {
                if (lower.contains("environmental") || lower.contains("env")) SafetyEnvReference.CATEGORY_ENVIRONMENTAL
                else ""
            }
            else -> ""
        }
        if (lower.contains("summary") && !lower.contains("export") && !lower.contains("pdf")) {
            return buildSummary(context, dateKey, category)
        }
        if (lower.contains("csv")) {
            val file = exportCsv(context, dateKey, category)
            val summary = buildSummary(context, dateKey, category)
            return if (file != null) "$summary CSV saved: ${file.name}" else "I could not save the CSV report."
        }
        val file = exportDailyPdf(context, dateKey, category)
        val summary = buildSummary(context, dateKey, category)
        return if (file != null) "$summary PDF saved: ${file.name}" else "I could not save the PDF report."
    }
}
