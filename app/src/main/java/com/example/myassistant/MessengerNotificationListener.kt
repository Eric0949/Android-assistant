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

        fun resolveChatAppName(pkg: String): String? {
            val lower = pkg.lowercase()
            return when {
                lower == "com.facebook.orca" -> "Messenger"
                lower == "com.viber.voip" -> "Viber"
                lower == "com.google.android.apps.messaging" ||
                    lower == "com.samsung.android.messaging" ||
                    lower.contains("mms") ||
                    lower.contains("sms") -> "Messages"
                else -> null
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Maple is stopped: do not read messages or start the service.
        if (MaplePower.isStopped(this)) return
        val pkg = sbn?.packageName ?: return
        val appName = resolveChatAppName(pkg) ?: return
        if (sbn.isOngoing) return

        val extras = sbn.notification?.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val message = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim().orEmpty()

        if (sender.isBlank() || message.isBlank()) return
        if (sender.equals("Chat heads active", ignoreCase = true)) return
        // OTP and promo spam never wakes Maple or the HUD modes.
        if (ContextBriefingManager.isOtpOrPromo(sender, message)) return

        val fingerprint = "$appName|$sender|$message"
        val now = System.currentTimeMillis()
        if (fingerprint == lastFingerprint && now - lastTimestamp < 5000L) return
        lastFingerprint = fingerprint
        lastTimestamp = now

        // PH Scam Shield: flag suspicious links in incoming chat text. Never opens any link.
        val scam = ScamShield.scanText(message)
        val intent = Intent(this, FloatingAssistantService::class.java).apply {
            action = FloatingAssistantService.ACTION_INCOMING_MESSAGE
            putExtra(FloatingAssistantService.EXTRA_SENDER, sender)
            putExtra(FloatingAssistantService.EXTRA_MESSAGE, message)
            putExtra(FloatingAssistantService.EXTRA_APP_NAME, appName)
            if (scam.level != ScamShield.LEVEL_SAFE) {
                putExtra(FloatingAssistantService.EXTRA_SCAM_LEVEL, scam.level)
                putExtra(FloatingAssistantService.EXTRA_SCAM_WARNING, scam.warning)
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (ignored: Exception) {
        }
    }
}
