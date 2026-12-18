package com.example.myassistant

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sqrt

object VoiceProfileManager {
    private const val PREFS = "voice_profile_prefs"
    private const val SAMPLE_RATE = 16000

    fun isVoiceLockEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("voice_lock_enabled", false)

    fun setVoiceLockEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("voice_lock_enabled", enabled).apply()
    }

    fun hasEnrolledVoice(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat("enrolled_pitch", 0f) > 0f

    fun getEnrolledPitch(context: Context): Float =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat("enrolled_pitch", 0f)

    @SuppressLint("MissingPermission")
    suspend fun enrollOwnerVoice(context: Context, durationMs: Long = 2500L): String = withContext(Dispatchers.IO) {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return@withContext "Microphone unavailable."

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2
        )

        val totalSamples = ((SAMPLE_RATE * durationMs) / 1000L).toInt()
        val buffer = ShortArray(totalSamples)
        var offset = 0

        try {
            recorder.startRecording()
            while (offset < totalSamples) {
                val read = recorder.read(buffer, offset, minOf(1024, totalSamples - offset))
                if (read > 0) offset += read else break
            }
            recorder.stop()
        } catch (e: Exception) {
            return@withContext "Enrollment failed: ${e.message}"
        } finally {
            try { recorder.release() } catch (_: Exception) {}
        }

        delay(80)
        val (pitch, zcr) = analyzeVocalSignature(buffer, offset)
        if (pitch <= 0f) {
            return@withContext "Didn't hear your voice clearly. Tap Enroll again and speak naturally."
        }

        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("enrolled_pitch", pitch)
            .putFloat("enrolled_zcr", zcr)
            .putBoolean("voice_lock_enabled", true)
            .apply()

        "Voice saved (${pitch.toInt()} Hz)! Voice-Only Lock is now ON."
    }

    @SuppressLint("MissingPermission")
    suspend fun verifySpeakerMatchesOwner(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isVoiceLockEnabled(context) || !hasEnrolledVoice(context)) return@withContext true

        val targetPitch = getEnrolledPitch(context)
        val targetZcr = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat("enrolled_zcr", 0f)

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return@withContext true

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf
        )

        val probe = ShortArray(SAMPLE_RATE / 3) // 0.33s fast check
        var offset = 0
        try {
            recorder.startRecording()
            while (offset < probe.size) {
                val r = recorder.read(probe, offset, minOf(512, probe.size - offset))
                if (r > 0) offset += r else break
            }
            recorder.stop()
        } catch (_: Exception) {
            return@withContext true
        } finally {
            try { recorder.release() } catch (_: Exception) {}
        }

        delay(60)
        val (pitch, zcr) = analyzeVocalSignature(probe, offset)
        if (pitch <= 0f) return@withContext true // If user already finished speaking before probe, allow wake word

        val pitchDiff = abs(pitch - targetPitch)
        val zcrDiff = abs(zcr - targetZcr)
        pitchDiff <= 45f && zcrDiff <= 0.07f
    }

    private fun analyzeVocalSignature(samples: ShortArray, count: Int): Pair<Float, Float> {
        if (count < 1024) return 0f to 0f
        var energy = 0.0
        var zeroCrossings = 0
        for (i in 1 until count) {
            val s = samples[i].toDouble()
            energy += s * s
            if ((samples[i] >= 0 && samples[i - 1] < 0) || (samples[i] < 0 && samples[i - 1] >= 0)) {
                zeroCrossings++
            }
        }
        val rms = sqrt(energy / count)
        if (rms < 300.0) return 0f to 0f

        val minLag = SAMPLE_RATE / 320
        val maxLag = SAMPLE_RATE / 75
        var bestLag = -1
        var bestCorr = 0.0
        val window = minOf(count, 4096)

        for (lag in minLag..minOf(maxLag, window / 2)) {
            var corr = 0.0
            for (i in 0 until window - lag) {
                corr += samples[i].toDouble() * samples[i + lag].toDouble()
            }
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }

        val pitchHz = if (bestLag > 0) SAMPLE_RATE.toFloat() / bestLag else 0f
        val zcrRate = zeroCrossings.toFloat() / count
        return pitchHz to zcrRate
    }
}
