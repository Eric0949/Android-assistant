package com.example.myassistant

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.widget.Toast

// On-device reflex commands and safe speech output for Local AI mode.
object OfflineCommandEngine {

    // Instant local actions: timers, flashlight, volume, apps, notes, battery/time, undo.
    // Glossary correction runs before every command match.
    suspend fun tryExecute(context: Context, rawQuery: String): String? {
        val query = VoiceGlossary.apply(context, rawQuery).trim()
        if (query.isEmpty()) return null
        // Personal Memory Vault voice helpers (remember, save note, recall, forget).
        MemoryVault.handleVoiceCommand(context, query)?.let { return it }
        // PH Scam Shield link and text scan. Never opens any link.
        ScamShield.handleCommand(context, query)?.let { return it }
        // Safety log summary and report export.
        SafetyReportManager.handleVoiceCommand(context, query)?.let { return it }
        return DualBrainRouter.tryReflex(context, query)
    }

    fun getBatteryStatus(context: Context): String {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level < 0 || scale <= 0) "unknown" else "${level * 100 / scale}%"
        } catch (ignored: Exception) {
            "unknown"
        }
    }

    // Speaks a reply. Honors SILENT mute and STEALTH preview hiding.
    fun speak(context: Context, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val behavior = MaplePersonaStore.getActiveModeBehavior()
        try {
            if (behavior.muteVoice || AIAvatar.silentMode) {
                Toast.makeText(context.applicationContext, "Reply ready", Toast.LENGTH_SHORT).show()
                return
            }
            if (behavior.hideMessagePreviews) {
                Toast.makeText(
                    context.applicationContext,
                    "Reply ready (hidden in Stealth mode)",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
        } catch (ignored: Exception) {
        }
        AIAvatar.speak(clean, context.applicationContext)
    }

    fun warmupTts(context: Context) {
        try {
            AIAvatar.init(context)
        } catch (ignored: Exception) {
        }
    }

    fun offlineHelpMessage(): String =
        "try \"open Spotify\", \"volume 40%\", \"flashlight on\", \"timer 5 minutes\", " +
            "\"set alarm 6:30 am\", \"what time is it\", \"battery\", \"remember that ...\", or \"undo that\"."
}
