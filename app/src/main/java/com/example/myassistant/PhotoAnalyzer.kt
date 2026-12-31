package com.example.myassistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

// Zero-API-key photo and safety inspection analyzer.
// Decodes 108 MP photos safely, then sends the image to the Web AI bridge.
object PhotoAnalyzer {
    const val MAX_DIMENSION_PX = 1280
    const val JPEG_QUALITY = 82
    const val PENDING_FILE_NAME = "maple_pending_photo.jpg"
    const val PENDING_TTL_MS = 5 * 60 * 1000L
    const val HALF_CELL_PX = 640
    const val COMPOSITE_HEADER_PX = 64

    private const val PREFS = "maple_photo_prefs"
    private const val KEY_PENDING_TS = "pending_photo_ts"

    data class AnalysisResult(
        val ok: Boolean,
        val reply: String,
        val isSafetyInspection: Boolean,
        val usedWebAi: Boolean
    )

    private val SAFETY_KEYWORDS = listOf(
        "safety finding", "hazard", "unsafe", "ppe", "hard hat", "helmet",
        "harness", "vest", "goggles", "gloves", "steel toe", "scaffold",
        "ladder", "fall risk", "electrical", "exposed wire", "fire risk",
        "extinguisher", "blocked exit", "spill", "trip hazard", "housekeeping",
        "osh", "osha", "dole", "risk assessment", "near miss", "violation",
        // Environmental / DENR-EMB cues (PCO scope).
        "environmental", "environment", "env finding", "pollution", "polusyon",
        "wastewater", "effluent", "emission", "smoke", "usok", "hazardous waste",
        "hazwaste", "oil spill", "chemical spill", "spill", "leak", "estero",
        "drainage", "discharge", "segregation", "basura", "marumi", "denr",
        "dao 2014", "pco", "pollution control",
        // Tagalog / Taglish safety cues.
        "delikado", "mapanganib", "panganib", "aksidente", "ligtas",
        "safe ba", "safe ba ito", "may unsafe", "check mo kung may unsafe",
        "may delikado", "safety check"
    )

    private val PHOTO_PHRASES = listOf(
        "this photo", "this picture", "this image", "this pic", "in the photo",
        "analyze this", "check this photo", "inspect this", "look at this",
        "safety finding", "photo na ito", "picture na ito", "larawan na ito",
        "tingnan mo ang photo", "tingnan mo ang picture"
    )

    // --- Detection helpers ---

    fun isSafetyQuestion(question: String): Boolean {
        val q = question.lowercase()
        if (q.isBlank()) return false
        return SAFETY_KEYWORDS.any { keyword ->
            Regex("\\b" + Regex.escape(keyword) + "\\b").containsMatchIn(q)
        }
    }

    fun isPhotoQuestion(text: String): Boolean {
        val q = text.lowercase()
        if (q.isBlank()) return false
        return PHOTO_PHRASES.any { q.contains(it) }
    }

    // --- Smart prompt builder ---

    fun buildAnalysisPrompt(userQuestion: String): String {
        val q = userQuestion.trim()
        if (isSafetyQuestion(q)) {
            return """
                You are a Philippine workplace safety (DOLE RA 11058 / OSHS) and environmental (DENR-EMB DAO 2014-02) inspector. Inspect the attached photo and answer this question: "$q"
                Reply in this exact short format, easy to read aloud:
                Category: <SAFETY or ENVIRONMENTAL>
                Finding: <visible unsafe condition, unsafe act, or environmental issue>
                Severity: <CRITICAL, HIGH, MEDIUM, or LOW>
                Regulation: <specific Philippine law or standard, e.g. RA 11058 / DOLE DO 198-18 / OSHS Rule 1080, or RA 6969 / RA 9275 / RA 8749 / RA 9003 / DENR-EMB DAO 2014-02>
                Hazard/Impact: <what could happen: injury, fire, shock, fall, pollution, health risk>
                Corrective Action: <immediate practical fix and required PPE, control, or containment>
                Rules:
                - Report only hazards or environmental issues clearly visible in the photo. Do not invent issues.
                - Use ENVIRONMENTAL for waste, spill, wastewater, smoke, odor, or permit issues; SAFETY for worker hazards.
                - If the photo is blurry or dark, or shows no clear hazard, say so honestly.
                - Keep each line short and concise. Use plain English.
            """.trimIndent()
        }
        return "Inspect the attached photo carefully and answer this question: \"$q\"\n" +
            "Use only details that are clearly visible in the photo. Be concise and easy to read aloud. " +
            "If the photo is blurry, dark, or does not show the needed detail, say so honestly. Do not guess."
    }

    // Prompt for the side-by-side BEFORE/AFTER closeout compare.
    fun buildBeforeAfterPrompt(findingSummary: String): String {
        val summary = findingSummary.trim().take(400).ifBlank { "the reported safety hazard" }
        return """
            The attached image shows two photos side by side. The LEFT half is labeled BEFORE and the RIGHT half is labeled AFTER.
            Reported finding: "$summary"
            Compare the BEFORE and AFTER photos and check if this specific hazard is fixed.
            Reply in this exact short format, easy to read aloud:
            Status: <FIXED, PARTIALLY FIXED, or STILL OPEN>
            New Hazard: <any new hazard introduced by the fix, or NONE>
            Closeout: <one concise closeout statement>
            Rules:
            - Judge only from what is clearly visible in the two photos. Do not invent issues.
            - If the photos are blurry, dark, or do not show the hazard area, say so honestly.
            - If a new hazard is visible, name it briefly. Otherwise write NONE.
            - Keep each line short and use plain English.
        """.trimIndent()
    }

    // Composites BEFORE (left) and AFTER (right) into one 1280 px wide labeled JPEG
    // so the single-image WebAiBridge upload can handle both photos.
    fun composeBeforeAfterJpeg(beforeBytes: ByteArray, afterBytes: ByteArray): ByteArray? {
        if (beforeBytes.isEmpty() || afterBytes.isEmpty()) return null
        var before: Bitmap? = null
        var after: Bitmap? = null
        var composite: Bitmap? = null
        return try {
            before = decodeScaled(beforeBytes, HALF_CELL_PX)
            after = decodeScaled(afterBytes, HALF_CELL_PX)
            if (before == null || after == null) return null

            val cellW = HALF_CELL_PX
            val cellH = HALF_CELL_PX
            val headerH = COMPOSITE_HEADER_PX
            val totalW = cellW * 2
            val totalH = headerH + cellH
            composite = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(composite)
            canvas.drawColor(android.graphics.Color.rgb(20, 20, 24))

            val headerPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = android.graphics.Paint.Align.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                textSize = 34f
                color = android.graphics.Color.WHITE
            }
            val beforeBar = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.FILL
                color = android.graphics.Color.rgb(183, 28, 28)
            }
            val afterBar = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.FILL
                color = android.graphics.Color.rgb(27, 94, 32)
            }
            canvas.drawRect(0f, 0f, cellW.toFloat(), headerH.toFloat(), beforeBar)
            canvas.drawRect(cellW.toFloat(), 0f, totalW.toFloat(), headerH.toFloat(), afterBar)
            val baseline = headerH / 2f - (headerPaint.descent() + headerPaint.ascent()) / 2f
            canvas.drawText("BEFORE", cellW / 2f, baseline, headerPaint)
            canvas.drawText("AFTER", cellW + cellW / 2f, baseline, headerPaint)

            val bitmapPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
            val pad = 8f
            fun drawCell(bmp: Bitmap, left: Float) {
                val availW = cellW - pad * 2
                val availH = cellH - pad * 2
                val scale = minOf(availW / bmp.width.toFloat(), availH / bmp.height.toFloat())
                val drawW = (bmp.width * scale).coerceAtMost(availW)
                val drawH = (bmp.height * scale).coerceAtMost(availH)
                val leftX = left + (cellW - drawW) / 2f
                val topY = headerH + (cellH - drawH) / 2f
                canvas.drawBitmap(
                    bmp,
                    null,
                    android.graphics.RectF(leftX, topY, leftX + drawW, topY + drawH),
                    bitmapPaint
                )
            }
            drawCell(before, 0f)
            drawCell(after, cellW.toFloat())
            val divider = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                strokeWidth = 3f
            }
            canvas.drawLine(cellW.toFloat(), 0f, cellW.toFloat(), totalH.toFloat(), divider)

            val out = ByteArrayOutputStream()
            val ok = composite.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            if (ok) out.toByteArray() else null
        } catch (ignored: Exception) {
            null
        } finally {
            try { before?.recycle() } catch (ignored: Exception) {}
            try { after?.recycle() } catch (ignored: Exception) {}
            try { composite?.recycle() } catch (ignored: Exception) {}
        }
    }

    private fun decodeScaled(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / sample > maxDim || h / sample > maxDim) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val maxEdge = maxOf(decoded.width, decoded.height)
        if (maxEdge <= maxDim) return decoded
        val ratio = maxDim.toFloat() / maxEdge.toFloat()
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * ratio).toInt().coerceAtLeast(1),
            (decoded.height * ratio).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    // --- 5-minute pending photo slot ---

    private fun pendingFile(context: Context): File =
        File(context.applicationContext.filesDir, PENDING_FILE_NAME)

    private fun tsPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun savePendingPhoto(context: Context, jpegBytes: ByteArray): Boolean {
        if (jpegBytes.isEmpty()) return false
        return try {
            val app = context.applicationContext
            val file = pendingFile(app)
            file.outputStream().use { it.write(jpegBytes) }
            val now = System.currentTimeMillis()
            tsPrefs(app).edit().putLong(KEY_PENDING_TS, now).apply()
            file.setLastModified(now)
            true
        } catch (ignored: Exception) {
            false
        }
    }

    fun savePendingPhoto(context: Context, uri: Uri): Boolean {
        val bytes = prepareJpegFromUri(context, uri) ?: return false
        return savePendingPhoto(context, bytes)
    }

    fun savePendingPhoto(context: Context, bitmap: Bitmap): Boolean {
        val bytes = prepareJpegFromBitmap(bitmap) ?: return false
        return savePendingPhoto(context, bytes)
    }

    @Synchronized
    fun hasPendingPhoto(context: Context): Boolean {
        val app = context.applicationContext
        val file = pendingFile(app)
        if (!file.isFile || file.length() <= 0L) return false
        val ts = tsPrefs(app).getLong(KEY_PENDING_TS, file.lastModified())
        if (System.currentTimeMillis() - ts > PENDING_TTL_MS) {
            clearPendingPhoto(app)
            return false
        }
        return true
    }

    @Synchronized
    fun loadPendingPhotoBytes(context: Context): ByteArray? {
        if (!hasPendingPhoto(context)) return null
        return try {
            pendingFile(context).readBytes()
        } catch (ignored: Exception) {
            null
        }
    }

    @Synchronized
    fun clearPendingPhoto(context: Context) {
        val app = context.applicationContext
        try {
            pendingFile(app).delete()
        } catch (ignored: Exception) {
        }
        tsPrefs(app).edit().remove(KEY_PENDING_TS).apply()
    }

    // --- Safe image preprocessing (no extra Gradle deps) ---

    // Decodes a photo URI with bounds first, uses power-of-2 inSampleSize so giant
    // 108 MP photos never OOM, applies EXIF rotation, then compresses to JPEG.
    fun prepareJpegFromUri(context: Context, uri: Uri): ByteArray? {
        return try {
            val resolver = context.applicationContext.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null

            var sample = 1
            while (w / sample > MAX_DIMENSION_PX || h / sample > MAX_DIMENSION_PX) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return null

            val orientation = try {
                resolver.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (ignored: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }

            val rotated = when (orientation) {
                ExifInterface.ORIENTATION_NORMAL,
                ExifInterface.ORIENTATION_UNDEFINED -> decoded
                ExifInterface.ORIENTATION_ROTATE_90,
                ExifInterface.ORIENTATION_ROTATE_180,
                ExifInterface.ORIENTATION_ROTATE_270,
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                ExifInterface.ORIENTATION_FLIP_VERTICAL,
                ExifInterface.ORIENTATION_TRANSPOSE,
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    val matrix = Matrix()
                    when (orientation) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                        ExifInterface.ORIENTATION_TRANSPOSE -> {
                            matrix.postRotate(90f)
                            matrix.postScale(-1f, 1f)
                        }
                        ExifInterface.ORIENTATION_TRANSVERSE -> {
                            matrix.postRotate(270f)
                            matrix.postScale(-1f, 1f)
                        }
                    }
                    Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                        .also { if (it !== decoded) decoded.recycle() }
                }
                else -> decoded
            }

            val scaled = scaleToMaxDimension(rotated)
            val out = ByteArrayOutputStream()
            val ok = scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            scaled.recycle()
            if (ok) out.toByteArray() else null
        } catch (ignored: Exception) {
            null
        }
    }

    // Downscales the longest edge to MAX_DIMENSION_PX and compresses at JPEG_QUALITY.
    // The caller's bitmap is never recycled.
    fun prepareJpegFromBitmap(bitmap: Bitmap?): ByteArray? {
        if (bitmap == null || bitmap.isRecycled) return null
        return try {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return null
            val scaled = if (maxOf(w, h) > MAX_DIMENSION_PX) {
                val ratio = MAX_DIMENSION_PX.toFloat() / maxOf(w, h).toFloat()
                Bitmap.createScaledBitmap(
                    bitmap,
                    (w * ratio).toInt().coerceAtLeast(1),
                    (h * ratio).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                bitmap
            }
            val out = ByteArrayOutputStream()
            val ok = scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            if (scaled !== bitmap) scaled.recycle()
            if (ok) out.toByteArray() else null
        } catch (ignored: Exception) {
            null
        }
    }

    private fun scaleToMaxDimension(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        val maxEdge = maxOf(w, h)
        if (maxEdge <= MAX_DIMENSION_PX) return source
        val ratio = MAX_DIMENSION_PX.toFloat() / maxEdge.toFloat()
        val scaled = Bitmap.createScaledBitmap(
            source,
            (w * ratio).toInt().coerceAtLeast(1),
            (h * ratio).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== source) source.recycle()
        return scaled
    }

    // --- Analysis entry points ---

    suspend fun analyzeUri(
        context: Context,
        uri: Uri,
        question: String,
        onlineAvailable: Boolean,
        onStatusUpdate: (String) -> Unit = {}
    ): AnalysisResult = withContext(Dispatchers.IO) {
        val safety = isSafetyQuestion(question)
        val bytes = prepareJpegFromUri(context, uri)
        if (bytes == null || bytes.isEmpty()) {
            AnalysisResult(false, "I could not read that photo. Try picking it again.", safety, false)
        } else {
            analyzeBytes(context, bytes, question, onlineAvailable, onStatusUpdate)
        }
    }

    suspend fun analyzeFile(
        context: Context,
        file: File,
        question: String,
        onlineAvailable: Boolean,
        onStatusUpdate: (String) -> Unit = {}
    ): AnalysisResult = withContext(Dispatchers.IO) {
        val safety = isSafetyQuestion(question)
        if (!file.isFile) {
            AnalysisResult(false, "I could not find that photo file. Try picking it again.", safety, false)
        } else {
            analyzeUri(context, Uri.fromFile(file), question, onlineAvailable, onStatusUpdate)
        }
    }

    suspend fun analyzeBitmap(
        context: Context,
        bitmap: Bitmap,
        question: String,
        onlineAvailable: Boolean,
        onStatusUpdate: (String) -> Unit = {}
    ): AnalysisResult = withContext(Dispatchers.IO) {
        val safety = isSafetyQuestion(question)
        val bytes = prepareJpegFromBitmap(bitmap)
        if (bytes == null || bytes.isEmpty()) {
            AnalysisResult(false, "I could not read that photo. Try picking it again.", safety, false)
        } else {
            analyzeBytes(context, bytes, question, onlineAvailable, onStatusUpdate)
        }
    }

    suspend fun analyzeBytes(
        context: Context,
        jpegBytes: ByteArray,
        question: String,
        onlineAvailable: Boolean,
        onStatusUpdate: (String) -> Unit = {}
    ): AnalysisResult = withContext(Dispatchers.IO) {
        val safety = isSafetyQuestion(question)
        if (jpegBytes.isEmpty()) {
            return@withContext AnalysisResult(false, "I did not get a photo to analyze.", safety, false)
        }
        val webEnabled = try {
            WebAiBridge.loadConfig(context).enabled
        } catch (ignored: Exception) {
            false
        }
        val cleanQuestion = question.trim().ifBlank { "What is the safety finding in this photo?" }
        if (!onlineAvailable) {
            if (safety) {
                return@withContext AnalysisResult(
                    true,
                    SafetyEnvAnalyzer.offlinePhotoFallback(context, cleanQuestion),
                    true,
                    false
                )
            }
            return@withContext AnalysisResult(
                false,
                "You are offline. Connect to the internet, then ask again.",
                safety,
                false
            )
        }
        if (!webEnabled) {
            if (safety) {
                return@withContext AnalysisResult(
                    true,
                    SafetyEnvAnalyzer.offlinePhotoFallback(context, cleanQuestion),
                    true,
                    false
                )
            }
            return@withContext AnalysisResult(
                false,
                "Web AI is turned off. Turn it on in Settings > Web AI URL Bridge, then ask again.",
                safety,
                false
            )
        }
        android.util.Log.d("MapleScreenRead", "PhotoAnalyzer screenshot sent: jpegBytes=${jpegBytes.size} prompt=${buildAnalysisPrompt(cleanQuestion).take(200)}")
        val prompt = buildAnalysisPrompt(cleanQuestion)
        onStatusUpdate(if (safety) "Inspecting safety and environment..." else "Inspecting photo...")
        val result = LocalAiBridge.ask(
            context = context,
            userPrompt = prompt,
            onlineAvailable = true,
            jpegBytes = jpegBytes,
            onStatusUpdate = onStatusUpdate
        )
        val usedWeb = result.source == "web_ai_bridge"
        val ok = usedWeb && result.reply.isNotBlank()
        if (ok) {
            val enriched = if (safety) SafetyEnvAnalyzer.enrichReply(result.reply, cleanQuestion) else result.reply
            return@withContext AnalysisResult(true, enriched, safety, true)
        }
        // Web AI failed or gave no reply: fall back to the offline safety/environmental rule engine.
        if (safety) {
            return@withContext AnalysisResult(
                true,
                SafetyEnvAnalyzer.offlinePhotoFallback(context, cleanQuestion),
                true,
                false
            )
        }
        AnalysisResult(false, result.reply, safety, usedWeb)
    }

    // Before vs. After closeout compare: composites both photos into one labeled JPEG,
    // then asks the vision AI if the specific hazard is FIXED, PARTIALLY FIXED, or STILL OPEN.
    suspend fun analyzeBeforeAfter(
        context: Context,
        beforeBytes: ByteArray,
        afterBytes: ByteArray,
        findingSummary: String,
        onlineAvailable: Boolean,
        onStatusUpdate: (String) -> Unit = {}
    ): AnalysisResult = withContext(Dispatchers.IO) {
        if (beforeBytes.isEmpty() || afterBytes.isEmpty()) {
            return@withContext AnalysisResult(
                false,
                "I need both the before and after photos to compare.",
                true,
                false
            )
        }
        val webEnabled = try {
            WebAiBridge.loadConfig(context).enabled
        } catch (ignored: Exception) {
            false
        }
        if (!onlineAvailable) {
            return@withContext AnalysisResult(
                false,
                "You are offline. Connect to the internet, then ask again.",
                true,
                false
            )
        }
        if (!webEnabled) {
            return@withContext AnalysisResult(
                false,
                "Web AI is turned off. Turn it on in Settings > Web AI URL Bridge, then ask again.",
                true,
                false
            )
        }
        onStatusUpdate("Comparing before and after...")
        val composite = composeBeforeAfterJpeg(beforeBytes, afterBytes)
        if (composite == null || composite.isEmpty()) {
            return@withContext AnalysisResult(
                false,
                "I could not read the before and after photos. Try again.",
                true,
                false
            )
        }
        val result = LocalAiBridge.ask(
            context = context,
            userPrompt = buildBeforeAfterPrompt(findingSummary),
            onlineAvailable = true,
            jpegBytes = composite,
            onStatusUpdate = onStatusUpdate
        )
        val usedWeb = result.source == "web_ai_bridge"
        val ok = usedWeb && result.reply.isNotBlank()
        AnalysisResult(ok, result.reply, true, usedWeb)
    }
}
