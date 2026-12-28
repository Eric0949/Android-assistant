package com.example.myassistant

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.cos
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

    fun isDesign(style: MapleAvatarStyle): Boolean = when (style) {
        MapleAvatarStyle.GLOWING_ORB,
        MapleAvatarStyle.ARC_REACTOR,
        MapleAvatarStyle.QUANTUM_RINGS,
        MapleAvatarStyle.NEURAL_NETWORK,
        MapleAvatarStyle.WARP_APERTURE -> true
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
        stroke.pathEffect = null
        when (mode) {
            MapleHudMode.STANDARD -> {
                // Outer ring plus 10 coils, inner ring, triangle core.
                stroke.strokeWidth = r * 0.035f
                stroke.color = a(primary, 200)
                canvas.drawCircle(cx, cy, r * 0.86f, stroke)
                val coil = RectF(cx - r * 0.70f, cy - r * 0.70f, cx + r * 0.70f, cy + r * 0.70f)
                stroke.strokeWidth = r * 0.12f
                stroke.color = a(primary, 225)
                for (i in 0 until 10) {
                    canvas.drawArc(coil, i * 36f + 90f - 7f, 14f, false, stroke)
                }
                stroke.strokeWidth = r * 0.028f
                stroke.color = a(highlight, 210)
                canvas.drawCircle(cx, cy, r * 0.50f, stroke)
                drawPolygon(canvas, cx, cy, r * 0.30f, 3, -90f, stroke, a(highlight, 240), r * 0.04f)
                fill.color = a(highlight, 240)
                canvas.drawCircle(cx, cy, r * 0.075f, fill)
            }
            MapleHudMode.STEALTH -> {
                // Stealth octagon shroud with a slit.
                drawPolygon(canvas, cx, cy, r * 0.80f, 8, 22.5f, stroke, a(primary, 190), r * 0.045f)
                stroke.strokeWidth = r * 0.04f
                stroke.color = a(primary, 160)
                canvas.drawLine(cx - r * 0.62f, cy, cx + r * 0.62f, cy, stroke)
                fill.color = Color.rgb(5, 15, 12)
                canvas.drawCircle(cx, cy, r * 0.15f, fill)
                stroke.strokeWidth = r * 0.035f
                stroke.color = a(primary, 220)
                canvas.drawCircle(cx, cy, r * 0.15f, stroke)
            }
            MapleHudMode.SILENT -> {
                // Hollow calm breathing ring.
                val breath = 1f + 0.035f * sin(phase.toDouble()).toFloat()
                stroke.strokeWidth = r * 0.04f
                stroke.color = a(primary, 200)
                canvas.drawCircle(cx, cy, r * 0.76f * breath, stroke)
                stroke.strokeWidth = r * 0.025f
                stroke.color = a(secondary, 190)
                canvas.drawCircle(cx, cy, r * 0.56f * breath, stroke)
                stroke.strokeWidth = r * 0.018f
                stroke.color = a(secondary, 130)
                canvas.drawCircle(cx, cy, r * 0.34f * breath, stroke)
                fill.color = a(primary, 240)
                canvas.drawCircle(cx, cy, r * 0.07f, fill)
            }
            MapleHudMode.AUTOPILOT -> {
                // 12-coil turbine plus gold outer ring.
                val coil = RectF(cx - r * 0.66f, cy - r * 0.66f, cx + r * 0.66f, cy + r * 0.66f)
                stroke.strokeWidth = r * 0.075f
                for (i in 0 until 12) {
                    stroke.color = a(if (i % 2 == 0) primary else secondary, 235)
                    canvas.drawArc(coil, i * 30f + 90f - 5f, 10f, false, stroke)
                }
                stroke.pathEffect = DashPathEffect(floatArrayOf(r * 0.16f, r * 0.09f), phase * 8f)
                stroke.strokeWidth = r * 0.035f
                stroke.color = a(secondary, 235)
                canvas.drawCircle(cx, cy, r * 0.94f, stroke)
                stroke.pathEffect = null
                drawPolygon(canvas, cx, cy, r * 0.26f, 3, -90f, stroke, a(highlight, 240), r * 0.045f)
                fill.color = a(secondary, 245)
                canvas.drawCircle(cx, cy, r * 0.085f, fill)
            }
        }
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
