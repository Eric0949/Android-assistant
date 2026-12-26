package com.example.myassistant

import android.content.Context

// The 4 Live HUD modes. SILENT is linked to Standby and is never stored as an active mode.
// bubbleScale = floating bubble size, voiceVolume = Maple voice output volume,
// autoBriefings = spoken morning / Bluetooth / low-battery briefings.
enum class MapleHudMode(
    val id: String,
    val label: String,
    val bubbleScale: Float,
    val voiceVolume: Float,
    val autoBriefings: Boolean
) {
    STANDARD("standard", "Standard", 1.00f, 1.00f, true),
    STEALTH("stealth", "Stealth", 0.78f, 0.30f, false),
    SILENT("silent", "Silent", 0.88f, 0.00f, false),
    AUTOPILOT("autopilot", "Autopilot", 1.05f, 1.00f, true);

    companion object {
        fun from(raw: String?): MapleHudMode =
            entries.firstOrNull { it.id.equals(raw?.trim().orEmpty(), ignoreCase = true) } ?: STANDARD
    }
}

object MapleHudModeStore {
    private const val PREFS = "maple_hud_mode_prefs"
    private const val KEY_ACTIVE = "active_hud_mode"

    @Volatile
    private var cached: MapleHudMode? = null

    // Active non-silent mode: STANDARD, STEALTH, or AUTOPILOT.
    fun active(context: Context): MapleHudMode {
        cached?.let { return it }
        val stored = MapleHudMode.from(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ACTIVE, MapleHudMode.STANDARD.id)
        )
        val clean = if (stored == MapleHudMode.SILENT) MapleHudMode.STANDARD else stored
        cached = clean
        return clean
    }

    fun setActive(context: Context, mode: MapleHudMode) {
        val clean = if (mode == MapleHudMode.SILENT) MapleHudMode.STANDARD else mode
        cached = clean
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACTIVE, clean.id)
            .apply()
    }

    // Standby/Silent mode morphs the HUD to SILENT; leaving standby restores the active mode.
    fun lookMode(context: Context, standby: Boolean): MapleHudMode =
        if (standby) MapleHudMode.SILENT else active(context)
}
