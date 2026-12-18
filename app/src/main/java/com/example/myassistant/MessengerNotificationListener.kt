package com.example.myassistant

import android.app.Notification
import android.content.Intent
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class MessengerNotificationListener : NotificationListenerService() {

    companion object {
        private var lastFingerprint = ""
        private var lastTimestamp = 0L
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg != "com.facebook.orca") return
        if (sbn.isOngoing) return

        val extras = sbn.notification?.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val message = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim().orEmpty()

        if (sender.isBlank() || message.isBlank()) return
        if (sender.equals("Chat heads active", ignoreCase = true)) return

        val fingerprint = "$sender|$message"
        val now = System.currentTimeMillis()
        if (fingerprint == lastFingerprint && now - lastTimestamp < 5000L) return
        lastFingerprint = fingerprint
        lastTimestamp = now

        val intent = Intent(this, FloatingAssistantService::class.java).apply {
            action = FloatingAssistantService.ACTION_INCOMING_MESSAGE
            putExtra(FloatingAssistantService.EXTRA_SENDER, sender)
            putExtra(FloatingAssistantService.EXTRA_MESSAGE, message)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {
        }
    }
}
