package com.example.myassistant

import android.content.Context
import android.graphics.Color

enum class HudColorPreset(
    val id: String,
    val label: String,
    val primaryHex: Int,
    val secondaryHex: Int,
    val highlightHex: Int
) {
    GOLD(
        id = "gold",
        label = "Gold-Amber",
        primaryHex = Color.parseColor("#FFAE19"),
        secondaryHex = Color.parseColor("#EA580C"),
        highlightHex = Color.parseColor("#FFF4D2")
    ),
    CRIMSON(
        id = "crimson",
        label = "Ultron Crimson",
        primaryHex = Color.parseColor("#EF4444"),
        secondaryHex = Color.parseColor("#F59E0B"),
        highlightHex = Color.parseColor("#FFE4E6")
    ),
    CYAN(
        id = "cyan",
        label = "Arc Cyan",
        primaryHex = Color.parseColor("#06B6D4"),
        secondaryHex = Color.parseColor("#3B82F6"),
        highlightHex = Color.parseColor("#E0F2FE")
    ),
    EMERALD(
        id = "emerald",
        label = "Emerald Matrix",
        primaryHex = Color.parseColor("#10B981"),
        secondaryHex = Color.parseColor("#06B6D4"),
        highlightHex = Color.parseColor("#D1FAE5")
    ),
    VIOLET(
        id = "violet",
        label = "Violet Pulse",
        primaryHex = Color.parseColor("#A855F7"),
        secondaryHex = Color.parseColor("#EC4899"),
        highlightHex = Color.parseColor("#F3E8FF")
    )
}

enum class HudDisplayStyle(val id: String, val label: String) {
    HEXAGRAM("hexagram", "Hexagram Core"),
    NEURAL_SPHERE("sphere", "Neural Sphere"),
    ORBITAL_RINGS("rings", "Orbital Rings"),
    MINIMAL_CORE("minimal", "Minimal Core")
}

enum class ModeColorPreset(val id: String, val label: String, val rgb: Int) {
    DEFAULT("default", "Siri Default", Color.rgb(10, 132, 255)),
    CRIMSON("crimson", "Crimson", Color.rgb(255, 45, 85)),
    AMBER("amber", "Amber", Color.rgb(255, 170, 20)),
    CYAN("cyan", "Cyan", Color.rgb(30, 190, 235)),
    EMERALD("emerald", "Emerald", Color.rgb(30, 200, 120)),
    VIOLET("violet", "Violet", Color.rgb(168, 85, 247)),
    ROSE("rose", "Rose", Color.rgb(255, 105, 160)),
    SLATE("slate", "Slate Gray", Color.rgb(130, 150, 178)),
    ICE("ice", "Ice Blue", Color.rgb(120, 170, 220)),
    SMOKE("smoke", "Smoke", Color.rgb(150, 140, 130))
}

enum class ModeMark(val id: String, val label: String) {
    SLASH("slash", "Slash"),
    BAR("bar", "Bar"),
    DOT("dot", "Dot"),
    NONE("none", "None")
}

/** Stealth and silent mode look settings. Cached so the HUD can read them every frame. */
object ModeLookStore {
    private const val PREFS_NAME = "maple_mode_look_prefs"
    private const val KEY_STEALTH_COLOR = "stealth_color"
    private const val KEY_STEALTH_MARK = "stealth_mark"
    private const val KEY_SILENT_COLOR = "silent_color"
    private const val KEY_SILENT_MARK = "silent_mark"
    private const val KEY_NORMAL_COLOR = "normal_color"
    private const val KEY_NORMAL_MARK = "normal_mark"

    @Volatile var stealthColor: Int = ModeColorPreset.CRIMSON.rgb
        private set
    @Volatile var stealthMark: ModeMark = ModeMark.SLASH
        private set
    @Volatile var silentColor: Int = ModeColorPreset.SLATE.rgb
        private set
    @Volatile var silentMark: ModeMark = ModeMark.BAR
        private set
    @Volatile var normalColor: Int = ModeColorPreset.DEFAULT.rgb
        private set
    @Volatile var normalMark: ModeMark = ModeMark.NONE
        private set

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        stealthColor = colorOf(prefs.getString(KEY_STEALTH_COLOR, null), ModeColorPreset.CRIMSON)
        stealthMark = markOf(prefs.getString(KEY_STEALTH_MARK, null), ModeMark.SLASH)
        silentColor = colorOf(prefs.getString(KEY_SILENT_COLOR, null), ModeColorPreset.SLATE)
        silentMark = markOf(prefs.getString(KEY_SILENT_MARK, null), ModeMark.BAR)
        normalColor = colorOf(prefs.getString(KEY_NORMAL_COLOR, null), ModeColorPreset.DEFAULT)
        normalMark = markOf(prefs.getString(KEY_NORMAL_MARK, null), ModeMark.NONE)
    }

    fun getNormalColor(context: Context): ModeColorPreset = presetOf(prefs(context).getString(KEY_NORMAL_COLOR, null), ModeColorPreset.DEFAULT)
    fun getNormalMark(context: Context): ModeMark = markOf(prefs(context).getString(KEY_NORMAL_MARK, null), ModeMark.NONE)

    fun setNormalColor(context: Context, preset: ModeColorPreset) {
        prefs(context).edit().putString(KEY_NORMAL_COLOR, preset.id).apply()
        normalColor = preset.rgb
    }

    fun setNormalMark(context: Context, mark: ModeMark) {
        prefs(context).edit().putString(KEY_NORMAL_MARK, mark.id).apply()
        normalMark = mark
    }

    /** True when the user has not chosen a normal mode color. */
    fun isNormalDefault(): Boolean = normalColor == ModeColorPreset.DEFAULT.rgb

    fun getStealthColor(context: Context): ModeColorPreset = presetOf(prefs(context).getString(KEY_STEALTH_COLOR, null), ModeColorPreset.CRIMSON)
    fun getSilentColor(context: Context): ModeColorPreset = presetOf(prefs(context).getString(KEY_SILENT_COLOR, null), ModeColorPreset.SLATE)
    fun getStealthMark(context: Context): ModeMark = markOf(prefs(context).getString(KEY_STEALTH_MARK, null), ModeMark.SLASH)
    fun getSilentMark(context: Context): ModeMark = markOf(prefs(context).getString(KEY_SILENT_MARK, null), ModeMark.BAR)

    fun setStealthColor(context: Context, preset: ModeColorPreset) {
        prefs(context).edit().putString(KEY_STEALTH_COLOR, preset.id).apply()
        stealthColor = preset.rgb
    }

    fun setSilentColor(context: Context, preset: ModeColorPreset) {
        prefs(context).edit().putString(KEY_SILENT_COLOR, preset.id).apply()
        silentColor = preset.rgb
    }

    fun setStealthMark(context: Context, mark: ModeMark) {
        prefs(context).edit().putString(KEY_STEALTH_MARK, mark.id).apply()
        stealthMark = mark
    }

    fun setSilentMark(context: Context, mark: ModeMark) {
        prefs(context).edit().putString(KEY_SILENT_MARK, mark.id).apply()
        silentMark = mark
    }

    /** Mix a color toward white (amount 0..1) and scale brightness (1 = keep). */
    fun tone(rgb: Int, white: Float, brightness: Float): Int {
        val r = (Color.red(rgb) + (255 - Color.red(rgb)) * white) * brightness
        val g = (Color.green(rgb) + (255 - Color.green(rgb)) * white) * brightness
        val b = (Color.blue(rgb) + (255 - Color.blue(rgb)) * white) * brightness
        return Color.rgb(r.coerceIn(0f, 255f).toInt(), g.coerceIn(0f, 255f).toInt(), b.coerceIn(0f, 255f).toInt())
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun presetOf(raw: String?, fallback: ModeColorPreset): ModeColorPreset =
        ModeColorPreset.entries.firstOrNull { it.id == raw } ?: fallback

    private fun colorOf(raw: String?, fallback: ModeColorPreset): Int = presetOf(raw, fallback).rgb

    private fun markOf(raw: String?, fallback: ModeMark): ModeMark =
        ModeMark.entries.firstOrNull { it.id == raw } ?: fallback
}

object HudThemeStore {
    private const val PREFS_NAME = "hud_prefs"
    private const val KEY_COLOR = "hud_color"
    private const val KEY_STYLE = "hud_style"
    private const val KEY_SHOW_PROJECTOR = "hud_projector"

    fun getColorPreset(context: Context): HudColorPreset {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_COLOR, HudColorPreset.GOLD.id)
        return HudColorPreset.values().firstOrNull { it.id == saved } ?: HudColorPreset.GOLD
    }

    fun setColorPreset(context: Context, preset: HudColorPreset) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_COLOR, preset.id)
            .apply()
    }

    fun getDisplayStyle(context: Context): HudDisplayStyle {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_STYLE, HudDisplayStyle.HEXAGRAM.id)
        return HudDisplayStyle.values().firstOrNull { it.id == saved } ?: HudDisplayStyle.HEXAGRAM
    }

    fun setDisplayStyle(context: Context, style: HudDisplayStyle) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_STYLE, style.id)
            .apply()
    }

    fun isProjectorEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHOW_PROJECTOR, true)
    }

    fun setProjectorEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SHOW_PROJECTOR, enabled)
            .apply()
    }
}
