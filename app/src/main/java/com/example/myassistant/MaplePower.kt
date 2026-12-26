package com.example.myassistant

import android.content.Context

/**
 * Global stop switch for Maple.
 * When stopped, Maple cancels running work, stops live voice and wake-word
 * listening, ignores new messages, and does not start itself again.
 * Starting the HUD again clears the flag.
 */
object MaplePower {
    private const val PREFS = "maple_power_prefs"
    private const val KEY_STOPPED = "stopped"

    fun isStopped(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_STOPPED, false)

    fun setStopped(context: Context, stopped: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_STOPPED, stopped)
            .apply()
    }
}
