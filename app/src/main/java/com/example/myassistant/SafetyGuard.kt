package com.example.myassistant

import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

object SafetyGuard {

    private const val PREFS_NAME = "assistant_prefs"
    private const val KEY_SENSITIVE_KEYWORDS = "sensitive_keywords"

    val defaultKeywords = listOf(
        "send",
        "pay",
        "delete",
        "remove",
        "purchase",
        "buy",
        "transfer",
        "confirm",
        "post",
        "call",
        "submit"
    )

    fun getKeywords(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_SENSITIVE_KEYWORDS, null)
        return if (saved == null) {
            defaultKeywords
        } else {
            saved.split(",")
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
        }
    }

    fun saveKeywords(context: Context, keywords: List<String>) {
        val cleaned = keywords
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_SENSITIVE_KEYWORDS, cleaned.joinToString(",")).apply()
    }

    fun resetToDefaults(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_SENSITIVE_KEYWORDS).apply()
        return defaultKeywords
    }

    fun isSensitiveAction(context: Context, targetLabel: String): Boolean {
        val lower = targetLabel.trim().lowercase()
        val activeKeywords = getKeywords(context)
        return activeKeywords.any { keyword ->
            lower == keyword || lower.contains(keyword)
        }
    }

    suspend fun requestUserConfirmation(
        context: Context,
        actionDescription: String
    ): Boolean = withContext(Dispatchers.Main) {
        if (!Settings.canDrawOverlays(context)) {
            return@withContext false
        }

        suspendCancellableCoroutine { continuation ->
            val dialog = AlertDialog.Builder(context, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Confirm Assistant Action")
                .setMessage("Allow MyAndroidAssistant to $actionDescription?")
                .setCancelable(false)
                .setPositiveButton("Allow") { d, _ ->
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

            continuation.invokeOnCancellation {
                if (dialog.isShowing) dialog.dismiss()
            }

            dialog.show()
        }
    }
}
