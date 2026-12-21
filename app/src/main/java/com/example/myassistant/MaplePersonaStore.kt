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
import kotlin.math.exp
import kotlin.math.sin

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

    private data class Projected3D(val sx: Float, val sy: Float, val zCam: Float, val depth: Float)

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

        val emo = AIAvatar.emotion
        val vis = AIAvatar.resolvedVisemes(phase, responding)
        val activeSpeaking = responding || AIAvatar.state == AvatarState.RESPONDING || vis.open > 0.05f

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
            color = if (activeSpeaking) accentColor else primaryColor
        }
        val mouthOpen = radius * (0.025f + vis.open * 0.135f)
        val mouthHalfW = radius * (0.21f + vis.wide * 0.08f - vis.round * 0.07f)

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
                val visorH = radius * 0.14f * emo.eyeScaleY
                val visor = RectF(
                    cx - radius * 0.50f,
                    cy - radius * 0.12f - visorH,
                    cx + radius * 0.50f,
                    cy - radius * 0.12f + visorH
                )
                canvas.drawRoundRect(visor, radius * 0.10f, radius * 0.10f, glow)
                val grille = RectF(
                    cx - mouthHalfW * 1.4f,
                    cy + radius * 0.24f - mouthOpen,
                    cx + mouthHalfW * 1.4f,
                    cy + radius * 0.24f + mouthOpen
                )
                canvas.drawRoundRect(grille, 6f, 6f, stroke)
            }
            MapleAvatarStyle.MAN -> {
                canvas.drawCircle(cx, cy, radius * 0.72f, fill)
                canvas.drawCircle(cx, cy, radius * 0.72f, stroke)
                val browOffset = emo.browLift * radius
                val browTilt = emo.browSlant * radius
                canvas.drawLine(
                    cx - radius * 0.36f,
                    cy - radius * 0.18f - browOffset + browTilt,
                    cx - radius * 0.12f,
                    cy - radius * 0.16f - browOffset - browTilt,
                    stroke
                )
                canvas.drawLine(
                    cx + radius * 0.12f,
                    cy - radius * 0.16f - browOffset - browTilt,
                    cx + radius * 0.36f,
                    cy - radius * 0.18f - browOffset + browTilt,
                    stroke
                )
                canvas.drawCircle(cx - radius * 0.24f, cy - radius * 0.06f, radius * 0.06f * emo.eyeScaleY, glow)
                canvas.drawCircle(cx + radius * 0.24f, cy - radius * 0.06f, radius * 0.06f * emo.eyeScaleY, glow)
                canvas.drawLine(
                    cx - radius * 0.34f,
                    cy + radius * 0.48f,
                    cx + radius * 0.34f,
                    cy + radius * 0.48f,
                    stroke
                )
                val mouth = RectF(
                    cx - mouthHalfW,
                    cy + radius * 0.24f - mouthOpen,
                    cx + mouthHalfW,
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
                canvas.drawCircle(cx - radius * 0.23f, cy - radius * 0.08f, radius * 0.065f * emo.eyeScaleY, glow)
                canvas.drawCircle(cx + radius * 0.23f, cy - radius * 0.08f, radius * 0.065f * emo.eyeScaleY, glow)
                canvas.drawLine(
                    cx - radius * 0.30f,
                    cy - radius * 0.12f,
                    cx - radius * 0.42f,
                    cy - radius * 0.19f - emo.browLift * radius,
                    stroke
                )
                canvas.drawLine(
                    cx + radius * 0.30f,
                    cy - radius * 0.12f,
                    cx + radius * 0.42f,
                    cy - radius * 0.19f - emo.browLift * radius,
                    stroke
                )
                val lips = RectF(
                    cx - mouthHalfW,
                    cy + radius * 0.24f - mouthOpen,
                    cx + mouthHalfW,
                    cy + radius * 0.24f + mouthOpen
                )
                canvas.drawOval(lips, glow)
            }
            MapleAvatarStyle.HOLO,
            MapleAvatarStyle.DATA_MESH -> Unit
        }
    }

    private fun gauss2D(dx: Float, dy: Float, sx: Float, sy: Float): Float {
        val ux = dx / sx
        val uy = dy / sy
        return exp((-0.5f * (ux * ux + uy * uy)).toDouble()).toFloat()
    }

    private fun drawDataMeshAvatar(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        responding: Boolean,
        phase: Float
    ) {
        val avatarState = AIAvatar.state
        val emo = AIAvatar.emotion
        val vis = AIAvatar.resolvedVisemes(phase, responding)
        val isSpeaking = responding || avatarState == AvatarState.RESPONDING || vis.open > 0.05f
        val isThinking = avatarState == AvatarState.THINKING

        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val barCount = 14
        val spanW = radius * 1.95f
        for (i in 0 until barCount) {
            val t = i.toFloat() / (barCount - 1).toFloat()
            val bx = cx - spanW * 0.5f + t * spanW
            val speedScale = if (isThinking) 0.36f else 0.20f
            val scroll = (phase * speedScale + i * 0.37f) % 1f
            val barH = radius * (0.28f + 0.34f * abs(sin((phase * 0.7f + i).toDouble())).toFloat())
            val topY = cy - radius * 0.92f + scroll * radius * 1.15f
            val alpha = if (isSpeaking || isThinking) 94 else 54
            barPaint.color = if (i % 3 == 0) {
                Color.argb(alpha, 130, 195, 255)
            } else {
                Color.argb(alpha - 16, 62, 118, 215)
            }
            canvas.drawRect(bx - 2.5f, topY, bx + 2.5f, topY + barH, barPaint)
        }
        val headCy = cy - radius * 0.12f
        val aura = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                headCy,
                radius * 0.98f,
                intArrayOf(
                    Color.argb(if (isSpeaking) 152 else 108, 165, 215, 255),
                    Color.argb(58, 70, 135, 240),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, headCy, radius * 0.98f, aura)

        val yaw = when (avatarState) {
            AvatarState.THINKING -> sin((phase * 0.65f).toDouble()).toFloat() * 0.52f
            AvatarState.LISTENING -> sin((phase * 0.30f).toDouble()).toFloat() * 0.22f
            else -> sin((phase * 0.42f).toDouble()).toFloat() * 0.42f
        }
        val pitch = 0.24f + if (isSpeaking) {
            sin((phase * 1.35f).toDouble()).toFloat() * (0.04f + vis.open * 0.04f)
        } else if (isThinking) {
            -0.06f
        } else {
            sin((phase * 0.28f).toDouble()).toFloat() * 0.025f
        }
        val roll: Float = emo.headRollRad + if (isThinking) 0.08f else 0f
        val cosY = cos(yaw.toDouble()).toFloat()
        val sinY = sin(yaw.toDouble()).toFloat()
        val cosX = cos(pitch.toDouble()).toFloat()
        val sinX = sin(pitch.toDouble()).toFloat()
        val cosZ = cos(roll.toDouble()).toFloat()
        val sinZ = sin(roll.toDouble()).toFloat()
        val camDist = 2.65f
        val jawDrop = vis.open * 0.135f
        val mouthHalfW = 0.17f + vis.wide * 0.075f - vis.round * 0.065f
        val cornerLift = emo.smileCurve

        fun project(x: Float, y: Float, z: Float, originY: Float = headCy): Projected3D {
            val rx = x * cosZ - y * sinZ
            val ry = x * sinZ + y * cosZ
            val x1 = rx * cosY + z * sinY
            val z1 = -rx * sinY + z * cosY
            val y2 = ry * cosX - z1 * sinX
            val z2 = ry * sinX + z1 * cosX
            val persp = camDist / (camDist - z2)
            val depth = ((z2 + 0.72f) / 1.44f).coerceIn(0f, 1f)
            return Projected3D(
                sx = cx + x1 * radius * persp,
                sy = originY + y2 * radius * persp,
                zCam = z2,
                depth = depth
            )
        }

        val wire = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val shRings = 5
        val shCols = 14
        val shGrid = Array(shRings) { r ->
            val f = r.toFloat() / (shRings - 1).toFloat()
            val y = 0.56f + f * 0.36f
            val rx = 0.28f + f * 0.62f
            val rz = 0.22f + f * 0.20f
            Array(shCols) { c ->
                val az = -PI * 0.85 + (c.toFloat() / (shCols - 1).toFloat()) * (PI * 1.70)
                val sx = (sin(az) * rx).toFloat()
                val sz = (cos(az) * rz).toFloat() - 0.06f
                project(sx, y, sz, originY = headCy)
            }
        }
        for (r in 0 until shRings) {
            for (c in 0 until shCols - 1) {
                val p1 = shGrid[r][c]
                val p2 = shGrid[r][c + 1]
                val d = (p1.depth + p2.depth) * 0.5f
                wire.strokeWidth = (0.9f + d * 1.4f).coerceAtLeast(0.8f)
                wire.color = Color.argb((30 + d * 145f).toInt().coerceIn(22, 195), 128, 188, 255)
                canvas.drawLine(p1.sx, p1.sy, p2.sx, p2.sy, wire)
            }
        }
        for (c in 0 until shCols) {
            for (r in 0 until shRings - 1) {
                val p1 = shGrid[r][c]
                val p2 = shGrid[r + 1][c]
                val d = (p1.depth + p2.depth) * 0.5f
                wire.strokeWidth = (0.9f + d * 1.3f).coerceAtLeast(0.8f)
                wire.color = Color.argb((26 + d * 135f).toInt().coerceIn(20, 185), 128, 188, 255)
                canvas.drawLine(p1.sx, p1.sy, p2.sx, p2.sy, wire)
            }
        }

        val latCount = 15
        val lonCount = 24
        val headGrid = Array(latCount) { r ->
            val phi = -PI * 0.46 + (r.toFloat() / (latCount - 1).toFloat()) * (PI * 0.92)
            val ny = sin(phi).toFloat()
            val ringScale = cos(phi).toFloat()
            Array(lonCount) { c ->
                val theta = -PI + (c.toFloat() / lonCount.toFloat()) * (2.0 * PI)
                val sinT = sin(theta).toFloat()
                val cosT = cos(theta).toFloat()
                val jawTaper = if (ny > 0.08f) 1f - (ny - 0.08f) * 0.36f else 1f
                var x = sinT * ringScale * 0.54f * jawTaper
                var y = ny * 0.65f
                var z = cosT * ringScale * 0.58f
                if (cosT > 0f) {
                    val frontWeight = cosT
                    val browY = ny + 0.16f + emo.browLift - abs(sinT) * emo.browSlant
                    val brow = gauss2D(abs(sinT) - 0.32f, browY, 0.28f, 0.09f) * 0.055f
                    val socket = gauss2D(abs(sinT) - 0.34f, ny + 0.02f, 0.17f, 0.095f) * 0.075f
                    val cheek = gauss2D(abs(sinT) - 0.48f, ny - 0.14f, 0.22f, 0.14f) * (0.048f + cornerLift * 0.25f)
                    val nose = gauss2D(sinT, ny - 0.11f, 0.11f, 0.17f) * 0.115f
                    val chin = gauss2D(sinT, ny - 0.62f, 0.22f, 0.16f) * 0.055f
                    z += (brow + cheek + nose + chin - socket) * frontWeight
                    if (ny > 0.32f) {
                        val jawMask = ((ny - 0.32f) / 0.58f).coerceIn(0f, 1f) *
                            (1f - (abs(sinT) * 0.55f).coerceIn(0f, 1f))
                        y += jawDrop * jawMask
                        z -= jawDrop * 0.32f * jawMask
                        x *= 1f + (vis.wide - vis.round) * 0.06f * jawMask
                    }
                }
                project(x, y, z)
            }
        }

        for (r in 0 until latCount) {
            for (c in 0 until lonCount) {
                val p1 = headGrid[r][c]
                val p2 = headGrid[r][(c + 1) % lonCount]
                val zMid = (p1.zCam + p2.zCam) * 0.5f
                if (zMid < -0.22f) continue
                val d = (p1.depth + p2.depth) * 0.5f
                val alpha = (26 + d * d * 212f).toInt().coerceIn(20, 240)
                wire.strokeWidth = (0.85f + d * 1.65f).coerceAtLeast(0.8f)
                wire.color = Color.argb(alpha, 150, 210, 255)
                canvas.drawLine(p1.sx, p1.sy, p2.sx, p2.sy, wire)
            }
        }
        for (c in 0 until lonCount) {
            for (r in 0 until latCount - 1) {
                val p1 = headGrid[r][c]
                val p2 = headGrid[r + 1][c]
                val zMid = (p1.zCam + p2.zCam) * 0.5f
                if (zMid < -0.22f) continue
                val d = (p1.depth + p2.depth) * 0.5f
                val alpha = (24 + d * d * 208f).toInt().coerceIn(18, 238)
                wire.strokeWidth = (0.85f + d * 1.6f).coerceAtLeast(0.8f)
                wire.color = Color.argb(alpha, 160, 216, 255)
                canvas.drawLine(p1.sx, p1.sy, p2.sx, p2.sy, wire)
            }
        }

        val eyeGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(if (isSpeaking) 255 else 235, 226, 246, 255)
        }
        val eyeHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(if (isSpeaking) 145 else 95, 110, 195, 255)
        }
        val halfEyeSpanY = 0.044f * emo.eyeScaleY
        for (side in listOf(-1f, 1f)) {
            val outer = project(side * 0.29f, -0.02f - emo.browLift * 0.25f, 0.45f)
            val inner = project(side * 0.11f, 0.00f - emo.browLift * 0.25f, 0.49f)
            val top = project(side * 0.20f, -0.01f - halfEyeSpanY, 0.485f)
            val bot = project(side * 0.20f, -0.01f + halfEyeSpanY * 0.78f, 0.485f)
            if (inner.zCam < 0.05f && outer.zCam < 0.05f) continue
            val midX = (inner.sx + outer.sx) * 0.5f
            val midY = (top.sy + bot.sy) * 0.5f
            val eyeHalfW = abs(outer.sx - inner.sx) * 0.65f
            val eyeHalfH = abs(bot.sy - top.sy) * 0.90f
            canvas.drawOval(
                RectF(midX - eyeHalfW, midY - eyeHalfH, midX + eyeHalfW, midY + eyeHalfH),
                eyeHalo
            )
            val eyePath = Path().apply {
                moveTo(inner.sx, inner.sy)
                quadTo(top.sx, top.sy, outer.sx, outer.sy)
                quadTo(bot.sx, bot.sy, inner.sx, inner.sy)
                close()
            }
            canvas.drawPath(eyePath, eyeGlow)
        }

        val mLeft = project(-mouthHalfW, 0.36f - cornerLift, 0.46f)
        val mRight = project(mouthHalfW, 0.36f - cornerLift, 0.46f)
        val mUpper = project(0f, 0.345f - jawDrop * 0.18f, 0.50f + vis.round * 0.025f)
        val mLower = project(0f, 0.385f + jawDrop * 0.85f, 0.49f - jawDrop * 0.25f + vis.round * 0.025f)
        if (mUpper.zCam > 0.05f) {
            val mouthPath = Path().apply {
                moveTo(mLeft.sx, mLeft.sy)
                quadTo(mUpper.sx, mUpper.sy, mRight.sx, mRight.sy)
                quadTo(mLower.sx, mLower.sy, mLeft.sx, mLeft.sy)
                close()
            }
            canvas.drawPath(mouthPath, eyeGlow)
        }
    }
}
