package com.example.myassistant

import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

object SafetyGuard {

    private const val PREFS_NAME = "safety_prefs"
    private const val KEY_WORDS = "sensitive_keywords"

    val DEFAULT_KEYWORDS = listOf(
        "send", "pay", "delete", "remove", "purchase",
        "buy", "transfer", "confirm", "post", "call", "submit"
    )

    fun getKeywords(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_WORDS, null) ?: return DEFAULT_KEYWORDS
        return raw.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    }

    fun saveKeywords(context: Context, words: List<String>) {
        val cleaned = words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_WORDS, cleaned.joinToString(","))
            .apply()
    }

    fun resetToDefaults(context: Context) {
        saveKeywords(context, DEFAULT_KEYWORDS)
    }

    fun isSensitiveAction(context: Context, buttonText: String): Boolean {
        val lower = buttonText.trim().lowercase()
        return getKeywords(context).any { kw -> lower == kw || lower.contains(kw) }
    }

    suspend fun requestUserConfirmation(context: Context, actionLabel: String): Boolean {
        return requestOverlayDialog(
            context,
            "Confirm Assistant Action",
            "Allow assistant to tap \"$actionLabel\"?",
            "Allow"
        )
    }

    suspend fun requestOverlayDialog(
        context: Context,
        title: String,
        message: String,
        confirmLabel: String = "Allow"
    ): Boolean {
        if (!Settings.canDrawOverlays(context)) {
            return false
        }
        return suspendCancellableCoroutine { continuation ->
            Handler(Looper.getMainLooper()).post {
                val dialog = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(title)
                    .setMessage(message)
                    .setCancelable(false)
                    .setPositiveButton(confirmLabel) { d, _ ->
                        d.dismiss()
                        if (continuation.isActive) continuation.resume(true)
                    }
                    .setNegativeButton("Cancel") { d, _ ->
                        d.dismiss()
                        if (continuation.isActive) continuation.resume(false)
                    }
                    .create()

                val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }
                dialog.window?.setType(windowType)
                dialog.show()
            }
        }
    }
}
