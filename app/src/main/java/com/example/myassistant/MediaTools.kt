package com.example.myassistant

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// Holds the document the user attached with the Doc button.
object DocumentStore {
    @Volatile
    var pendingPath: String? = null
    @Volatile
    var pendingName: String = ""
}

object MediaTools {

    private val GEMINI_HOST = "generativelanguage" + ".googleapis.com"

    // ---- Audio playback ----

    @Volatile
    private var audioPlayer: MediaPlayer? = null

    fun playAudio(path: String) {
        Handler(Looper.getMainLooper()).post {
            try {
                audioPlayer?.release()
                val p = MediaPlayer()
                p.setDataSource(path)
                p.setOnCompletionListener {
                    try {
                        it.release()
                    } catch (_: Exception) {
                    }
                    if (audioPlayer === it) audioPlayer = null
                }
                p.prepare()
                p.start()
                audioPlayer = p
            } catch (_: Exception) {
            }
        }
    }

    // ---- Video editing: trim / cut / mute on the phone ----

    suspend fun trimVideo(
        context: Context,
        sourceArg: String,
        startSec: Double,
        endSec: Double,
        mute: Boolean
    ): Pair<String?, String> = withContext(Dispatchers.IO) {
        val source = resolveVideoSource(context, sourceArg)
            ?: return@withContext null to "No video found. Generate a video first or give a video file path."
        val startMs = (startSec.coerceAtLeast(0.0) * 1000.0).toLong()
        val endMs = (endSec * 1000.0).toLong()
        if (endMs <= startMs) return@withContext null to "End time must be bigger than start time."
        try {
            val outFile = File(context.cacheDir, "maple_edit_${System.currentTimeMillis()}.mp4")
            val extractor = MediaExtractor()
            extractor.setDataSource(source.absolutePath)
            val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackMap = HashMap<Int, Int>()
            var durationUs = 0L
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                val keep = mime.startsWith("video/") || (mime.startsWith("audio/") && !mute)
                if (!keep) continue
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    durationUs = maxOf(durationUs, format.getLong(MediaFormat.KEY_DURATION))
                }
                extractor.selectTrack(i)
                trackMap[i] = muxer.addTrack(format)
            }
            if (trackMap.isEmpty()) {
                extractor.release()
                muxer.release()
                outFile.delete()
                return@withContext null to "No video or audio track found in the source file."
            }
            val startUs = (startMs * 1000L).coerceIn(0L, maxOf(0L, durationUs - 1))
            val endUs = if (durationUs > 0L) minOf(endMs * 1000L, durationUs) else endMs * 1000L
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            muxer.start()
            val bufferSize = 1024 * 1024
            val buffer = java.nio.ByteBuffer.allocate(bufferSize)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val trackIndex = extractor.sampleTrackIndex
                if (trackIndex < 0) break
                val sampleTime = extractor.sampleTime
                if (sampleTime > endUs) break
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val outTrack = trackMap[trackIndex]
                if (outTrack != null && sampleTime >= 0L) {
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = (sampleTime - startUs).coerceAtLeast(0L)
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(outTrack, buffer, info)
                }
                extractor.advance()
            }
            muxer.stop()
            muxer.release()
            extractor.release()
            val uri = "file://${outFile.absolutePath}"
            val secs = "%.1f".format(java.util.Locale.US, endMs / 1000.0 - startMs / 1000.0)
            val note = if (mute) " (sound removed)" else ""
            uri to "Edited clip saved: ${source.name} from ${startMs / 1000.0}s to ${endMs / 1000.0}s, length ${secs}s$note."
        } catch (e: Exception) {
            null to "Video edit failed: ${e.message ?: "unknown error"}"
        }
    }

    private fun resolveVideoSource(context: Context, sourceArg: String): File? {
        val clean = sourceArg.trim().removePrefix("file://")
        if (clean.isNotEmpty() && clean.lowercase() != "last") {
            val f = File(clean)
            if (f.exists() && f.isFile) return f
            val inCache = File(context.cacheDir, clean)
            if (inCache.exists() && inCache.isFile) return inCache
            return null
        }
        val mp4s = (context.cacheDir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.lowercase().endsWith(".mp4") }
            .sortedByDescending { it.lastModified() }
        return mp4s.firstOrNull()
    }

    // ---- Photo cleanup: remove background, upscale, passport size ----

    suspend fun cleanupPhoto(
        context: Context,
        action: String,
        size: String,
        extraPrompt: String
    ): Pair<Bitmap?, String> = withContext(Dispatchers.IO) {
        val source = RichMediaHelper.pendingPhotoBitmap
            ?: return@withContext null to "Attach or capture a photo first."
        val instruction = when (action) {
            "upscale", "enhance", "hd" ->
                "Upscale and enhance this photo to high resolution. Keep the same subject, colors and framing. Sharpen small details and reduce noise." +
                    if (extraPrompt.isNotBlank()) " Extra request: $extraPrompt" else ""
            "passport", "id", "id_photo" ->
                "Turn this into a formal passport or ID photo. Plain white background, face centered and facing forward, natural lighting, no shadow, formal clothes if possible, keep the person's real face." +
                    if (extraPrompt.isNotBlank()) " Extra request: $extraPrompt" else ""
            else ->
                "Remove the background of this photo completely and replace it with a clean plain white background. Keep the main subject exactly the same, sharp edges." +
                    if (extraPrompt.isNotBlank()) " Extra request: $extraPrompt" else ""
        }
        val (bmp, caption) = RichMediaHelper.editPhotoBitmap(context, instruction, source)
        if (bmp == null) return@withContext null to caption

        var result = bmp
        if (action == "passport" || action == "id" || action == "id_photo") {
            val (w, h) = passportDims(size)
            result = centerCropScale(bmp, w, h)
        }
        RichMediaHelper.pendingPhotoBitmap = result
        val label = when (action) {
            "upscale", "enhance", "hd" -> "Photo upscaled and enhanced."
            "passport", "id", "id_photo" -> "Passport photo made (${size.ifBlank { "2x2" }})."
            else -> "Background removed."
        }
        result to "$label Shown in Maple chat."
    }

    private fun passportDims(size: String): Pair<Int, Int> {
        val s = size.trim().lowercase()
        return when {
            s.contains("35") || s.contains("45mm") -> 413 to 531
            s.contains("1x1") || s.contains("2x2") || s.contains("square") -> 600 to 600
            s.contains("2x3") || s.contains("3x4") || s.contains("passport") || s.isBlank() -> 600 to 900
            else -> 600 to 600
        }
    }

    private fun centerCropScale(bmp: Bitmap, targetW: Int, targetH: Int): Bitmap {
        val targetRatio = targetW.toFloat() / targetH.toFloat()
        val srcRatio = bmp.width.toFloat() / bmp.height.toFloat()
        val cropW: Int
        val cropH: Int
        if (srcRatio > targetRatio) {
            cropH = bmp.height
            cropW = (bmp.height * targetRatio).toInt().coerceAtLeast(1)
        } else {
            cropW = bmp.width
            cropH = (bmp.width / targetRatio).toInt().coerceAtLeast(1)
        }
        val cropped = Bitmap.createBitmap(bmp, (bmp.width - cropW) / 2, (bmp.height - cropH) / 2, cropW, cropH)
        val scaled = Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
        if (scaled !== cropped) cropped.recycle()
        return scaled
    }

    // ---- Audio generation: music, sound effect, voiceover ----

    suspend fun generateAudio(
        context: Context,
        type: String,
        prompt: String,
        voice: String
    ): Pair<String?, String> = withContext(Dispatchers.IO) {
        val key = LlmClient.resolveGeminiKey(context)
        if (key.isBlank()) {
            return@withContext null to "No Gemini API key configured. Open Settings > API Pool."
        }
        val kind = type.trim().lowercase()
        if (kind == "voiceover" || kind == "voice" || kind == "speech" || kind == "tts") {
            generateVoiceover(context, key, prompt, voice)
        } else {
            generateMusicOrSound(context, key, prompt, kind)
        }
    }

    private fun findModels(key: String, predicate: (String, String) -> Boolean): List<String> {
        val out = ArrayList<String>()
        try {
            val conn = (URL("https://$GEMINI_HOST/v1beta/models?key=$key").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 12000
            }
            if (conn.responseCode !in 200..299) return out
            val raw = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONObject(raw).optJSONArray("models") ?: return out
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name").removePrefix("models/")
                val methods = obj.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                if (predicate(name.lowercase(), methods)) out.add(name)
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun generateVoiceover(context: Context, key: String, text: String, voice: String): Pair<String?, String> {
        val discovered = findModels(key) { lower, methods ->
            lower.contains("tts") && !lower.contains("embedding") && methods.contains("generateContent")
        }
        val candidates = (discovered + listOf("gemini-2.5-flash-preview-tts", "gemini-2.5-pro-preview-tts")).distinct()
        val voiceName = voice.ifBlank { "Kore" }
        val speechConfig = JSONObject()
            .put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName)))
        val payload = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))
                )
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put("speechConfig", speechConfig)
            )
            .toString()
        var lastError = "Voiceover failed."
        for (model in candidates) {
            try {
                val url = "https://$GEMINI_HOST/v1beta/models/$model:generateContent?key=$key"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 12000
                    readTimeout = 60000
                    doOutput = true
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val msg = try {
                        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                    } catch (_: Exception) {
                        raw.take(140)
                    }
                    lastError = "Voiceover HTTP $code ($model)${if (msg.isNotBlank()) ": $msg" else ""}"
                    continue
                }
                val parts = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                var saved: String? = null
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                        val mime = inline.optString("mimeType")
                        if (!mime.startsWith("audio/")) continue
                        val bytes = Base64.decode(inline.optString("data"), Base64.DEFAULT)
                        if (bytes.isEmpty()) continue
                        val isWav = mime.contains("wav") || (bytes.size > 4 && String(bytes, 0, 4) == "RIFF")
                        val outFile = if (isWav) {
                            File(context.cacheDir, "maple_voice_${System.currentTimeMillis()}.wav").also { it.writeBytes(bytes) }
                        } else {
                            val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 24000
                            File(context.cacheDir, "maple_voice_${System.currentTimeMillis()}.wav").also {
                                it.writeBytes(pcmToWav(bytes, rate))
                            }
                        }
                        saved = outFile.absolutePath
                        break
                    }
                }
                if (saved != null) {
                    return saved to "Voiceover made and playing now. Saved as ${File(saved).name}."
                }
                lastError = "Model $model returned no audio."
            } catch (e: Exception) {
                lastError = "Voiceover error: ${e.message ?: "network issue"}"
            }
        }
        return null to lastError
    }

    private fun pcmToWav(pcm: ByteArray, sampleRate: Int = 24000, channels: Int = 1, bits: Int = 16): ByteArray {
        val byteRate = sampleRate * channels * bits / 8
        val dataSize = pcm.size
        val out = ByteArrayOutputStream()
        fun writeStr(s: String) {
            out.write(s.toByteArray(Charsets.US_ASCII))
        }
        fun le32(v: Int) {
            out.write(v and 0xff)
            out.write((v shr 8) and 0xff)
            out.write((v shr 16) and 0xff)
            out.write((v shr 24) and 0xff)
        }
        fun le16(v: Int) {
            out.write(v and 0xff)
            out.write((v shr 8) and 0xff)
        }
        writeStr("RIFF")
        le32(36 + dataSize)
        writeStr("WAVE")
        writeStr("fmt ")
        le32(16)
        le16(1)
        le16(channels)
        le32(sampleRate)
        le32(byteRate)
        le16(channels * bits / 8)
        le16(bits)
        writeStr("data")
        le32(dataSize)
        out.write(pcm)
        return out.toByteArray()
    }

    private fun generateMusicOrSound(
        context: Context,
        key: String,
        prompt: String,
        kind: String
    ): Pair<String?, String> {
        val discovered = findModels(key) { lower, methods ->
            lower.contains("lyria") && methods.contains("predict")
        }
        if (discovered.isEmpty()) {
            // Try known Lyria names anyway, in case the list call is limited.
            val fallback = listOf("lyria-3-clip", "lyria-2-clip", "lyria-002")
            val result = tryLyriaModels(context, key, prompt, kind, fallback)
            if (result.first != null) return result
        }
        val candidates = (discovered + listOf("lyria-3-clip", "lyria-2-clip", "lyria-002")).distinct()
        val result = tryLyriaModels(context, key, prompt, kind, candidates)
        if (result.first != null) return result
        return null to "Music and sound generation is not available on this API key. Voiceover works. Details: ${result.second}"
    }

    private fun tryLyriaModels(
        context: Context,
        key: String,
        prompt: String,
        kind: String,
        candidates: List<String>
    ): Pair<String?, String> {
        val fullPrompt = if (kind == "sound" || kind == "sound_effect" || kind == "sfx") {
            "Sound effect: $prompt"
        } else {
            prompt
        }
        val payload = JSONObject()
            .put("instances", JSONArray().put(JSONObject().put("prompt", fullPrompt)))
            .put("parameters", JSONObject().put("sample_count", 1))
            .toString()
        var lastError = "No Lyria model worked."
        for (model in candidates) {
            try {
                val url = "https://$GEMINI_HOST/v1beta/models/$model:predict?key=$key"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 12000
                    readTimeout = 90000
                    doOutput = true
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val msg = try {
                        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                    } catch (_: Exception) {
                        raw.take(140)
                    }
                    lastError = "Music HTTP $code ($model)${if (msg.isNotBlank()) ": $msg" else ""}"
                    continue
                }
                val audio = findAudioBytes(JSONObject(raw)) ?: continue
                val ext = if (audio.size > 4 && String(audio, 0, 4) == "RIFF") "wav" else "mp3"
                val outFile = File(context.cacheDir, "maple_audio_${System.currentTimeMillis()}.$ext")
                outFile.writeBytes(audio)
                val label = if (kind == "sound" || kind == "sound_effect" || kind == "sfx") "Sound effect" else "Music"
                return outFile.absolutePath to "$label made and playing now. Saved as ${outFile.name}."
            } catch (e: Exception) {
                lastError = "Music error: ${e.message ?: "network issue"}"
            }
        }
        return null to lastError
    }

    // Finds the first big base64 audio string in a JSON result.
    private fun findAudioBytes(obj: Any?, depth: Int = 0): ByteArray? {
        if (depth > 8) return null
        when (obj) {
            is JSONObject -> {
                for (key in listOf("audioContent", "bytesBase64Encoded", "data")) {
                    val value = obj.optString(key)
                    if (value.length > 400) {
                        try {
                            val bytes = Base64.decode(value, Base64.DEFAULT)
                            if (bytes.size > 500) return bytes
                        } catch (_: Exception) {
                        }
                    }
                }
                val keys = obj.keys()
                while (keys.hasNext()) {
                    findAudioBytes(obj.opt(keys.next()), depth + 1)?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until obj.length()) {
                    findAudioBytes(obj.opt(i), depth + 1)?.let { return it }
                }
            }
        }
        return null
    }

    // ---- Photo translation ----

    suspend fun translatePhoto(context: Context, language: String): Pair<Boolean, String> {
        val photo = RichMediaHelper.pendingPhotoBitmap
            ?: return false to "Attach or capture a photo first, then ask to translate the text in it."
        val jpeg = withContext(Dispatchers.IO) {
            val stream = ByteArrayOutputStream()
            photo.compress(Bitmap.CompressFormat.JPEG, 86, stream)
            stream.toByteArray()
        }
        val prompt = "Read all text in this image. Detect its language. Translate all the text into $language. " +
            "Show the original text, then the translation. Keep the layout order of lines."
        return RichMediaHelper.analyzeImageJpeg(context, jpeg, prompt)
    }

    // ---- Documents: read / summarize / answer / edit ----

    private fun resolveDocPath(arg: String): File? {
        val clean = arg.trim().removePrefix("file://")
        if (clean.isNotEmpty() && clean.lowercase() != "last") {
            val f = File(clean)
            if (f.exists() && f.isFile) return f
        }
        val pending = DocumentStore.pendingPath
        if (!pending.isNullOrBlank()) {
            val f = File(pending)
            if (f.exists() && f.isFile) return f
        }
        return null
    }

    private fun extractDocxText(file: File): String {
        return try {
            ZipInputStream(file.inputStream()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name == "word/document.xml") {
                        val xml = zip.readBytes().toString(Charsets.UTF_8)
                        val withBreaks = xml
                            .replace("</w:p>", "\n")
                            .replace("<w:br/>", "\n")
                            .replace("<w:tab/>", "\t")
                        val text = withBreaks.replace(Regex("<[^>]+>"), "")
                        return unescapeXml(text).trim()
                    }
                    entry = zip.nextEntry
                }
            }
            ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractXlsxText(file: File): String {
        return try {
            val chunks = ArrayList<String>()
            ZipInputStream(file.inputStream()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name.contains("sharedStrings") || entry.name.contains("worksheets/sheet")) {
                        val xml = zip.readBytes().toString(Charsets.UTF_8)
                        val text = xml
                            .replace("</t>", " ")
                            .replace("</row>", "\n")
                            .replace("</c>", "\t")
                        val plain = text.replace(Regex("<[^>]+>"), "")
                        val cleaned = unescapeXml(plain)
                            .replace(Regex("[ \t]+"), " ")
                            .replace(Regex(" ?\\n ?"), "\n")
                            .trim()
                        if (cleaned.isNotBlank()) chunks.add(cleaned)
                    }
                    entry = zip.nextEntry
                }
            }
            chunks.joinToString("\n")
        } catch (_: Exception) {
            ""
        }
    }

    private fun unescapeXml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    private fun extractPlainText(file: File): String {
        return try {
            file.readText(Charsets.UTF_8).take(24000)
        } catch (_: Exception) {
            ""
        }
    }

    private suspend fun extractDocumentText(file: File): String = withContext(Dispatchers.IO) {
        val name = file.name.lowercase()
        when {
            name.endsWith(".docx") -> extractDocxText(file)
            name.endsWith(".xlsx") -> extractXlsxText(file)
            name.endsWith(".pdf") || name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".csv") ||
                name.endsWith(".json") || name.endsWith(".xml") || name.endsWith(".html") || name.endsWith(".log") ->
                extractPlainText(file)
            else -> extractPlainText(file)
        }
    }

    private fun pdfToJpegs(file: File, maxPages: Int = 6): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(pfd)
        try {
            val count = minOf(renderer.pageCount, maxPages)
            for (i in 0 until count) {
                val page = renderer.openPage(i)
                try {
                    val scale = 1400f / maxOf(page.width, page.height).coerceAtLeast(1)
                    val w = (page.width * scale).toInt().coerceAtLeast(1)
                    val h = (page.height * scale).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val stream = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 72, stream)
                    bmp.recycle()
                    out.add(stream.toByteArray())
                } finally {
                    page.close()
                }
            }
        } finally {
            renderer.close()
            pfd.close()
        }
        return out
    }

    suspend fun readDocument(context: Context, question: String, pathArg: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val file = resolveDocPath(pathArg)
                ?: return@withContext false to "No document found. Tap Doc in Maple chat and pick a PDF, Word, Excel, or text file first."
            val ask = question.ifBlank { "Summarize this document in a few clear points." }
            val name = file.name.lowercase()
            if (name.endsWith(".pdf")) {
                val pages = try {
                    pdfToJpegs(file)
                } catch (e: Exception) {
                    return@withContext false to "Could not open PDF: ${e.message ?: "broken file"}"
                }
                if (pages.isEmpty()) return@withContext false to "This PDF has no readable pages."
                val prompt = "These images are pages of a PDF document (${file.name}). Read the pages and answer this request: $ask. Include the main facts, numbers, and names."
                return@withContext askGemini(context, prompt, pages)
            }
            val text = extractDocumentText(file)
            if (text.isBlank()) return@withContext false to "Could not read any text from ${file.name}."
            val prompt = "This is the text of the document ${file.name}:\n\n$text\n\nRequest: $ask\nAnswer in 1-5 short lines, or in clear points for a summary."
            askGemini(context, prompt)
        }

    suspend fun editDocument(context: Context, instruction: String, pathArg: String): Pair<String, String> =
        withContext(Dispatchers.IO) {
            val file = resolveDocPath(pathArg)
                ?: return@withContext "No document found. Tap Doc in Maple chat and pick a PDF, Word, Excel, or text file first." to ""
            val lower = file.name.lowercase()
            if (lower.endsWith(".pdf")) {
                return@withContext "PDF files cannot be edited directly. Pick a Word, Excel, or text file with the Doc button." to ""
            }
            val text = extractDocumentText(file)
            if (text.isBlank()) return@withContext "Could not read any text from ${file.name}." to ""
            val prompt = "Rewrite the document text below according to this instruction: $instruction\n" +
                "Keep the same language and facts unless the instruction says to change them. Return only the new document text, with no extra notes.\n\nDOCUMENT:\n$text"
            val (ok, newText) = askGemini(context, prompt)
            if (!ok) return@withContext newText to ""
            val base = file.nameWithoutExtension.ifBlank { "maple_doc" }
            val stamp = System.currentTimeMillis() % 100000
            val result: Pair<String, String> = when {
                lower.endsWith(".docx") -> {
                    val outName = "${base}_edited.docx"
                    val saved = saveToDownloads(
                        context, outName,
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        buildDocx(newText)
                    )
                    "Edited Word document saved as $saved." to saved
                }
                lower.endsWith(".xlsx") -> {
                    val outName = "${base}_edited.csv"
                    val csv = newText.lines().joinToString("\n") { line ->
                        line.split(Regex("\\s{2,}|\\t")).joinToString(",") { cell ->
                            if (cell.contains(",") || cell.contains("\"")) "\"${cell.replace("\"", "\"\"")}\"" else cell
                        }
                    }
                    val saved = saveToDownloads(context, outName, "text/csv", csv.toByteArray(Charsets.UTF_8))
                    "Edited spreadsheet saved as CSV: $saved." to saved
                }
                else -> {
                    val outName = "${base}_edited_$stamp.txt"
                    val saved = saveToDownloads(context, outName, "text/plain", newText.toByteArray(Charsets.UTF_8))
                    "Edited document saved as $saved." to saved
                }
            }
            val preview = newText.take(400).let { if (newText.length > 400) "$it..." else it }
            "${result.first} Preview: $preview" to result.second
        }

    private fun buildDocx(text: String): ByteArray {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val paragraphs = text.lines().joinToString("") { line ->
            "<w:p><w:r><w:t xml:space=\"preserve\">${esc(line)}</w:t></w:r></w:p>"
        }
        val documentXml = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:body>$paragraphs<w:sectPr/></w:body></w:document>"
        val contentTypes = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
            "</Types>"
        val rels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
            "</Relationships>"
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            fun put(entryName: String, content: String) {
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put("[Content_Types].xml", contentTypes)
            put("_rels/.rels", rels)
            put("word/document.xml", documentXml)
        }
        return bos.toByteArray()
    }

    private fun saveToDownloads(context: Context, displayName: String, mime: String, bytes: ByteArray): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Maple")
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { it.write(bytes) }
                    return "Downloads/Maple/$displayName".also { savedPaths.add(it) }
                }
            }
            val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Maple")
            } else {
                File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Maple")
            }
            dir.mkdirs()
            val f = File(dir, displayName)
            f.writeBytes(bytes)
            f.absolutePath
        } catch (e: Exception) {
            "Downloads (failed: ${e.message ?: "save error"})"
        }
    }

    // Keeps saved file paths so other tools can find "last" document.
    val savedPaths = ArrayList<String>()

    // ---- Plain Gemini calls (text and images) ----

    private fun askGemini(context: Context, prompt: String, jpegs: List<ByteArray> = emptyList()): Pair<Boolean, String> {
        val key = LlmClient.resolveGeminiKey(context)
        if (key.isBlank()) return false to "No Gemini API key configured. Open Settings > API Pool."
        val savedModel = LlmClient.normalizeModel(
            context.getSharedPreferences("llm_prefs", Context.MODE_PRIVATE)
                .getString("model", LlmClient.DEFAULT_MODEL)
                .orEmpty()
        )
        val models = listOf(savedModel, "gemini-3.5-flash-lite", "gemini-3.8-flash").filter { it.isNotBlank() }.distinct()
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        for (jpg in jpegs) {
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", Base64.encodeToString(jpg, Base64.NO_WRAP))
                )
            )
        }
        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .toString()
        var lastError = "Gemini request failed."
        for (model in models) {
            try {
                val url = "https://$GEMINI_HOST/v1beta/models/$model:generateContent?key=$key"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 12000
                    readTimeout = 45000
                    doOutput = true
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code in 200..299) {
                    val respParts = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")
                    val text = buildString {
                        if (respParts != null) {
                            for (i in 0 until respParts.length()) {
                                append(respParts.optJSONObject(i)?.optString("text").orEmpty())
                            }
                        }
                    }.trim()
                    if (text.isNotBlank()) return true to text
                    lastError = "Empty reply from $model."
                } else {
                    val msg = try {
                        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                    } catch (_: Exception) {
                        raw.take(140)
                    }
                    lastError = "Gemini HTTP $code ($model)${if (msg.isNotBlank()) ": $msg" else ""}"
                }
            } catch (e: Exception) {
                lastError = "Gemini error: ${e.message ?: "network issue"}"
            }
        }
        return false to lastError
    }
}
