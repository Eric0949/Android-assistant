package com.example.myassistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.sin

// Instant 40 ms wake confirmation tick, synthesized in PCM (no audio files).
object ReflexChime {
    fun play(context: Context, mode: MapleHudMode) {
        // SILENT (No-Mouth): silent pulse only, no sound.
        if (mode == MapleHudMode.SILENT) return
        try {
            val sr = 24000
            val n = (sr * 0.04f).toInt()
            val pcm = ShortArray(n)
            for (i in 0 until n) {
                val t = i / sr.toFloat()
                val env = 1f - i / n.toFloat()
                val v = when (mode) {
                    MapleHudMode.STEALTH -> sin(2.0 * Math.PI * 660.0 * t) * 0.32
                    MapleHudMode.AUTOPILOT -> {
                        val freq = 1100.0 + 600.0 * (t / 0.04)
                        sin(2.0 * Math.PI * freq * t) * 0.36
                    }
                    else -> (sin(2.0 * Math.PI * 880.0 * t) + 0.5 * sin(2.0 * Math.PI * 1320.0 * t)) * 0.26
                } * env
                pcm[i] = (v.coerceIn(-1.0, 1.0) * 11000).toInt().toShort()
            }
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(n * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(pcm, 0, n)
            track.play()
            Thread {
                try {
                    Thread.sleep(180)
                } catch (ignored: Exception) {
                }
                try {
                    track.stop()
                    track.release()
                } catch (ignored: Exception) {
                }
            }.apply {
                isDaemon = true
                start()
            }
        } catch (ignored: Exception) {
        }
    }
}
