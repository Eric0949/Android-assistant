package com.example.myassistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioTrack
import android.media.PlaybackParams
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class MapleAvatarStyle(val id: String, val label: String) {
    HOLO("HOLO", "Holo Core"),
    DATA_MESH("DATA_MESH", "Data Mesh"),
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
    val robotEffect: Boolean,
    val speakingStyleInstruction: String
) {
    MAN(
        id = "MAN",
        label = "Man (Deep)",
        geminiVoiceName = "Charon",
        playbackSpeed = 0.98f,
        playbackPitch = 0.94f,
        robotEffect = false,
        speakingStyleInstruction = "Speak in a calm, grounded, concise tone."
    ),
    ROBOT(
        id = "ROBOT",
        label = "Robot (Synth Unit)",
        geminiVoiceName = "Puck",
        playbackSpeed = 0.96f,
        playbackPitch = 0.88f,
        robotEffect = true,
        speakingStyleInstruction =
            "Speak strictly like a synthetic AI machine unit. " +
                "Never use contractions (say 'do not', 'cannot', 'will not', 'it is'). " +
                "Eliminate filler words, greetings, and casual slang. " +
                "Use short, evenly paced, clipped clauses separated by periods. " +
                "Use machine terminology when natural ('Affirmative', 'Negative', 'Processing complete', 'Optimal option'). " +
                "Begin multi-part replies with a brief tag such as 'STATUS:' or 'ANALYSIS:'."
    ),
    SULTRY(
        id = "SULTRY",
        label = "Sultry (Warm)",
        geminiVoiceName = "Aoede",
        playbackSpeed = 0.93f,
        playbackPitch = 0.95f,
        robotEffect = false,
        speakingStyleInstruction = "Speak in a smooth, poised, unhurried, warm tone."
    )
}

object MaplePersonaStore {
    private const val PREFS = "maple_persona_prefs"
    private const val KEY_AVATAR = "maple_avatar_style"
    private const val KEY_VOICE = "maple_voice_style"

    private const val COMB_MAX_SAMPLES = 256
    private const val DECIMATE_FACTOR = 3

    private var carrierPhaseA = 0.0
    private var carrierPhaseB = 0.0
    private val combBuffer = FloatArray(COMB_MAX_SAMPLES)
    private var combIndex = 0
    private var holdCounter = 0
    private var heldSample = 0f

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
        combBuffer.fill(0f)
        combIndex = 0
        holdCounter = 0
        heldSample = 0f
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VOICE, style.id)
            .apply()
    }

    fun buildVoiceStylePrompt(context: Context): String {
        return getVoice(context).speakingStyleInstruction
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
        val sr = sampleRate.coerceAtLeast(8000).toDouble()
        val stepA = 2.0 * PI * 92.0 / sr
        val stepB = 2.0 * PI * 138.0 / sr
        val delaySamples = ((sr * 0.006).toInt()).coerceIn(24, COMB_MAX_SAMPLES - 1)

        var i = 0
        while (i + 1 < out.size) {
            val lo = out[i].toInt() and 0xFF
            val hi = out[i + 1].toInt()
            val rawSample = ((hi shl 8) or lo).toShort().toFloat()

            if (holdCounter == 0) {
                heldSample = rawSample
            }
            holdCounter = (holdCounter + 1) % DECIMATE_FACTOR

            val mod = 0.25 + 0.45 * sin(carrierPhaseA) + 0.30 * sin(carrierPhaseB)
            carrierPhaseA += stepA
            carrierPhaseB += stepB
            if (carrierPhaseA >= 2.0 * PI) carrierPhaseA -= 2.0 * PI
            if (carrierPhaseB >= 2.0 * PI) carrierPhaseB -= 2.0 * PI
            val ringSample = (heldSample * mod).toFloat()

            val readIdx = (combIndex - delaySamples + COMB_MAX_SAMPLES) % COMB_MAX_SAMPLES
            val delayed = combBuffer[readIdx]
            val resonated = ringSample * 0.68f + delayed * 0.58f
            combBuffer[combIndex] = resonated.coerceIn(-30000f, 30000f)
            combIndex = (combIndex + 1) % COMB_MAX_SAMPLES

            val quantized = ((resonated.toInt()) / 512) * 512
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
        if (style == MapleAvatarStyle.DATA_MESH) {
            drawDataMeshAvatar(canvas, cx, cy, radius, responding, phase)
            return
        }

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
            MapleAvatarStyle.HOLO,
            MapleAvatarStyle.DATA_MESH -> Unit
        }
    }

    private fun drawDataMeshAvatar(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        responding: Boolean,
        phase: Float
    ) {
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val barCount = 14
        val spanW = radius * 1.95f
        for (i in 0 until barCount) {
            val t = i.toFloat() / (barCount - 1).toFloat()
            val bx = cx - spanW * 0.5f + t * spanW
            val scroll = ((phase * 0.22f + i * 0.37f) % 1f)
            val barH = radius * (0.28f + 0.34f * abs(sin((phase * 0.7f + i).toDouble())).toFloat())
            val topY = cy - radius * 0.92f + scroll * radius * 1.15f
            val alpha = if (responding) 95 else 58
            barPaint.color = if (i % 3 == 0) {
                Color.argb(alpha, 130, 195, 255)
            } else {
                Color.argb(alpha - 16, 62, 118, 215)
            }
            canvas.drawRect(bx - 2.5f, topY, bx + 2.5f, topY + barH, barPaint)
        }
        val aura = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                cy - radius * 0.04f,
                radius * 0.96f,
                intArrayOf(
                    Color.argb(if (responding) 150 else 108, 165, 215, 255),
                    Color.argb(58, 70, 135, 240),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy - radius * 0.04f, radius * 0.96f, aura)
        val headFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(232, 11, 16, 30)
        }
        val wire = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (radius * 0.017f).coerceAtLeast(1.2f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val rimWire = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (radius * 0.032f).coerceAtLeast(2.2f)
            color = Color.argb(235, 190, 228, 255)
            strokeCap = Paint.Cap.ROUND
        }
        val shoulderTopY = cy + radius * 0.46f
        val shoulderBotY = cy + radius * 0.88f
        val shoulderPath = Path().apply {
            moveTo(cx - radius * 0.92f, shoulderBotY)
            quadTo(cx - radius * 0.62f, shoulderTopY, cx - radius * 0.24f, cy + radius * 0.40f)
            lineTo(cx + radius * 0.24f, cy + radius * 0.40f)
            quadTo(cx + radius * 0.62f, shoulderTopY, cx + radius * 0.92f, shoulderBotY)
            close()
        }
        canvas.drawPath(shoulderPath, headFill)
        for (row in 0..4) {
            val f = row / 4f
            val y = shoulderTopY + f * (shoulderBotY - shoulderTopY)
            val halfW = radius * (0.34f + f * 0.58f)
            wire.color = Color.argb(145 - row * 18, 128, 186, 255)
            val curve = Path().apply {
                moveTo(cx - halfW, y + radius * 0.06f)
                quadTo(cx, y - radius * 0.08f, cx + halfW, y + radius * 0.06f)
            }
            canvas.drawPath(curve, wire)
        }
        for (col in -5..5) {
            val f = col / 5f
            wire.color = Color.argb(135, 128, 186, 255)
            canvas.drawLine(
                cx + f * radius * 0.30f,
                cy + radius * 0.41f,
                cx + f * radius * 0.90f,
                shoulderBotY,
                wire
            )
        }
        val headRx = radius * 0.56f
        val headRy = radius * 0.68f
        val headCy = cy - radius * 0.14f
        val sway = sin((phase * 0.45f).toDouble()).toFloat() * 0.09f
        fun headHalfWidth(ny: Float): Float {
            val base = sqrt((1f - ny * ny).coerceAtLeast(0f))
            val jawTaper = if (ny > 0.1f) 1f - (ny - 0.1f) * 0.38f else 1f
            return headRx * base * jawTaper
        }
        val headOutline = Path()
        val steps = 28
        for (i in 0..steps) {
            val a = -PI / 2.0 + i * (2.0 * PI / steps)
            val ny = sin(a).toFloat()
            val side = if (cos(a) >= 0.0) 1f else -1f
            val px = cx + side * headHalfWidth(ny)
            val py = headCy + ny * headRy
            if (i == 0) headOutline.moveTo(px, py) else headOutline.lineTo(px, py)
        }
        headOutline.close()
        canvas.drawPath(headOutline, headFill)
        val latRows = 12
        for (r in 1 until latRows) {
            val ny = -0.92f + (r.toFloat() / latRows.toFloat()) * 1.84f
            val hw = headHalfWidth(ny)
            val y = headCy + ny * headRy
            val bow = radius * 0.11f * (1f - ny * ny * 0.5f)
            val alpha = (115 + (1f - abs(ny)) * 115f).toInt().coerceIn(80, 235)
            wire.color = Color.argb(alpha, 145, 205, 255)
            val rowPath = Path().apply {
                moveTo(cx - hw, y)
                quadTo(cx + sway * radius * 0.35f, y + bow, cx + hw, y)
            }
            canvas.drawPath(rowPath, wire)
        }
        val lonCols = 12
        for (c in 0..lonCols) {
            val u = -1f + (c.toFloat() / lonCols.toFloat()) * 2f
            val colPath = Path()
            for (s in 0..20) {
                val ny = -0.95f + (s / 20f) * 1.90f
                val hw = headHalfWidth(ny)
                val noseBump = if (abs(u) < 0.18f && ny in -0.06f..0.28f) {
                    (1f - abs(u) / 0.18f) * radius * 0.045f
                } else {
                    0f
                }
                val px = cx + (u + sway * (1f - ny * ny)) * hw
                val py = headCy + ny * headRy + noseBump
                if (s == 0) colPath.moveTo(px, py) else colPath.lineTo(px, py)
            }
            val centerBoost = 1f - abs(u) * 0.45f
            wire.color = Color.argb((125 + centerBoost * 105f).toInt().coerceIn(85, 235), 155, 212, 255)
            canvas.drawPath(colPath, wire)
        }
        canvas.drawPath(headOutline, rimWire)
        val eyeY = headCy + radius * 0.01f
        val eyeOffsetX = radius * 0.21f
        val eyeGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(if (responding) 255 else 235, 226, 246, 255)
        }
        val eyeHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(if (responding) 140 else 95, 110, 195, 255)
        }
        val slit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            color = Color.argb(145, 75, 145, 235)
        }
        for (side in listOf(-1f, 1f)) {
            val ex = cx + side * eyeOffsetX
            val haloRect = RectF(
                ex - radius * 0.17f,
                eyeY - radius * 0.075f,
                ex + radius * 0.17f,
                eyeY + radius * 0.075f
            )
            canvas.drawOval(haloRect, eyeHalo)
            val eyePath = Path().apply {
                moveTo(ex - radius * 0.13f, eyeY - side * radius * 0.018f)
                quadTo(ex, eyeY - radius * 0.055f, ex + radius * 0.13f, eyeY + side * radius * 0.018f)
                quadTo(ex, eyeY + radius * 0.055f, ex - radius * 0.13f, eyeY - side * radius * 0.018f)
                close()
            }
            canvas.drawPath(eyePath, eyeGlow)
            for (k in -1..1) {
                canvas.drawLine(
                    ex - radius * 0.11f,
                    eyeY + k * radius * 0.018f,
                    ex + radius * 0.11f,
                    eyeY + k * radius * 0.018f,
                    slit
                )
            }
        }
        val nosePath = Path().apply {
            moveTo(cx - radius * 0.075f, headCy + radius * 0.24f)
            quadTo(cx, headCy + radius * 0.30f, cx + radius * 0.075f, headCy + radius * 0.24f)
        }
        canvas.drawPath(nosePath, rimWire)
        val mouthY = headCy + radius * 0.41f
        val meshMouthOpen = if (responding) {
            radius * (0.025f + 0.065f * abs(sin(phase.toDouble())).toFloat())
        } else {
            radius * 0.014f
        }
        val mouthPath = Path().apply {
            moveTo(cx - radius * 0.21f, mouthY - radius * 0.025f)
            quadTo(cx, mouthY + radius * 0.045f - meshMouthOpen, cx + radius * 0.21f, mouthY - radius * 0.025f)
            quadTo(cx, mouthY + radius * 0.065f + meshMouthOpen, cx - radius * 0.21f, mouthY - radius * 0.025f)
            close()
        }
        canvas.drawPath(mouthPath, eyeGlow)
        canvas.drawPath(mouthPath, rimWire)
    }
}
