package com.example.myassistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioTrack
import android.media.PlaybackParams
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

enum class MapleAvatarStyle(val id: String, val label: String) {
    HOLO("HOLO", "Holo Core"),
    MAN("MAN", "Man Avatar"),
    ROBOT("ROBOT", "Robot Avatar"),
    SIREN("SIREN", "Glam Avatar")
}

enum class MapleVoiceStyle(
    val id: String,
    val label: String,
    val geminiVoiceName: String,
    val playbackSpeed: Float,
    val playbackPitch: Float,
    val robotEffect: Boolean
) {
    MAN("MAN", "Man (Deep)", "Charon", 0.98f, 0.94f, false),
    ROBOT("ROBOT", "Robot (Synth)", "Puck", 1.00f, 1.00f, true),
    SULTRY("SULTRY", "Sultry (Warm)", "Aoede", 0.93f, 0.95f, false)
}

object MaplePersonaStore {
    private const val PREFS = "maple_persona_prefs"
    private const val KEY_AVATAR = "maple_avatar_style"
    private const val KEY_VOICE = "maple_voice_style"

    private var robotPhase = 0.0

    fun getAvatar(context: Context): MapleAvatarStyle {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_AVATAR, MapleAvatarStyle.HOLO.id)
            .orEmpty()
        return MapleAvatarStyle.entries.firstOrNull { it.id == raw } ?: MapleAvatarStyle.HOLO
    }

    fun setAvatar(context: Context, style: MapleAvatarStyle) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_AVATAR, style.id)
            .apply()
    }

    fun getVoice(context: Context): MapleVoiceStyle {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_VOICE, MapleVoiceStyle.MAN.id)
            .orEmpty()
        return MapleVoiceStyle.entries.firstOrNull { it.id == raw } ?: MapleVoiceStyle.MAN
    }

    fun setVoice(context: Context, style: MapleVoiceStyle) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VOICE, style.id)
            .apply()
    }

    fun applyVoiceToAudioTrack(track: AudioTrack?, voice: MapleVoiceStyle) {
        if (track == null) return
        try {
            val params = PlaybackParams()
                .setSpeed(voice.playbackSpeed)
                .setPitch(voice.playbackPitch)
            track.playbackParams = params
        } catch (ignored: Exception) {
        }
    }

    fun processPcm16kOr24k(
        pcm: ByteArray,
        sampleRate: Int,
        voice: MapleVoiceStyle
    ): ByteArray {
        if (!voice.robotEffect || pcm.size < 2) return pcm
        val out = pcm.copyOf()
        val step = 2.0 * PI * 115.0 / sampleRate.toDouble()
        var i = 0
        while (i + 1 < out.size) {
            val lo = out[i].toInt() and 0xFF
            val hi = out[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val carrier = sin(robotPhase)
            robotPhase += step
            if (robotPhase >= 2.0 * PI) robotPhase -= 2.0 * PI
            val modulated = (sample * (0.35 + 0.65 * carrier)).toInt()
            val quantized = (modulated / 256) * 256
            val clamped = quantized.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = (clamped and 0xFF).toByte()
            out[i + 1] = ((clamped shr 8) and 0xFF).toByte()
            i += 2
        }
        return out
    }

    fun drawAvatar(
        canvas: Canvas,
        style: MapleAvatarStyle,
        cx: Float,
        cy: Float,
        radius: Float,
        responding: Boolean,
        phase: Float,
        primaryColor: Int,
        accentColor: Int
    ) {
        if (style == MapleAvatarStyle.HOLO) return
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeWidth = (radius * 0.065f).coerceAtLeast(3f)
            color = primaryColor
            strokeCap = Paint.Cap.ROUND
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = Color.argb(225, 22, 14, 18)
        }
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = if (responding) accentColor else primaryColor
        }
        val mouthOpen = if (responding) {
            radius * (0.06f + 0.10f * abs(sin(phase.toDouble())).toFloat())
        } else {
            radius * 0.025f
        }

        when (style) {
            MapleAvatarStyle.ROBOT -> {
                val box = RectF(
                    cx - radius * 0.72f,
                    cy - radius * 0.68f,
                    cx + radius * 0.72f,
                    cy + radius * 0.68f
                )
                canvas.drawRoundRect(box, radius * 0.22f, radius * 0.22f, fill)
                canvas.drawRoundRect(box, radius * 0.22f, radius * 0.22f, stroke)
                canvas.drawLine(cx, box.top, cx, box.top - radius * 0.24f, stroke)
                canvas.drawCircle(cx, box.top - radius * 0.28f, radius * 0.07f, glow)
                val visor = RectF(
                    cx - radius * 0.50f,
                    cy - radius * 0.26f,
                    cx + radius * 0.50f,
                    cy + radius * 0.02f
                )
                canvas.drawRoundRect(visor, radius * 0.10f, radius * 0.10f, glow)
                val grille = RectF(
                    cx - radius * 0.36f,
                    cy + radius * 0.24f - mouthOpen,
                    cx + radius * 0.36f,
                    cy + radius * 0.24f + mouthOpen
                )
                canvas.drawRoundRect(grille, 6f, 6f, stroke)
            }
            MapleAvatarStyle.MAN -> {
                canvas.drawCircle(cx, cy, radius * 0.72f, fill)
                canvas.drawCircle(cx, cy, radius * 0.72f, stroke)
                canvas.drawLine(
                    cx - radius * 0.36f,
                    cy - radius * 0.18f,
                    cx - radius * 0.12f,
                    cy - radius * 0.16f,
                    stroke
                )
                canvas.drawLine(
                    cx + radius * 0.12f,
                    cy - radius * 0.16f,
                    cx + radius * 0.36f,
                    cy - radius * 0.18f,
                    stroke
                )
                canvas.drawCircle(cx - radius * 0.24f, cy - radius * 0.06f, radius * 0.06f, glow)
                canvas.drawCircle(cx + radius * 0.24f, cy - radius * 0.06f, radius * 0.06f, glow)
                canvas.drawLine(
                    cx - radius * 0.34f,
                    cy + radius * 0.48f,
                    cx + radius * 0.34f,
                    cy + radius * 0.48f,
                    stroke
                )
                val mouth = RectF(
                    cx - radius * 0.22f,
                    cy + radius * 0.24f - mouthOpen,
                    cx + radius * 0.22f,
                    cy + radius * 0.24f + mouthOpen
                )
                canvas.drawRoundRect(mouth, 10f, 10f, glow)
            }
            MapleAvatarStyle.SIREN -> {
                val halo = RectF(
                    cx - radius * 0.84f,
                    cy - radius * 0.78f,
                    cx + radius * 0.84f,
                    cy + radius * 0.86f
                )
                canvas.drawOval(halo, stroke)
                canvas.drawCircle(cx, cy, radius * 0.66f, fill)
                canvas.drawCircle(cx, cy, radius * 0.66f, stroke)
                canvas.drawCircle(cx - radius * 0.23f, cy - radius * 0.08f, radius * 0.065f, glow)
                canvas.drawCircle(cx + radius * 0.23f, cy - radius * 0.08f, radius * 0.065f, glow)
                canvas.drawLine(
                    cx - radius * 0.30f,
                    cy - radius * 0.12f,
                    cx - radius * 0.42f,
                    cy - radius * 0.19f,
                    stroke
                )
                canvas.drawLine(
                    cx + radius * 0.30f,
                    cy - radius * 0.12f,
                    cx + radius * 0.42f,
                    cy - radius * 0.19f,
                    stroke
                )
                val lips = RectF(
                    cx - radius * 0.20f,
                    cy + radius * 0.24f - mouthOpen,
                    cx + radius * 0.20f,
                    cy + radius * 0.24f + mouthOpen
                )
                canvas.drawOval(lips, glow)
            }
            MapleAvatarStyle.HOLO -> Unit
        }
    }
}
