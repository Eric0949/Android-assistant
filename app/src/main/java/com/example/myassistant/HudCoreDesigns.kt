package com.example.myassistant

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Mode-synced core designs for the HUD and the floating bubble.
 * Each design has its own look for STANDARD, STEALTH, SILENT, and AUTOPILOT.
 */
object HudCoreDesigns {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val path = Path()
    private val pathB = Path()
    private val clipPath = Path()
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
    }

    fun isDesign(style: MapleAvatarStyle): Boolean = when (style) {
        MapleAvatarStyle.GLOWING_ORB,
        MapleAvatarStyle.ARC_REACTOR,
        MapleAvatarStyle.QUANTUM_RINGS,
        MapleAvatarStyle.NEURAL_NETWORK,
        MapleAvatarStyle.WARP_APERTURE,
        MapleAvatarStyle.ULTRON_CORE -> true
        else -> false
    }

    private fun pal(mode: MapleHudMode): IntArray = when (mode) {
        MapleHudMode.STEALTH -> intArrayOf(
            Color.parseColor("#35F5B8"),
            Color.parseColor("#0E8F6A"),
            Color.parseColor("#E6FFF7")
        )
        MapleHudMode.SILENT -> intArrayOf(
            Color.parseColor("#9EC6E8"),
            Color.parseColor("#5C7E9E"),
            Color.parseColor("#EAF4FF")
        )
        MapleHudMode.AUTOPILOT -> intArrayOf(
            Color.parseColor("#5CE1FF"),
            Color.parseColor("#FFD67A"),
            Color.parseColor("#FFF2CC")
        )
        MapleHudMode.STANDARD -> intArrayOf(
            Color.parseColor("#58E8FF"),
            Color.parseColor("#3AA0FF"),
            Color.parseColor("#FFFFFF")
        )
    }

    private fun a(color: Int, alpha: Int): Int = Color.argb(
        alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color)
    )

    fun draw(
        canvas: Canvas,
        style: MapleAvatarStyle,
        mode: MapleHudMode,
        cx: Float,
        cy: Float,
        radius: Float,
        responding: Boolean,
        phase: Float,
        thinking: Boolean
    ) {
        val colors = pal(mode)
        val r = radius * 0.88f * (if (responding) 1.04f else 1f)
        val lowGlare = mode == MapleHudMode.STEALTH
        when (style) {
            MapleAvatarStyle.GLOWING_ORB ->
                drawGlowingOrb(canvas, mode, cx, cy, r, responding, phase, colors[0], colors[1], colors[2], lowGlare)
            MapleAvatarStyle.ARC_REACTOR ->
                drawArcReactor(canvas, mode, cx, cy, r, responding, phase, colors[0], colors[1], colors[2], lowGlare)
            MapleAvatarStyle.QUANTUM_RINGS ->
                drawQuantumRings(canvas, mode, cx, cy, r, responding, phase, colors[0], colors[1], colors[2], lowGlare)
            MapleAvatarStyle.NEURAL_NETWORK ->
                drawNeuralNetwork(canvas, mode, cx, cy, r, responding, thinking, phase, colors[0], colors[1], colors[2], lowGlare)
            MapleAvatarStyle.WARP_APERTURE ->
                drawWarpAperture(canvas, mode, cx, cy, r, responding, phase, colors[0], colors[1], colors[2], lowGlare)
            MapleAvatarStyle.ULTRON_CORE ->
                drawUltronCore(canvas, mode, cx, cy, r, responding, phase)
            else -> Unit
        }
    }

    // --- Glowing Orb ---

    private fun drawGlowingOrb(
        canvas: Canvas,
        mode: MapleHudMode,
        cx: Float,
        cy: Float,
        r: Float,
        responding: Boolean,
        phase: Float,
        primary: Int,
        secondary: Int,
        highlight: Int,
        lowGlare: Boolean
    ) {
        when (mode) {
            MapleHudMode.STANDARD -> {
                // Bright liquid plasma sphere.
                fill.shader = RadialGradient(
                    cx, cy, r * 1.02f,
                    intArrayOf(highlight, primary, a(secondary, 150), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.34f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, r * 1.02f, fill)
                fill.shader = null
                for (i in 0 until 3) {
                    val ang = phase * (0.7f + i * 0.18f) + i * 2.1f
                    val ox = cx + cos(ang.toDouble()).toFloat() * r * 0.28f
                    val oy = cy + sin((ang * 1.2f).toDouble()).toFloat() * r * 0.26f
                    fill.shader = RadialGradient(
                        ox, oy, r * 0.55f,
                        intArrayOf(
                            a(highlight, if (responding) 190 else 130),
                            a(primary, 70),
                            Color.TRANSPARENT
                        ),
                        floatArrayOf(0f, 0.45f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawCircle(ox, oy, r * 0.55f, fill)
                    fill.shader = null
                }
            }
            MapleHudMode.STEALTH -> {
                // Hooded dark core with ninja eye slit.
                fill.color = Color.rgb(5, 15, 12)
                canvas.drawCircle(cx, cy, r * 0.92f, fill)
                stroke.pathEffect = null
                stroke.strokeWidth = r * 0.045f
                stroke.color = a(primary, 130)
                canvas.drawCircle(cx, cy, r * 0.92f, stroke)
                stroke.strokeWidth = r * 0.14f
                stroke.color = a(Color.BLACK, 190)
                canvas.drawCircle(cx, cy - r * 0.16f, r * 0.70f, stroke)
                stroke.strokeWidth = r * 0.055f
                stroke.color = a(primary, 240)
                canvas.drawLine(cx - r * 0.36f, cy - r * 0.02f, cx - r * 0.12f, cy - r * 0.02f, stroke)
                canvas.drawLine(cx + r * 0.12f, cy - r * 0.02f, cx + r * 0.36f, cy - r * 0.02f, stroke)
            }
            MapleHudMode.SILENT -> {
                // Calm sleeping moon crescent.
                fill.color = a(primary, 235)
                canvas.drawCircle(cx - r * 0.08f, cy, r * 0.94f, fill)
                fill.shader = RadialGradient(
                    cx - r * 0.36f, cy - r * 0.28f, r * 0.85f,
                    intArrayOf(a(highlight, 220), a(primary, 200), a(secondary, 180)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx - r * 0.08f, cy, r * 0.94f, fill)
                fill.shader = null
                fill.color = Color.rgb(4, 10, 20)
                canvas.drawCircle(cx + r * 0.30f, cy - r * 0.14f, r * 0.82f, fill)
                fill.color = a(highlight, 230)
                canvas.drawCircle(cx + r * 0.36f, cy - r * 0.34f, r * 0.055f, fill)
            }
            MapleHudMode.AUTOPILOT -> {
                // Gold targeting reticle plus wings.
                fill.shader = RadialGradient(
                    cx, cy, r * 0.92f,
                    intArrayOf(highlight, primary, a(secondary, 170)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, r * 0.88f, fill)
                fill.shader = null
                stroke.pathEffect = null
                stroke.strokeWidth = r * 0.035f
                stroke.color = a(secondary, 240)
                canvas.drawCircle(cx, cy, r * 0.98f, stroke)
                // Dashed gold ring.
                stroke.pathEffect = DashPathEffect(
                    floatArrayOf(r * 0.16f, r * 0.10f),
                    -Math.toDegrees(phase.toDouble()).toFloat() * 2f
                )
                stroke.strokeWidth = r * 0.03f
                stroke.color = a(secondary, 220)
                canvas.drawCircle(cx, cy, r * 1.16f, stroke)
                stroke.pathEffect = null
                // Outer arcs.
                rect.set(cx - r * 1.32f, cy - r * 1.32f, cx + r * 1.32f, cy + r * 1.32f)
                stroke.strokeWidth = r * 0.028f
                stroke.color = a(primary, 190)
                canvas.drawArc(rect, -150f, 70f, false, stroke)
                canvas.drawArc(rect, 30f, 70f, false, stroke)
                // Wings.
                stroke.strokeWidth = r * 0.045f
                stroke.color = a(secondary, 240)
                canvas.drawLine(cx - r * 1.32f, cy, cx - r * 0.86f, cy, stroke)
                canvas.drawLine(cx + r * 0.86f, cy, cx + r * 1.32f, cy, stroke)
                // Inner ring and center.
                stroke.strokeWidth = r * 0.025f
                stroke.color = a(secondary, 210)
                canvas.drawCircle(cx, cy, r * 0.42f, stroke)
                fill.color = a(highlight, 240)
                canvas.drawCircle(cx, cy, r * 0.10f, fill)
            }
        }
    }

    // --- Arc Reactor ---

    private data class ArcPreset(
        val primary: Int,
        val accent: Int,
        val coreFill: Float,
        val spin: Float,
        val energy: Float
    )

    // Mode presets for the plasma-core Arc Reactor.
    private fun arcPreset(mode: MapleHudMode): ArcPreset = when (mode) {
        MapleHudMode.STEALTH -> ArcPreset(
            Color.parseColor("#28B981"), Color.parseColor("#0A2A1E"), 0.35f, 0.45f, 0.45f
        )
        MapleHudMode.SILENT -> ArcPreset(
            Color.parseColor("#94A3B8"), Color.parseColor("#CBD5E1"), 0.18f, 0.20f, 0.25f
        )
        MapleHudMode.AUTOPILOT -> ArcPreset(
            Color.parseColor("#FF9E2C"), Color.parseColor("#38D9FF"), 0.95f, 1.75f, 1.35f
        )
        MapleHudMode.STANDARD -> ArcPreset(
            Color.parseColor("#38D9FF"), Color.parseColor("#E8FBFF"), 0.85f, 1.0f, 1.0f
        )
    }

    private fun drawArcReactor(
        canvas: Canvas,
        mode: MapleHudMode,
        cx: Float,
        cy: Float,
        r: Float,
        responding: Boolean,
        phase: Float,
        primary: Int,
        secondary: Int,
        highlight: Int,
        lowGlare: Boolean
    ) {
        val preset = arcPreset(mode)
        val audio = maxOf(AIAvatar.audioLevel, if (responding) 0.45f else 0f).coerceIn(0f, 1f)
        val t = phase * preset.spin
        val orbR = r * 0.62f * (
            1f + audio * 0.05f * preset.energy + if (responding) 0.02f * sin(t * 3f) else 0f
        )
        drawPlasmaOrb(canvas, mode, cx, cy, orbR, t, audio, preset)
        drawTelemetryRings(canvas, mode, cx, cy, r, t, audio, preset)
    }

    private fun drawPlasmaOrb(
        canvas: Canvas,
        mode: MapleHudMode,
        cx: Float,
        cy: Float,
        orbR: Float,
        t: Float,
        audio: Float,
        preset: ArcPreset
    ) {
        val primary = preset.primary
        val accent = preset.accent
        val fillAmt = preset.coreFill
        val energy = preset.energy
        // Soft outer aura.
        fill.shader = RadialGradient(
            cx, cy, orbR * 1.50f,
            intArrayOf(
                a(primary, (70 * energy * fillAmt + 10).toInt().coerceIn(10, 130)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.34f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, orbR * 1.50f, fill)
        fill.shader = null
        // Core sphere base.
        when (mode) {
            MapleHudMode.SILENT -> {
                fill.shader = RadialGradient(
                    cx, cy, orbR,
                    intArrayOf(Color.rgb(7, 11, 18), Color.rgb(12, 18, 28), Color.rgb(28, 38, 52)),
                    floatArrayOf(0f, 0.70f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            MapleHudMode.STEALTH -> {
                fill.shader = RadialGradient(
                    cx - orbR * 0.14f, cy - orbR * 0.16f, orbR * 1.06f,
                    intArrayOf(
                        a(primary, (95 + 80 * fillAmt).toInt()),
                        a(accent, 200),
                        Color.rgb(4, 16, 12)
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            else -> {
                fill.shader = RadialGradient(
                    cx - orbR * 0.14f, cy - orbR * 0.18f, orbR * 1.10f,
                    intArrayOf(
                        a(accent, (250 * fillAmt + 80).toInt().coerceIn(90, 255)),
                        a(primary, (225 * fillAmt + 70).toInt().coerceIn(70, 255)),
                        a(primary, 90),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.40f, 0.76f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }
        canvas.drawCircle(cx, cy, orbR, fill)
        fill.shader = null

        // Swirling plasma filaments. SILENT stays dark with no filaments.
        if (mode != MapleHudMode.SILENT) {
            canvas.save()
            clipPath.reset()
            clipPath.addCircle(cx, cy, orbR, Path.Direction.CW)
            canvas.clipPath(clipPath)
            val filaments = when (mode) {
                MapleHudMode.AUTOPILOT -> 5
                MapleHudMode.STEALTH -> 3
                else -> 4
            }
            val alphaBase = when (mode) {
                MapleHudMode.STEALTH -> 95
                MapleHudMode.AUTOPILOT -> 215
                else -> 195
            }
            val widthBase = orbR * (if (mode == MapleHudMode.AUTOPILOT) 0.085f else 0.070f)
            for (k in 0 until filaments) {
                path.reset()
                val steps = 30
                for (i in 0..steps) {
                    val u = (i.toFloat() / steps) * 2f - 1f
                    val baseY = sin((u * 3.2f + t * (1.3f + k * 0.35f) + k * 1.7f).toDouble()).toFloat()
                    val bloom = 0.30f + 0.42f * abs(sin((u * 2.1f - t * (0.9f + k * 0.22f) + k).toDouble()).toFloat())
                    val warp = sin((u * 5.0f + t * 2.2f + k * 2.6f).toDouble()).toFloat() * 0.18f
                    val y = cy + (baseY * bloom + warp) * orbR * 0.82f
                    val x = cx + u * orbR * 0.94f
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                stroke.pathEffect = null
                stroke.strokeWidth = widthBase
                stroke.color = a(
                    if (k % 2 == 0) accent else primary,
                    (alphaBase * (0.55f + 0.45f * fillAmt) + audio * 60f).toInt().coerceIn(20, 250)
                )
                canvas.drawPath(path, stroke)
                stroke.strokeWidth = widthBase * 0.32f
                stroke.color = a(accent, (150 * fillAmt + 70).toInt().coerceIn(20, 250))
                canvas.drawPath(path, stroke)
            }
            canvas.restore()
        }

        // Rim glow.
        val rimColor = if (mode == MapleHudMode.STEALTH) primary else accent
        val rimAlpha = when (mode) {
            MapleHudMode.SILENT -> 240
            MapleHudMode.STEALTH -> 170
            else -> 235
        }
        stroke.pathEffect = null
        stroke.strokeWidth = orbR * 0.16f
        stroke.color = a(rimColor, (42 * energy).toInt().coerceIn(14, 95))
        canvas.drawCircle(cx, cy, orbR, stroke)
        stroke.strokeWidth = orbR * 0.045f
        stroke.color = a(rimColor, rimAlpha)
        canvas.drawCircle(cx, cy, orbR, stroke)
        if (mode == MapleHudMode.STANDARD || mode == MapleHudMode.AUTOPILOT) {
            val hotR = orbR * (0.50f + audio * 0.12f)
            fill.shader = RadialGradient(
                cx, cy, hotR,
                intArrayOf(a(primary, 160), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, hotR, fill)
            fill.shader = null
            fill.color = a(accent, 240)
            canvas.drawCircle(cx, cy, orbR * (0.11f + audio * 0.06f), fill)
        }
    }

    private fun drawTelemetryRings(
        canvas: Canvas,
        mode: MapleHudMode,
        cx: Float,
        cy: Float,
        r: Float,
        t: Float,
        audio: Float,
        preset: ArcPreset
    ) {
        val primary = preset.primary
        val accent = preset.accent
        val energy = preset.energy
        val alphaMain = when (mode) {
            MapleHudMode.SILENT -> 140
            MapleHudMode.STEALTH -> 175
            MapleHudMode.AUTOPILOT -> 240
            else -> 225
        }
        val alphaAlt = when (mode) {
            MapleHudMode.SILENT -> 115
            MapleHudMode.STEALTH -> 125
            MapleHudMode.AUTOPILOT -> 235
            else -> 195
        }
        // Outer clockwise ring of 48 telemetry ticks. Every 4th tick is longer.
        val tickGain = 0.70f + 0.60f * audio * energy
        val tickBase = r * (if (mode == MapleHudMode.SILENT) 0.055f else 0.080f)
        stroke.pathEffect = null
        stroke.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 48) {
            val angle = i * (2f * PI.toFloat() / 48f) + t * 0.35f
            val cs = cos(angle.toDouble()).toFloat()
            val sn = sin(angle.toDouble()).toFloat()
            val major = i % 4 == 0
            val inner = r * 1.04f
            val len = tickBase * tickGain * if (major) 1.85f else 0.90f
            stroke.strokeWidth = if (major) r * 0.022f else r * 0.014f
            stroke.color = a(if (major) accent else primary, if (major) alphaMain else alphaAlt)
            canvas.drawLine(cx + cs * inner, cy + sn * inner, cx + cs * (inner + len), cy + sn * (inner + len), stroke)
        }
        // Thin outer boundary circle.
        stroke.strokeWidth = r * 0.012f
        stroke.color = a(primary, (alphaAlt * 0.55f).toInt().coerceIn(30, 200))
        canvas.drawCircle(cx, cy, r * 1.04f, stroke)

        // Middle counter-clockwise precision ring: 6 sharp arcs.
        rect.set(cx - r * 0.91f, cy - r * 0.91f, cx + r * 0.91f, cy + r * 0.91f)
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeWidth = r * 0.030f
        stroke.color = a(accent, alphaAlt)
        val midBase = -Math.toDegrees(t.toDouble()).toFloat() * 0.85f
        for (i in 0 until 6) {
            canvas.drawArc(rect, midBase + i * 60f, 38f, false, stroke)
        }
        stroke.strokeCap = Paint.Cap.ROUND

        // Inner clockwise segmented ring: 4 rounded arcs.
        rect.set(cx - r * 0.77f, cy - r * 0.77f, cx + r * 0.77f, cy + r * 0.77f)
        stroke.strokeWidth = r * 0.055f
        stroke.color = a(primary, alphaMain)
        val innerBase = Math.toDegrees(t.toDouble()).toFloat() * 1.35f
        for (i in 0 until 4) {
            canvas.drawArc(rect, innerBase + i * 90f, 58f, false, stroke)
        }
        // Autopilot: extra cyan counter-ring accent.
        if (mode == MapleHudMode.AUTOPILOT) {
            stroke.pathEffect = DashPathEffect(floatArrayOf(r * 0.10f, r * 0.08f), -t * 12f)
            stroke.strokeWidth = r * 0.022f
            stroke.color = a(accent, 205)
            canvas.drawCircle(cx, cy, r * 0.85f, stroke)
            stroke.pathEffect = null
        }
    }

    /** Full-screen HUD frame for the Arc Reactor or Ultron look: titles, brackets, and arc gauge. */
    fun drawHudFrame(
        canvas: Canvas,
        mode: MapleHudMode,
        width: Float,
        height: Float,
        phase: Float,
        responding: Boolean,
        thinking: Boolean,
        stateText: String,
        ultron: Boolean = false
    ) {
        val primary = if (ultron) ultronPreset(mode).primary else arcPreset(mode).primary
        val insetX = width * 0.09f
        val top = height * 0.085f
        val bottom = height * 0.94f
        val corner = height * 0.045f
        stroke.pathEffect = null
        stroke.strokeWidth = (height * 0.0022f).coerceAtLeast(2f)
        stroke.color = a(primary, 150)
        // Four corner brackets.
        canvas.drawLine(insetX, top, insetX + corner, top, stroke)
        canvas.drawLine(insetX, top, insetX, top + corner, stroke)
        canvas.drawLine(width - insetX, top, width - insetX - corner, top, stroke)
        canvas.drawLine(width - insetX, top, width - insetX, top + corner, stroke)
        canvas.drawLine(insetX, bottom, insetX + corner, bottom, stroke)
        canvas.drawLine(insetX, bottom, insetX, bottom - corner, stroke)
        canvas.drawLine(width - insetX, bottom, width - insetX - corner, bottom, stroke)
        canvas.drawLine(width - insetX, bottom, width - insetX, bottom - corner, stroke)
        // Center crosshair markers.
        val faint = a(primary, 80)
        val mark = height * 0.011f
        stroke.strokeWidth = (height * 0.0018f).coerceAtLeast(2f)
        stroke.color = faint
        canvas.drawLine(width / 2f - mark, height * 0.175f, width / 2f + mark, height * 0.175f, stroke)
        canvas.drawLine(width / 2f, height * 0.175f - mark, width / 2f, height * 0.175f + mark, stroke)
        val midY = height * 0.36f
        canvas.drawLine(insetX + height * 0.075f, midY, insetX + height * 0.10f, midY, stroke)
        canvas.drawLine(width - insetX - height * 0.075f, midY, width - insetX - height * 0.10f, midY, stroke)
        // Title block.
        val title = if (ultron) {
            when (mode) {
                MapleHudMode.STEALTH -> "STEALTH // CORE"
                MapleHudMode.SILENT -> "SILENT // CORE"
                MapleHudMode.AUTOPILOT -> "AUTOPILOT // CORE"
                else -> "STANDARD // CORE"
            }
        } else when (mode) {
            MapleHudMode.STEALTH -> "STEALTH // LOW-EMISSION"
            MapleHudMode.SILENT -> "SILENT // MONITOR"
            MapleHudMode.AUTOPILOT -> "AUTOPILOT // MAXIMUM"
            else -> "STANDARD // AI CORE"
        }
        val sub = if (ultron) {
            when (mode) {
                MapleHudMode.STEALTH -> "SYS: CLOAKED"
                MapleHudMode.SILENT -> "SYS: DORMANT"
                MapleHudMode.AUTOPILOT -> "SYS: OVERDRIVE"
                else -> "SYS: ACTIVE"
            }
        } else when (mode) {
            MapleHudMode.STEALTH -> "SYS: CLOAKED"
            MapleHudMode.SILENT -> "SYS: MUTE // AMBIENT"
            MapleHudMode.AUTOPILOT -> "SYS: OVERDRIVE"
            else -> "SYS: ENGAGED"
        }
        val code = when (mode) {
            MapleHudMode.STEALTH -> "02 // STH"
            MapleHudMode.SILENT -> "03 // SLN"
            MapleHudMode.AUTOPILOT -> "04 // AP"
            else -> "01 // STD"
        }
        val titleSize = (height * 0.026f).coerceIn(30f, 62f)
        val smallSize = (height * 0.013f).coerceIn(18f, 34f)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = titleSize
        textPaint.color = a(primary, 240)
        canvas.drawText(title, insetX + height * 0.024f, top + height * 0.014f, textPaint)
        stroke.strokeWidth = (height * 0.004f).coerceAtLeast(3f)
        stroke.color = a(primary, 215)
        canvas.drawLine(insetX + height * 0.010f, top - height * 0.008f, insetX + height * 0.010f, top + height * 0.022f, stroke)
        textPaint.textSize = smallSize
        textPaint.color = a(primary, 195)
        canvas.drawText(sub, insetX + height * 0.024f, top + height * 0.036f, textPaint)
        val live = when {
            responding -> "VOICE // ON"
            thinking -> "SYS // THINKING"
            else -> "SYS // ${stateText.ifBlank { "READY" }}"
        }
        textPaint.textSize = smallSize * 0.92f
        canvas.drawText(live, insetX + height * 0.024f, top + height * 0.052f, textPaint)
        // Top-right code.
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.textSize = smallSize * 1.25f
        textPaint.color = a(primary, 225)
        canvas.drawText(code, width - insetX - height * 0.016f, top + height * 0.030f, textPaint)
        // Bottom arc gauge.
        val gy = height * 0.955f
        val gr = width * 0.42f
        rect.set(width / 2f - gr, gy - gr, width / 2f + gr, gy + gr)
        stroke.strokeWidth = (height * 0.0025f).coerceAtLeast(2.5f)
        stroke.color = a(primary, 140)
        canvas.drawArc(rect, 205f, 130f, false, stroke)
        for (i in 0..26) {
            val ang = Math.toRadians(205.0 + i * 5.0)
            val cs = cos(ang).toFloat()
            val sn = sin(ang).toFloat()
            val major = i % 5 == 0
            val len = if (major) height * 0.022f else height * 0.010f
            stroke.strokeWidth = if (major) (height * 0.0035f).coerceAtLeast(3f) else (height * 0.0018f).coerceAtLeast(2f)
            stroke.color = a(primary, if (major) 210 else 120)
            canvas.drawLine(
                width / 2f + cs * gr, gy + sn * gr,
                width / 2f + cs * (gr + len), gy + sn * (gr + len),
                stroke
            )
        }
        // Pointer at the top of the arc.
        path.reset()
        path.moveTo(width / 2f, gy - gr * 0.94f)
        path.lineTo(width / 2f - height * 0.008f, gy - gr * 0.88f)
        path.lineTo(width / 2f + height * 0.008f, gy - gr * 0.88f)
        path.close()
        fill.color = a(primary, 230)
        canvas.drawPath(path, fill)
        // Moving sweep dot.
        val sweepDeg = 235.0 + (sin(phase.toDouble()) * 0.5 + 0.5) * 70.0
        val sa = Math.toRadians(sweepDeg)
        fill.color = a(primary, 240)
        canvas.drawCircle(
            width / 2f + cos(sa).toFloat() * gr,
            gy + sin(sa).toFloat() * gr,
            (height * 0.006f).coerceAtLeast(5f),
            fill
        )
    }

    // --- Quantum Rings ---

    private fun drawQuantumRings(
        canvas: Canvas,
        mode: MapleHudMode,
        cx: Float,
        cy: Float,
        r: Float,
        responding: Boolean,
        phase: Float,
        primary: Int,
        secondary: Int,
        highlight: Int,
        lowGlare: Boolean
    ) {
        stroke.pathEffect = null
        when (mode) {
            MapleHudMode.STANDARD -> {
                // Three tilted rings plus sparks.
                drawTiltedOval(canvas, cx, cy, r * 0.94f, r * 0.34f, -28f + sin(phase.toDouble()).toFloat() * 4f, stroke, a(primary, 220), r * 0.045f)
                drawTiltedOval(canvas, cx, cy, r * 0.94f, r * 0.34f, 42f, stroke, a(secondary, 200), r * 0.038f)
                drawTiltedOval(canvas, cx, cy, r * 0.90f, r * 0.30f, 90f + sin((phase * 0.8f).toDouble()).toFloat() * 5f, stroke, a(primary, 200), r * 0.038f)
                fill.color = a(highlight, 240)
                canvas.drawCircle(cx, cy, r * 0.11f, fill)
                for (i in 0 until 3) {
                    val ang = phase * 1.1f + i * 2.094f
                    val px = cx + cos(ang.toDouble()).toFloat() * r * 0.78f
                    val py = cy + sin(ang.toDouble()).toFloat() * r * 0.28f
                    fill.color = a(if (i % 2 == 0) highlight else primary, 235)
                    canvas.drawCircle(px, py, r * 0.055f, fill)
                }
            }
            MapleHudMode.STEALTH -> {
                // Single tight stealth ellipse.
                drawTiltedOval(canvas, cx, cy, r * 0.74f, r * 0.20f, 0f, stroke, a(primary, 185), r * 0.04f)
                fill.color = a(primary, 235)
                val px = cx + cos((phase * 0.5f).toDouble()).toFloat() * r * 0.58f
                canvas.drawCircle(px, cy, r * 0.06f, fill)
            }
            MapleHudMode.SILENT -> {
                // Flat concentric ripple halos.
                val breath = 1f + 0.03f * sin(phase.toDouble()).toFloat()
                stroke.strokeWidth = r * 0.032f
                stroke.color = a(primary, 200)
                canvas.drawCircle(cx, cy, r * 0.80f * breath, stroke)
                stroke.strokeWidth = r * 0.025f
                stroke.color = a(secondary, 180)
                canvas.drawCircle(cx, cy, r * 0.58f * breath, stroke)
                stroke.strokeWidth = r * 0.018f
                stroke.color = a(secondary, 130)
                canvas.drawCircle(cx, cy, r * 0.36f * breath, stroke)
                fill.color = a(highlight, 230)
                canvas.drawCircle(cx, cy, r * 0.065f, fill)
            }
            MapleHudMode.AUTOPILOT -> {
                // Four-ring gimbal plus gold compass ticks.
                drawTiltedOval(canvas, cx, cy, r * 0.84f, r * 0.30f, phase * 0.35f, stroke, a(primary, 220), r * 0.035f)
                drawTiltedOval(canvas, cx, cy, r * 0.84f, r * 0.30f, 90f + phase * 0.35f, stroke, a(primary, 200), r * 0.035f)
                drawTiltedOval(canvas, cx, cy, r * 0.86f, r * 0.28f, 45f, stroke, a(secondary, 220), r * 0.03f)
                drawTiltedOval(canvas, cx, cy, r * 0.86f, r * 0.28f, 135f, stroke, a(secondary, 200), r * 0.03f)
                stroke.strokeWidth = r * 0.05f
                stroke.color = a(secondary, 240)
                for (k in 0 until 4) {
                    val ang = k * PI.toFloat() / 2f
                    val cs = cos(ang.toDouble()).toFloat()
                    val sn = sin(ang.toDouble()).toFloat()
                    canvas.drawLine(cx + cs * r * 0.88f, cy + sn * r * 0.88f, cx + cs * r * 1.02f, cy + sn * r * 1.02f, stroke)
                }
                fill.color = a(primary, 245)
                canvas.drawCircle(cx, cy, r * 0.11f, fill)
                stroke.strokeWidth = r * 0.024f
                stroke.color = a(secondary, 230)
                canvas.drawCircle(cx, cy, r * 0.20f, stroke)
            }
        }
    }

    // --- Neural Network ---

    private val webNodes: List<Pair<Float, Float>> = listOf(
        -0.62f to -0.42f, -0.30f to -0.66f, 0.08f to -0.74f, 0.44f to -0.54f,
        0.70f to -0.18f, 0.58f to 0.22f, 0.26f to 0.58f, -0.10f to 0.72f,
        -0.46f to 0.54f, -0.74f to 0.16f, -0.44f to -0.06f, -0.08f to -0.30f,
        0.26f to -0.18f, 0.38f to 0.16f, 0.02f to 0.30f, -0.26f to 0.14f
    )
    private val webLinks: List<Pair<Int, Int>> = listOf(
        0 to 1, 1 to 2, 2 to 3, 3 to 4, 4 to 5, 5 to 6, 6 to 7, 7 to 8, 8 to 9, 9 to 0,
        0 to 10, 1 to 11, 2 to 12, 3 to 12, 4 to 13, 5 to 13, 6 to 14, 7 to 14, 8 to 15, 9 to 15,
        10 to 11, 11 to 12, 12 to 13, 13 to 14, 14 to 15, 15 to 10,
        10 to 15, 11 to 14, 12 to 15, 13 to 10
    )
    private val stealthNodes: List<Pair<Float, Float>> = listOf(
        0f to -0.72f, 0.50f to -0.26f, 0.34f to 0.42f, -0.34f to 0.42f, -0.50f to -0.26f,
        0f to -0.22f, 0.24f to 0.10f, -0.24f to 0.10f
    )
    private val stealthLinks: List<Pair<Int, Int>> = listOf(
        0 to 1, 1 to 2, 2 to 3, 3 to 4, 4 to 0, 0 to 5, 1 to 5, 2 to 5, 3 to 5, 4 to 5,
        5 to 6, 5 to 7, 6 to 7, 1 to 6, 4 to 7, 2 to 6, 3 to 7
    )

    private fun drawNeuralNetwork(
        canvas: Canvas,
        mode: MapleHudMode,
        cx: Float,
        cy: Float,
        r: Float,
        responding: Boolean,
        thinking: Boolean,
        phase: Float,
        primary: Int,
        secondary: Int,
        highlight: Int,
        lowGlare: Boolean
    ) {
        stroke.pathEffect = null
        when (mode) {
            MapleHudMode.STANDARD -> {
                // 16-node organic web.
                stroke.strokeWidth = r * 0.02f
                stroke.color = a(primary, 140)
                for ((i, j) in webLinks) {
                    val p = webNodes[i]
                    val q = webNodes[j]
                    canvas.drawLine(cx + p.first * r, cy + p.second * r, cx + q.first * r, cy + q.second * r, stroke)
                }
                for (i in webNodes.indices) {
                    val n = webNodes[i]
                    val pulse = 0.65f + 0.35f * sin((phase * 1.7f + i).toDouble()).toFloat()
                    fill.color = a(if (i % 3 == 0) highlight else primary, (170 + 80 * pulse).toInt())
                    canvas.drawCircle(cx + n.first * r, cy + n.second * r, r * (0.05f + 0.025f * pulse), fill)
                }
            }
            MapleHudMode.STEALTH -> {
                // Diamond stealth cluster.
                stroke.strokeWidth = r * 0.022f
                stroke.color = a(primary, 135)
                for ((i, j) in stealthLinks) {
                    val p = stealthNodes[i]
                    val q = stealthNodes[j]
                    canvas.drawLine(cx + p.first * r, cy + p.second * r, cx + q.first * r, cy + q.second * r, stroke)
                }
                for (i in stealthNodes.indices) {
                    val n = stealthNodes[i]
                    fill.color = a(primary, if (i == 5) 235 else 190)
                    canvas.drawCircle(cx + n.first * r, cy + n.second * r, r * if (i == 5) 0.085f else 0.055f, fill)
                }
            }
            MapleHudMode.SILENT -> {
                // Calm evenly-spaced outer ring.
                fill.color = a(highlight, 230)
                canvas.drawCircle(cx, cy, r * 0.07f, fill)
                for (i in 0 until 8) {
                    val ang = phase * 0.12f + i * (PI.toFloat() * 2f / 8f)
                    val px = cx + cos(ang.toDouble()).toFloat() * r * 0.72f
                    val py = cy + sin(ang.toDouble()).toFloat() * r * 0.72f
                    fill.color = a(primary, 215)
                    canvas.drawCircle(px, py, r * 0.055f, fill)
                }
                stroke.strokeWidth = r * 0.014f
                stroke.color = a(secondary, 110)
                canvas.drawCircle(cx, cy, r * 0.72f, stroke)
            }
            MapleHudMode.AUTOPILOT -> {
                // Hub-and-spoke network plus gold sweep.
                stroke.strokeWidth = r * 0.022f
                stroke.color = a(primary, 170)
                val ringNodes = ArrayList<Pair<Float, Float>>(8)
                for (i in 0 until 8) {
                    val ang = i * (PI.toFloat() * 2f / 8f) + 0.25f
                    val px = cx + cos(ang.toDouble()).toFloat() * r * 0.70f
                    val py = cy + sin(ang.toDouble()).toFloat() * r * 0.70f
                    ringNodes.add(px to py)
                    canvas.drawLine(cx, cy, px, py, stroke)
                }
                for (i in 0 until 8) {
                    val p = ringNodes[i]
                    val q = ringNodes[(i + 1) % 8]
                    stroke.color = a(secondary, 120)
                    canvas.drawLine(p.first, p.second, q.first, q.second, stroke)
                }
                // Gold sweep line.
                val sweep = phase * 1.2f
                stroke.strokeWidth = r * 0.035f
                stroke.color = a(secondary, 235)
                canvas.drawLine(
                    cx, cy,
                    cx + cos(sweep.toDouble()).toFloat() * r * 0.92f,
                    cy + sin(sweep.toDouble()).toFloat() * r * 0.92f,
                    stroke
                )
                fill.color = a(secondary, 240)
                canvas.drawCircle(cx, cy, r * 0.10f, fill)
                for (i in ringNodes.indices) {
                    val n = ringNodes[i]
                    fill.color = a(if (i % 2 == 0) primary else secondary, 230)
                    canvas.drawCircle(n.first, n.second, r * 0.06f, fill)
                }
            }
        }
    }

    // --- Warp Aperture ---

    private fun drawWarpAperture(
        canvas: Canvas,
        mode: MapleHudMode,
        cx: Float,
        cy: Float,
        r: Float,
        responding: Boolean,
        phase: Float,
        primary: Int,
        secondary: Int,
        highlight: Int,
        lowGlare: Boolean
    ) {
        stroke.pathEffect = null
        when (mode) {
            MapleHudMode.STANDARD -> {
                // Seven rotating hexagons.
                for (i in 0 until 7) {
                    val rr = r * (0.28f + i * 0.105f)
                    val rot = -90f + i * 4f + phase * (4f + i * 0.6f) * if (responding) 1.6f else 1f
                    drawPolygon(
                        canvas, cx, cy, rr, 6, rot, stroke,
                        a(if (i % 2 == 0) primary else secondary, 225 - i * 14),
                        r * 0.026f
                    )
                }
                fill.color = a(highlight, 240)
                canvas.drawCircle(cx, cy, r * 0.08f, fill)
            }
            MapleHudMode.STEALTH -> {
                // Narrow slit stealth aperture.
                stroke.strokeWidth = r * 0.035f
                val widths = floatArrayOf(1.44f, 1.04f, 0.68f, 0.36f)
                val heights = floatArrayOf(0.66f, 0.48f, 0.32f, 0.18f)
                for (i in widths.indices) {
                    val hw = r * widths[i] * 0.5f
                    val hh = r * heights[i] * 0.5f
                    rect.set(cx - hw, cy - hh, cx + hw, cy + hh)
                    stroke.color = a(primary, 190 - i * 25)
                    canvas.drawRoundRect(rect, r * 0.02f, r * 0.02f, stroke)
                }
                fill.color = a(primary, 235)
                canvas.drawCircle(cx, cy, r * 0.055f, fill)
            }
            MapleHudMode.SILENT -> {
                // Slow open breathing portal.
                val breath = 0.92f + 0.08f * sin(phase * 0.9f.toDouble()).toFloat()
                for (i in 0 until 5) {
                    val rr = r * (0.30f + i * 0.135f) * breath
                    drawPolygon(
                        canvas, cx, cy, rr, 6, -90f, stroke,
                        a(if (i % 2 == 0) primary else secondary, 190 - i * 20),
                        r * 0.024f
                    )
                }
                fill.color = a(highlight, 240)
                canvas.drawCircle(cx, cy, r * 0.075f, fill)
            }
            MapleHudMode.AUTOPILOT -> {
                // Eight-sided afterburner plus gold wings.
                for (i in 0 until 6) {
                    val rr = r * (0.30f + i * 0.115f)
                    val rot = 22.5f + i * 5f + phase * (2.5f + i * 0.4f)
                    drawPolygon(
                        canvas, cx, cy, rr, 8, rot, stroke,
                        a(if (i % 2 == 0) primary else secondary, 225 - i * 16),
                        r * 0.026f
                    )
                }
                stroke.strokeWidth = r * 0.04f
                stroke.color = a(secondary, 240)
                canvas.drawCircle(cx, cy, r * 0.98f, stroke)
                canvas.drawLine(cx - r * 1.34f, cy, cx - r * 0.80f, cy, stroke)
                canvas.drawLine(cx + r * 0.80f, cy, cx + r * 1.34f, cy, stroke)
                fill.color = a(secondary, 245)
                canvas.drawCircle(cx, cy, r * 0.085f, fill)
            }
        }
    }

    // --- Ultron neural-mesh core ---

    private data class UltronPreset(
        val primary: Int,
        val accent: Int,
        val jitter: Float,
        val spin: Float,
        val energy: Float
    )

    private fun ultronPreset(mode: MapleHudMode): UltronPreset = when (mode) {
        MapleHudMode.STEALTH -> UltronPreset(
            Color.parseColor("#1F9D6E"), Color.parseColor("#0B2E22"), 0.10f, 0.40f, 0.45f
        )
        MapleHudMode.SILENT -> UltronPreset(
            Color.parseColor("#64748B"), Color.parseColor("#94A3B8"), 0.02f, 0.15f, 0.20f
        )
        MapleHudMode.AUTOPILOT -> UltronPreset(
            Color.parseColor("#FF5E1A"), Color.parseColor("#FFD166"), 0.75f, 1.85f, 1.35f
        )
        MapleHudMode.STANDARD -> UltronPreset(
            Color.parseColor("#FF2A3C"), Color.parseColor("#FF9B54"), 0.35f, 1.0f, 1.0f
        )
    }

    private const val ULT_N = 90
    private const val ULT_CLUSTER = 14
    private val ultVx = FloatArray(ULT_N)
    private val ultVy = FloatArray(ULT_N)
    private val ultVz = FloatArray(ULT_N)
    private val ultPhase = FloatArray(ULT_N)
    private val ultSx = FloatArray(ULT_N)
    private val ultSy = FloatArray(ULT_N)
    private val ultDepth = FloatArray(ULT_N)
    private val ultEdges = ArrayList<Int>()
    private val clusterX = FloatArray(ULT_CLUSTER)
    private val clusterY = FloatArray(ULT_CLUSTER)
    private val clusterZ = FloatArray(ULT_CLUSTER)

    init {
        val golden = Math.PI * (3.0 - Math.sqrt(5.0))
        for (i in 0 until ULT_N) {
            val y = 1.0 - (i.toFloat() / (ULT_N - 1).toFloat()) * 2.0
            val ring = Math.sqrt((1.0 - y * y).coerceAtLeast(0.0))
            val theta = golden * i
            ultVx[i] = (Math.cos(theta) * ring).toFloat()
            ultVy[i] = y.toFloat()
            ultVz[i] = (Math.sin(theta) * ring).toFloat()
            ultPhase[i] = (i * 2.399f) % 6.2831853f
        }
        for (i in 0 until ULT_N) {
            for (j in i + 1 until ULT_N) {
                val dot = ultVx[i] * ultVx[j] + ultVy[i] * ultVy[j] + ultVz[i] * ultVz[j]
                if (dot > 0.83f) {
                    ultEdges.add(i)
                    ultEdges.add(j)
                }
            }
        }
        for (i in 0 until ULT_CLUSTER) {
            val a = i * 2.39996
            val y = 1.0 - (i.toFloat() / (ULT_CLUSTER - 1).toFloat()) * 2.0
            val ring = Math.sqrt((1.0 - y * y).coerceAtLeast(0.0))
            clusterX[i] = (Math.cos(a) * ring).toFloat()
            clusterY[i] = y.toFloat()
            clusterZ[i] = (Math.sin(a) * ring).toFloat()
        }
    }

    private fun drawUltronCore(
        canvas: Canvas,
        mode: MapleHudMode,
        cx: Float,
        cy: Float,
        r: Float,
        responding: Boolean,
        phase: Float
    ) {
        val preset = ultronPreset(mode)
        val primary = preset.primary
        val accent = preset.accent
        val audio = maxOf(AIAvatar.audioLevel, if (responding) 0.45f else 0f).coerceIn(0f, 1f)
        val t = phase * preset.spin
        val energy = preset.energy
        val yaw = t * 0.55f
        val pitch = 0.35f + sin(t * 0.33f) * 0.18f
        val roll = 0.22f + sin(t * 0.21f) * 0.12f
        val cyaw = cos(yaw.toDouble()).toFloat()
        val syaw = sin(yaw.toDouble()).toFloat()
        val cp = cos(pitch.toDouble()).toFloat()
        val sp = sin(pitch.toDouble()).toFloat()
        val cr = cos(roll.toDouble()).toFloat()
        val sr = sin(roll.toDouble()).toFloat()
        val camDist = 3.2f
        val sphereR = r * 0.80f
        val fracture = 1f + audio * 0.16f * energy
        val jitterAmt = preset.jitter * (0.35f + audio * 0.85f) * r * 0.045f

        // Project all mesh vertices with a light breath and audio fracture.
        for (i in 0 until ULT_N) {
            val breathe = 1f + 0.025f * sin((t * 1.1f + ultPhase[i]).toDouble()).toFloat()
            val burst = fracture + 0.07f * abs(sin((ultPhase[i] * 1.7f + t * 1.9f).toDouble()).toFloat()) * audio
            val rad = breathe * burst
            val x = ultVx[i] * rad
            val y = ultVy[i] * rad
            val z = ultVz[i] * rad
            val x1 = x * cyaw + z * syaw
            val z1 = -x * syaw + z * cyaw
            val y2 = y * cp - z1 * sp
            val z2 = y * sp + z1 * cp
            val x3 = x1 * cr - y2 * sr
            val y3 = x1 * sr + y2 * cr
            val persp = camDist / (camDist - z2 * 0.9f)
            ultSx[i] = cx + x3 * sphereR * persp + sin((t * 3.1f + ultPhase[i]).toDouble()).toFloat() * jitterAmt
            ultSy[i] = cy + y3 * sphereR * persp + cos((t * 2.7f + ultPhase[i] * 1.3f).toDouble()).toFloat() * jitterAmt
            ultDepth[i] = ((z2 + 1f) * 0.5f).coerceIn(0f, 1f)
        }

        // Dynamic proximity edges, brighter in front.
        stroke.pathEffect = null
        stroke.strokeCap = Paint.Cap.ROUND
        var e = 0
        while (e < ultEdges.size) {
            val a = ultEdges[e]
            val b = ultEdges[e + 1]
            val d = (ultDepth[a] + ultDepth[b]) * 0.5f
            stroke.strokeWidth = r * (0.010f + 0.010f * d)
            stroke.color = a(primary, (40 + 150 * d * (0.55f + 0.45f * energy)).toInt().coerceIn(25, 220))
            canvas.drawLine(ultSx[a], ultSy[a], ultSx[b], ultSy[b], stroke)
            e += 2
        }

        // Sharp inner energy cluster with peak jitter.
        val clusterR = r * (0.20f + audio * 0.07f * energy)
        fill.color = a(accent, (24 + 44 * audio * energy).toInt().coerceIn(14, 95))
        canvas.drawCircle(cx, cy, clusterR * 1.8f, fill)
        fill.color = a(primary, (105 + 100 * energy).toInt().coerceIn(80, 220))
        canvas.drawCircle(cx, cy, clusterR * 0.62f, fill)
        val cy2 = cos((t * 1.6f).toDouble()).toFloat()
        val sy2 = sin((t * 1.6f).toDouble()).toFloat()
        val cp2 = cos((0.9f + t * 0.4f).toDouble()).toFloat()
        val sp2 = sin((0.9f + t * 0.4f).toDouble()).toFloat()
        for (i in 0 until ULT_CLUSTER) {
            val x = clusterX[i]
            val y = clusterY[i]
            val z = clusterZ[i]
            val x1 = x * cy2 + z * sy2
            val z1 = -x * sy2 + z * cy2
            val y2 = y * cp2 - z1 * sp2
            val z2 = y * sp2 + z1 * cp2
            val persp = camDist / (camDist - z2 * 0.7f)
            val j = preset.jitter * audio * r * 0.08f
            val px = cx + x1 * clusterR * persp + sin((t * 4f + i * 1.3f).toDouble()).toFloat() * j
            val py = cy + y2 * clusterR * persp + cos((t * 3.7f + i * 1.7f).toDouble()).toFloat() * j
            fill.color = a(if (i % 2 == 0) accent else primary, if (energy > 1f) 245 else 210)
            canvas.drawCircle(px, py, r * (0.022f + 0.018f * abs(sin((t * 2f + i).toDouble()).toFloat())), fill)
        }

        // Mesh nodes on top of the edges.
        for (i in 0 until ULT_N) {
            val d = ultDepth[i]
            fill.color = a(
                if (mode == MapleHudMode.AUTOPILOT && i % 5 == 0) accent else primary,
                (90 + 140 * audio * energy * d).toInt().coerceIn(60, 240)
            )
            canvas.drawCircle(ultSx[i], ultSy[i], r * (0.016f + 0.016f * d + audio * 0.012f), fill)
        }

        // Three tilted, non-coplanar gyroscope rings with gap notches.
        drawGyroRing(
            canvas, cx, cy, r * 0.96f, t * 0.90f + 0.30f, 0.55f, 0.30f,
            primary, 200, r * 0.020f, camDist, 16f
        )
        drawGyroRing(
            canvas, cx, cy, r * 1.10f, 1.05f, t * 0.70f + 0.90f, 0.85f + sin(t * 0.3f) * 0.10f,
            primary, 160, r * 0.018f, camDist, 20f
        )
        drawGyroRing(
            canvas, cx, cy, r * 1.22f, 0.65f + t * 0.10f, 1.15f, t * 0.55f,
            if (mode == MapleHudMode.AUTOPILOT) accent else primary,
            if (mode == MapleHudMode.AUTOPILOT) 230 else 170,
            r * 0.022f, camDist, 14f
        )
    }

    private fun drawGyroRing(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        ringR: Float,
        rotX: Float,
        rotY: Float,
        rotZ: Float,
        color: Int,
        alpha: Int,
        strokeW: Float,
        camDist: Float,
        gapDeg: Float
    ) {
        val cxr = cos(rotX.toDouble()).toFloat()
        val sxr = sin(rotX.toDouble()).toFloat()
        val cyr = cos(rotY.toDouble()).toFloat()
        val syr = sin(rotY.toDouble()).toFloat()
        val czr = cos(rotZ.toDouble()).toFloat()
        val szr = sin(rotZ.toDouble()).toFloat()
        stroke.pathEffect = null
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeWidth = strokeW
        stroke.color = a(color, alpha)
        val segs = 3
        val span = 360f / segs
        val stepDeg = span / 18f
        for (seg in 0 until segs) {
            val start = seg * span + gapDeg * 0.5f
            val end = (seg + 1) * span - gapDeg * 0.5f
            path.reset()
            var first = true
            var deg = start
            while (deg <= end) {
                val ang = Math.toRadians(deg.toDouble())
                val x = cos(ang).toFloat() * ringR
                val y = sin(ang).toFloat() * ringR
                val y1 = y * cxr
                val z1 = y * sxr
                val x2 = x * cyr + z1 * syr
                val z2 = -x * syr + z1 * cyr
                val x3 = x2 * czr - y1 * szr
                val y3 = x2 * szr + y1 * czr
                val persp = camDist / (camDist - z2 * 0.7f)
                val px = cx + x3 * persp
                val py = cy + y3 * persp
                if (first) {
                    path.moveTo(px, py)
                    first = false
                } else {
                    path.lineTo(px, py)
                }
                deg += stepDeg
            }
            canvas.drawPath(path, stroke)
        }
    }

    /** Sharp center-mirrored spike spectrum with a curved horizon arc. */
    fun drawUltronSpikes(
        canvas: Canvas,
        cx: Float,
        baselineY: Float,
        halfWidth: Float,
        maxHeight: Float,
        mode: MapleHudMode,
        phase: Float,
        audio: Float,
        responding: Boolean
    ) {
        val preset = ultronPreset(mode)
        val primary = preset.primary
        val accent = preset.accent
        val level = maxOf(audio, if (responding) 0.45f else 0f).coerceIn(0f, 1f)
        val bars = 48
        val half = bars / 2
        val gap = (halfWidth * 2f) / bars
        val barW = (gap * 0.42f).coerceAtLeast(1.2f)
        val energy = preset.energy
        val flat = mode == MapleHudMode.SILENT
        stroke.pathEffect = null
        stroke.strokeCap = Paint.Cap.BUTT
        for (i in 0 until half) {
            val idx = (i + 1).toFloat()
            val env =
                exp(-((idx - 9f) * (idx - 9f)) / 60f) +
                    exp(-((idx - 16f) * (idx - 16f)) / 26f) * 0.72f +
                    exp(-((idx - 3f) * (idx - 3f)) / 14f) * 0.35f
            val wave = 0.35f + 0.65f * abs(
                sin((idx * 0.55f + phase * 1.9f).toDouble()).toFloat() *
                    sin((idx * 0.23f + phase * 0.8f + 1.3f).toDouble()).toFloat()
            )
            val h = if (flat) {
                maxHeight * 0.025f
            } else {
                (maxHeight * (0.04f + level * env * wave * energy)).coerceIn(1.5f, maxHeight)
            }
            val alpha = if (flat) 150 else (180 + 70 * level).toInt().coerceIn(150, 250)
            stroke.strokeWidth = barW
            stroke.color = a(if (i % 4 == 0) accent else primary, alpha)
            val xL = cx - gap * (idx - 0.5f)
            val xR = cx + gap * (idx - 0.5f)
            canvas.drawLine(xL, baselineY, xL, baselineY - h, stroke)
            canvas.drawLine(xR, baselineY, xR, baselineY - h, stroke)
        }
        // Minimal curved horizon arc under the bars.
        val arcR = halfWidth * 0.95f
        val gy = baselineY + arcR
        rect.set(cx - arcR, gy - arcR, cx + arcR, gy + arcR)
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeWidth = (maxHeight * 0.022f).coerceAtLeast(2f)
        stroke.color = a(primary, 130)
        canvas.drawArc(rect, 231f, 78f, false, stroke)
    }

    // --- Helpers ---

    private fun drawTiltedOval(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        angleDeg: Float,
        paint: Paint,
        color: Int,
        strokeW: Float
    ) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(angleDeg)
        rect.set(-rx, -ry, rx, ry)
        paint.pathEffect = null
        paint.strokeWidth = strokeW
        paint.color = color
        canvas.drawOval(rect, paint)
        canvas.restore()
    }

    private fun drawPolygon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        sides: Int,
        rotationDeg: Float,
        paint: Paint,
        color: Int,
        strokeW: Float
    ) {
        path.reset()
        val rot = Math.toRadians(rotationDeg.toDouble())
        for (i in 0 until sides) {
            val ang = rot + i * (2.0 * PI / sides)
            val x = cx + cos(ang).toFloat() * radius
            val y = cy + sin(ang).toFloat() * radius
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        paint.pathEffect = null
        paint.strokeWidth = strokeW
        paint.color = color
        canvas.drawPath(path, paint)
    }
}
