package com.example.myassistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Voice wave shapes for the Live HUD and the floating bubble. */
enum class WaveStyle(val id: String, val label: String) {
    AUTO_MODE("auto_mode", "Auto (Mode Sync)"),
    RIBBON_SINE("ribbon_sine", "Ribbon Sine Wave"),
    SPECTRUM_BARS("spectrum_bars", "Spectrum Bars"),
    BREATH_LINE("breath_line", "Breath Horizon"),
    RADAR_EQ("radar_eq", "Pilot Radar EQ"),
    HEARTBEAT_ECG("heartbeat_ecg", "Heartbeat ECG");

    companion object {
        fun from(raw: String?): WaveStyle {
            val key = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull {
                it.id == key || it.label.lowercase() == key || it.name.lowercase() == key
            } ?: when (key) {
                "auto", "wave", "mode" -> AUTO_MODE
                "sine", "ribbon", "ribbon_sine" -> RIBBON_SINE
                "bars", "bar", "spectrum", "ninja" -> SPECTRUM_BARS
                "breath", "calm" -> BREATH_LINE
                "radar", "pilot" -> RADAR_EQ
                "pulse", "heartbeat", "ecg", "heart" -> HEARTBEAT_ECG
                else -> AUTO_MODE
            }
        }
    }
}

/** Wave color palettes. AUTO_MODE follows the active HUD mode. */
enum class WaveColorTheme(
    val id: String,
    val label: String,
    val primaryHex: Int,
    val secondaryHex: Int,
    val highlightHex: Int
) {
    AUTO_MODE("auto_mode", "Auto (Mode Sync)", 0, 0, 0),
    ELECTRIC_CYAN(
        "cyan", "Electric Cyan",
        Color.parseColor("#22D3EE"), Color.parseColor("#67E8F9"), Color.parseColor("#FFFFFF")
    ),
    NEON_EMERALD(
        "emerald", "Neon Emerald",
        Color.parseColor("#10B981"), Color.parseColor("#6EE7B7"), Color.parseColor("#ECFDF5")
    ),
    SOLAR_GOLD(
        "gold", "Solar Gold",
        Color.parseColor("#FFAE19"), Color.parseColor("#FFD67A"), Color.parseColor("#FFF4D2")
    ),
    CYBER_VIOLET(
        "violet", "Cyber Violet",
        Color.parseColor("#A855F7"), Color.parseColor("#D8B4FE"), Color.parseColor("#F5F3FF")
    ),
    CRIMSON_PULSE(
        "red", "Crimson Pulse",
        Color.parseColor("#FF2D55"), Color.parseColor("#FB7185"), Color.parseColor("#FFE4E6")
    ),
    ICE_WHITE(
        "white", "Ice White",
        Color.parseColor("#BFE6FF"), Color.parseColor("#FFFFFF"), Color.parseColor("#FFFFFF")
    );

    companion object {
        fun from(raw: String?): WaveColorTheme {
            val key = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull {
                it.id == key || it.label.lowercase() == key || it.name.lowercase() == key
            } ?: when (key) {
                "auto", "mode" -> AUTO_MODE
                "cyan", "blue" -> ELECTRIC_CYAN
                "emerald", "green" -> NEON_EMERALD
                "gold", "amber", "yellow" -> SOLAR_GOLD
                "violet", "purple" -> CYBER_VIOLET
                "red", "crimson", "pink" -> CRIMSON_PULSE
                "white", "ice", "silver" -> ICE_WHITE
                else -> AUTO_MODE
            }
        }
    }
}

data class HudConfig(
    val waveStyle: WaveStyle = WaveStyle.AUTO_MODE,
    val theme: WaveColorTheme = WaveColorTheme.AUTO_MODE,
    val scale: Float = 1f,
    val glowIntensity: Float = 1f,
    val sensitivity: Float = 1f,
    val backdropAlpha: Int = 120,
    val waveOnlyMode: Boolean = false,
    val overlayWaveOnAvatar: Boolean = false,
    val showStatusLabel: Boolean = true,
    val bubbleWaveEnabled: Boolean = true
)

/**
 * Mode-synced voice wave renderer and settings store.
 * Settings are cached so the overlay can read them every frame.
 */
object HudVisualizer {
    const val PREFS_NAME = "hud_visualizer_prefs"
    private const val KEY_STYLE = "wave_style"
    private const val KEY_THEME = "wave_theme"
    private const val KEY_SCALE = "wave_scale"
    private const val KEY_GLOW = "wave_glow"
    private const val KEY_SENSITIVITY = "wave_sensitivity"
    private const val KEY_BACKDROP = "wave_backdrop_alpha"
    private const val KEY_WAVE_ONLY = "wave_only_mode"
    private const val KEY_OVERLAY_AVATAR = "overlay_wave_on_avatar"
    private const val KEY_SHOW_STATUS = "show_status_label"
    private const val KEY_BUBBLE_WAVE = "bubble_wave_enabled"

    const val SCALE_MIN = 0.6f
    const val SCALE_MAX = 1.4f
    const val GLOW_MIN = 0.2f
    const val GLOW_MAX = 1.5f
    const val SENSITIVITY_MIN = 0.5f
    const val SENSITIVITY_MAX = 2.2f
    const val BACKDROP_MIN = 0
    const val BACKDROP_MAX = 245

    @Volatile
    private var cached: HudConfig? = null

    private val pathA = Path()
    private val pathB = Path()
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val rect = RectF()

    fun config(context: Context): HudConfig {
        cached?.let { return it }
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val c = HudConfig(
            waveStyle = WaveStyle.from(p.getString(KEY_STYLE, WaveStyle.AUTO_MODE.id)),
            theme = WaveColorTheme.from(p.getString(KEY_THEME, WaveColorTheme.AUTO_MODE.id)),
            scale = p.getFloat(KEY_SCALE, 1f).coerceIn(SCALE_MIN, SCALE_MAX),
            glowIntensity = p.getFloat(KEY_GLOW, 1f).coerceIn(GLOW_MIN, GLOW_MAX),
            sensitivity = p.getFloat(KEY_SENSITIVITY, 1f).coerceIn(SENSITIVITY_MIN, SENSITIVITY_MAX),
            backdropAlpha = p.getInt(KEY_BACKDROP, 120).coerceIn(BACKDROP_MIN, BACKDROP_MAX),
            waveOnlyMode = p.getBoolean(KEY_WAVE_ONLY, false),
            overlayWaveOnAvatar = p.getBoolean(KEY_OVERLAY_AVATAR, false),
            showStatusLabel = p.getBoolean(KEY_SHOW_STATUS, true),
            bubbleWaveEnabled = p.getBoolean(KEY_BUBBLE_WAVE, true)
        )
        cached = c
        return c
    }

    private fun save(context: Context, config: HudConfig) {
        val clean = config.copy(
            scale = config.scale.coerceIn(SCALE_MIN, SCALE_MAX),
            glowIntensity = config.glowIntensity.coerceIn(GLOW_MIN, GLOW_MAX),
            sensitivity = config.sensitivity.coerceIn(SENSITIVITY_MIN, SENSITIVITY_MAX),
            backdropAlpha = config.backdropAlpha.coerceIn(BACKDROP_MIN, BACKDROP_MAX)
        )
        cached = clean
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_STYLE, clean.waveStyle.id)
            .putString(KEY_THEME, clean.theme.id)
            .putFloat(KEY_SCALE, clean.scale)
            .putFloat(KEY_GLOW, clean.glowIntensity)
            .putFloat(KEY_SENSITIVITY, clean.sensitivity)
            .putInt(KEY_BACKDROP, clean.backdropAlpha)
            .putBoolean(KEY_WAVE_ONLY, clean.waveOnlyMode)
            .putBoolean(KEY_OVERLAY_AVATAR, clean.overlayWaveOnAvatar)
            .putBoolean(KEY_SHOW_STATUS, clean.showStatusLabel)
            .putBoolean(KEY_BUBBLE_WAVE, clean.bubbleWaveEnabled)
            .apply()
    }

    fun setWaveStyle(context: Context, style: WaveStyle) {
        save(context, config(context).copy(waveStyle = style))
    }

    /** Replace all settings at once (for the settings UI). */
    fun updateConfig(context: Context, config: HudConfig) {
        save(context, config)
    }

    fun setTheme(context: Context, theme: WaveColorTheme) {
        save(context, config(context).copy(theme = theme))
    }

    fun setScale(context: Context, value: Float) {
        save(context, config(context).copy(scale = value))
    }

    fun setGlowIntensity(context: Context, value: Float) {
        save(context, config(context).copy(glowIntensity = value))
    }

    fun setSensitivity(context: Context, value: Float) {
        save(context, config(context).copy(sensitivity = value))
    }

    fun setBackdropAlpha(context: Context, value: Int) {
        save(context, config(context).copy(backdropAlpha = value))
    }

    fun setWaveOnlyMode(context: Context, enabled: Boolean) {
        save(context, config(context).copy(waveOnlyMode = enabled))
    }

    fun setOverlayWaveOnAvatar(context: Context, enabled: Boolean) {
        save(context, config(context).copy(overlayWaveOnAvatar = enabled))
    }

    fun setShowStatusLabel(context: Context, enabled: Boolean) {
        save(context, config(context).copy(showStatusLabel = enabled))
    }

    fun setBubbleWaveEnabled(context: Context, enabled: Boolean) {
        save(context, config(context).copy(bubbleWaveEnabled = enabled))
    }

    /** Mode-synced wave style when AUTO_MODE is active. */
    fun resolveStyle(config: HudConfig, mode: MapleHudMode): WaveStyle {
        if (config.waveStyle != WaveStyle.AUTO_MODE) return config.waveStyle
        return when (mode) {
            MapleHudMode.STEALTH -> WaveStyle.SPECTRUM_BARS
            MapleHudMode.SILENT -> WaveStyle.BREATH_LINE
            MapleHudMode.AUTOPILOT -> WaveStyle.RADAR_EQ
            MapleHudMode.STANDARD -> WaveStyle.RIBBON_SINE
        }
    }

    /** Returns primary, secondary and highlight colors for the current theme and mode. */
    fun palette(config: HudConfig, mode: MapleHudMode): IntArray {
        if (config.theme != WaveColorTheme.AUTO_MODE) {
            return intArrayOf(
                config.theme.primaryHex,
                config.theme.secondaryHex,
                config.theme.highlightHex
            )
        }
        return when (mode) {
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
                Color.parseColor("#FFFFFF"),
                Color.parseColor("#78E1FF")
            )
        }
    }

    /** Full-screen backdrop. Draw before the wave when the backdrop alpha is above zero. */
    fun drawBackdrop(canvas: Canvas, width: Float, height: Float, config: HudConfig): Boolean {
        val alpha = config.backdropAlpha.coerceIn(BACKDROP_MIN, BACKDROP_MAX)
        if (alpha <= 0) return false
        canvas.drawColor(Color.argb(alpha, 2, 5, 14))
        return true
    }

    /** Draws the active voice wave centered at cx, cy. */
    fun drawWave(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        mode: MapleHudMode,
        config: HudConfig,
        level: Float,
        phase: Float,
        responding: Boolean,
        thinking: Boolean
    ) {
        val style = resolveStyle(config, mode)
        val colors = palette(config, mode)
        val primary = colors[0]
        val secondary = colors[1]
        val highlight = colors[2]
        val r = radius * config.scale.coerceIn(SCALE_MIN, SCALE_MAX)
        val glow = config.glowIntensity.coerceIn(GLOW_MIN, GLOW_MAX)
        val energy = (level * config.sensitivity).coerceIn(0f, 1f)
        val speech = (if (responding) 0.35f else if (thinking) 0.2f else 0.12f) + energy * 0.65f
        val amp = speech.coerceIn(0.05f, 1f)
        val lowGlare = mode == MapleHudMode.STEALTH
        when (style) {
            WaveStyle.AUTO_MODE, WaveStyle.RIBBON_SINE ->
                drawRibbonSine(canvas, cx, cy, r, amp, phase, primary, secondary, highlight, glow)
            WaveStyle.SPECTRUM_BARS ->
                drawSpectrumBars(canvas, cx, cy, r, amp, phase, primary, secondary, glow, lowGlare)
            WaveStyle.BREATH_LINE ->
                drawBreathLine(canvas, cx, cy, r, amp, phase, primary, secondary, highlight, glow)
            WaveStyle.RADAR_EQ ->
                drawRadarEq(canvas, cx, cy, r, amp, phase, primary, secondary, highlight, glow)
            WaveStyle.HEARTBEAT_ECG ->
                drawHeartbeatEcg(canvas, cx, cy, r, amp, phase, primary, secondary, highlight, glow)
        }
    }

    /** Status label for the full-screen HUD. STEALTH always hides the text badge. */
    fun drawStatusLabel(
        canvas: Canvas,
        cx: Float,
        bottom: Float,
        mode: MapleHudMode,
        config: HudConfig,
        stateText: String
    ) {
        if (!config.showStatusLabel) return
        if (mode == MapleHudMode.STEALTH) return
        val colors = palette(config, mode)
        val size = (bottom * 0.022f).coerceIn(20f, 34f)
        textPaint.textSize = size
        textPaint.color = Color.argb(235, Color.red(colors[2]), Color.green(colors[2]), Color.blue(colors[2]))
        val label = if (stateText.isBlank()) mode.label.uppercase() else "${mode.label.uppercase()}  ·  ${stateText.uppercase()}"
        val y = (bottom - size * 1.4f).coerceAtLeast(size)
        canvas.drawText(label, cx, y, textPaint)
    }

    private fun alpha(color: Int, a: Int): Int =
        Color.argb(a.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun drawRibbonSine(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        amp: Float,
        phase: Float,
        primary: Int,
        secondary: Int,
        highlight: Int,
        glow: Float
    ) {
        val halfW = r * 1.12f
        val steps = 56
        val a = r * (0.10f + 0.36f * amp)
        pathA.reset()
        pathB.reset()
        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val x = cx - halfW + halfW * 2f * t
            val env = sin(PI * t.toDouble()).toFloat()
            val ang = t * PI.toFloat() * 2.1f
            val y1 = cy + (
                sin((ang * 1.15f + phase * 2.2f).toDouble()).toFloat() * 0.68f +
                    sin((ang * 2.2f - phase * 1.4f).toDouble()).toFloat() * 0.32f
                ) * a * env
            val y2 = cy + (
                sin((ang * 1.15f + phase * 2.2f + 1.35f).toDouble()).toFloat() * 0.55f
                ) * a * env * 0.86f
            if (i == 0) {
                pathA.moveTo(x, y1)
                pathB.moveTo(x, y2)
            } else {
                pathA.lineTo(x, y1)
                pathB.lineTo(x, y2)
            }
        }
        // Soft glow pass.
        linePaint.pathEffect = null
        linePaint.color = alpha(primary, (36 * glow).toInt().coerceIn(8, 90))
        linePaint.strokeWidth = r * 0.14f * (0.7f + 0.3f * glow)
        canvas.drawPath(pathA, linePaint)
        canvas.drawPath(pathB, linePaint)
        // Ribbon body.
        linePaint.color = alpha(primary, 225)
        linePaint.strokeWidth = r * 0.07f
        canvas.drawPath(pathA, linePaint)
        linePaint.color = alpha(secondary, 190)
        linePaint.strokeWidth = r * 0.045f
        canvas.drawPath(pathB, linePaint)
        // White core highlight.
        linePaint.color = alpha(highlight, 240)
        linePaint.strokeWidth = r * 0.028f
        canvas.drawPath(pathA, linePaint)
    }

    private fun drawSpectrumBars(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        amp: Float,
        phase: Float,
        primary: Int,
        secondary: Int,
        glow: Float,
        lowGlare: Boolean
    ) {
        val bars = if (lowGlare) 13 else 15
        val totalW = r * 2.0f
        val gap = totalW / bars
        val barW = gap * (if (lowGlare) 0.24f else 0.44f)
        val maxH = r * (0.24f + 0.62f * amp)
        val mid = (bars - 1) / 2f
        for (i in 0 until bars) {
            val dist = abs(i - mid) / mid
            val env = (1f - dist * 0.72f).coerceAtLeast(0.28f)
            val wobble = 0.35f + 0.65f * abs(sin((phase * 1.7f + i * 0.62f).toDouble()).toFloat())
            val h = maxH * env * wobble * 0.5f
            val left = cx - totalW / 2f + i * gap + (gap - barW) / 2f
            val color = if (i % 2 == 0) primary else secondary
            if (!lowGlare) {
                fillPaint.color = alpha(color, (34 * glow).toInt().coerceIn(8, 80))
                rect.set(left - barW * 0.5f, cy - h * 1.22f, left + barW * 1.5f, cy + h * 1.22f)
                canvas.drawRoundRect(rect, barW, barW, fillPaint)
            }
            fillPaint.color = alpha(color, if (lowGlare) 170 else 235)
            rect.set(left, cy - h, left + barW, cy + h)
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, fillPaint)
        }
    }

    private fun drawBreathLine(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        amp: Float,
        phase: Float,
        primary: Int,
        secondary: Int,
        highlight: Int,
        glow: Float
    ) {
        val halfW = r * 1.15f
        val breath = 0.72f + 0.28f * sin((phase * 1.05f).toDouble()).toFloat()
        val lift = r * (0.05f + 0.15f * amp) * breath
        val steps = 48
        pathA.reset()
        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val x = cx - halfW + halfW * 2f * t
            val d = (t - 0.5f) / 0.24f
            val bump = exp((-0.5f * d * d).toDouble()).toFloat()
            val y = cy - lift * bump
            if (i == 0) pathA.moveTo(x, y) else pathA.lineTo(x, y)
        }
        linePaint.pathEffect = null
        linePaint.color = alpha(primary, (48 * glow).toInt().coerceIn(10, 110))
        linePaint.strokeWidth = r * 0.09f
        canvas.drawPath(pathA, linePaint)
        linePaint.color = alpha(primary, 225)
        linePaint.strokeWidth = r * 0.03f
        canvas.drawPath(pathA, linePaint)
        linePaint.color = alpha(secondary, 150)
        linePaint.strokeWidth = r * 0.014f
        canvas.drawPath(pathA, linePaint)
        // Center ripple dot.
        fillPaint.color = alpha(highlight, 240)
        canvas.drawCircle(cx, cy - lift, r * 0.045f, fillPaint)
        val ripple = (phase * 0.22f) % 1f
        linePaint.color = alpha(primary, ((1f - ripple) * 130f).toInt().coerceIn(0, 150))
        linePaint.strokeWidth = r * 0.018f
        canvas.drawCircle(cx, cy - lift, r * (0.07f + ripple * 0.34f), linePaint)
    }

    private fun drawRadarEq(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        amp: Float,
        phase: Float,
        primary: Int,
        secondary: Int,
        highlight: Int,
        glow: Float
    ) {
        val ringR = r * 0.56f
        val rot = phase * 1.3f
        // Rotating dashed cockpit ring.
        linePaint.pathEffect = DashPathEffect(
            floatArrayOf(ringR * 0.16f, ringR * 0.11f),
            Math.toDegrees(rot.toDouble()).toFloat()
        )
        linePaint.color = alpha(primary, 215)
        linePaint.strokeWidth = r * 0.045f
        canvas.drawCircle(cx, cy, ringR, linePaint)
        linePaint.pathEffect = null
        // Radial equalizer bars around the ring.
        val bars = 24
        val barW = r * 0.032f
        linePaint.strokeWidth = barW
        for (i in 0 until bars) {
            val angle = rot + i * (2f * PI.toFloat() / bars)
            val wobble = 0.3f + 0.7f * abs(sin((i * 1.7f + phase * 2.1f).toDouble()).toFloat())
            val len = r * (0.05f + 0.26f * amp * wobble)
            val r1 = ringR * 1.10f
            val r2 = r1 + len
            val cs = cos(angle.toDouble()).toFloat()
            val sn = sin(angle.toDouble()).toFloat()
            linePaint.color = alpha(if (i % 2 == 0) primary else highlight, if (i % 2 == 0) 230 else 180)
            canvas.drawLine(cx + cs * r1, cy + sn * r1, cx + cs * r2, cy + sn * r2, linePaint)
        }
        // Gold cardinal ticks.
        linePaint.strokeWidth = r * 0.06f
        linePaint.color = alpha(secondary, 240)
        for (k in 0 until 4) {
            val angle = k * (PI.toFloat() / 2f)
            val cs = cos(angle.toDouble()).toFloat()
            val sn = sin(angle.toDouble()).toFloat()
            val r1 = ringR * 1.52f
            val r2 = ringR * 1.74f
            canvas.drawLine(cx + cs * r1, cy + sn * r1, cx + cs * r2, cy + sn * r2, linePaint)
        }
        // Crosshair wings.
        val innerR = ringR * 0.30f
        val wingR = ringR * 0.94f
        linePaint.strokeWidth = r * 0.02f
        linePaint.color = alpha(primary, 150)
        canvas.drawLine(cx - wingR, cy, cx - innerR, cy, linePaint)
        canvas.drawLine(cx + innerR, cy, cx + wingR, cy, linePaint)
        canvas.drawLine(cx, cy - wingR, cx, cy - innerR, linePaint)
        canvas.drawLine(cx, cy + innerR, cx, cy + wingR, linePaint)
        // Glow halo and center dot.
        fillPaint.color = alpha(primary, (38 * glow).toInt().coerceIn(8, 90))
        canvas.drawCircle(cx, cy, ringR * 1.08f, fillPaint)
        fillPaint.color = alpha(highlight, 250)
        canvas.drawCircle(cx, cy, r * 0.055f, fillPaint)
        linePaint.strokeWidth = r * 0.018f
        linePaint.color = alpha(secondary, 220)
        canvas.drawCircle(cx, cy, r * 0.11f, linePaint)
    }

    private fun ecgPulse(d: Float): Float {
        val peak = exp((-0.5 * (d / 0.010).toDouble() * (d / 0.010).toDouble())).toFloat()
        val dip = exp((-0.5 * ((d - 0.022) / 0.010).toDouble() * ((d - 0.022) / 0.010).toDouble())).toFloat()
        val bump = exp((-0.5 * ((d + 0.055) / 0.022).toDouble() * ((d + 0.055) / 0.022).toDouble())).toFloat()
        val tWave = exp((-0.5 * ((d - 0.09) / 0.028).toDouble() * ((d - 0.09) / 0.028).toDouble())).toFloat()
        return -peak * 1.0f + dip * 0.32f - bump * 0.16f + tWave * 0.22f
    }

    private fun drawHeartbeatEcg(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        amp: Float,
        phase: Float,
        primary: Int,
        secondary: Int,
        highlight: Int,
        glow: Float
    ) {
        val halfW = r * 1.15f
        val steps = 72
        val pulsePos = ((phase * 0.28f) % 1f) * 1.35f - 0.18f
        val h = r * (0.22f + 0.55f * amp)
        pathA.reset()
        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val x = cx - halfW + halfW * 2f * t
            val y = cy + ecgPulse(t - pulsePos) * h
            if (i == 0) pathA.moveTo(x, y) else pathA.lineTo(x, y)
        }
        linePaint.pathEffect = null
        linePaint.color = alpha(primary, (52 * glow).toInt().coerceIn(10, 120))
        linePaint.strokeWidth = r * 0.10f
        canvas.drawPath(pathA, linePaint)
        linePaint.color = alpha(primary, 235)
        linePaint.strokeWidth = r * 0.034f
        canvas.drawPath(pathA, linePaint)
        linePaint.color = alpha(highlight, 220)
        linePaint.strokeWidth = r * 0.014f
        canvas.drawPath(pathA, linePaint)
        // Traveling pulse dot.
        val dotT = pulsePos.coerceIn(0f, 1f)
        val dotX = cx - halfW + halfW * 2f * dotT
        val dotY = cy + ecgPulse(dotT - pulsePos) * h
        fillPaint.color = alpha(secondary, 240)
        canvas.drawCircle(dotX, dotY, r * 0.045f, fillPaint)
        fillPaint.color = alpha(highlight, 250)
        canvas.drawCircle(dotX, dotY, r * 0.022f, fillPaint)
    }
}
