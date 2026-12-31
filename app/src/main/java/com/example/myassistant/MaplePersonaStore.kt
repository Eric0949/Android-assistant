package com.example.myassistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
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
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class MapleAvatarStyle(val id: String, val label: String) {
    NEURAL_ORB("NEURAL_ORB", "Neural Orb"),
    SYNAPSE_IRIS("SYNAPSE_IRIS", "Synapse Iris"),
    HARMONIC_WAVE("HARMONIC_WAVE", "Harmonic Wave"),
    QUANTUM_LATTICE("QUANTUM_LATTICE", "Quantum Lattice"),
    HOLO("HOLO", "Holo Core"),
    DATA_MESH("DATA_MESH", "Data Mesh"),
    GLOWING_ORB("GLOWING_ORB", "Glowing Orb"),
    ARC_REACTOR("ARC_REACTOR", "Arc Reactor"),
    QUANTUM_RINGS("QUANTUM_RINGS", "Quantum Rings"),
    NEURAL_NETWORK("NEURAL_NETWORK", "Neural Network"),
    WARP_APERTURE("WARP_APERTURE", "Warp Aperture"),
    ULTRON_CORE("ULTRON_CORE", "Ultron Neural Core"),
    MAN("MAN", "Man Avatar"),
    ROBOT("ROBOT", "Robot Avatar"),
    SIREN("SIREN", "Glam Avatar")
}

enum class AvatarMotion(val id: String, val label: String, val speed: Float) {
    CALM("CALM", "Calm", 0.5f),
    BALANCED("BALANCED", "Balanced", 1.0f),
    VIVID("VIVID", "Vivid", 1.8f);

    companion object {
        fun from(raw: String): AvatarMotion =
            entries.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) } ?: BALANCED
    }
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
    ),
    WOMAN(
        id = "WOMAN",
        label = "Woman (Firm)",
        geminiVoiceName = "Kore",
        playbackSpeed = 1.00f,
        playbackPitch = 1.04f,
        robotEffect = false,
        speakingStyleInstruction = "Speak in a clear, confident, friendly tone."
    ),
    BRIGHT(
        id = "BRIGHT",
        label = "Woman (Bright)",
        geminiVoiceName = "Zephyr",
        playbackSpeed = 1.02f,
        playbackPitch = 1.08f,
        robotEffect = false,
        speakingStyleInstruction = "Speak in a bright, upbeat, lively tone."
    ),
    SOFT(
        id = "SOFT",
        label = "Woman (Soft)",
        geminiVoiceName = "Leda",
        playbackSpeed = 0.96f,
        playbackPitch = 1.00f,
        robotEffect = false,
        speakingStyleInstruction = "Speak in a gentle, soft, relaxed tone."
    ),
    BOLD(
        id = "BOLD",
        label = "Man (Bold)",
        geminiVoiceName = "Fenrir",
        playbackSpeed = 1.00f,
        playbackPitch = 0.98f,
        robotEffect = false,
        speakingStyleInstruction = "Speak in a bold, energetic, upbeat tone."
    ),
    CALM(
        id = "CALM",
        label = "Man (Calm)",
        geminiVoiceName = "Orus",
        playbackSpeed = 0.97f,
        playbackPitch = 0.96f,
        robotEffect = false,
        speakingStyleInstruction = "Speak in a calm, steady, reassuring tone."
    )
}

enum class MapleLiveHudStyle(val id: String, val label: String) {
    ORB("orb", "Siri Orb"),
    AVATAR("avatar", "Maple Avatar"),
    RINGS("rings", "Neon Rings"),
    DOT("dot", "Pulse Dot"),
    WAVE("wave", "Voice Wave")
}

object MaplePersonaStore {
    private const val PREFS = "maple_persona_prefs"
    private const val KEY_AVATAR = "maple_avatar_style"
    private const val KEY_VOICE = "maple_voice_style"
    private const val KEY_LIVE_HUD = "maple_live_hud_style"
    private const val KEY_LIVE_OBSERVE = "maple_live_screen_observe"
    private const val KEY_HIDE_COMMAND_PROMPT = "maple_hide_command_prompt"

    private const val COMB_MAX_SAMPLES = 256
    private const val DECIMATE_FACTOR = 3

    // Sculptural 3D anatomical quad-mesh resolution (tuned for smooth 60 FPS on Android)
    private const val MESH_COLS = 36
    private const val MESH_ROWS = 30
    private const val VERT_COUNT = MESH_COLS * MESH_ROWS
    private const val QUAD_COUNT = (MESH_COLS - 1) * (MESH_ROWS - 1)

    // Precomputed rest vertex buffers (zero per-frame GC allocations!)
    private class RestVert(
        val x: Float,
        val y: Float, // Canonical Android Y: negative = UP (crown), positive = DOWN (shoulders)
        val z: Float, // Positive = toward viewer
        val headMask: Float,
        val bodyBlend: Float,
        val jawW: Float,
        val lowerLipW: Float,
        val upperLipW: Float,
        val cornerLW: Float,
        val cornerRW: Float,
        val browLW: Float,
        val browRW: Float,
        val browInnerW: Float,
        val cheekW: Float,
        val chestW: Float,
        val eyeCut: Float
    )

    private class MeshQuad(
        val a: Int,
        val b: Int,
        val c: Int,
        val d: Int,
        val avgEyeCut: Float
    )

    private class QuadSortItem(
        var idx: Int = 0,
        var z: Float = 0f,
        var nx: Float = 0f,
        var ny: Float = 0f,
        var nz: Float = 0f
    )

    private class Palette(
        val accent: IntArray,
        val line: IntArray,
        val rim: IntArray,
        val deep: IntArray,
        val eye: IntArray,
        val bar: IntArray
    )

    private val PAL_IDLE = Palette(
        accent = intArrayOf(132, 206, 255),
        line = intArrayOf(148, 202, 255),
        rim = intArrayOf(244, 250, 255),
        deep = intArrayOf(54, 92, 176),
        eye = intArrayOf(228, 248, 255),
        bar = intArrayOf(58, 102, 190)
    )
    private val PAL_LISTENING = Palette(
        accent = intArrayOf(88, 232, 255),
        line = intArrayOf(108, 224, 255),
        rim = intArrayOf(232, 252, 255),
        deep = intArrayOf(32, 114, 188),
        eye = intArrayOf(212, 252, 255),
        bar = intArrayOf(36, 148, 210)
    )
    private val PAL_THINKING = Palette(
        accent = intArrayOf(162, 146, 255),
        line = intArrayOf(152, 170, 255),
        rim = intArrayOf(240, 236, 255),
        deep = intArrayOf(72, 66, 188),
        eye = intArrayOf(226, 220, 255),
        bar = intArrayOf(86, 72, 204)
    )
    private val PAL_RESPONDING = Palette(
        accent = intArrayOf(120, 225, 255),
        line = intArrayOf(174, 224, 255),
        rim = intArrayOf(255, 255, 255),
        deep = intArrayOf(58, 118, 215),
        eye = intArrayOf(245, 252, 255),
        bar = intArrayOf(70, 136, 228)
    )
    // Fixed palettes for the 4 Live HUD modes.
    private val PAL_STEALTH = Palette(
        accent = intArrayOf(53, 245, 184),
        line = intArrayOf(86, 236, 196),
        rim = intArrayOf(214, 255, 244),
        deep = intArrayOf(6, 58, 52),
        eye = intArrayOf(168, 255, 230),
        bar = intArrayOf(20, 132, 110)
    )
    private val PAL_SILENT = Palette(
        accent = intArrayOf(158, 198, 232),
        line = intArrayOf(176, 208, 238),
        rim = intArrayOf(238, 246, 255),
        deep = intArrayOf(46, 72, 110),
        eye = intArrayOf(214, 232, 250),
        bar = intArrayOf(84, 120, 164)
    )
    private val PAL_AUTOPILOT = Palette(
        accent = intArrayOf(92, 225, 255),
        line = intArrayOf(130, 234, 255),
        rim = intArrayOf(255, 214, 122),
        deep = intArrayOf(18, 74, 108),
        eye = intArrayOf(255, 238, 186),
        bar = intArrayOf(64, 158, 204)
    )

    // Stealth and silent palettes follow the user's Mode Look settings.
    private fun modePalette(base: Int, brightness: Float = 1f): Palette {
        val r = Color.red(base)
        val g = Color.green(base)
        val b = Color.blue(base)
        fun mix(white: Float, k: Float): IntArray {
            val t = ModeLookStore.tone(base, white, k * brightness)
            return intArrayOf(Color.red(t), Color.green(t), Color.blue(t))
        }
        return Palette(
            accent = intArrayOf(r, g, b),
            line = mix(0.28f, 1f),
            rim = mix(0.85f, 1f),
            deep = mix(0f, 0.36f),
            eye = mix(0.90f, 1f),
            bar = mix(0.05f, 0.56f)
        )
    }

    // Reusable working buffers to avoid allocations inside Canvas.onDraw()
    private val wx = FloatArray(VERT_COUNT)
    private val wy = FloatArray(VERT_COUNT)
    private val wz = FloatArray(VERT_COUNT)
    private val sx = FloatArray(VERT_COUNT)
    private val sy = FloatArray(VERT_COUNT)
    private val sz = FloatArray(VERT_COUNT)

    private val restVerts: Array<RestVert> by lazy { buildRestVerts() }
    private val meshQuads: Array<MeshQuad> by lazy { buildMeshQuads(restVerts) }
    private val quadOrder: Array<QuadSortItem> by lazy { Array(QUAD_COUNT) { QuadSortItem(it) } }
    private val tmpPath = Path()
    private val clipPath = Path()
    private val tmpRect = RectF()
    private val wirePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private var carrierPhaseA = 0.0
    private var carrierPhaseB = 0.0
    private val combBuffer = FloatArray(COMB_MAX_SAMPLES)
    private var combIndex = 0
    private var holdCounter = 0
    private var heldSample = 0f

    fun getAvatar(context: Context): MapleAvatarStyle {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_AVATAR, MapleAvatarStyle.NEURAL_ORB.id)
            .orEmpty()
        return MapleAvatarStyle.entries.firstOrNull { it.id == raw } ?: MapleAvatarStyle.NEURAL_ORB
    }

    fun setAvatar(context: Context, style: MapleAvatarStyle) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_AVATAR, style.id)
            .apply()
        refreshAvatarRuntime(context)
    }

    // --- AI avatar look customization (style, color, motion, size, rings, particles) ---

    private const val KEY_AVATAR_MOTION = "maple_avatar_motion"
    private const val KEY_AVATAR_FOLLOW_MODE = "maple_avatar_follow_mode"
    private const val KEY_AVATAR_ACCENT = "maple_avatar_accent"
    private const val KEY_AVATAR_SIZE = "maple_avatar_size"
    private const val KEY_AVATAR_RINGS = "maple_avatar_rings"
    private const val KEY_AVATAR_PARTICLES = "maple_avatar_particles"
    const val AVATAR_ACCENT_CHOICES = "#38BDF8,#10B981,#F59E0B,#A855F7,#F43F5E,#E2E8F0"

    fun getAvatarMotion(context: Context): AvatarMotion =
        AvatarMotion.from(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_AVATAR_MOTION, AvatarMotion.BALANCED.id).orEmpty()
        )

    fun setAvatarMotion(context: Context, motion: AvatarMotion) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_AVATAR_MOTION, motion.id).apply()
        refreshAvatarRuntime(context)
    }

    fun isAvatarColorFollowingMode(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AVATAR_FOLLOW_MODE, true)

    fun setAvatarColorFollowMode(context: Context, follow: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AVATAR_FOLLOW_MODE, follow).apply()
        refreshAvatarRuntime(context)
    }

    fun getAvatarAccentColor(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_AVATAR_ACCENT, "#38BDF8").orEmpty().ifBlank { "#38BDF8" }

    fun setAvatarAccentColor(context: Context, hex: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_AVATAR_ACCENT, hex).apply()
        refreshAvatarRuntime(context)
    }

    fun getAvatarSize(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_AVATAR_SIZE, "M").orEmpty().uppercase().let {
                if (it == "S" || it == "L") it else "M"
            }

    fun setAvatarSize(context: Context, sizeKey: String) {
        val clean = sizeKey.uppercase().let { if (it == "S" || it == "L") it else "M" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_AVATAR_SIZE, clean).apply()
        refreshAvatarRuntime(context)
    }

    fun isAvatarRingsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AVATAR_RINGS, true)

    fun setAvatarRingsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AVATAR_RINGS, enabled).apply()
        refreshAvatarRuntime(context)
    }

    fun isAvatarParticlesEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AVATAR_PARTICLES, true)

    fun setAvatarParticlesEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AVATAR_PARTICLES, enabled).apply()
        refreshAvatarRuntime(context)
    }

    @Volatile private var avatarRuntimeAccent: Int = 0
    @Volatile private var avatarRuntimeMotion: Float = 1f
    @Volatile private var avatarRuntimeSize: Float = 1f
    @Volatile private var avatarRuntimeRings: Boolean = true
    @Volatile private var avatarRuntimeParticles: Boolean = true

    fun refreshAvatarRuntime(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        avatarRuntimeMotion = AvatarMotion.from(p.getString(KEY_AVATAR_MOTION, AvatarMotion.BALANCED.id).orEmpty()).speed
        avatarRuntimeSize = when (p.getString(KEY_AVATAR_SIZE, "M").orEmpty().uppercase()) {
            "S" -> 0.84f
            "L" -> 1.16f
            else -> 1f
        }
        avatarRuntimeRings = p.getBoolean(KEY_AVATAR_RINGS, true)
        avatarRuntimeParticles = p.getBoolean(KEY_AVATAR_PARTICLES, true)
        val follow = p.getBoolean(KEY_AVATAR_FOLLOW_MODE, true)
        avatarRuntimeAccent = if (follow) 0 else try {
            Color.parseColor(p.getString(KEY_AVATAR_ACCENT, "#38BDF8").orEmpty())
        } catch (ignored: Exception) {
            0
        }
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

    fun getLiveHud(context: Context): MapleLiveHudStyle {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LIVE_HUD, MapleLiveHudStyle.ORB.id)
            .orEmpty()
        return MapleLiveHudStyle.entries.firstOrNull { it.id == raw } ?: MapleLiveHudStyle.ORB
    }

    fun setLiveHud(context: Context, style: MapleLiveHudStyle) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIVE_HUD, style.id)
            .apply()
    }

    fun isLiveObserveEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_LIVE_OBSERVE, true)

    fun setLiveObserveEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LIVE_OBSERVE, enabled)
            .apply()
    }

    fun isCommandPromptHidden(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_HIDE_COMMAND_PROMPT, true)

    fun setCommandPromptHidden(context: Context, hidden: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HIDE_COMMAND_PROMPT, hidden)
            .apply()
    }

    // Behavior flags for the current HUD look mode (used by popups and Local AI speech).
    data class ModeBehavior(
        val hideMessagePreviews: Boolean,
        val muteVoice: Boolean,
        val label: String
    )

    fun getActiveModeBehavior(): ModeBehavior = when (AIAvatar.hudMode) {
        MapleHudMode.STEALTH -> ModeBehavior(hideMessagePreviews = true, muteVoice = false, label = "STEALTH")
        MapleHudMode.SILENT -> ModeBehavior(hideMessagePreviews = true, muteVoice = true, label = "SILENT")
        MapleHudMode.AUTOPILOT -> ModeBehavior(hideMessagePreviews = false, muteVoice = false, label = "AUTOPILOT")
        MapleHudMode.STANDARD -> ModeBehavior(hideMessagePreviews = false, muteVoice = false, label = "STANDARD")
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

    /**
     * Full avatar renderer (used in main assistant screen).
     * Syncs automatically with AIAvatar.state, AIAvatar.emotion, and AIAvatar.resolvedVisemes().
     */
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
        if (style == MapleAvatarStyle.NEURAL_ORB || style == MapleAvatarStyle.SYNAPSE_IRIS ||
            style == MapleAvatarStyle.HARMONIC_WAVE || style == MapleAvatarStyle.QUANTUM_LATTICE
        ) {
            drawReactiveAvatar(canvas, style, cx, cy, radius, responding, phase, primaryColor, accentColor)
            return
        }
        if (style == MapleAvatarStyle.HOLO) return
        if (style == MapleAvatarStyle.DATA_MESH) {
            drawDataMeshAvatar(
                canvas = canvas,
                cx = cx,
                cy = cy,
                radius = radius,
                responding = responding,
                phase = phase,
                compactBubble = false
            )
            return
        }
        if (HudCoreDesigns.isDesign(style)) {
            HudCoreDesigns.draw(
                canvas = canvas,
                style = style,
                mode = AIAvatar.hudMode,
                cx = cx,
                cy = cy,
                radius = radius,
                responding = responding,
                phase = phase,
                thinking = AIAvatar.state == AvatarState.THINKING
            )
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
            MapleAvatarStyle.DATA_MESH,
            MapleAvatarStyle.GLOWING_ORB,
            MapleAvatarStyle.ARC_REACTOR,
            MapleAvatarStyle.QUANTUM_RINGS,
            MapleAvatarStyle.NEURAL_NETWORK,
            MapleAvatarStyle.WARP_APERTURE,
            MapleAvatarStyle.ULTRON_CORE,
            MapleAvatarStyle.NEURAL_ORB,
            MapleAvatarStyle.SYNAPSE_IRIS,
            MapleAvatarStyle.HARMONIC_WAVE,
            MapleAvatarStyle.QUANTUM_LATTICE -> Unit
        }
    }

    private fun alphaColor(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    // Modern reactive AI avatar styles: Neural Orb, Synapse Iris, Harmonic Wave, Quantum Lattice.
    private fun drawReactiveAvatar(
        canvas: Canvas,
        avatarStyle: MapleAvatarStyle,
        cx: Float,
        cy: Float,
        radius: Float,
        responding: Boolean,
        phase: Float,
        primaryColor: Int,
        accentColor: Int
    ) {
        val silent = AIAvatar.silentMode
        val custom = avatarRuntimeAccent
        val col = if (custom != 0) custom else primaryColor
        val col2 = if (custom != 0) alphaColor(custom, 180) else accentColor
        val rBase = radius * avatarRuntimeSize
        val speed = if (silent) 0.12f else avatarRuntimeMotion * (if (responding) 1.5f else 1f)
        val ph = phase * speed
        val pulse = 1f + 0.04f * sin(ph.toDouble() * 2.0).toFloat() * (if (responding) 1f else 0.4f)
        val rr = rBase * pulse
        val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        glow.shader = RadialGradient(
            cx, cy, rr * 1.75f,
            intArrayOf(alphaColor(col, if (silent) 55 else 125), alphaColor(col2, 35), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, rr * 1.75f, glow)
        glow.shader = null

        when (avatarStyle) {
            MapleAvatarStyle.NEURAL_ORB -> {
                fill.shader = RadialGradient(
                    cx - rr * 0.25f, cy - rr * 0.30f, rr * 1.3f,
                    intArrayOf(Color.rgb(24, 44, 70), Color.rgb(8, 16, 34), Color.rgb(2, 5, 14)),
                    floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, rr, fill)
                fill.shader = null
                val arcRect = RectF(cx - rr * 0.82f, cy - rr * 0.82f, cx + rr * 0.82f, cy + rr * 0.82f)
                stroke.strokeWidth = rr * 0.16f
                for (i in 0 until 3) {
                    stroke.color = alphaColor(if (i % 2 == 0) col else col2, if (silent) 65 else 175 - i * 25)
                    canvas.drawArc(arcRect, ph * (0.9f + i * 0.35f) + i * 120f, 95f, false, stroke)
                }
                fill.shader = RadialGradient(
                    cx - rr * 0.32f, cy - rr * 0.36f, rr * 0.3f,
                    intArrayOf(Color.argb(125, 255, 255, 255), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx - rr * 0.32f, cy - rr * 0.36f, rr * 0.26f, fill)
                fill.shader = null
            }
            MapleAvatarStyle.SYNAPSE_IRIS -> {
                fill.shader = RadialGradient(
                    cx, cy, rr,
                    intArrayOf(Color.rgb(10, 24, 34), Color.rgb(3, 10, 16)),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, rr, fill)
                fill.shader = null
                stroke.strokeWidth = rr * 0.055f
                stroke.color = alphaColor(col, if (silent) 60 else 150)
                canvas.drawCircle(cx, cy, rr * 0.9f, stroke)
                stroke.strokeWidth = rr * 0.04f
                for (i in 0 until 16) {
                    val ang = (ph * 1.2f + i * 22.5f) * PI / 180.0
                    val inner = rr * if (i % 2 == 0) 0.34f else 0.46f
                    val outer = rr * if (i % 2 == 0) 0.84f else 0.72f
                    stroke.color = alphaColor(if (i % 2 == 0) col else col2, if (silent) 70 else 190)
                    canvas.drawLine(
                        cx + cos(ang).toFloat() * inner, cy + sin(ang).toFloat() * inner,
                        cx + cos(ang).toFloat() * outer, cy + sin(ang).toFloat() * outer,
                        stroke
                    )
                }
                val apRect = RectF(cx - rr * 0.62f, cy - rr * 0.62f, cx + rr * 0.62f, cy + rr * 0.62f)
                stroke.strokeWidth = rr * 0.08f
                stroke.color = alphaColor(col, if (silent) 80 else 220)
                for (i in 0 until 4) canvas.drawArc(apRect, ph * 1.5f + i * 90f, 58f, false, stroke)
                fill.shader = RadialGradient(
                    cx, cy, rr * 0.42f,
                    intArrayOf(Color.argb(240, 255, 255, 255), alphaColor(col, 180), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, rr * 0.42f, fill)
                fill.shader = null
            }
            MapleAvatarStyle.HARMONIC_WAVE -> {
                canvas.save()
                clipPath.reset()
                clipPath.addCircle(cx, cy, rr, Path.Direction.CW)
                canvas.clipPath(clipPath)
                fill.color = Color.rgb(5, 12, 22)
                fill.shader = null
                canvas.drawCircle(cx, cy, rr, fill)
                val wavePath = Path()
                stroke.strokeWidth = rr * 0.11f
                for (layer in 0 until 4) {
                    wavePath.reset()
                    val amp = rr * (0.14f + layer * 0.035f) * (if (responding) 1.35f else 1f)
                    val freq = 1.4f + layer * 0.35f
                    val yOff = cy + (layer - 1.5f) * rr * 0.26f
                    val steps = 48
                    for (s in 0..steps) {
                        val x = cx - rr + (2f * rr * s / steps)
                        val y = yOff + sin((s.toFloat() / steps) * freq * 2.0 * PI + ph * (1.1f + layer * 0.22f)).toFloat() * amp
                        if (s == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                    }
                    stroke.color = alphaColor(if (layer % 2 == 0) col else col2, if (silent) 80 else 205 - layer * 24)
                    canvas.drawPath(wavePath, stroke)
                }
                canvas.restore()
            }
            MapleAvatarStyle.QUANTUM_LATTICE -> {
                val verts = arrayOf(
                    floatArrayOf(-1f, -1f, -1f), floatArrayOf(1f, -1f, -1f),
                    floatArrayOf(1f, 1f, -1f), floatArrayOf(-1f, 1f, -1f),
                    floatArrayOf(-1f, -1f, 1f), floatArrayOf(1f, -1f, 1f),
                    floatArrayOf(1f, 1f, 1f), floatArrayOf(-1f, 1f, 1f)
                )
                val edges = listOf(
                    0 to 1, 1 to 2, 2 to 3, 3 to 0, 4 to 5, 5 to 6, 6 to 7, 7 to 4,
                    0 to 4, 1 to 5, 2 to 6, 3 to 7
                )
                val yaw = ph * 0.8f
                val pitch = 0.45f + sin((ph * 0.5f).toDouble()).toFloat() * 0.18f
                val cyaw = cos(yaw.toDouble()).toFloat()
                val syaw = sin(yaw.toDouble()).toFloat()
                val cp = cos(pitch.toDouble()).toFloat()
                val sp = sin(pitch.toDouble()).toFloat()
                val px = FloatArray(8)
                val py = FloatArray(8)
                val pz = FloatArray(8)
                for (i in 0 until 8) {
                    val v = verts[i]
                    val x1 = v[0] * cyaw + v[2] * syaw
                    val z1 = -v[0] * syaw + v[2] * cyaw
                    val y2 = v[1] * cp - z1 * sp
                    val z2 = v[1] * sp + z1 * cp
                    val persp = 2.9f / (2.9f - z2)
                    px[i] = cx + x1 * rr * 0.62f * persp
                    py[i] = cy + y2 * rr * 0.62f * persp
                    pz[i] = z2
                }
                stroke.strokeWidth = rr * 0.045f
                for ((a, b) in edges) {
                    val depth = (((pz[a] + pz[b]) * 0.5f + 1f) * 0.5f).coerceIn(0f, 1f)
                    stroke.color = alphaColor(if (depth > 0.55f) col else col2, if (silent) 60 else (60 + depth * 160).toInt())
                    canvas.drawLine(px[a], py[a], px[b], py[b], stroke)
                }
                for (i in 0 until 8) {
                    val depth = ((pz[i] + 1f) * 0.5f).coerceIn(0f, 1f)
                    fill.color = alphaColor(if (depth > 0.7f) Color.WHITE else col, if (silent) 100 else (110 + depth * 140).toInt())
                    fill.shader = null
                    canvas.drawCircle(px[i], py[i], rr * (0.045f + depth * 0.055f), fill)
                }
                fill.shader = RadialGradient(
                    cx, cy, rr * 0.55f,
                    intArrayOf(alphaColor(col, 210), alphaColor(col2, 80), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, rr * 0.55f, fill)
                fill.shader = null
            }
            else -> Unit
        }

        if (avatarRuntimeRings) {
            stroke.strokeWidth = (rr * 0.03f).coerceAtLeast(1.5f)
            stroke.color = alphaColor(col, if (silent) 45 else 110)
            canvas.drawCircle(cx, cy, rr * 1.2f, stroke)
            val rect = RectF(cx - rr * 1.3f, cy - rr * 1.3f, cx + rr * 1.3f, cy + rr * 1.3f)
            stroke.color = alphaColor(col2, if (silent) 55 else 160)
            canvas.drawArc(rect, ph * 0.8f, 70f, false, stroke)
            canvas.drawArc(rect, ph * 0.8f + 180f, 70f, false, stroke)
        }
        if (avatarRuntimeParticles) {
            fill.shader = null
            for (i in 0 until 8) {
                val ang = (ph * 0.7f + i * 45f) * PI / 180.0
                val d = rr * (1.22f + 0.08f * (i % 3))
                fill.color = alphaColor(if (i % 2 == 0) col2 else col, if (silent) 70 else 200)
                canvas.drawCircle(cx + cos(ang).toFloat() * d, cy + sin(ang).toFloat() * d, rr * 0.035f, fill)
            }
        }
        if (silent) {
            // Silent mode: calm still avatar with a subtle mute badge.
            val mx = cx + rr * 0.68f
            val my = cy + rr * 0.68f
            val mr = rr * 0.22f
            fill.shader = null
            fill.color = Color.argb(230, 15, 23, 42)
            canvas.drawCircle(mx, my, mr, fill)
            stroke.strokeWidth = (mr * 0.18f).coerceAtLeast(1.5f)
            stroke.color = Color.WHITE
            canvas.drawCircle(mx, my, mr, stroke)
            canvas.drawLine(mx - mr * 0.45f, my + mr * 0.45f, mx + mr * 0.45f, my - mr * 0.45f, stroke)
        }
    }

    /**
     * Compact Floating Bubble renderer for Android overlay / chat-head Views.
     */
    fun drawFloatingBubble(
        canvas: Canvas,
        style: MapleAvatarStyle,
        cx: Float,
        cy: Float,
        bubbleRadius: Float,
        responding: Boolean,
        phase: Float,
        primaryColor: Int,
        accentColor: Int
    ) {
        val state = AIAvatar.state
        val vis = AIAvatar.resolvedVisemes(phase, responding)
        val isSpeaking = responding || state == AvatarState.RESPONDING || vis.open > 0.05f
        val isThinking = state == AvatarState.THINKING
        val isListening = state == AvatarState.LISTENING
        val stealth = AIAvatar.stealthMode
        val silent = AIAvatar.silentMode
        val pal = paletteFor(state, isSpeaking)
        val energy = if (isSpeaking) vis.open.coerceIn(0f, 1f) else 0f

        if ((isListening || isSpeaking) && !stealth && !silent) {
            val speed = if (isSpeaking) 0.9f else 0.55f
            val t = (phase * speed) % 1f
            val ringR = bubbleRadius * (0.98f + t * 0.42f)
            val ringA = ((1f - t) * (if (isSpeaking) 190f else 155f)).toInt().coerceIn(0, 220)
            ringPaint.pathEffect = null
            ringPaint.strokeWidth = (bubbleRadius * 0.032f).coerceAtLeast(1.8f)
            ringPaint.color = rgb(pal.accent, ringA)
            canvas.drawCircle(cx, cy, ringR, ringPaint)
        }

        fillPaint.shader = RadialGradient(
            cx, cy, bubbleRadius * 1.38f,
            intArrayOf(
                rgb(pal.accent, (95 + energy * 95f).toInt().coerceIn(60, 195)),
                rgb(pal.deep, 38),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.58f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, bubbleRadius * 1.38f, fillPaint)
        fillPaint.shader = null

        canvas.save()
        clipPath.reset()
        clipPath.addCircle(cx, cy, bubbleRadius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        fillPaint.shader = RadialGradient(
            cx, cy - bubbleRadius * 0.12f, bubbleRadius * 1.08f,
            intArrayOf(
                Color.rgb(
                    (12 + pal.accent[0] * 0.12f).toInt(),
                    (22 + pal.accent[1] * 0.12f).toInt(),
                    (46 + pal.accent[2] * 0.16f).toInt()
                ),
                Color.rgb(4, 9, 24),
                Color.rgb(1, 3, 10)
            ),
            floatArrayOf(0f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, bubbleRadius, fillPaint)
        fillPaint.shader = null

        if (style == MapleAvatarStyle.DATA_MESH || style == MapleAvatarStyle.HOLO) {
            drawDataMeshAvatar(
                canvas = canvas,
                cx = cx,
                cy = cy,
                radius = bubbleRadius * 1.06f,
                responding = responding,
                phase = phase,
                compactBubble = true
            )
        } else {
            drawAvatar(
                canvas = canvas,
                style = style,
                cx = cx,
                cy = cy,
                radius = bubbleRadius * 0.92f,
                responding = responding,
                phase = phase,
                primaryColor = primaryColor,
                accentColor = accentColor
            )
        }

        fillPaint.shader = RadialGradient(
            cx - bubbleRadius * 0.28f,
            cy - bubbleRadius * 0.56f,
            bubbleRadius * 0.85f,
            intArrayOf(Color.argb(46, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, bubbleRadius, fillPaint)
        fillPaint.shader = null
        canvas.restore()

        ringPaint.pathEffect = null
        ringPaint.strokeWidth = (bubbleRadius * (0.042f + energy * 0.015f)).coerceAtLeast(2.2f)
        ringPaint.color = rgb(pal.accent, (185 + energy * 60f).toInt().coerceIn(160, 245))
        canvas.drawCircle(cx, cy, bubbleRadius, ringPaint)

        if (isThinking || isListening || isSpeaking) {
            val arcR = bubbleRadius * 1.12f
            tmpRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
            val spinDeg = (phase * (if (isThinking) 190f else if (isSpeaking) -115f else 52f)) % 360f
            ringPaint.strokeWidth = (bubbleRadius * 0.045f).coerceAtLeast(2.4f)
            ringPaint.color = rgb(pal.rim, if (isThinking) 235 else 185)
            ringPaint.pathEffect = if (isListening) DashPathEffect(floatArrayOf(18f, 20f), 0f) else null
            val sweep = when {
                isThinking -> 88f
                isSpeaking -> 135f
                else -> 360f
            }
            canvas.drawArc(tmpRect, spinDeg, sweep, false, ringPaint)
            ringPaint.pathEffect = null
        }

        val badgeR = bubbleRadius * 0.17f
        val bx = cx + bubbleRadius * 0.72f
        val by = cy + bubbleRadius * 0.72f
        fillPaint.color = Color.argb(235, 5, 11, 26)
        canvas.drawCircle(bx, by, badgeR, fillPaint)
        ringPaint.strokeWidth = (badgeR * 0.18f).coerceAtLeast(1.4f)
        ringPaint.color = rgb(pal.accent, 230)
        canvas.drawCircle(bx, by, badgeR, ringPaint)
        if (silent) {
            // Silent mode badge: muted bar.
            ringPaint.strokeWidth = (badgeR * 0.26f).coerceAtLeast(1.8f)
            ringPaint.color = rgb(pal.rim, 245)
            canvas.drawLine(bx - badgeR * 0.46f, by, bx + badgeR * 0.46f, by, ringPaint)
        } else if (stealth) {
            // Stealth mode badge: quiet slash.
            ringPaint.strokeWidth = (badgeR * 0.24f).coerceAtLeast(1.8f)
            ringPaint.color = rgb(pal.rim, 245)
            canvas.drawLine(
                bx - badgeR * 0.42f, by + badgeR * 0.42f,
                bx + badgeR * 0.42f, by - badgeR * 0.42f,
                ringPaint
            )
        } else {
            fillPaint.color = rgb(pal.rim, 245)
            canvas.drawCircle(bx, by, badgeR * (0.34f + energy * 0.18f), fillPaint)
        }
    }

    // =========================================================================
    // SCULPTURAL 3D WIREFRAME BUST ENGINE (NO EXTERNAL DEPS, ZERO GC ALLOCS)
    // =========================================================================

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
    private fun clamp(v: Float, lo: Float, hi: Float): Float = if (v < lo) lo else if (v > hi) hi else v

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = clamp((x - e0) / (e1 - e0), 0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun gauss(d: Float, s: Float): Float {
        val u = d / s
        return exp((-0.5f * u * u).toDouble()).toFloat()
    }

    private fun gauss2D(dx: Float, dy: Float, sx: Float, sy: Float): Float {
        val ux = dx / sx
        val uy = dy / sy
        return exp((-0.5f * (ux * ux + uy * uy)).toDouble()).toFloat()
    }

    private fun rgb(c: IntArray, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), c[0].coerceIn(0, 255), c[1].coerceIn(0, 255), c[2].coerceIn(0, 255))
    }

    private fun mixRgb(a: IntArray, b: IntArray, t: Float, alpha: Int): Int {
        val k = clamp(t, 0f, 1f)
        return Color.argb(
            alpha.coerceIn(0, 255),
            lerp(a[0].toFloat(), b[0].toFloat(), k).toInt().coerceIn(0, 255),
            lerp(a[1].toFloat(), b[1].toFloat(), k).toInt().coerceIn(0, 255),
            lerp(a[2].toFloat(), b[2].toFloat(), k).toInt().coerceIn(0, 255)
        )
    }

    private fun paletteFor(state: AvatarState, isSpeaking: Boolean): Palette = when (AIAvatar.hudMode) {
        MapleHudMode.STEALTH -> PAL_STEALTH
        MapleHudMode.SILENT -> PAL_SILENT
        // STANDARD and AUTOPILOT keep the classic white/cyan Data Mesh;
        // AUTOPILOT adds cyan/gold uniform details on top.
        else -> when {
            state == AvatarState.THINKING -> PAL_THINKING
            state == AvatarState.LISTENING -> PAL_LISTENING
            isSpeaking || state == AvatarState.RESPONDING -> PAL_RESPONDING
            else -> PAL_IDLE
        }
    }

    private fun mapU(i: Int): Float {
        val s = (i.toFloat() / (MESH_COLS - 1).toFloat()) * 2f - 1f
        return s * (0.58f + 0.42f * s * s)
    }

    private fun mapYUp(j: Int): Float {
        val t = j.toFloat() / (MESH_ROWS - 1).toFloat()
        return if (t < 0.70f) {
            lerp(1.26f, -1.04f, t / 0.70f)
        } else {
            lerp(-1.04f, -2.30f, (t - 0.70f) / 0.30f)
        }
    }

    private fun buildRestVerts(): Array<RestVert> {
        val out = arrayOfNulls<RestVert>(VERT_COUNT)
        for (j in 0 until MESH_ROWS) {
            val yUp = mapYUp(j)
            for (i in 0 until MESH_COLS) {
                val u = mapU(i)
                out[j * MESH_COLS + i] = computeBaseVertex(u, yUp)
            }
        }
        @Suppress("UNCHECKED_CAST")
        return out as Array<RestVert>
    }

    private fun computeBaseVertex(u: Float, yUpIn: Float): RestVert {
        var y = yUpIn
        val headMask = 1f - smoothstep(-0.88f, -1.26f, y)
        val bodyMask = smoothstep(-0.92f, -1.32f, y)
        val shoulderT = clamp((-1.02f - y) / 1.28f, 0f, 1f)

        val maxTheta = lerp(PI.toFloat() * 0.74f, PI.toFloat() * 0.46f, smoothstep(-1.10f, -1.85f, y))
        val theta = u * maxTheta
        val sinT = sin(theta.toDouble()).toFloat()
        val cosT = cos(theta.toDouble()).toFloat()
        val absSin = abs(sinT)

        var rxHead = 0.76f
        var rzHead = 0.88f
        var zShift = 0f

        when {
            y >= 0.36f -> {
                val ft = clamp((y - 0.36f) / 0.90f, 0f, 1f)
                val dome = sqrt((1f - ft * ft * 0.985f).coerceAtLeast(0.008f))
                rxHead = 0.75f * dome
                rzHead = 0.88f * dome
                zShift = -0.04f * ft
            }
            y >= -0.08f -> {
                val ct = smoothstep(0.36f, -0.02f, y)
                rxHead = lerp(0.75f, 0.78f, ct)
                rzHead = lerp(0.88f, 0.86f, ct)
            }
            y >= -0.66f -> {
                val jt = smoothstep(-0.08f, -0.66f, y)
                rxHead = lerp(0.78f, 0.59f, jt)
                rzHead = lerp(0.86f, 0.84f, jt)
                rxHead += gauss(y + 0.55f, 0.14f) * absSin.pow(2.0f) * 0.055f
            }
            else -> {
                val ch = clamp((-0.66f - y) / 0.44f, 0f, 1f)
                val curve = (1f - ch * 0.88f).pow(0.62f)
                rxHead = lerp(0.59f * curve, 0.38f, smoothstep(0.55f, 1f, ch) * (1f - maxOf(0f, cosT) * 0.5f))
                rzHead = lerp(0.84f, 0.74f, ch)
                zShift = -smoothstep(-0.88f, -1.16f, y) * 0.24f
            }
        }

        val frontFlat = maxOf(0f, cosT).pow(4f) * headMask
        var x = rxHead * sinT
        var z = rzHead * cosT + zShift - frontFlat * 0.025f

        if (y in -1.08f..-0.35f) {
            z += gauss2D(sinT, y + 0.90f, 0.32f, 0.13f) * 0.10f
        }

        val frontMask = smoothstep(0.02f, 0.62f, cosT) * headMask
        if (frontMask > 0.001f) {
            val ax = abs(x)
            val browY = 0.42f + 0.048f * gauss(ax - 0.31f, 0.18f) - 0.018f * gauss(ax, 0.11f)
            z += gauss(y - browY, 0.082f) * smoothstep(0.66f, 0.24f, ax) * 0.072f * frontMask
            z -= gauss2D(x, y - 0.34f, 0.095f, 0.075f) * 0.038f * frontMask

            val eyeDX = ax - 0.31f
            z -= gauss2D(eyeDX, y - 0.215f, 0.17f, 0.118f) * 0.165f * frontMask
            z += gauss2D(eyeDX, y - 0.118f, 0.155f, 0.042f) * 0.036f * frontMask

            z += gauss2D(ax - 0.46f, y, 0.21f, 0.155f) * 0.095f * frontMask
            z -= gauss2D(ax - 0.44f, y + 0.36f, 0.16f, 0.185f) * 0.046f * frontMask

            val bridgeVert = smoothstep(0.38f, 0.18f, y) * smoothstep(-0.34f, -0.14f, y)
            val bridgeRamp = smoothstep(0.36f, -0.14f, y)
            z += bridgeVert * gauss(ax, lerp(0.082f, 0.102f, bridgeRamp)) * lerp(0.035f, 0.138f, bridgeRamp) * frontMask
            z += gauss2D(x, y + 0.165f, 0.115f, 0.105f) * 0.105f * frontMask
            z += gauss2D(x, y + 0.255f, 0.125f, 0.052f) * 0.045f * frontMask
            z += gauss2D(ax - 0.132f, y + 0.232f, 0.072f, 0.058f) * 0.092f * frontMask
            z -= gauss2D(ax - 0.082f, y + 0.285f, 0.036f, 0.025f) * 0.058f * frontMask

            z -= gauss2D(x, y + 0.395f, 0.042f, 0.065f) * 0.022f * frontMask
            val cupid = 1f - 0.26f * gauss(ax, 0.035f)
            val uLipY = -0.495f - 0.026f * (ax / 0.30f) * (ax / 0.30f)
            z += gauss(y - uLipY, 0.046f) * gauss(ax, 0.22f) * cupid * 0.068f * frontMask
            val lLipY = -0.608f + 0.024f * (ax / 0.30f) * (ax / 0.30f)
            z += gauss(y - lLipY, 0.055f) * gauss(ax, 0.195f) * 0.082f * frontMask
            val seamY = -0.552f + 0.056f * (ax / 0.32f).pow(2f)
            z -= gauss(y - seamY, 0.022f) * gauss(ax, 0.265f) * 0.044f * frontMask

            z -= gauss2D(x, y + 0.742f, 0.155f, 0.055f) * 0.042f * frontMask
            z -= gauss2D(ax - 0.62f, y - 0.34f, 0.14f, 0.16f) * 0.045f * frontMask

            val ear = gauss2D(ax - 0.75f, y - 0.02f, 0.08f, 0.22f) * smoothstep(0.30f, 0f, cosT)
            if (x != 0f) x += (if (x > 0f) 1f else -1f) * ear * 0.06f
        }

        if (bodyMask > 0.001f) {
            val rxBody = 0.44f + shoulderT.pow(1.48f) * 2.15f
            val rzBody = lerp(0.46f, 0.78f, shoulderT.pow(0.85f))
            val zBodyOff = lerp(-0.18f, -0.02f, shoulderT.pow(0.9f))
            val bx = rxBody * sin((theta * (1f + shoulderT * 0.18f)).toDouble()).toFloat()
            var bz = rzBody * cosT + zBodyOff
            val by = y - absSin.pow(1.85f) * smoothstep(0.18f, 0.95f, shoulderT) * 0.22f

            val scmX = 0.06f + smoothstep(-1.58f, -1.04f, y) * 0.34f
            bz += gauss(abs(bx) - scmX, 0.072f) *
                smoothstep(-1.02f, -1.24f, y) *
                smoothstep(-1.66f, -1.46f, y) * 0.048f * smoothstep(0.05f, 0.65f, cosT)
            bz -= gauss2D(bx, by + 1.62f, 0.11f, 0.062f) * 0.042f
            val clavY = -1.62f - abs(bx) * 0.04f + 0.038f * sin(minOf(abs(bx), 1.3f).toDouble() * 1.9).toFloat()
            bz += gauss(by - clavY, 0.062f) *
                smoothstep(0.08f, 0.28f, abs(bx)) *
                smoothstep(1.5f, 0.95f, abs(bx)) * 0.056f * smoothstep(0.1f, 0.65f, cosT)

            x = lerp(x, bx, bodyMask)
            z = lerp(z, bz, bodyMask)
            y = lerp(y, by, bodyMask)
        }

        val ax = abs(x)
        val frontW = smoothstep(0f, 0.55f, cosT) * headMask
        val jawW = smoothstep(-0.48f, -0.62f, y) * (1f - smoothstep(-0.98f, -1.22f, y)) * smoothstep(0.72f, 0.18f, ax)
        val eyeCut = maxOf(
            gauss2D(x + 0.31f, y - 0.215f, 0.128f, 0.056f) * frontW,
            gauss2D(x - 0.31f, y - 0.215f, 0.128f, 0.056f) * frontW
        )

        return RestVert(
            x = x,
            y = -y,
            z = z,
            headMask = headMask,
            bodyBlend = smoothstep(-0.88f, -1.32f, y),
            jawW = jawW,
            lowerLipW = gauss2D(x, y + 0.61f, 0.24f, 0.085f) * frontW,
            upperLipW = gauss2D(x, y + 0.50f, 0.24f, 0.075f) * frontW,
            cornerLW = gauss2D(x + 0.27f, y + 0.55f, 0.14f, 0.12f) * frontW,
            cornerRW = gauss2D(x - 0.27f, y + 0.55f, 0.14f, 0.12f) * frontW,
            browLW = gauss2D(x + 0.30f, y - 0.45f, 0.24f, 0.14f) * frontW,
            browRW = gauss2D(x - 0.30f, y - 0.45f, 0.24f, 0.14f) * frontW,
            browInnerW = gauss2D(x, y - 0.43f, 0.16f, 0.13f) * frontW,
            cheekW = gauss2D(ax - 0.42f, y - 0.02f, 0.22f, 0.16f) * frontW,
            chestW = smoothstep(-1.35f, -2.08f, y),
            eyeCut = eyeCut
        )
    }

    private fun buildMeshQuads(verts: Array<RestVert>): Array<MeshQuad> {
        val quads = arrayOfNulls<MeshQuad>(QUAD_COUNT)
        var idx = 0
        for (j in 0 until MESH_ROWS - 1) {
            for (i in 0 until MESH_COLS - 1) {
                val a = j * MESH_COLS + i
                val b = a + 1
                val c = (j + 1) * MESH_COLS + i + 1
                val d = c - 1
                val avgEye = (verts[a].eyeCut + verts[b].eyeCut + verts[c].eyeCut + verts[d].eyeCut) * 0.25f
                quads[idx++] = MeshQuad(a, b, c, d, avgEye)
            }
        }
        @Suppress("UNCHECKED_CAST")
        return quads as Array<MeshQuad>
    }

    private class CameraFrame(
        val cx: Float,
        val cy: Float,
        val scale: Float,
        val camZ: Float,
        val hm: FloatArray
    )

    private fun buildRotMat(yaw: Float, pitch: Float, roll: Float): FloatArray {
        val cy = cos(yaw.toDouble()).toFloat()
        val sy = sin(yaw.toDouble()).toFloat()
        val cp = cos(pitch.toDouble()).toFloat()
        val sp = sin(pitch.toDouble()).toFloat()
        val cr = cos(roll.toDouble()).toFloat()
        val sr = sin(roll.toDouble()).toFloat()
        return floatArrayOf(
            cy * cr + sy * sp * sr, -cy * sr + sy * sp * cr, sy * cp,
            cp * sr, cp * cr, -sp,
            -sy * cr + cy * sp * sr, sy * sr + cy * sp * cr, cy * cp
        )
    }

    private fun projectHeadPoint(
        lx: Float,
        lyUp: Float,
        lz: Float,
        cam: CameraFrame,
        out: FloatArray
    ) {
        val hpY = 0.55f
        val ly = -lyUp - hpY
        val m = cam.hm
        val fx = m[0] * lx + m[1] * ly + m[2] * lz
        val fy = m[3] * lx + m[4] * ly + m[5] * lz + hpY - 0.34f
        val fz = m[6] * lx + m[7] * ly + m[8] * lz
        val dz = (cam.camZ - fz).coerceAtLeast(0.6f)
        val p = cam.scale / dz
        out[0] = cam.cx + fx * p
        out[1] = cam.cy + fy * p
        out[2] = fz
    }

    private fun drawDataMeshAvatar(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        responding: Boolean,
        phase: Float,
        compactBubble: Boolean
    ) {
        val state = AIAvatar.state
        val emo = AIAvatar.emotion
        val vis = AIAvatar.resolvedVisemes(phase, responding)
        val isSpeaking = responding || state == AvatarState.RESPONDING || vis.open > 0.05f
        val isThinking = state == AvatarState.THINKING
        val isListening = state == AvatarState.LISTENING
        val pal = paletteFor(state, isSpeaking)
        val verts = restVerts
        val quads = meshQuads

        if (!compactBubble) {
            val barCount = 24
            val spanW = radius * 2.25f
            val speedScale = if (isThinking) 0.44f else if (isSpeaking) 0.30f else 0.16f
            for (i in 0 until barCount) {
                val t = i.toFloat() / (barCount - 1).toFloat()
                val bx = cx - spanW * 0.5f + t * spanW
                val scroll = (phase * speedScale + i * 0.37f) % 1f
                val pulse = 0.45f + 0.55f * abs(sin((phase * 0.65f + i * 0.9f).toDouble())).toFloat()
                val barW = radius * (0.018f + (i % 3) * 0.012f)
                val barH = radius * (0.62f + 0.55f * pulse)
                val topY = cy - radius * 1.15f + scroll * radius * 0.72f
                val alpha = (if (isSpeaking || isThinking) 58f else 36f) * pulse
                fillPaint.color = rgb(if (i % 3 == 0) pal.accent else pal.bar, alpha.toInt())
                canvas.drawRect(bx - barW, topY, bx + barW, topY + barH, fillPaint)
            }
        }

        val auraR = radius * (if (compactBubble) 0.92f else 1.05f)
        val auraCy = cy - radius * (if (compactBubble) 0.06f else 0.14f)
        fillPaint.shader = RadialGradient(
            cx, auraCy, auraR,
            intArrayOf(
                rgb(pal.accent, if (isSpeaking) 115 else 78),
                rgb(pal.deep, 32),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, auraCy, auraR, fillPaint)
        fillPaint.shader = null

        if (!compactBubble && isThinking) {
            ringPaint.strokeWidth = (radius * 0.009f).coerceAtLeast(1.4f)
            ringPaint.color = rgb(pal.accent, 115)
            ringPaint.pathEffect = DashPathEffect(floatArrayOf(radius * 0.12f, radius * 0.10f), -phase * radius * 0.25f)
            canvas.save()
            canvas.translate(cx, auraCy)
            canvas.rotate(sin((phase * 0.35f).toDouble()).toFloat() * 14f - 10f)
            tmpRect.set(-radius * 0.88f, -radius * 0.26f, radius * 0.88f, radius * 0.26f)
            canvas.drawOval(tmpRect, ringPaint)
            canvas.restore()
            ringPaint.pathEffect = null
        } else if (!compactBubble && isListening) {
            val t = (phase * 0.55f) % 1f
            ringPaint.strokeWidth = (radius * 0.008f).coerceAtLeast(1.2f)
            ringPaint.color = rgb(pal.accent, ((1f - t) * 110f).toInt())
            canvas.drawCircle(cx, auraCy, radius * (0.58f + t * 0.52f), ringPaint)
        }

        val jawOpen = vis.open.coerceIn(0f, 1f)
        val noMouth = AIAvatar.silentMode
        val lipWide = vis.wide.coerceIn(0f, 1f)
        val lipRound = vis.round.coerceIn(0f, 1f)
        val smile = clamp(emo.smileCurve * 6.5f + 0.22f, -0.2f, 1f)
        val browUp = clamp(emo.browLift * 6f + (if (isListening) 0.22f else 0f) + jawOpen * 0.18f, -0.35f, 1f)
        val browFurrow = clamp(
            emo.browSlant * 7f + (if (isThinking) 0.58f else 0f),
            -0.25f, 1f
        )
        val browAsym = if (isThinking) 0.48f + sin((phase * 0.7f).toDouble()).toFloat() * 0.18f else 0f
        // Blinking eyes for every Data Mesh mode.
        val blinkCycle = ((phase % 2.6f) + 2.6f) % 2.6f / 2.6f
        val blink = if (blinkCycle > 0.92f) {
            val b = ((blinkCycle - 0.92f) / 0.08f).coerceIn(0f, 1f)
            (1f - sin((b * PI).toDouble()).toFloat() * 0.92f).coerceAtLeast(0.06f)
        } else 1f
        val narrowEyes = AIAvatar.hudMode == MapleHudMode.STEALTH
        val eyeOpen = clamp(
            (emo.eyeScaleY + (if (isListening) 0.14f else 0f) - (if (isThinking) 0.08f else 0f)) * blink,
            0.12f, 1.35f
        ) * (if (narrowEyes) 0.60f else 1f)
        val gazeX = if (isThinking) 0.35f * sin((phase * 0.9f).toDouble()).toFloat() else 0f
        val gazeY = if (isThinking) 0.24f else 0f

        val yaw = when {
            isThinking -> 0.12f + sin((phase * 0.72f).toDouble()).toFloat() * 0.18f
            isListening -> sin((phase * 0.36f).toDouble()).toFloat() * 0.12f
            isSpeaking -> sin((phase * 1.15f).toDouble()).toFloat() * 0.14f
            else -> sin((phase * 0.42f).toDouble()).toFloat() * 0.18f
        }
        val pitch = -0.10f + when {
            isSpeaking -> sin((phase * 2.1f).toDouble()).toFloat() * (0.03f + jawOpen * 0.03f)
            isThinking -> 0.05f
            isListening -> 0.03f
            else -> sin((phase * 0.30f).toDouble()).toFloat() * 0.02f
        }
        val roll = emo.headRollRad + (if (isThinking) -0.07f else if (isListening) 0.045f else 0f)

        val headMat = buildRotMat(yaw, pitch, roll)
        val bodyMat = buildRotMat(yaw * 0.34f, -0.05f, roll * 0.25f)

        val scale = if (compactBubble) radius * 3.12f else radius * 2.28f
        val camZ = if (compactBubble) 4.15f else 4.45f
        val headOriginY = if (compactBubble) cy + radius * 0.16f else cy + radius * 0.08f
        val cam = CameraFrame(cx, headOriginY, scale, camZ, headMat)

        val breathY = sin((phase * 1.1f).toDouble()).toFloat() * 0.016f
        val breathZ = sin((phase * 1.1f).toDouble()).toFloat() * 0.012f
        val jawPivotY = 0.36f

        for (i in 0 until VERT_COUNT) {
            val v = verts[i]
            var x = v.x
            var y = v.y
            var z = v.z

            if (v.headMask > 0.001f) {
                if (v.browLW > 0.001f || v.browRW > 0.001f) {
                    val asymL = browAsym * 0.04f
                    val asymR = -browAsym * 0.035f
                    y -= v.browLW * (browUp * 0.07f - browFurrow * 0.048f - asymL)
                    y -= v.browRW * (browUp * 0.07f - browFurrow * 0.048f - asymR)
                    x += (v.browLW - v.browRW) * browFurrow * 0.03f
                    z += v.browInnerW * browFurrow * 0.022f
                }

                y -= v.cheekW * smile * 0.032f
                z += v.cheekW * smile * 0.02f

                if (!noMouth) {
                    val cW = v.cornerLW + v.cornerRW
                    if (cW > 0.001f) {
                        val sign = if (v.cornerRW > v.cornerLW) 1f else -1f
                        y -= cW * smile * 0.062f
                        x += sign * cW * (smile * 0.04f + lipWide * 0.04f - lipRound * 0.045f)
                        z -= cW * smile * 0.028f
                    }

                    if (v.upperLipW > 0.001f) {
                        y -= v.upperLipW * (jawOpen * 0.036f + lipWide * 0.01f)
                        z += v.upperLipW * (lipRound * 0.052f + jawOpen * 0.014f)
                    }
                    if (v.lowerLipW > 0.001f) {
                        y += v.lowerLipW * jawOpen * 0.044f
                        z += v.lowerLipW * lipRound * 0.055f
                    }
                    if (v.jawW > 0.001f && jawOpen > 0.001f) {
                        val ang = jawOpen * 0.24f * v.jawW
                        val dy = y - jawPivotY
                        val ca = cos(ang.toDouble()).toFloat()
                        val sa = sin(ang.toDouble()).toFloat()
                        y = jawPivotY + dy * ca + z * sa
                        z = -dy * sa + z * ca
                    }
                }
            }

            if (v.chestW > 0.001f) {
                y -= breathY * v.chestW
                z += breathZ * v.chestW
            }

            val hpY = 0.55f
            val hy = y - hpY
            val hrx = headMat[0] * x + headMat[1] * hy + headMat[2] * z
            val hry = headMat[3] * x + headMat[4] * hy + headMat[5] * z + hpY
            val hrz = headMat[6] * x + headMat[7] * hy + headMat[8] * z

            val brx = bodyMat[0] * x + bodyMat[1] * hy + bodyMat[2] * z
            val bry = bodyMat[3] * x + bodyMat[4] * hy + bodyMat[5] * z + hpY
            val brz = bodyMat[6] * x + bodyMat[7] * hy + bodyMat[8] * z

            val b = v.bodyBlend
            val fx = lerp(hrx, brx, b)
            val fy = lerp(hry, bry, b) - 0.34f
            val fz = lerp(hrz, brz, b)

            wx[i] = fx
            wy[i] = fy
            wz[i] = fz
            val dz = (camZ - fz).coerceAtLeast(0.6f)
            val p = scale / dz
            sx[i] = cx + fx * p
            sy[i] = headOriginY + fy * p
            sz[i] = dz
        }

        for (k in 0 until QUAD_COUNT) {
            val q = quads[k]
            val a = q.a; val b = q.b; val c = q.c; val d = q.d
            val ux = wx[c] - wx[a]; val uy = wy[c] - wy[a]; val uz = wz[c] - wz[a]
            val vx = wx[d] - wx[b]; val vy = wy[d] - wy[b]; val vz = wz[d] - wz[b]
            var nx = uy * vz - uz * vy
            var ny = uz * vx - ux * vz
            var nz = ux * vy - uy * vx
            val nLen = hypot(hypot(nx, ny), nz).coerceAtLeast(1e-5f)
            nx /= nLen; ny /= nLen; nz /= nLen

            val item = quadOrder[k]
            item.idx = k
            item.z = (sz[a] + sz[b] + sz[c] + sz[d]) * 0.25f
            item.nx = nx
            item.ny = ny
            item.nz = nz
        }

        quadOrder.sortByDescending { it.z }

        val waveYUp = if (isThinking) -1.25f + ((phase * 1.45f) % 2.65f) else -99f
        val speakWave = if (isSpeaking) (phase * 1.55f) % 1.65f else -99f
        val baseStroke = (radius * (if (compactBubble) 0.008f else 0.0045f)).coerceAtLeast(0.75f)

        for (k in 0 until QUAD_COUNT) {
            val item = quadOrder[k]
            val nz = item.nz
            if (nz < -0.16f) continue

            val q = quads[item.idx]
            val a = q.a; val b = q.b; val c = q.c; val d = q.d
            val qCyUp = -((wy[a] + wy[b] + wy[c] + wy[d]) * 0.25f)
            if (compactBubble && qCyUp < -1.08f) continue

            val qCx = (wx[a] + wx[b] + wx[c] + wx[d]) * 0.25f
            val qCz = (wz[a] + wz[b] + wz[c] + wz[d]) * 0.25f
            val facing = clamp(nz, 0f, 1f)

            tmpPath.reset()
            tmpPath.moveTo(sx[a], sy[a])
            tmpPath.lineTo(sx[b], sy[b])
            tmpPath.lineTo(sx[c], sy[c])
            tmpPath.lineTo(sx[d], sy[d])
            tmpPath.close()

            val spec = clamp(-item.ny * 0.25f + item.nz * 0.88f, 0f, 1f).pow(2.6f)
            val shellA = (smoothstep(-0.16f, 0.14f, nz) * 228f).toInt()
            fillPaint.color = Color.argb(
                shellA,
                lerp(3f, 14f + pal.deep[0] * 0.12f, spec).toInt(),
                lerp(7f, 22f + pal.deep[1] * 0.14f, spec).toInt(),
                lerp(18f, 48f + pal.deep[2] * 0.18f, spec).toInt()
            )
            canvas.drawPath(tmpPath, fillPaint)

            val eyeMask = 1f - smoothstep(0.32f, 0.72f, q.avgEyeCut)
            if (eyeMask < 0.08f) continue

            val fresnel = (1f - facing).pow(2.15f)
            val noseHi = gauss2D(qCx, qCyUp - 0.19f, 0.14f, 0.22f) * smoothstep(0.65f, 1.0f, qCz) * 0.42f
            val cheekHi = gauss2D(abs(qCx) - 0.42f, qCyUp - 0.30f, 0.22f, 0.18f) * 0.44f
            val browHi = gauss(qCyUp - 0.72f, 0.15f) * smoothstep(0.48f, 0.88f, qCz) * 0.42f
            val chinHi = gauss2D(qCx, qCyUp + 0.60f, 0.24f, 0.13f) * smoothstep(0.40f, 0.86f, qCz) * 0.48f
            val shHi = smoothstep(-0.98f, -1.58f, qCyUp) * (fresnel * 1.1f + smoothstep(0.05f, 0.55f, -item.ny) * 0.55f)

            var statePulse = 0f
            if (isThinking) statePulse += gauss(qCyUp - waveYUp, 0.18f) * 1.05f
            if (isSpeaking) {
                val distMouth = hypot(qCx, qCyUp + 0.22f)
                statePulse += gauss(distMouth - speakWave, 0.19f) * jawOpen * 0.88f
            }

            val bottomFade = if (compactBubble) 1f else smoothstep(-1.98f, -1.28f, qCyUp)
            val intensity = clamp(
                (0.25f + fresnel * 0.98f + noseHi + cheekHi + browHi + chinHi + shHi * 0.52f + statePulse * 0.92f) *
                    bottomFade * eyeMask,
                0.05f, 1f
            )
            val whiteMix = clamp(fresnel * 0.78f + noseHi * 0.52f + chinHi * 0.45f + statePulse * 0.65f, 0f, 1f)
            val alpha = (intensity * (115f + whiteMix * 130f)).toInt().coerceIn(18, 245)

            wirePaint.strokeWidth = baseStroke * lerp(0.85f, 1.85f, intensity)
            wirePaint.color = mixRgb(pal.line, pal.rim, whiteMix, alpha)
            canvas.drawPath(tmpPath, wirePaint)
        }

        val p0 = FloatArray(3)
        val p1 = FloatArray(3)
        for (side in floatArrayOf(-1f, 1f)) {
            val asym = if (side < 0f) -browAsym * 0.05f else browAsym * 0.048f
            val steps = 8
            for (i in 0 until steps) {
                val t0 = i.toFloat() / steps
                val t1 = (i + 1).toFloat() / steps
                val tm = (t0 + t1) * 0.5f
                val taper = sin((tm * PI).toDouble()).toFloat()

                val ax0 = lerp(0.125f, 0.49f, t0)
                val ax1 = lerp(0.125f, 0.49f, t1)
                val lx0 = side * (ax0 - browFurrow * 0.026f * (1f - t0))
                val lx1 = side * (ax1 - browFurrow * 0.026f * (1f - t1))
                val ly0 = 0.368f + sin((t0 * PI * 0.86).toDouble()).toFloat() * 0.044f +
                    browUp * 0.068f - (1f - t0) * browFurrow * 0.068f + asym * (0.55f + 0.45f * t0)
                val ly1 = 0.368f + sin((t1 * PI * 0.86).toDouble()).toFloat() * 0.044f +
                    browUp * 0.068f - (1f - t1) * browFurrow * 0.068f + asym * (0.55f + 0.45f * t1)
                val lz0 = 0.822f - ax0 * ax0 * 0.88f
                val lz1 = 0.822f - ax1 * ax1 * 0.88f
                projectHeadPoint(lx0, ly0, lz0, cam, p0)
                projectHeadPoint(lx1, ly1, lz1, cam, p1)
                wirePaint.strokeWidth = (scale * (0.0020f + 0.0024f * taper)).coerceAtLeast(1.1f)
                wirePaint.color = rgb(pal.rim, (48f + 185f * taper).toInt())
                canvas.drawLine(p0[0], p0[1], p1[0], p1[1], wirePaint)
            }
        }

        for (side in floatArrayOf(-1f, 1f)) {
            tmpPath.reset()
            for (i in 0..6) {
                val t = i / 6f
                val ang = lerp(0.15f, PI.toFloat() * 0.92f, t)
                val lx = side * (0.118f + cos(ang.toDouble()).toFloat() * 0.044f)
                val ly = -0.242f + sin(ang.toDouble()).toFloat() * 0.028f
                val lz = 0.928f + sin((t * PI).toDouble()).toFloat() * 0.022f
                projectHeadPoint(lx, ly, lz, cam, p0)
                if (i == 0) tmpPath.moveTo(p0[0], p0[1]) else tmpPath.lineTo(p0[0], p0[1])
            }
            wirePaint.strokeWidth = (scale * 0.0022f).coerceAtLeast(0.9f)
            wirePaint.color = rgb(pal.rim, 128)
            canvas.drawPath(tmpPath, wirePaint)
        }

        val closedFade = if (noMouth) 0f else clamp(1f - jawOpen * 2.8f, 0f, 1f)
        if (closedFade > 0.05f) {
            val smileLift = smile * 0.068f
            val wMod = 0.25f + smile * 0.03f
            val steps = 10
            for (i in 0 until steps) {
                val t0 = (i.toFloat() / steps) * 2f - 1f
                val t1 = ((i + 1).toFloat() / steps) * 2f - 1f
                val tm = ((i + 0.5f) / steps)
                val taper = sin((tm * PI).toDouble()).toFloat().pow(0.75f)
                val lx0 = t0 * wMod
                val lx1 = t1 * wMod
                projectHeadPoint(lx0, -0.552f + smileLift * t0 * t0, 0.878f - t0 * t0 * 0.14f, cam, p0)
                projectHeadPoint(lx1, -0.552f + smileLift * t1 * t1, 0.878f - t1 * t1 * 0.14f, cam, p1)
                wirePaint.strokeWidth = (scale * (0.0018f + 0.0022f * taper)).coerceAtLeast(1.0f)
                wirePaint.color = rgb(pal.rim, (220f * taper * closedFade).toInt())
                canvas.drawLine(p0[0], p0[1], p1[0], p1[1], wirePaint)
            }
        }
        if (!noMouth && jawOpen > 0.04f) {
            val wMod = 0.215f + lipWide * 0.055f - lipRound * 0.06f
            val hMod = 0.012f + jawOpen * 0.078f
            val centerY = -0.556f + smile * 0.024f - jawOpen * 0.016f
            val centerZ = 0.875f + lipRound * 0.042f
            val smileLift = smile * 0.036f
            val steps = 10

            tmpPath.reset()
            for (i in 0..steps) {
                val t = (i.toFloat() / steps) * 2f - 1f
                val arch = sqrt((1f - t * t).coerceAtLeast(0f))
                val cupid = 1f - 0.16f * gauss(t, 0.22f)
                val topY = centerY - hMod * arch * 0.72f * cupid - smileLift * t * t
                projectHeadPoint(t * wMod, topY, centerZ - t * t * 0.115f, cam, p0)
                if (i == 0) tmpPath.moveTo(p0[0], p0[1]) else tmpPath.lineTo(p0[0], p0[1])
            }
            for (i in steps downTo 0) {
                val t = (i.toFloat() / steps) * 2f - 1f
                val arch = sqrt((1f - t * t).coerceAtLeast(0f))
                val botY = centerY + hMod * arch * 1.05f - smileLift * t * t * 0.75f
                projectHeadPoint(t * wMod, botY, centerZ - t * t * 0.12f - jawOpen * 0.015f, cam, p0)
                tmpPath.lineTo(p0[0], p0[1])
            }
            tmpPath.close()
            fillPaint.color = Color.argb(235, 3, 7, 18)
            canvas.drawPath(tmpPath, fillPaint)
            wirePaint.strokeWidth = (scale * 0.0038f).coerceAtLeast(1.3f)
            wirePaint.color = rgb(pal.rim, (165 + jawOpen * 85f).toInt())
            canvas.drawPath(tmpPath, wirePaint)
        }

        val rxEye = 0.148f
        val ryEye = 0.054f * eyeOpen
        val eyeSteps = 10
        val upperX = FloatArray(eyeSteps + 1)
        val upperY = FloatArray(eyeSteps + 1)
        val lowerX = FloatArray(eyeSteps + 1)
        val lowerY = FloatArray(eyeSteps + 1)

        for (side in floatArrayOf(-1f, 1f)) {
            val ecx = side * 0.315f
            val ecy = 0.215f
            val ecz = 0.725f
            val slant = side * (if (narrowEyes) 0.040f else 0.018f)

            for (i in 0..eyeSteps) {
                val t = (i.toFloat() / eyeSteps) * 2f - 1f
                val xOff = t * rxEye * side
                val arch = sqrt((1f - t * t).coerceAtLeast(0f))
                val zCurve = ecz - t * t * 0.068f
                projectHeadPoint(ecx + xOff, ecy + ryEye * arch * 0.95f + slant * t, zCurve, cam, p0)
                upperX[i] = p0[0]; upperY[i] = p0[1]
                projectHeadPoint(ecx + xOff, ecy - ryEye * arch * 0.76f + slant * t, zCurve, cam, p1)
                lowerX[i] = p1[0]; lowerY[i] = p1[1]
            }

            projectHeadPoint(ecx + gazeX * 0.045f, ecy + gazeY * 0.022f, ecz + 0.012f, cam, p0)
            val gx = p0[0]; val gy = p0[1]
            val haloR = scale * 0.115f * maxOf(0.55f, eyeOpen * 0.95f)
            fillPaint.shader = RadialGradient(
                gx, gy, haloR,
                intArrayOf(
                    rgb(pal.eye, if (isSpeaking) 145 else 112),
                    rgb(pal.accent, 52),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(gx, gy, haloR, fillPaint)
            fillPaint.shader = null

            clipPath.reset()
            clipPath.moveTo(upperX[0], upperY[0])
            for (i in 1..eyeSteps) clipPath.lineTo(upperX[i], upperY[i])
            for (i in eyeSteps downTo 0) clipPath.lineTo(lowerX[i], lowerY[i])
            clipPath.close()

            fillPaint.shader = RadialGradient(
                gx, gy, (scale * 0.038f).coerceAtLeast(4f),
                intArrayOf(Color.argb(245, 255, 255, 255), rgb(pal.eye, 212), rgb(pal.accent, 118)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(clipPath, fillPaint)
            fillPaint.shader = null

            if (eyeOpen > 0.22f) {
                canvas.save()
                canvas.clipPath(clipPath)
                wirePaint.strokeWidth = (scale * 0.0020f).coerceAtLeast(0.75f)
                wirePaint.color = rgb(pal.deep, 165)
                for (i in 2 until eyeSteps - 1 step 2) {
                    canvas.drawLine(upperX[i], upperY[i], lowerX[i], lowerY[i], wirePaint)
                }
                val irisR = (scale * 0.0145f).coerceAtLeast(2.2f)
                ringPaint.strokeWidth = (scale * 0.0026f).coerceAtLeast(0.9f)
                ringPaint.color = rgb(pal.accent, 210)
                canvas.drawCircle(gx, gy, irisR, ringPaint)
                fillPaint.color = Color.argb(245, 255, 255, 255)
                canvas.drawCircle(gx, gy, irisR * 0.44f, fillPaint)
                canvas.restore()
            }

            tmpPath.reset()
            tmpPath.moveTo(upperX[0], upperY[0])
            for (i in 1..eyeSteps) tmpPath.lineTo(upperX[i], upperY[i])
            wirePaint.strokeWidth = (scale * 0.0042f).coerceAtLeast(1.25f)
            wirePaint.color = Color.argb(245, 255, 255, 255)
            canvas.drawPath(tmpPath, wirePaint)
        }

        when (AIAvatar.hudMode) {
            MapleHudMode.STEALTH -> drawNinjaUniformV2(canvas, cam, scale, pal, phase, compactBubble)
            MapleHudMode.SILENT -> drawSilentCollarHalo(canvas, cam, scale, phase, compactBubble)
            MapleHudMode.AUTOPILOT -> drawPilotUniformV2(
                canvas = canvas,
                cam = cam,
                scale = scale,
                pal = pal,
                phase = phase,
                compactBubble = compactBubble,
                talk = if (isSpeaking) 0.45f + vis.open.coerceIn(0f, 1f) * 0.55f else 0f
            )
            else -> Unit
        }
    }

    // Ninja uniform for stealth mode: headband with knot tails and a face mask.
    private fun drawNinjaUniform(
        canvas: Canvas,
        cam: CameraFrame,
        scale: Float,
        pal: Palette
    ) {
        val p = FloatArray(3)
        val steps = 14
        fun headZ(x: Float): Float = 0.80f - x * x * 0.62f

        // Forehead headband.
        val bandTop = 0.74f
        val bandBot = 0.52f
        val topPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.70f
            projectHeadPoint(x, bandTop, headZ(x), cam, p)
            floatArrayOf(p[0], p[1])
        }
        val botPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.70f
            projectHeadPoint(x, bandBot, headZ(x), cam, p)
            floatArrayOf(p[0], p[1])
        }
        tmpPath.reset()
        tmpPath.moveTo(topPts[0][0], topPts[0][1])
        for (i in 1..steps) tmpPath.lineTo(topPts[i][0], topPts[i][1])
        for (i in steps downTo 0) tmpPath.lineTo(botPts[i][0], botPts[i][1])
        tmpPath.close()
        fillPaint.color = Color.argb(205, 6, 10, 24)
        canvas.drawPath(tmpPath, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0052f).coerceAtLeast(1.4f)
        wirePaint.color = rgb(pal.rim, 235)
        canvas.drawPath(tmpPath, wirePaint)

        // Accent stripe on the band.
        tmpPath.reset()
        for (i in 0..steps) {
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.66f
            projectHeadPoint(x, (bandTop + bandBot) * 0.5f, headZ(x) + 0.01f, cam, p)
            if (i == 0) tmpPath.moveTo(p[0], p[1]) else tmpPath.lineTo(p[0], p[1])
        }
        wirePaint.strokeWidth = (scale * 0.0026f).coerceAtLeast(1.0f)
        wirePaint.color = rgb(pal.accent, 230)
        canvas.drawPath(tmpPath, wirePaint)

        // Knot tails.
        val knot = FloatArray(3)
        projectHeadPoint(0.74f, 0.58f, headZ(0.70f), cam, knot)
        for (k in 0 until 2) {
            val drop = (0.11f + k * 0.05f) * scale
            tmpPath.reset()
            tmpPath.moveTo(knot[0], knot[1])
            tmpPath.quadTo(
                knot[0] + drop * 0.9f, knot[1] + drop * 0.2f,
                knot[0] + drop * 1.3f, knot[1] + drop * (0.9f + k * 0.35f)
            )
            wirePaint.strokeWidth = (scale * 0.0042f).coerceAtLeast(1.2f)
            wirePaint.color = rgb(pal.accent, 220)
            canvas.drawPath(tmpPath, wirePaint)
        }

        // Face mask over the nose and mouth.
        val maskTop = 0.03f
        val maskBot = -0.98f
        val maskTopPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.72f
            projectHeadPoint(x, maskTop, headZ(x) + 0.01f, cam, p)
            floatArrayOf(p[0], p[1])
        }
        val maskBotPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.50f
            projectHeadPoint(x, maskBot, headZ(x) + 0.01f, cam, p)
            floatArrayOf(p[0], p[1])
        }
        tmpPath.reset()
        tmpPath.moveTo(maskTopPts[0][0], maskTopPts[0][1])
        for (i in 1..steps) tmpPath.lineTo(maskTopPts[i][0], maskTopPts[i][1])
        for (i in steps downTo 0) tmpPath.lineTo(maskBotPts[i][0], maskBotPts[i][1])
        tmpPath.close()
        fillPaint.color = Color.argb(215, 4, 8, 20)
        canvas.drawPath(tmpPath, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0050f).coerceAtLeast(1.4f)
        wirePaint.color = rgb(pal.rim, 230)
        canvas.drawPath(tmpPath, wirePaint)

        // Mesh lines across the mask.
        for (row in 1..3) {
            val f = row / 4f
            val yUp = lerp(maskTop, maskBot, f)
            val w = lerp(0.70f, 0.50f, f)
            tmpPath.reset()
            for (i in 0..12) {
                val t = i.toFloat() / 12f * 2f - 1f
                val x = t * w
                projectHeadPoint(x, yUp, headZ(x) + 0.012f, cam, p)
                if (i == 0) tmpPath.moveTo(p[0], p[1]) else tmpPath.lineTo(p[0], p[1])
            }
            wirePaint.strokeWidth = (scale * 0.0022f).coerceAtLeast(0.9f)
            wirePaint.color = rgb(pal.accent, 170)
            canvas.drawPath(tmpPath, wirePaint)
        }
    }

    // Pilot uniform for autopilot mode: pilot cap with brim, seams, and a wing badge.
    private fun drawPilotUniform(
        canvas: Canvas,
        cam: CameraFrame,
        scale: Float,
        pal: Palette
    ) {
        val p = FloatArray(3)
        val steps = 14
        fun headZ(x: Float): Float = 0.80f - x * x * 0.60f

        // Cap crown.
        val crown = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.74f
            val yUp = 1.34f - 0.62f * t * t
            projectHeadPoint(x, yUp, headZ(x) * 0.86f, cam, p)
            floatArrayOf(p[0], p[1])
        }
        val base = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.74f
            projectHeadPoint(x, 0.70f, headZ(x), cam, p)
            floatArrayOf(p[0], p[1])
        }
        tmpPath.reset()
        tmpPath.moveTo(crown[0][0], crown[0][1])
        for (i in 1..steps) tmpPath.lineTo(crown[i][0], crown[i][1])
        for (i in steps downTo 0) tmpPath.lineTo(base[i][0], base[i][1])
        tmpPath.close()
        fillPaint.color = Color.argb(210, 8, 14, 30)
        canvas.drawPath(tmpPath, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0052f).coerceAtLeast(1.4f)
        wirePaint.color = rgb(pal.rim, 235)
        canvas.drawPath(tmpPath, wirePaint)

        // Cap seam lines.
        for (k in -1..1) {
            if (k == 0) continue
            tmpPath.reset()
            for (i in 0..8) {
                val f = i.toFloat() / 8f
                val yUp = lerp(0.72f, 1.16f, f)
                val x = k * 0.34f * (1f - f * 0.55f)
                projectHeadPoint(x, yUp, headZ(x) * 0.88f + 0.02f, cam, p)
                if (i == 0) tmpPath.moveTo(p[0], p[1]) else tmpPath.lineTo(p[0], p[1])
            }
            wirePaint.strokeWidth = (scale * 0.0022f).coerceAtLeast(0.9f)
            wirePaint.color = rgb(pal.accent, 160)
            canvas.drawPath(tmpPath, wirePaint)
        }

        // Brim.
        val brimTop = 0.74f
        val brimBot = 0.52f
        val brimTopPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.74f
            projectHeadPoint(x, brimTop, headZ(x) + 0.08f, cam, p)
            floatArrayOf(p[0], p[1])
        }
        val brimBotPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.76f
            projectHeadPoint(x, brimBot, headZ(x) + 0.22f, cam, p)
            floatArrayOf(p[0], p[1])
        }
        tmpPath.reset()
        tmpPath.moveTo(brimTopPts[0][0], brimTopPts[0][1])
        for (i in 1..steps) tmpPath.lineTo(brimTopPts[i][0], brimTopPts[i][1])
        for (i in steps downTo 0) tmpPath.lineTo(brimBotPts[i][0], brimBotPts[i][1])
        tmpPath.close()
        fillPaint.color = Color.argb(190, 10, 18, 36)
        canvas.drawPath(tmpPath, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0042f).coerceAtLeast(1.2f)
        wirePaint.color = rgb(pal.accent, 225)
        canvas.drawPath(tmpPath, wirePaint)

        // Wing badge at the front of the cap.
        val badge = FloatArray(3)
        projectHeadPoint(0f, 0.86f, 0.90f, cam, badge)
        val bR = (scale * 0.016f).coerceAtLeast(2.2f)
        fillPaint.color = rgb(pal.accent, 235)
        canvas.drawCircle(badge[0], badge[1], bR, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0028f).coerceAtLeast(1.0f)
        wirePaint.color = rgb(pal.rim, 230)
        for (side in floatArrayOf(-1f, 1f)) {
            tmpPath.reset()
            tmpPath.moveTo(badge[0] + side * bR, badge[1])
            tmpPath.lineTo(badge[0] + side * bR * 3.4f, badge[1] - bR * 1.4f)
            tmpPath.lineTo(badge[0] + side * bR * 2.6f, badge[1] + bR * 0.2f)
            tmpPath.lineTo(badge[0] + side * bR * 3.8f, badge[1] - bR * 0.3f)
            canvas.drawPath(tmpPath, wirePaint)
        }
    }

    // SILENT mode: subtle pulsing mute halo on the collar.
    private fun drawSilentCollarHalo(
        canvas: Canvas,
        cam: CameraFrame,
        scale: Float,
        phase: Float,
        compactBubble: Boolean
    ) {
        // Small muted-mic icon at the collar: ring + diagonal slash, subtle pulse.
        val p = FloatArray(3)
        projectHeadPoint(0f, -1.34f, 0.16f, cam, p)
        val pulse = 0.5f + 0.5f * sin((phase * 1.6f).toDouble()).toFloat()
        val cx = p[0]
        val cy = p[1]
        val r = scale * (if (compactBubble) 0.055f else 0.080f)
        val alpha = (140 + pulse * 95).toInt().coerceIn(0, 255)
        ringPaint.pathEffect = null
        ringPaint.strokeWidth = (scale * 0.0048f).coerceAtLeast(1.2f)
        ringPaint.color = Color.argb(alpha, 214, 232, 250)
        canvas.drawCircle(cx, cy, r, ringPaint)
        val s = r * 0.72f
        canvas.drawLine(cx - s, cy - s, cx + s, cy + s, ringPaint)
        // Soft outer halo pulse.
        ringPaint.strokeWidth = (scale * 0.0036f).coerceAtLeast(1.0f)
        ringPaint.color = Color.argb((40 + pulse * 60).toInt().coerceIn(0, 255), 158, 198, 232)
        canvas.drawCircle(cx, cy, r * (1.35f + pulse * 0.12f), ringPaint)
    }

    // STEALTH mode: obsidian-emerald Shinobi Data Mesh.
    private fun drawNinjaUniformV2(
        canvas: Canvas,
        cam: CameraFrame,
        scale: Float,
        pal: Palette,
        phase: Float,
        compactBubble: Boolean
    ) {
        val p = FloatArray(3)
        val steps = 14
        fun headZ(x: Float): Float = 0.80f - x * x * 0.62f
        val obsidian = Color.argb(228, 4, 10, 12)
        val teal = rgb(pal.accent, 235)
        val tealSoft = rgb(pal.accent, 170)
        val rim = rgb(pal.rim, 235)

        // Shinobi hood cowl: teal outline framing the head, with the mesh visible inside.
        val hoodPts = arrayOf(
            floatArrayOf(-0.90f, 0.06f),
            floatArrayOf(-0.80f, 0.62f),
            floatArrayOf(-0.54f, 1.02f),
            floatArrayOf(-0.24f, 1.22f),
            floatArrayOf(0.00f, 1.28f),
            floatArrayOf(0.24f, 1.22f),
            floatArrayOf(0.54f, 1.02f),
            floatArrayOf(0.80f, 0.62f),
            floatArrayOf(0.90f, 0.06f),
            floatArrayOf(0.84f, -0.58f),
            floatArrayOf(0.62f, -0.94f)
        )
        tmpPath.reset()
        for (i in hoodPts.indices) {
            val x = hoodPts[i][0]
            projectHeadPoint(x, hoodPts[i][1], headZ(x) * 0.92f - 0.05f, cam, p)
            if (i == 0) tmpPath.moveTo(p[0], p[1]) else tmpPath.lineTo(p[0], p[1])
        }
        // Draw only the outer cowl arc (from right jaw over the crown to the left jaw).
        wirePaint.strokeWidth = (scale * 0.008f).coerceAtLeast(1.6f)
        wirePaint.color = rgb(pal.accent, 230)
        canvas.drawPath(tmpPath, wirePaint)
        wirePaint.strokeWidth = (scale * 0.0030f).coerceAtLeast(0.9f)
        wirePaint.color = rim
        canvas.drawPath(tmpPath, wirePaint)
        // Thin inner cowl fold line on both sides.
        for (side in floatArrayOf(-1f, 1f)) {
            tmpPath.reset()
            projectHeadPoint(side * 0.70f, 0.86f, headZ(0.70f) * 0.92f - 0.03f, cam, p); tmpPath.moveTo(p[0], p[1])
            projectHeadPoint(side * 0.86f, 0.34f, headZ(0.86f) * 0.92f - 0.05f, cam, p); tmpPath.lineTo(p[0], p[1])
            projectHeadPoint(side * 0.76f, -0.36f, headZ(0.76f) * 0.92f - 0.04f, cam, p); tmpPath.lineTo(p[0], p[1])
            wirePaint.strokeWidth = (scale * 0.0024f).coerceAtLeast(0.9f)
            wirePaint.color = tealSoft
            canvas.drawPath(tmpPath, wirePaint)
        }

        // Forehead hitai-ate headband.
        val bandTop = 0.68f
        val bandBot = 0.50f
        val topPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.70f
            projectHeadPoint(x, bandTop, headZ(x), cam, p)
            floatArrayOf(p[0], p[1])
        }
        val botPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.70f
            projectHeadPoint(x, bandBot, headZ(x), cam, p)
            floatArrayOf(p[0], p[1])
        }
        tmpPath.reset()
        tmpPath.moveTo(topPts[0][0], topPts[0][1])
        for (i in 1..steps) tmpPath.lineTo(topPts[i][0], topPts[i][1])
        for (i in steps downTo 0) tmpPath.lineTo(botPts[i][0], botPts[i][1])
        tmpPath.close()
        fillPaint.color = Color.argb(230, 8, 16, 18)
        canvas.drawPath(tmpPath, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0052f).coerceAtLeast(1.4f)
        wirePaint.color = rim
        canvas.drawPath(tmpPath, wirePaint)

        // Accent stripe on the band.
        tmpPath.reset()
        for (i in 0..steps) {
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.66f
            projectHeadPoint(x, (bandTop + bandBot) * 0.5f, headZ(x) + 0.01f, cam, p)
            if (i == 0) tmpPath.moveTo(p[0], p[1]) else tmpPath.lineTo(p[0], p[1])
        }
        wirePaint.strokeWidth = (scale * 0.0026f).coerceAtLeast(1.0f)
        wirePaint.color = teal
        canvas.drawPath(tmpPath, wirePaint)

        // Metal plate with diamond at the center of the headband.
        val plateL = FloatArray(3)
        val plateR = FloatArray(3)
        projectHeadPoint(-0.22f, bandTop - 0.01f, headZ(0.22f) + 0.02f, cam, plateL)
        projectHeadPoint(0.22f, bandBot + 0.01f, headZ(0.22f) + 0.02f, cam, plateR)
        tmpRect.set(
            minOf(plateL[0], plateR[0]),
            minOf(plateL[1], plateR[1]),
            maxOf(plateL[0], plateR[0]),
            maxOf(plateL[1], plateR[1])
        )
        fillPaint.color = Color.argb(235, 196, 226, 214)
        canvas.drawRoundRect(tmpRect, scale * 0.004f, scale * 0.004f, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0034f).coerceAtLeast(1.1f)
        wirePaint.color = Color.argb(240, 12, 32, 30)
        canvas.drawRoundRect(tmpRect, scale * 0.004f, scale * 0.004f, wirePaint)
        val plateCy = (bandTop + bandBot) * 0.5f
        val dS = 0.065f
        tmpPath.reset()
        projectHeadPoint(0f, plateCy + dS, headZ(0f) + 0.03f, cam, p); tmpPath.moveTo(p[0], p[1])
        projectHeadPoint(dS, plateCy, headZ(dS) + 0.03f, cam, p); tmpPath.lineTo(p[0], p[1])
        projectHeadPoint(0f, plateCy - dS, headZ(0f) + 0.03f, cam, p); tmpPath.lineTo(p[0], p[1])
        projectHeadPoint(-dS, plateCy, headZ(dS) + 0.03f, cam, p); tmpPath.lineTo(p[0], p[1])
        tmpPath.close()
        fillPaint.color = Color.argb(240, 10, 36, 34)
        canvas.drawPath(tmpPath, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0032f).coerceAtLeast(1.0f)
        wirePaint.color = teal
        canvas.drawPath(tmpPath, wirePaint)

        // Animated waving ribbons on the right side (long tails on the full HUD).
        val knot = FloatArray(3)
        projectHeadPoint(0.70f, 0.56f, headZ(0.68f) + 0.02f, cam, knot)
        val ribbonLen = scale * (if (compactBubble) 0.16f else 0.42f)
        for (k in 0 until 2) {
            val phaseOff = k * 1.7f
            val wave = sin((phase * 2.4f + phaseOff).toDouble()).toFloat()
            val wave2 = sin((phase * 2.4f + phaseOff + 1.3f).toDouble()).toFloat()
            val p1x = knot[0] + ribbonLen * 0.45f
            val p1y = knot[1] + ribbonLen * (0.10f + k * 0.18f) + wave * ribbonLen * 0.10f
            val p2x = knot[0] + ribbonLen * (0.85f + k * 0.10f)
            val p2y = knot[1] + ribbonLen * (0.50f + k * 0.26f) + wave2 * ribbonLen * 0.14f
            val p3x = knot[0] + ribbonLen * (1.15f + k * 0.16f)
            val p3y = knot[1] + ribbonLen * (0.88f + k * 0.42f) + wave * ribbonLen * 0.16f
            tmpPath.reset()
            tmpPath.moveTo(knot[0], knot[1])
            tmpPath.cubicTo(p1x, p1y, p2x, p2y, p3x, p3y)
            wirePaint.strokeWidth = (scale * 0.0085f).coerceAtLeast(1.5f)
            wirePaint.color = rgb(pal.accent, 235)
            canvas.drawPath(tmpPath, wirePaint)
            wirePaint.strokeWidth = (scale * 0.0028f).coerceAtLeast(0.9f)
            wirePaint.color = rim
            canvas.drawPath(tmpPath, wirePaint)
        }

        // Skin-tight menpo face mask over nose and mouth.
        val maskTop = 0.04f
        val maskBot = -0.98f
        val maskTopPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.72f
            projectHeadPoint(x, maskTop, headZ(x) + 0.01f, cam, p)
            floatArrayOf(p[0], p[1])
        }
        val maskBotPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.50f
            projectHeadPoint(x, maskBot, headZ(x) + 0.01f, cam, p)
            floatArrayOf(p[0], p[1])
        }
        tmpPath.reset()
        tmpPath.moveTo(maskTopPts[0][0], maskTopPts[0][1])
        for (i in 1..steps) tmpPath.lineTo(maskTopPts[i][0], maskTopPts[i][1])
        for (i in steps downTo 0) tmpPath.lineTo(maskBotPts[i][0], maskBotPts[i][1])
        tmpPath.close()
        fillPaint.color = Color.argb(225, 4, 10, 12)
        canvas.drawPath(tmpPath, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0050f).coerceAtLeast(1.4f)
        wirePaint.color = rim
        canvas.drawPath(tmpPath, wirePaint)

        // Chevron seam pleats across the mask.
        for (pleat in 0 until 2) {
            val rowY = lerp(maskTop - 0.22f, maskBot + 0.24f, pleat.toFloat())
            val rowW = if (pleat == 0) 0.60f else 0.44f
            tmpPath.reset()
            projectHeadPoint(-rowW, rowY + 0.06f, headZ(rowW) + 0.014f, cam, p); tmpPath.moveTo(p[0], p[1])
            projectHeadPoint(0f, rowY - 0.08f, headZ(0f) + 0.016f, cam, p); tmpPath.lineTo(p[0], p[1])
            projectHeadPoint(rowW, rowY + 0.06f, headZ(rowW) + 0.014f, cam, p); tmpPath.lineTo(p[0], p[1])
            wirePaint.strokeWidth = (scale * 0.0022f).coerceAtLeast(0.9f)
            wirePaint.color = rgb(pal.accent, 190)
            canvas.drawPath(tmpPath, wirePaint)
        }
    }

    // AUTOPILOT mode: avionics cyan + HUD gold pilot uniform.
    private fun drawPilotUniformV2(
        canvas: Canvas,
        cam: CameraFrame,
        scale: Float,
        pal: Palette,
        phase: Float,
        compactBubble: Boolean,
        talk: Float
    ) {
        val p = FloatArray(3)
        val steps = 14
        fun headZ(x: Float): Float = 0.80f - x * x * 0.60f
        val cyan = rgb(pal.accent, 235)
        val gold = Color.rgb(255, 214, 122)
        val shellDark = Color.argb(216, 8, 22, 36)

        // Aero-pilot helmet dome.
        val domePts = arrayOf(
            floatArrayOf(-0.84f, 0.34f),
            floatArrayOf(-0.74f, 0.82f),
            floatArrayOf(-0.42f, 1.20f),
            floatArrayOf(0f, 1.34f),
            floatArrayOf(0.42f, 1.20f),
            floatArrayOf(0.74f, 0.82f),
            floatArrayOf(0.84f, 0.34f)
        )
        tmpPath.reset()
        for (i in domePts.indices) {
            val x = domePts[i][0]
            val yUp = domePts[i][1]
            projectHeadPoint(x, yUp, headZ(x) * 0.90f - 0.02f, cam, p)
            if (i == 0) tmpPath.moveTo(p[0], p[1]) else tmpPath.lineTo(p[0], p[1])
        }
        tmpPath.close()
        fillPaint.color = Color.argb(24, 8, 22, 36)
        canvas.drawPath(tmpPath, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0060f).coerceAtLeast(1.5f)
        wirePaint.color = cyan
        canvas.drawPath(tmpPath, wirePaint)

        // Gold crest arc across the crown of the dome.
        tmpPath.reset()
        for (i in 0..12) {
            val t = i.toFloat() / 12f * 2f - 1f
            val x = t * 0.58f
            val yUp = 1.32f - 0.46f * t * t
            projectHeadPoint(x, yUp, headZ(x) * 0.90f - 0.03f, cam, p)
            if (i == 0) tmpPath.moveTo(p[0], p[1]) else tmpPath.lineTo(p[0], p[1])
        }
        wirePaint.strokeWidth = (scale * 0.009f).coerceAtLeast(1.8f)
        wirePaint.color = gold
        canvas.drawPath(tmpPath, wirePaint)
        wirePaint.strokeWidth = (scale * 0.0030f).coerceAtLeast(0.9f)
        wirePaint.color = Color.argb(245, 255, 244, 205)
        canvas.drawPath(tmpPath, wirePaint)

        // Headset ear cups.
        for (side in floatArrayOf(-1f, 1f)) {
            val ear = FloatArray(3)
            projectHeadPoint(side * 0.80f, 0.02f, 0.02f, cam, ear)
            val r = scale * 0.105f
            tmpRect.set(ear[0] - r, ear[1] - r * 1.25f, ear[0] + r, ear[1] + r * 1.25f)
            fillPaint.color = Color.argb(228, 8, 22, 36)
            canvas.drawRoundRect(tmpRect, r * 0.62f, r * 0.62f, fillPaint)
            wirePaint.strokeWidth = (scale * 0.007f).coerceAtLeast(1.4f)
            wirePaint.color = gold
            canvas.drawRoundRect(tmpRect, r * 0.62f, r * 0.62f, wirePaint)
            fillPaint.color = Color.argb(190, 255, 214, 122)
            canvas.drawCircle(ear[0], ear[1], r * 0.16f, fillPaint)
        }

        // Translucent swept HUD visor with animated scanline.
        val visorTop = 0.46f
        val visorBot = 0.20f
        val visorTopPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.70f
            projectHeadPoint(x, visorTop - abs(t) * 0.05f, headZ(x) + 0.055f, cam, p)
            floatArrayOf(p[0], p[1])
        }
        val visorBotPts = Array(steps + 1) { i ->
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.62f
            projectHeadPoint(x, visorBot + abs(t) * 0.04f, headZ(x) + 0.06f, cam, p)
            floatArrayOf(p[0], p[1])
        }
        clipPath.reset()
        clipPath.moveTo(visorTopPts[0][0], visorTopPts[0][1])
        for (i in 1..steps) clipPath.lineTo(visorTopPts[i][0], visorTopPts[i][1])
        for (i in steps downTo 0) clipPath.lineTo(visorBotPts[i][0], visorBotPts[i][1])
        clipPath.close()
        fillPaint.color = Color.argb(218, 188, 240, 255)
        canvas.drawPath(clipPath, fillPaint)
        canvas.save()
        canvas.clipPath(clipPath)
        val scanT = ((phase * 0.65f) % 1f + 1f) % 1f
        val scanY = lerp(visorTop, visorBot, scanT)
        tmpPath.reset()
        for (i in 0..steps) {
            val t = i.toFloat() / steps * 2f - 1f
            val x = t * 0.70f
            projectHeadPoint(x, scanY, headZ(x) + 0.062f, cam, p)
            if (i == 0) tmpPath.moveTo(p[0], p[1]) else tmpPath.lineTo(p[0], p[1])
        }
        wirePaint.strokeWidth = (scale * 0.024f).coerceAtLeast(3.0f)
        wirePaint.color = Color.argb(80, 255, 255, 255)
        canvas.drawPath(tmpPath, wirePaint)
        wirePaint.strokeWidth = (scale * 0.007f).coerceAtLeast(1.3f)
        wirePaint.color = Color.argb(235, 255, 255, 255)
        canvas.drawPath(tmpPath, wirePaint)
        canvas.restore()
        wirePaint.strokeWidth = (scale * 0.0046f).coerceAtLeast(1.2f)
        wirePaint.color = Color.argb(245, 200, 244, 255)
        canvas.drawPath(clipPath, wirePaint)
        // Gold end caps on the visor.
        wirePaint.strokeWidth = (scale * 0.0055f).coerceAtLeast(1.3f)
        wirePaint.color = gold
        for (side in floatArrayOf(-1f, 1f)) {
            projectHeadPoint(side * 0.68f, visorTop - 0.02f, headZ(0.68f) + 0.055f, cam, p)
            val x1 = p[0]; val y1 = p[1]
            projectHeadPoint(side * 0.62f, visorBot + 0.02f, headZ(0.62f) + 0.06f, cam, p)
            canvas.drawLine(x1, y1, p[0], p[1], wirePaint)
        }

        // Boom mic (brightens when talking).
        val earR = FloatArray(3)
        val micTip = FloatArray(3)
        val micCtrl = FloatArray(3)
        projectHeadPoint(0.80f, -0.04f, 0.06f, cam, earR)
        projectHeadPoint(0.54f, -0.46f, 0.48f, cam, micCtrl)
        projectHeadPoint(0.16f, -0.46f, 0.84f, cam, micTip)
        tmpPath.reset()
        tmpPath.moveTo(earR[0], earR[1])
        tmpPath.quadTo(micCtrl[0], micCtrl[1], micTip[0], micTip[1])
        wirePaint.strokeWidth = (scale * 0.009f).coerceAtLeast(1.5f)
        wirePaint.color = Color.argb(225, 74, 52, 12)
        canvas.drawPath(tmpPath, wirePaint)
        wirePaint.strokeWidth = (scale * 0.0044f).coerceAtLeast(1.1f)
        wirePaint.color = gold
        canvas.drawPath(tmpPath, wirePaint)
        val talkClamped = talk.coerceIn(0f, 1f)
        val glowR = scale * (0.052f + talkClamped * 0.014f)
        fillPaint.shader = RadialGradient(
            micTip[0], micTip[1], glowR,
            intArrayOf(
                Color.argb((150 + talkClamped * 100f).toInt().coerceIn(0, 255), 255, 232, 160),
                Color.argb(0, 255, 214, 122)
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(micTip[0], micTip[1], glowR, fillPaint)
        fillPaint.shader = null
        val micG = (236f + talkClamped * 12f).toInt().coerceIn(0, 255)
        val micB = (170f + talkClamped * 60f).toInt().coerceIn(0, 255)
        fillPaint.color = Color.argb(255, 255, micG, micB)
        canvas.drawCircle(micTip[0], micTip[1], scale * (0.011f + talkClamped * 0.013f), fillPaint)

        // Torso uniform details show on the full HUD.
        if (compactBubble) return

        // Flight-jacket V-collar.
        val vLeft = FloatArray(3)
        val vBottom = FloatArray(3)
        val vRight = FloatArray(3)
        projectHeadPoint(-0.66f, -1.14f, 0.26f, cam, vLeft)
        projectHeadPoint(0f, -1.68f, 0.44f, cam, vBottom)
        projectHeadPoint(0.66f, -1.14f, 0.26f, cam, vRight)
        tmpPath.reset()
        tmpPath.moveTo(vLeft[0], vLeft[1])
        tmpPath.lineTo(vBottom[0], vBottom[1])
        tmpPath.lineTo(vRight[0], vRight[1])
        wirePaint.strokeWidth = (scale * 0.012f).coerceAtLeast(2.0f)
        wirePaint.color = Color.argb(225, 62, 44, 10)
        canvas.drawPath(tmpPath, wirePaint)
        wirePaint.strokeWidth = (scale * 0.0048f).coerceAtLeast(1.2f)
        wirePaint.color = gold
        canvas.drawPath(tmpPath, wirePaint)
        tmpPath.reset()
        projectHeadPoint(-0.44f, -1.16f, 0.30f, cam, p); tmpPath.moveTo(p[0], p[1])
        projectHeadPoint(0f, -1.52f, 0.46f, cam, p); tmpPath.lineTo(p[0], p[1])
        projectHeadPoint(0.44f, -1.16f, 0.30f, cam, p); tmpPath.lineTo(p[0], p[1])
        wirePaint.strokeWidth = (scale * 0.0032f).coerceAtLeast(1.0f)
        wirePaint.color = gold
        canvas.drawPath(tmpPath, wirePaint)

        // Zipper seam down the torso center.
        tmpPath.reset()
        projectHeadPoint(0f, -1.68f, 0.44f, cam, p); tmpPath.moveTo(p[0], p[1])
        projectHeadPoint(0f, -2.24f, 0.26f, cam, p); tmpPath.lineTo(p[0], p[1])
        wirePaint.strokeWidth = (scale * 0.0034f).coerceAtLeast(1.0f)
        wirePaint.color = Color.argb(215, 150, 232, 255)
        canvas.drawPath(tmpPath, wirePaint)
        for (i in 1..5) {
            val f = i / 6f
            projectHeadPoint(0f, lerp(-1.68f, -2.24f, f), lerp(0.44f, 0.26f, f), cam, p)
            canvas.drawLine(p[0] - scale * 0.014f, p[1], p[0] + scale * 0.014f, p[1], wirePaint)
        }

        // Shoulder epaulets: 3 gold rank bars on each shoulder slope.
        val q = FloatArray(3)
        wirePaint.strokeWidth = (scale * 0.0050f).coerceAtLeast(1.2f)
        wirePaint.color = gold
        for (side in floatArrayOf(-1f, 1f)) {
            for (bar in 0 until 3) {
                val baseX = side * (1.02f + bar * 0.20f)
                val yTop = -1.44f - bar * 0.10f
                projectHeadPoint(baseX, yTop, 0.10f, cam, p)
                val x1 = p[0]
                val y1 = p[1]
                projectHeadPoint(baseX + side * 0.24f, yTop - 0.11f, 0.10f, cam, q)
                canvas.drawLine(x1, y1, q[0], q[1], wirePaint)
            }
        }

        // Chest pilot-wings badge.
        val badge = FloatArray(3)
        projectHeadPoint(-0.48f, -1.80f, 0.46f, cam, badge)
        val bR = (scale * 0.018f).coerceAtLeast(2.0f)
        fillPaint.color = gold
        canvas.drawCircle(badge[0], badge[1], bR, fillPaint)
        wirePaint.strokeWidth = (scale * 0.0036f).coerceAtLeast(1.0f)
        wirePaint.color = gold
        for (side in floatArrayOf(-1f, 1f)) {
            tmpPath.reset()
            tmpPath.moveTo(badge[0] + side * bR, badge[1])
            tmpPath.lineTo(badge[0] + side * bR * 3.4f, badge[1] - bR * 1.3f)
            tmpPath.lineTo(badge[0] + side * bR * 2.6f, badge[1] + bR * 0.15f)
            tmpPath.lineTo(badge[0] + side * bR * 3.8f, badge[1] - bR * 0.25f)
            canvas.drawPath(tmpPath, wirePaint)
        }
    }
}
