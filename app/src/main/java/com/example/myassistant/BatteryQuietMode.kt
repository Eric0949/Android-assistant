package com.example.myassistant

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

// Smart battery / temperature quiet mode.
// When the battery is low or the phone is hot, Maple goes to Silent mode.
object BatteryQuietMode {
    private const val PREFS = "maple_quiet_mode_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val LOW_BATTERY_PERCENT = 15
    private const val HOT_TEMP_C = 42.0

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    // Returns a short reason when Maple should go quiet, or null when it is fine.
    fun quietReason(context: Context): String? {
        if (!isEnabled(context)) return null
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return null
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
            val tempC = tempTenths / 10.0
            if (tempTenths > 0 && tempC >= HOT_TEMP_C) {
                "Phone is hot (${tempC.toInt()} C)"
            } else if (!charging && level >= 0 && scale > 0) {
                val pct = level * 100 / scale
                if (pct <= LOW_BATTERY_PERCENT) "Battery is low ($pct%)" else null
            } else {
                null
            }
        } catch (ignored: Exception) {
            null
        }
    }
}
