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
