package com.example.myassistant

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.util.Calendar

// Auto-Mode Choreography: switches HUD modes from real phone signals.
// Bluetooth/headset -> AUTOPILOT, late night/DND -> SILENT,
// quiet ringer/private app -> STEALTH, home Wi-Fi idle -> STANDARD.
object AutoModeChoreographer {
    private const val PREFS = "maple_auto_mode_prefs"
    private const val KEY_ENABLED = "auto_mode_enabled"
    private const val KEY_MANUAL_AT = "last_manual_mode_at"
    private const val KEY_BT = "bt_connected"
    private const val KEY_FG = "foreground_package"
    private const val MANUAL_HOLD_MS = 10 * 60 * 1000L

    private val privatePackages = listOf(
        "com.facebook.orca", "com.viber.voip", "messaging", "mms", "sms",
        "bank", "bdo", "bpi", "gcash", "maya", "paypal", "unionbank", "metrobank"
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    // Manual mode switches pause automatic choreography for a short time.
    fun noteManualMode(context: Context) {
        prefs(context).edit().putLong(KEY_MANUAL_AT, System.currentTimeMillis()).apply()
    }

    fun noteBluetooth(context: Context, connected: Boolean) {
        prefs(context).edit().putBoolean(KEY_BT, connected).apply()
    }

    fun noteForeground(context: Context, pkg: String) {
        if (pkg.isNotBlank()) prefs(context).edit().putString(KEY_FG, pkg).apply()
    }

    private fun isWifiConnected(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (ignored: Exception) {
            false
        }
    }

    private fun isQuietOrPrivate(context: Context, fgPkg: String): Boolean {
        val lower = fgPkg.lowercase()
        if (privatePackages.any { lower.contains(it) }) return true
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return true
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (cur * 100 / max <= 10) return true
            }
        } catch (ignored: Exception) {
        }
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) {
                return true
            }
        } catch (ignored: Exception) {
            // DND access not granted: skip this signal.
        }
        return false
    }

    // Returns the desired mode, or null to keep the current one.
    fun desiredMode(context: Context): MapleHudMode? {
        if (!isEnabled(context)) return null
        val p = prefs(context)
        if (System.currentTimeMillis() - p.getLong(KEY_MANUAL_AT, 0L) < MANUAL_HOLD_MS) return null
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (hour >= 22 || hour < 6) return MapleHudMode.SILENT
        if (p.getBoolean(KEY_BT, false)) return MapleHudMode.AUTOPILOT
        val fg = p.getString(KEY_FG, "").orEmpty()
        if (isQuietOrPrivate(context, fg)) return MapleHudMode.STEALTH
        if (isWifiConnected(context)) return MapleHudMode.STANDARD
        return null
    }
}
