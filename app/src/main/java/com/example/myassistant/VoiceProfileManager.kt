package com.example.myassistant

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import android.widget.Toast
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

object VoiceProfileManager {
    private const val PREFS = "maple_voice_security"
    private const val KEY_LOCK_ENABLED = "voice_lock_enabled"
    private const val KEY_TEXT_DEPENDENT = "text_dependent_enabled"
    private const val KEY_PASSPHRASE = "voice_passphrase"
    private const val KEY_ENCRYPTED_PROFILE = "encrypted_voiceprint_v2"
    private const val KEY_PROFILE_IV = "encrypted_voiceprint_iv"
    private const val KEY_PITCH_HZ = "enrolled_pitch_hz"
    private const val KEYSTORE_ALIAS = "MapleVoiceprintMasterKey"

    private const val SAMPLE_RATE = 16000
    // Unified capture source: must match the Gemini Live mic path (VOICE_COMMUNICATION)
    // so enrollment and verification use the same Bluetooth mic route and DSP.
    private const val CAPTURE_AUDIO_SOURCE = MediaRecorder.AudioSource.VOICE_COMMUNICATION
    private const val FRAME_SIZE = 512
    private const val HOP_SIZE = 256
    private const val NUM_BANDS = 24
    const val ENROLL_TAKES = 5
    private const val ENROLL_MIN_TAKES = 3
    private const val ENROLL_MAX_ATTEMPTS = 8
    const val ENROLL_TAKE_MS = 3500
    const val ENROLL_PHRASE = "Maple, this is my voice. Open my daily notes."

    enum class EnrollmentPhase { PREPARE, COUNTDOWN, SPEAK, CAPTURED, RETRY, FINISHED }

    data class EnrollmentUiState(
        val phase: EnrollmentPhase = EnrollmentPhase.PREPARE,
        val sampleIndex: Int = 1,
        val totalSamples: Int = ENROLL_TAKES,
        val elapsedMs: Int = 0,
        val durationMs: Int = ENROLL_TAKE_MS,
        val countdownSec: Int = 0,
        val message: String = ""
    )
    private const val VERIFY_CAPTURE_MS = 3000
    private const val MAX_VERIFY_SECONDS = 4
    private const val MAX_TURN_BUFFER_BYTES = 192000
    // Legacy 48-number voiceprint thresholds.
    private const val SIMILARITY_THRESHOLD = 0.70f
    // Voice dynamics (pitch/level swings) change between tries, so they get a small weight.
    private const val STD_FEATURE_WEIGHT = 0.15f
    private const val LEGACY_STD_FEATURE_WEIGHT = 0.35f
    private const val PROFILE_FORMAT_VERSION = 5

    // Neural speaker embedding (sherpa-onnx + 3D-Speaker CAM++).
    private const val SHERPA_MODEL_ASSET = "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
    private const val LEGACY_EMBEDDING_DIM = NUM_BANDS * 2
    private const val SHERPA_SIMILARITY_THRESHOLD = 0.50f
    // A live sample is added to the voiceprint only after a strong, verified match.
    private const val LEARN_MIN_SIMILARITY = 0.62f
    private const val MAX_PROFILE_EMBEDDINGS = 12
    private const val ADAPT_INTERVAL_MS = 45_000L

    @Volatile
    private var sherpaExtractor: SpeakerEmbeddingExtractor? = null
    @Volatile
    private var sherpaInitFailed = false
    private val sherpaLock = Any()
    private val adaptLock = Any()
    private val lastAdaptAt = HashMap<String, Long>()

    data class VerificationResult(
        val verified: Boolean,
        val similarity: Float,
        val livenessPassed: Boolean,
        val reason: String
    )

    private data class VoiceFeatures(
        val embedding: FloatArray,
        val pitchHz: Float,
        val livenessOk: Boolean,
        val livenessNote: String
    )

    data class VoiceProfileInfo(val id: String, val name: String, val pitchHz: Float)

    private data class EnrolledProfile(
        val id: String,
        val name: String,
        val embeddings: List<FloatArray>,
        val pitches: List<Float>,
        val pitchHz: Float
    )

    @Volatile
    private var cachedProfiles: List<EnrolledProfile>? = null

    // Settings & profile queries

    fun isVoiceLockEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOCK_ENABLED, false)

    fun setVoiceLockEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LOCK_ENABLED, enabled)
            .apply()
    }

    fun isTextDependentEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_TEXT_DEPENDENT, false)

    fun setTextDependentMode(context: Context, enabled: Boolean, passphrase: String = "") {
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TEXT_DEPENDENT, enabled)
        if (passphrase.isNotBlank()) {
            edit.putString(KEY_PASSPHRASE, passphrase.trim().lowercase())
        }
        edit.apply()
    }

    fun getPassphrase(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PASSPHRASE, "")
            .orEmpty()

    fun getEnrolledPitch(context: Context): Float =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat(KEY_PITCH_HZ, 0f)

    fun listVoiceProfiles(context: Context): List<VoiceProfileInfo> =
        loadProfiles(context).map { p -> VoiceProfileInfo(p.id, p.name, p.pitchHz) }

    fun deleteVoiceProfile(context: Context, voiceName: String): String {
        val cleanName = voiceName.trim()
        val existing = loadProfiles(context)
        if (existing.isEmpty()) return "No enrolled voice to delete."
        val remaining = existing.filter { !it.name.equals(cleanName, ignoreCase = true) }
        if (remaining.size == existing.size) return "Voice '$cleanName' not found."
        val saved = if (remaining.isEmpty()) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_ENCRYPTED_PROFILE)
                .remove(KEY_PROFILE_IV)
                .putFloat(KEY_PITCH_HZ, 0f)
                .apply()
            true
        } else {
            saveEncryptedProfiles(context, remaining)
        }
        cachedProfiles = null
        return if (saved) {
            if (remaining.isEmpty()) {
                setVoiceLockEnabled(context, false)
            }
            "Deleted voice '$cleanName'. Registered voices: ${remaining.size}."
        } else {
            "Failed to update voiceprint."
        }
    }

    // Enrollment & verification

    suspend fun enrollOwnerVoice(
        context: Context,
        optionalPassphrase: String = "",
        onProgress: (EnrollmentUiState) -> Unit = {}
    ): String = enrollVoice(context, "Owner", optionalPassphrase, onProgress)

    // Enrolls one more person. A voice with the same name is replaced.
    suspend fun enrollVoice(
        context: Context,
        voiceName: String,
        optionalPassphrase: String = "",
        onProgress: (EnrollmentUiState) -> Unit = {}
    ): String = withContext(Dispatchers.IO) {
        val cleanName = voiceName.trim().ifEmpty { "Owner" }
        fun emit(
            phase: EnrollmentPhase,
            sampleIndex: Int,
            elapsedMs: Int = 0,
            countdownSec: Int = 0,
            message: String = ""
        ) {
            onProgress(
                EnrollmentUiState(
                    phase = phase,
                    sampleIndex = sampleIndex.coerceIn(1, ENROLL_TAKES),
                    elapsedMs = elapsedMs,
                    countdownSec = countdownSec,
                    message = message
                )
            )
        }

        val takes = ArrayList<VoiceFeatures>()
        var lastProblem = "Not enough clear speech detected. Speak closer to the mic and retry."
        var attempts = 0
        while (takes.size < ENROLL_TAKES && attempts < ENROLL_MAX_ATTEMPTS) {
            attempts++
            val sampleNumber = takes.size + 1
            if (attempts > 1) delay(500L)
            for (sec in 3 downTo 1) {
                emit(
                    EnrollmentPhase.COUNTDOWN,
                    sampleNumber,
                    countdownSec = sec,
                    message = "Get ready for sample $sampleNumber of $ENROLL_TAKES"
                )
                delay(450L)
            }
            emit(
                EnrollmentPhase.SPEAK,
                sampleNumber,
                elapsedMs = 0,
                message = "Speak now"
            )
            val pcm = capturePcmSamples(context, durationMs = ENROLL_TAKE_MS, tag = "enroll") { elapsed ->
                emit(
                    EnrollmentPhase.SPEAK,
                    sampleNumber,
                    elapsedMs = elapsed,
                    message = "Speak now"
                )
            }
            emit(
                EnrollmentPhase.CAPTURED,
                sampleNumber,
                elapsedMs = ENROLL_TAKE_MS,
                message = "Stop speaking. Checking sample..."
            )
            if (pcm == null) {
                lastProblem = "Microphone busy or permission denied. Try enrolling again."
                emit(EnrollmentPhase.RETRY, sampleNumber, message = lastProblem)
                delay(1100L)
                continue
            }
            val features = extractVoiceFeatures(context, pcm)
            if (features == null) {
                lastProblem = "Too quiet or no clear speech. Speak louder and retry."
                emit(EnrollmentPhase.RETRY, sampleNumber, message = lastProblem)
                delay(1100L)
                continue
            }
            if (!features.livenessOk) {
                lastProblem = "Sample rejected (${features.livenessNote}). Speak live into the mic."
                emit(EnrollmentPhase.RETRY, sampleNumber, message = lastProblem)
                delay(1100L)
                continue
            }
            takes.add(features)
            emit(
                EnrollmentPhase.CAPTURED,
                takes.size,
                elapsedMs = ENROLL_TAKE_MS,
                message = "Sample ${takes.size} of $ENROLL_TAKES captured."
            )
        }
        if (takes.size < ENROLL_MIN_TAKES) {
            val msg = if (takes.isEmpty()) lastProblem
            else "Only ${takes.size} clear samples captured. Need at least $ENROLL_MIN_TAKES. Re-enroll in a quiet place."
            emit(EnrollmentPhase.FINISHED, takes.size, message = msg)
            return@withContext msg
        }

        val validPitches = takes.map { it.pitchHz }.filter { it > 40f }
        val meanPitch = if (validPitches.isEmpty()) 0f else validPitches.average().toFloat()
        val newProfile = EnrolledProfile(
            id = profileIdFor(cleanName),
            name = cleanName,
            embeddings = takes.map { it.embedding },
            pitches = takes.map { it.pitchHz },
            pitchHz = meanPitch
        )
        val existing = loadProfiles(context)
        val merged = existing.filter {
            !it.name.equals(cleanName, ignoreCase = true) && it.id != newProfile.id
        } + newProfile
        val saved = saveEncryptedProfiles(context, merged)
        if (!saved) {
            val msg = "Failed to seal voiceprint inside Android Keystore."
            emit(EnrollmentPhase.FINISHED, takes.size, message = msg)
            return@withContext msg
        }
        cachedProfiles = null

        setVoiceLockEnabled(context, true)
        if (optionalPassphrase.isNotBlank()) {
            setTextDependentMode(context, true, optionalPassphrase)
        }
        val doneMsg = "Voiceprint for $cleanName enrolled from ${takes.size} samples and encrypted in Android Keystore (${meanPitch.toInt()}Hz). Registered voices: ${merged.size}."
        emit(EnrollmentPhase.FINISHED, takes.size, message = doneMsg)
        doneMsg
    }

    suspend fun verifySpeakerMatchesOwner(
        context: Context,
        spokenTranscript: String = ""
    ): Boolean {
        val result = verifyCommand(context, spokenTranscript)
        if (!result.verified) {
            notifyRejected(context, result.reason)
            // In stealth mode a rejected voice would otherwise look like Maple ignored the wake word.
            if (isSpeakerMismatch(result) && ConversationManager.isStealthModeOn(context)) {
                sayNotRecognized(context)
            }
        }
        return result.verified
    }

    suspend fun verifyCommand(
        context: Context,
        spokenTranscript: String = ""
    ): VerificationResult = withContext(Dispatchers.IO) {
        if (!isVoiceLockEnabled(context)) {
            return@withContext VerificationResult(true, 1f, true, "Voice lock disabled")
        }
        val profiles = loadProfiles(context)
        if (profiles.isEmpty()) {
            return@withContext VerificationResult(
                false,
                0f,
                false,
                "No enrolled voiceprint found in Keystore."
            )
        }
        if (isTextDependentEnabled(context)) {
            val passReason = checkPassphrase(context, spokenTranscript)
            if (passReason != null) {
                return@withContext VerificationResult(false, 0f, true, passReason)
            }
        }
        // Capture two short takes if the first is too quiet, so the owner gets a fair retry.
        // Use the shared live mic ring buffer first; open the mic only when it is empty.
        var pcm = snapshotLivePcm().takeIf { it.size >= SAMPLE_RATE / 2 }
            ?.let { pcm16BytesToShorts(it) }
            ?: capturePcmSamples(context, durationMs = VERIFY_CAPTURE_MS, tag = "verify")
        var live = pcm?.let { extractVoiceFeatures(context, it) }
        if (live == null) {
            delay(150L)
            pcm = capturePcmSamples(context, durationMs = VERIFY_CAPTURE_MS, tag = "verify")
            live = pcm?.let { extractVoiceFeatures(context, it) }
        }
        if (pcm == null) {
            return@withContext VerificationResult(
                false,
                0f,
                false,
                "Unable to sample live mic audio."
            )
        }
        if (live == null) {
            return@withContext VerificationResult(
                false,
                0f,
                false,
                "Speech too quiet or noisy to verify."
            )
        }
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val inputDevice = audioManager?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.firstOrNull()
        Log.d(
            "MapleVoice",
            "verify: samples=${pcm?.size ?: 0}, sampleRate=$SAMPLE_RATE, source=VOICE_COMMUNICATION, " +
                "rms=${pcm?.let { rmsOfShorts(it) } ?: 0f}, audioMode=${audioManager?.mode}, " +
                "inputDevice=${inputDevice?.productName ?: "unknown"}, scoOn=${audioManager?.isBluetoothScoOn}"
        )
        compareWithProfiles(context, profiles, live)
    }

    fun verifyPcmSync(
        context: Context,
        pcmBytes: ByteArray,
        spokenTranscript: String = ""
    ): VerificationResult {
        if (!isVoiceLockEnabled(context)) {
            return VerificationResult(true, 1f, true, "Voice lock disabled")
        }
        val profiles = loadProfiles(context)
        if (profiles.isEmpty()) {
            return VerificationResult(false, 0f, false, "No enrolled voiceprint found in Keystore.")
        }
        if (isTextDependentEnabled(context)) {
            val passReason = checkPassphrase(context, spokenTranscript)
            if (passReason != null) {
                return VerificationResult(false, 0f, true, passReason)
            }
        }
        // Fall back to the shared live mic ring buffer when no turn PCM was passed.
        val useBytes = if (pcmBytes.size < SAMPLE_RATE / 4) snapshotLivePcm() else pcmBytes
        if (useBytes.size < SAMPLE_RATE / 4) {
            Log.w("MapleVoice", "verifyPcmSync: too few bytes (${useBytes.size})")
            return VerificationResult(false, 0f, false, "Speech too quiet or noisy to verify.")
        }
        val samples = pcm16BytesToShorts(useBytes)
        val maxSamples = SAMPLE_RATE * MAX_VERIFY_SECONDS
        val trimmed = if (samples.size > maxSamples) {
            samples.copyOfRange(samples.size - maxSamples, samples.size)
        } else {
            samples
        }
        val live = extractVoiceFeatures(context, trimmed)
            ?: return VerificationResult(false, 0f, false, "Speech too quiet or noisy to verify.")
        if (!live.livenessOk) {
            return VerificationResult(
                false,
                0f,
                false,
                "Spoof/replay check failed: ${live.livenessNote}"
            )
        }
        return compareWithProfiles(context, profiles, live)
    }

    private fun checkPassphrase(context: Context, spokenTranscript: String): String? {
        val requiredPhrase = getPassphrase(context).trim().lowercase()
        val actual = spokenTranscript.trim().lowercase()
        if (requiredPhrase.isNotEmpty() && !actual.contains(requiredPhrase)) {
            return "Required security passphrase did not match."
        }
        return null
    }

    private fun compareWithProfiles(
        context: Context,
        profiles: List<EnrolledProfile>,
        live: VoiceFeatures
    ): VerificationResult {
        var best: VerificationResult? = null
        for (profile in profiles) {
            val result = compareWithProfile(context, profile, live)
            if (result.verified) return result
            if (best == null || result.similarity > best.similarity) best = result
        }
        return best ?: VerificationResult(false, 0f, true, "No enrolled voiceprint found in Keystore.")
    }

    private fun compareWithProfile(
        context: Context,
        profile: EnrolledProfile,
        live: VoiceFeatures
    ): VerificationResult {
        if (!live.livenessOk) {
            return VerificationResult(
                false,
                0f,
                false,
                "Spoof/replay check failed: ${live.livenessNote}"
            )
        }
        var bestSimilarity = -1f
        var dimensionMismatch = false
        val centroid = FloatArray(live.embedding.size)
        var matchedCount = 0
        for (enrolledVec in profile.embeddings) {
            if (enrolledVec.size != live.embedding.size) {
                dimensionMismatch = true
                continue
            }
            matchedCount++
            for (i in centroid.indices) centroid[i] += enrolledVec[i]
            val sim = cosineSimilarity(enrolledVec, live.embedding)
            if (sim > bestSimilarity) bestSimilarity = sim
        }
        if (matchedCount == 0) {
            return if (dimensionMismatch) {
                VerificationResult(false, 0f, true, "Voiceprint format changed. Re-enroll owner voice.")
            } else {
                VerificationResult(false, 0f, true, "Corrupted voiceprint vector.")
            }
        }
        if (bestSimilarity < -0.5f) {
            return VerificationResult(false, 0f, true, "Corrupted voiceprint vector.")
        }
        // Average all enrollment samples into one stable voice template and blend
        // it with the best single sample score.
        var centroidNormSq = 0f
        for (i in centroid.indices) centroidNormSq += centroid[i] * centroid[i]
        val centroidNorm = sqrt(centroidNormSq).coerceAtLeast(1e-6f)
        for (i in centroid.indices) centroid[i] /= centroidNorm
        val centroidSimilarity = cosineSimilarity(centroid, live.embedding)
        val blended = bestSimilarity * 0.5f + centroidSimilarity * 0.5f
        val similarity = maxOf(blended, centroidSimilarity).coerceIn(-1f, 1f)

        val validPitches = profile.pitches.filter { it > 40f }
        val pitchOk = if (live.pitchHz <= 40f || validPitches.isEmpty()) {
            true
        } else {
            val sorted = validPitches.sorted()
            val medianPitch = sorted[sorted.size / 2]
            val lowBound = maxOf(medianPitch * 0.80f, medianPitch - 28f)
            val highBound = maxOf(medianPitch * 1.22f, medianPitch + 28f)
            live.pitchHz in lowBound..highBound
        }

        val neural = live.embedding.size > LEGACY_EMBEDDING_DIM
        val threshold = if (neural) SHERPA_SIMILARITY_THRESHOLD else SIMILARITY_THRESHOLD
        val passed = similarity >= threshold && pitchOk
        Log.d(
            "MapleVoice",
            "match: similarity=${(similarity * 100).toInt()}%, pitch=${live.pitchHz}, " +
                "threshold=${(threshold * 100).toInt()}%, passed=$passed"
        )
        if (passed && neural && similarity >= LEARN_MIN_SIMILARITY) {
            // Learn this verified voice sample so the voiceprint slowly follows the owner voice.
            adaptProfile(context, profile, live)
        }
        val reason = if (passed) {
            "Verified as ${profile.name} (${(similarity * 100).toInt()}%)"
        } else if (!pitchOk) {
            "Speaker mismatch (pitch differs, ${(similarity * 100).toInt()}% match)"
        } else {
            "Speaker mismatch (${(similarity * 100).toInt()}% match)"
        }
        return VerificationResult(passed, similarity, true, reason)
    }

    /** True when the speaker check failed because the voice does not match the enrolled voice. */
    fun isSpeakerMismatch(result: VerificationResult): Boolean =
        !result.verified && result.reason.startsWith("Speaker mismatch")

    private const val REJECTION_COOLDOWN_MS = 10_000L
    @Volatile
    private var lastRejectionAt = 0L

    /** True while a rejection was announced recently; used to stop repeated TV-triggered speech. */
    fun isRejectionOnCooldown(): Boolean =
        System.currentTimeMillis() - lastRejectionAt < REJECTION_COOLDOWN_MS

    /** Mark a rejection as announced so cooldown applies to speech and toasts. */
    fun markRejectionAnnounced() {
        lastRejectionAt = System.currentTimeMillis()
    }

    /** Maple says this out loud when the voice does not match the voice biometrics. */
    fun sayNotRecognized(context: Context) {
        if (isRejectionOnCooldown()) return
        markRejectionAnnounced()
        Handler(Looper.getMainLooper()).post {
            AIAvatar.speak("I don't recognize you.", context)
        }
    }

    private fun notifyRejected(context: Context, reason: String) {
        val message = "Command rejected: $reason"
        ChatUiBridge.addAssistant(message)
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    // Audio capture & DSP

    @SuppressLint("MissingPermission")
    private fun capturePcmSamples(
        context: Context,
        durationMs: Int,
        tag: String = "verify",
        onElapsed: ((Int) -> Unit)? = null
    ): ShortArray? {
        // One mic owner at a time: when the live session holds the mic, read the
        // shared ring buffer instead of opening a second AudioRecord.
        if (liveCaptureActive) {
            val shared = snapshotLivePcm()
            if (shared.isNotEmpty()) {
                Log.d("MapleVoice", "capture[$tag]: using shared live mic buffer (${shared.size} bytes)")
                return pcm16BytesToShorts(shared)
            }
            return null
        }
        val targetSamples = (SAMPLE_RATE * durationMs) / 1000
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val prevMode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        var switchedMode = false
        // Route to the communications device (Bluetooth intercom mic) consistently,
        // so enrollment and verification share the same capture path.
        try {
            if (audioManager != null && prevMode != AudioManager.MODE_IN_COMMUNICATION) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                switchedMode = true
            }
        } catch (ignored: Exception) {
            switchedMode = false
        }

        val recorder = try {
            AudioRecord(
                CAPTURE_AUDIO_SOURCE,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (ignored: Exception) {
            if (switchedMode) try { audioManager?.mode = prevMode } catch (ignored: Exception) {}
            return null
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            Log.w("MapleVoice", "capture: AudioRecord not initialized, source=$CAPTURE_AUDIO_SOURCE, rate=$SAMPLE_RATE")
            recorder.release()
            if (switchedMode) try { audioManager?.mode = prevMode } catch (ignored: Exception) {}
            return null
        }

        Log.d(
            "MapleVoice",
            "capture[$tag]: source=VOICE_COMMUNICATION($CAPTURE_AUDIO_SOURCE), sampleRate=${recorder.sampleRate}, " +
                "channels=${recorder.channelCount}, format=${recorder.audioFormat}, minBuf=$minBuf, " +
                "audioMode=${audioManager?.mode}, inputDevice=${audioManager?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.firstOrNull()?.productName ?: "unknown"}, " +
                "scoOn=${audioManager?.isBluetoothScoOn}"
        )

        val out = ShortArray(targetSamples)
        var offset = 0
        var lastReportMs = -1000
        val chunk = ShortArray(1024)
        var result: ShortArray? = null
        try {
            recorder.startRecording()
            while (offset < targetSamples) {
                val toRead = minOf(chunk.size, targetSamples - offset)
                val read = recorder.read(chunk, 0, toRead)
                if (read <= 0) break
                System.arraycopy(chunk, 0, out, offset, read)
                offset += read
                val elapsedMs = (offset * 1000L / SAMPLE_RATE).toInt()
                if (onElapsed != null && elapsedMs - lastReportMs >= 80) {
                    lastReportMs = elapsedMs
                    onElapsed(elapsedMs)
                }
            }
            onElapsed?.invoke((offset * 1000L / SAMPLE_RATE).toInt())
            result = if (offset < SAMPLE_RATE / 3) null else out.copyOf(offset)
        } catch (ignored: Exception) {
            result = null
        } finally {
            try { recorder.stop() } catch (ignored: Exception) {}
            try { recorder.release() } catch (ignored: Exception) {}
        }

        // Log + dump captured audio for side-by-side comparison.
        if (result != null) {
            val rms = rmsOfShorts(result)
            var peak = 0
            for (s in result) { val a = kotlin.math.abs(s.toInt()); if (a > peak) peak = a }
            val clipCount = result.count { kotlin.math.abs(it.toInt()) >= 32700 }
            Log.d(
                "MapleVoice",
                "capture[$tag]: captured=${result.size} samples (${result.size * 1000 / SAMPLE_RATE}ms), " +
                    "rms=${rms}, peak=$peak, clipCount=$clipCount, offset=$offset"
            )
            dumpPcmToFile(context, tag, result)
        } else {
            Log.w("MapleVoice", "capture[$tag]: no audio captured (offset=$offset)")
        }

        if (switchedMode) try { audioManager?.mode = prevMode } catch (ignored: Exception) {}
        return result
    }

    // Debug-only clip dump. Release builds never write voice audio to disk.
    // Clips live in cacheDir/voice_debug and only the 3 newest files are kept.
    private fun dumpPcmToFile(context: Context, tag: String, samples: ShortArray) {
        if (!BuildConfig.DEBUG) return
        try {
            val dir = File(context.applicationContext.cacheDir, "voice_debug").apply { mkdirs() }
            val safeTag = tag.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifEmpty { "clip" }
            val out = File(dir, "${safeTag}_${System.currentTimeMillis()}.wav")
            val dataBytes = samples.size * 2
            val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray())
                putInt(36 + dataBytes)
                put("WAVE".toByteArray())
                put("fmt ".toByteArray())
                putInt(16)
                putShort(1)
                putShort(1)
                putInt(SAMPLE_RATE)
                putInt(SAMPLE_RATE * 2)
                putShort(2)
                putShort(16)
                put("data".toByteArray())
                putInt(dataBytes)
            }.array()
            val body = ByteArray(dataBytes)
            for (i in samples.indices) {
                val v = samples[i].toInt()
                body[i * 2] = (v and 0xFF).toByte()
                body[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            }
            out.outputStream().use { it.write(header); it.write(body) }
            val clips = dir.listFiles { f -> f.isFile && f.name.endsWith(".wav") }
                ?.sortedByDescending { it.lastModified() }
                ?: emptyList()
            clips.drop(3).forEach { old -> try { old.delete() } catch (ignored: Exception) {} }
        } catch (ignored: Exception) {
        }
    }

    // Shared live mic ring: the live session pushes every mic chunk here, so
    // Voice Lock never opens a second AudioRecord while the mic is in use.
    private const val LIVE_RING_MAX_BYTES = SAMPLE_RATE * 2 * 3
    private val liveRingLock = Any()
    private var liveRing = ByteArray(0)

    @Volatile
    private var liveCaptureActive = false

    fun setLiveCaptureActive(active: Boolean) {
        liveCaptureActive = active
    }

    fun isLiveCaptureActive(): Boolean = liveCaptureActive

    fun pushLivePcm(buf: ByteArray, length: Int) {
        val len = length.coerceIn(0, buf.size)
        if (len <= 0) return
        synchronized(liveRingLock) {
            val next = ByteArray(liveRing.size + len)
            System.arraycopy(liveRing, 0, next, 0, liveRing.size)
            System.arraycopy(buf, 0, next, liveRing.size, len)
            if (next.size > LIVE_RING_MAX_BYTES) {
                liveRing = next.copyOfRange(next.size - LIVE_RING_MAX_BYTES, next.size)
            } else {
                liveRing = next
            }
        }
    }

    fun snapshotLivePcm(): ByteArray = synchronized(liveRingLock) { liveRing.copyOf() }

    fun clearLivePcm() {
        synchronized(liveRingLock) { liveRing = ByteArray(0) }
    }

    private fun pcm16BytesToShorts(bytes: ByteArray): ShortArray {
        val count = bytes.size / 2
        val out = ShortArray(count)
        for (i in 0 until count) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
        }
        return out
    }

    private fun extractVoiceFeatures(context: Context, samples: ShortArray): VoiceFeatures? {
        if (samples.size < FRAME_SIZE * 2) return null

        val bandFrameLogs = ArrayList<DoubleArray>()
        val pitches = ArrayList<Float>()
        var voicedFrames = 0
        var lowBandTotal = 0.0
        var highBandTotal = 0.0
        var peakAbs = 0.0
        var energySumSq = 0.0
        val window = DoubleArray(FRAME_SIZE) { i ->
            0.54 - 0.46 * cos(2.0 * PI * i / (FRAME_SIZE - 1))
        }
        var pos = 0
        while (pos + FRAME_SIZE <= samples.size) {
            var frameEnergy = 0.0
            for (i in 0 until FRAME_SIZE) {
                val v = samples[pos + i] / 32768.0
                val av = abs(v)
                if (av > peakAbs) peakAbs = av
                frameEnergy += v * v
            }
            val rms = sqrt(frameEnergy / FRAME_SIZE)
            if (rms > 0.015) {
                voicedFrames++
                energySumSq += frameEnergy / FRAME_SIZE
                val frame = DoubleArray(FRAME_SIZE) { i ->
                    (samples[pos + i] / 32768.0) * window[i]
                }
                // Per-frame log-energy across 20 spaced frequency bands (80 Hz .. 7600 Hz)
                val frameLogs = DoubleArray(NUM_BANDS)
                for (b in 0 until NUM_BANDS) {
                    val freq = 80.0 * Math.pow(7600.0 / 80.0, b.toDouble() / (NUM_BANDS - 1))
                    val omega = 2.0 * PI * freq / SAMPLE_RATE
                    val coeff = 2.0 * cos(omega)
                    var q0 = 0.0
                    var q1 = 0.0
                    var q2 = 0.0
                    for (n in 0 until FRAME_SIZE) {
                        q0 = coeff * q1 - q2 + frame[n]
                        q2 = q1
                        q1 = q0
                    }
                    val power = (q1 * q1 + q2 * q2 - q1 * q2 * coeff).coerceAtLeast(1e-9)
                    val logE = ln(power)
                    frameLogs[b] = logE
                    if (b <= 3) lowBandTotal += power
                    if (b >= 15) highBandTotal += power
                }
                bandFrameLogs.add(frameLogs)
                estimatePitchHz(samples, pos, FRAME_SIZE)?.let { pitches.add(it) }
            }
            pos += HOP_SIZE
        }
        if (voicedFrames < 6) return null
        val meanRms = sqrt(energySumSq / voicedFrames)
        val crestFactor = if (meanRms > 1e-6) peakAbs / meanRms else 0.0

        // Build mean and variance profile per band across voiced frames
        val meanVec = FloatArray(NUM_BANDS)
        val stdVec = FloatArray(NUM_BANDS)
        var bandStdSum = 0.0
        for (b in 0 until NUM_BANDS) {
            var sum = 0.0
            var sumSq = 0.0
            for (logs in bandFrameLogs) {
                val v = logs[b]
                sum += v
                sumSq += v * v
            }
            val mean = sum / voicedFrames
            val variance = (sumSq / voicedFrames - mean * mean).coerceAtLeast(0.0)
            val std = sqrt(variance)
            bandStdSum += std
            meanVec[b] = mean.toFloat()
            stdVec[b] = std.toFloat()
        }
        val avgTemporalJitter = bandStdSum / NUM_BANDS
        val subToHighRatio = lowBandTotal / (highBandTotal + 1e-9)
        val livenessOk = when {
            crestFactor < 2.2 -> false
            avgTemporalJitter < 0.22 -> false
            subToHighRatio < 0.05 -> false
            else -> true
        }
        val livenessNote = when {
            crestFactor < 2.2 -> "compressed speaker playback detected"
            avgTemporalJitter < 0.22 -> "flat synthetic or looped audio detected"
            subToHighRatio < 0.05 -> "missing natural low-frequency vocal resonance"
            else -> "live"
        }

        // Use the neural CAM++ voiceprint when sherpa-onnx is ready.
        // Fall back to the small spectral voiceprint only if the model cannot load.
        val embedding = computeSherpaEmbedding(context, samples) ?: buildLegacyEmbedding(meanVec, stdVec)
        val medianPitch = if (pitches.isNotEmpty()) {
            pitches.sorted()[pitches.size / 2]
        } else {
            0f
        }
        return VoiceFeatures(embedding, medianPitch, livenessOk, livenessNote)
    }

    private fun getSherpaExtractor(context: Context): SpeakerEmbeddingExtractor? {
        sherpaExtractor?.let { return it }
        if (sherpaInitFailed) return null
        synchronized(sherpaLock) {
            sherpaExtractor?.let { return it }
            if (sherpaInitFailed) return null
            return try {
                val extractor = SpeakerEmbeddingExtractor(
                    assetManager = context.applicationContext.assets,
                    config = SpeakerEmbeddingExtractorConfig(
                        model = SHERPA_MODEL_ASSET,
                        numThreads = 2,
                        debug = false,
                        provider = "cpu"
                    )
                )
                sherpaExtractor = extractor
                extractor
            } catch (e: Throwable) {
                sherpaInitFailed = true
                null
            }
        }
    }

    // Extract a fixed-size neural speaker voiceprint from 16 kHz mono PCM.
    private fun computeSherpaEmbedding(context: Context, samples: ShortArray): FloatArray? {
        val extractor = getSherpaExtractor(context) ?: return null
        return synchronized(sherpaLock) {
            try {
                val floats = FloatArray(samples.size) { i -> samples[i] / 32768f }
                val stream = extractor.createStream()
                stream.acceptWaveform(floats, SAMPLE_RATE)
                stream.inputFinished()
                val raw = extractor.compute(stream)
                stream.release()
                if (raw.isEmpty()) return null
                l2Normalize(raw)
                raw
            } catch (e: Throwable) {
                null
            }
        }
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var normSq = 0f
        for (v in vec) normSq += v * v
        val norm = sqrt(normSq).coerceAtLeast(1e-6f)
        for (i in vec.indices) vec[i] /= norm
        return vec
    }

    // Center and normalize spectral mean and temporal variance separately,
    // then join them so both timbre shape and voice dynamics count.
    private fun buildLegacyEmbedding(meanVec: FloatArray, stdVec: FloatArray): FloatArray {
        normalizeCentered(meanVec)
        normalizeCentered(stdVec)
        val embedding = FloatArray(LEGACY_EMBEDDING_DIM)
        for (i in 0 until NUM_BANDS) {
            embedding[i] = meanVec[i]
            embedding[NUM_BANDS + i] = stdVec[i] * STD_FEATURE_WEIGHT
        }
        return l2Normalize(embedding)
    }

    // Add a strong verified sample to the profile so the voiceprint follows the owner voice over time.
    private fun adaptProfile(context: Context, profile: EnrolledProfile, live: VoiceFeatures) {
        synchronized(adaptLock) {
            val now = System.currentTimeMillis()
            val last = lastAdaptAt[profile.id] ?: 0L
            if (now - last < ADAPT_INTERVAL_MS) return
            val current = loadProfiles(context).firstOrNull { it.id == profile.id } ?: return
            val embeddings = ArrayList(current.embeddings)
            embeddings.add(live.embedding)
            while (embeddings.size > MAX_PROFILE_EMBEDDINGS) {
                embeddings.removeAt(1)
            }
            val pitches = ArrayList(current.pitches)
            pitches.add(live.pitchHz)
            while (pitches.size > MAX_PROFILE_EMBEDDINGS) {
                pitches.removeAt(1)
            }
            val updated = current.copy(embeddings = embeddings, pitches = pitches)
            val all = loadProfiles(context).map { if (it.id == updated.id) updated else it }
            if (saveEncryptedProfiles(context, all)) {
                cachedProfiles = null
                lastAdaptAt[profile.id] = now
            }
        }
    }

    private fun normalizeCentered(vec: FloatArray) {
        val meanVal = vec.average().toFloat()
        var normSq = 0f
        for (i in vec.indices) {
            vec[i] -= meanVal
            normSq += vec[i] * vec[i]
        }
        val norm = sqrt(normSq).coerceAtLeast(1e-6f)
        for (i in vec.indices) {
            vec[i] /= norm
        }
    }

    private fun estimatePitchHz(samples: ShortArray, offset: Int, len: Int): Float? {
        val minLag = SAMPLE_RATE / 340
        val maxLag = SAMPLE_RATE / 75
        var bestLag = -1
        var bestCorr = 0.0
        for (lag in minLag..minOf(maxLag, len / 2)) {
            var corr = 0.0
            for (i in 0 until len - lag) {
                corr += (samples[offset + i].toDouble()) * (samples[offset + i + lag].toDouble())
            }
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }
        return if (bestLag > 0 && bestCorr > 0.0) SAMPLE_RATE.toFloat() / bestLag.toFloat() else null
    }

    private fun rmsOfShorts(samples: ShortArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s.toDouble()
        return (kotlin.math.sqrt(sum / samples.size) / 32768.0).toFloat()
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f
        var normA = 0f
        var normB = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 1e-6f) (dot / denom).coerceIn(-1f, 1f) else 0f
    }

    // Keystore persistence

    private fun profileIdFor(name: String): String {
        val base = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
        return "voice_" + base.ifEmpty { "user" }
    }

    private fun loadProfiles(context: Context): List<EnrolledProfile> {
        cachedProfiles?.let { return it }
        val json = loadEncryptedProfile(context) ?: return emptyList()
        val version = json.optInt("version", 0)
        val out = ArrayList<EnrolledProfile>()
        val list = json.optJSONArray("profiles")
        if (list != null) {
            for (k in 0 until list.length()) {
                val obj = list.optJSONObject(k) ?: continue
                val id = obj.optString("id").ifBlank { "voice_$k" }
                val name = obj.optString("name").ifBlank { "Voice ${k + 1}" }
                parseProfile(obj, id, name, version)?.let { out.add(it) }
            }
        } else {
            // Older single-voice format is read as one profile named Owner.
            parseProfile(json, "voice_owner", "Owner", version)?.let { out.add(it) }
        }
        cachedProfiles = out
        return out
    }

    private fun parseProfile(json: JSONObject, id: String, name: String, version: Int): EnrolledProfile? {
        val embeddings = ArrayList<FloatArray>()
        val list = json.optJSONArray("embeddings")
        if (list != null) {
            for (k in 0 until list.length()) {
                val arr = list.optJSONArray(k) ?: continue
                embeddings.add(FloatArray(arr.length()) { idx -> arr.optDouble(idx, 0.0).toFloat() })
            }
        } else {
            json.optJSONArray("embedding")?.let { arr ->
                embeddings.add(FloatArray(arr.length()) { idx -> arr.optDouble(idx, 0.0).toFloat() })
            }
        }
        if (embeddings.isEmpty()) return null
        if (version < PROFILE_FORMAT_VERSION) {
            // Old voiceprints weighted voice dynamics at 0.35. Rebuild them with the new weight.
            for (i in embeddings.indices) {
                embeddings[i] = convertLegacyEmbedding(embeddings[i])
            }
        }
        val pitches = ArrayList<Float>()
        json.optJSONArray("pitches")?.let { arr ->
            for (k in 0 until arr.length()) {
                pitches.add(arr.optDouble(k, 0.0).toFloat())
            }
        }
        val pitch = json.optDouble("pitchHz", 0.0).toFloat()
        if (pitches.isEmpty() && pitch > 0f) pitches.add(pitch)
        return EnrolledProfile(
            id = id,
            name = name,
            embeddings = embeddings,
            pitches = pitches,
            pitchHz = if (pitch > 0f) pitch else pitches.maxOrNull() ?: 0f
        )
    }

    private fun convertLegacyEmbedding(legacy: FloatArray): FloatArray {
        if (legacy.size != NUM_BANDS * 2) return legacy
        val oldNorm = sqrt(1f + LEGACY_STD_FEATURE_WEIGHT * LEGACY_STD_FEATURE_WEIGHT)
        val oldMeanScale = 1f / oldNorm
        val oldStdScale = LEGACY_STD_FEATURE_WEIGHT / oldNorm
        val out = FloatArray(legacy.size)
        var normSq = 0f
        for (i in 0 until NUM_BANDS) {
            val meanPart = legacy[i] / oldMeanScale
            val stdPart = legacy[NUM_BANDS + i] / oldStdScale
            out[i] = meanPart
            out[NUM_BANDS + i] = stdPart * STD_FEATURE_WEIGHT
            normSq += out[i] * out[i] + out[NUM_BANDS + i] * out[NUM_BANDS + i]
        }
        val norm = sqrt(normSq).coerceAtLeast(1e-6f)
        for (i in out.indices) out[i] /= norm
        return out
    }

    private fun getOrCreateKeystoreKey(): SecretKey {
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

    private fun saveEncryptedProfiles(context: Context, profiles: List<EnrolledProfile>): Boolean {
        return try {
            val profilesJson = JSONArray()
            for (profile in profiles) {
                val embeddingsJson = JSONArray()
                for (emb in profile.embeddings) {
                    embeddingsJson.put(JSONArray(emb.map { it.toDouble() }))
                }
                val pitchesJson = JSONArray()
                for (pitch in profile.pitches) pitchesJson.put(pitch.toDouble())
                profilesJson.put(
                    JSONObject()
                        .put("id", profile.id)
                        .put("name", profile.name)
                        .put("pitchHz", profile.pitchHz.toDouble())
                        .put("embeddings", embeddingsJson)
                        .put("pitches", pitchesJson)
                )
            }
            val jsonText = JSONObject()
                .put("version", PROFILE_FORMAT_VERSION)
                .put("profiles", profilesJson)
                .toString()
            val pitchHz = profiles.firstOrNull()?.pitchHz ?: 0f
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKeystoreKey())
            val encrypted = cipher.doFinal(jsonText.toByteArray(Charsets.UTF_8))
            val iv = cipher.iv
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ENCRYPTED_PROFILE, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString(KEY_PROFILE_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putFloat(KEY_PITCH_HZ, pitchHz)
                .apply()
            true
        } catch (ignored: Exception) {
            false
        }
    }

    private fun loadEncryptedProfile(context: Context): JSONObject? {
        return try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val cipherB64 = prefs.getString(KEY_ENCRYPTED_PROFILE, null) ?: return null
            val ivB64 = prefs.getString(KEY_PROFILE_IV, null) ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKeystoreKey(),
                GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP))
            )
            val plain = cipher.doFinal(Base64.decode(cipherB64, Base64.NO_WRAP))
            JSONObject(String(plain, Charsets.UTF_8))
        } catch (ignored: Exception) {
            null
        }
    }
}
