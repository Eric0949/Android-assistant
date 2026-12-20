package com.example.myassistant

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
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
    private const val FRAME_SIZE = 512
    private const val HOP_SIZE = 256
    private const val NUM_BANDS = 20
    private const val SIMILARITY_THRESHOLD = 0.84f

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

    // Enrollment & verification

    suspend fun enrollOwnerVoice(
        context: Context,
        optionalPassphrase: String = ""
    ): String = withContext(Dispatchers.IO) {
        val pcm = capturePcmSamples(durationMs = 3400)
            ?: return@withContext "Microphone busy or permission denied. Try enrolling again."
        val features = extractVoiceFeatures(pcm)
            ?: return@withContext "Not enough clear speech detected. Speak closer to the mic and retry."
        if (!features.livenessOk) {
            return@withContext "Enrollment rejected (${features.livenessNote}). Speak live into the mic."
        }

        val payload = JSONObject()
            .put("pitchHz", features.pitchHz.toDouble())
            .put("embedding", JSONArray(features.embedding.map { it.toDouble() }))
            .toString()

        val saved = saveEncryptedProfile(context, payload, features.pitchHz)
        if (!saved) {
            return@withContext "Failed to seal voiceprint inside Android Keystore."
        }

        setVoiceLockEnabled(context, true)
        if (optionalPassphrase.isNotBlank()) {
            setTextDependentMode(context, true, optionalPassphrase)
        }
        "Voiceprint enrolled and encrypted in Android Keystore (${features.pitchHz.toInt()}Hz)."
    }

    suspend fun verifySpeakerMatchesOwner(
        context: Context,
        spokenTranscript: String = ""
    ): Boolean {
        val result = verifyCommand(context, spokenTranscript)
        if (!result.verified) {
            notifyRejected(context, result.reason)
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

        val enrolledJson = loadEncryptedProfile(context)
            ?: return@withContext VerificationResult(
                false,
                0f,
                false,
                "No enrolled voiceprint found in Keystore."
            )

        if (isTextDependentEnabled(context)) {
            val requiredPhrase = getPassphrase(context).trim().lowercase()
            val actual = spokenTranscript.trim().lowercase()
            if (requiredPhrase.isNotEmpty() && !actual.contains(requiredPhrase)) {
                return@withContext VerificationResult(
                    false,
                    0f,
                    true,
                    "Required security passphrase did not match."
                )
            }
        }

        val pcm = capturePcmSamples(durationMs = 1500)
            ?: return@withContext VerificationResult(
                false,
                0f,
                false,
                "Unable to sample live mic audio."
            )

        val live = extractVoiceFeatures(pcm)
            ?: return@withContext VerificationResult(
                false,
                0f,
                false,
                "Speech too quiet or noisy to verify."
            )

        if (!live.livenessOk) {
            return@withContext VerificationResult(
                false,
                0f,
                false,
                "Spoof/replay check failed: ${live.livenessNote}"
            )
        }

        val arr = enrolledJson.optJSONArray("embedding")
            ?: return@withContext VerificationResult(false, 0f, true, "Corrupted voiceprint vector.")
        val enrolledVec = FloatArray(arr.length()) { idx -> arr.optDouble(idx, 0.0).toFloat() }
        val similarity = cosineSimilarity(enrolledVec, live.embedding)

        val enrolledPitch = enrolledJson.optDouble("pitchHz", 0.0).toFloat()
        val pitchDeltaRatio = if (enrolledPitch > 40f && live.pitchHz > 40f) {
            abs(enrolledPitch - live.pitchHz) / enrolledPitch
        } else {
            0f
        }

        val passed = similarity >= SIMILARITY_THRESHOLD && pitchDeltaRatio <= 0.34f
        val reason = if (passed) {
            "Verified (${(similarity * 100).toInt()}%)"
        } else {
            "Speaker mismatch (${(similarity * 100).toInt()}% match)"
        }
        VerificationResult(passed, similarity, true, reason)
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
    private fun capturePcmSamples(durationMs: Int): ShortArray? {
        val targetSamples = (SAMPLE_RATE * durationMs) / 1000
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (ignored: Exception) {
            return null
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return null
        }

        val out = ShortArray(targetSamples)
        var offset = 0
        val chunk = ShortArray(1024)
        return try {
            recorder.startRecording()
            while (offset < targetSamples) {
                val toRead = minOf(chunk.size, targetSamples - offset)
                val read = recorder.read(chunk, 0, toRead)
                if (read <= 0) break
                System.arraycopy(chunk, 0, out, offset, read)
                offset += read
            }
            if (offset < SAMPLE_RATE / 3) null else out.copyOf(offset)
        } catch (ignored: Exception) {
            null
        } finally {
            try {
                recorder.stop()
            } catch (ignored: Exception) {
            }
            try {
                recorder.release()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun extractVoiceFeatures(samples: ShortArray): VoiceFeatures? {
        if (samples.size < FRAME_SIZE * 2) return null

        val bandAccum = DoubleArray(NUM_BANDS)
        val bandSqAccum = DoubleArray(NUM_BANDS)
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
                // Compute log-energy across 20 spaced frequency bins (80 Hz .. 7600 Hz)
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
                    bandAccum[b] += logE
                    bandSqAccum[b] += logE * logE
                    if (b <= 3) lowBandTotal += power
                    if (b >= 15) highBandTotal += power
                }
                estimatePitchHz(samples, pos, FRAME_SIZE)?.let { pitches.add(it) }
            }
            pos += HOP_SIZE
        }
        if (voicedFrames < 6) return null
        val meanRms = sqrt(energySumSq / voicedFrames)
        val crestFactor = if (meanRms > 1e-6) peakAbs / meanRms else 0.0
        var bandStdSum = 0.0
        val vec = FloatArray(NUM_BANDS)
        for (b in 0 until NUM_BANDS) {
            val mean = bandAccum[b] / voicedFrames
            val variance = (bandSqAccum[b] / voicedFrames - mean * mean).coerceAtLeast(0.0)
            bandStdSum += sqrt(variance)
            vec[b] = mean.toFloat()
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
        // Mean-center and L2-normalize embedding for microphone gain invariance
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
        val medianPitch = if (pitches.isNotEmpty()) {
            pitches.sorted()[pitches.size / 2]
        } else {
            0f
        }
        return VoiceFeatures(vec, medianPitch, livenessOk, livenessNote)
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

    private fun saveEncryptedProfile(context: Context, jsonText: String, pitchHz: Float): Boolean {
        return try {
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
