package com.example.myassistant

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock

object AppIntents {

    const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"
    const val PKG_MESSENGER = "com.facebook.orca"
    const val PKG_TIKTOK = "com.zhiliaoapp.musically"

    fun navigateGoogleMaps(context: Context, destination: String) {
        val uri = Uri.parse("google.navigation:q=${Uri.encode(destination)}")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(PKG_GOOGLE_MAPS)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openApp(context: Context, packageName: String): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
        return if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            true
        } else {
            false
        }
    }

    fun setAlarm(context: Context, hour: Int, minutes: Int, message: String = "AI Assistant Alarm") {
        val alarmIntent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minutes)
            putExtra(AlarmClock.EXTRA_MESSAGE, message)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(alarmIntent)
    }
}
