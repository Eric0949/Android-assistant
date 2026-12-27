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
        "osh", "osha", "dole", "risk assessment", "near miss", "violation"
    )

    private val PHOTO_PHRASES = listOf(
        "this photo", "this picture", "this image", "this pic", "in the photo",
        "analyze this", "check this photo", "inspect this", "look at this",
        "safety finding"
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
                You are a workplace and field safety inspector. Inspect the attached photo and answer this question: "$q"
                Reply in this exact short format, easy to read aloud:
                Finding: <visible unsafe condition or unsafe act>
                Severity: <CRITICAL, HIGH, MEDIUM, or LOW>
                Risk: <what could happen: injury, fire, shock, fall, and so on>
                Corrective Action: <immediate practical fix and required PPE or control>
                Rules:
                - Report only hazards that are clearly visible in the photo. Do not invent issues.
                - If the photo is blurry or dark, or shows no clear hazard, say so honestly.
                - Keep each line short and concise. Use plain English.
            """.trimIndent()
        }
        return "Inspect the attached photo carefully and answer this question: \"$q\"\n" +
            "Use only details that are clearly visible in the photo. Be concise and easy to read aloud. " +
            "If the photo is blurry, dark, or does not show the needed detail, say so honestly. Do not guess."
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
        if (!onlineAvailable) {
            return@withContext AnalysisResult(
                false,
                "You are offline. Connect to the internet, then ask again.",
                safety,
                false
            )
        }
        if (!webEnabled) {
            return@withContext AnalysisResult(
                false,
                "Web AI is turned off. Turn it on in Settings > Web AI URL Bridge, then ask again.",
                safety,
                false
            )
        }
        val cleanQuestion = question.trim().ifBlank { "What is the safety finding in this photo?" }
        val prompt = buildAnalysisPrompt(cleanQuestion)
        onStatusUpdate(if (safety) "Inspecting safety..." else "Inspecting photo...")
        val result = LocalAiBridge.ask(
            context = context,
            userPrompt = prompt,
            onlineAvailable = true,
            jpegBytes = jpegBytes,
            onStatusUpdate = onStatusUpdate
        )
        val usedWeb = result.source == "web_ai_bridge"
        val ok = usedWeb && result.reply.isNotBlank()
        AnalysisResult(ok, result.reply, safety, usedWeb)
    }
}
