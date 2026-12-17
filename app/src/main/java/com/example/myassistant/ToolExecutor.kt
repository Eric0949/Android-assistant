package com.example.myassistant

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object ToolExecutor {

    suspend fun execute(context: Context, call: ToolCall): String {
        val service = AssistantAccessibilityService.instance
        val args = call.arguments

        return when (call.name) {
            "navigate_google_maps" -> withContext(Dispatchers.Main) {
                val destination = args.optString("destination", "")
                if (destination.isBlank()) {
                    "Missing destination."
                } else {
                    AppIntents.navigateGoogleMaps(context, destination)
                    "Started navigation to $destination in Google Maps."
                }
            }

            "open_app" -> {
                val pkg = args.optString("package_name", "")
                val opened = withContext(Dispatchers.Main) {
                    AppIntents.openApp(context, pkg)
                }
                if (!opened) {
                    "App $pkg is not installed."
                } else {
                    delay(1800)
                    val snapshot = withContext(Dispatchers.Main) {
                        service?.dumpScreenSnapshot() ?: "App opened."
                    }
                    "Opened $pkg. $snapshot"
                }
            }

            "wait_and_read_screen" -> {
                val waitMs = args.optLong("wait_ms", 1200L).coerceIn(300L, 5000L)
                delay(waitMs)
                withContext(Dispatchers.Main) {
                    service?.dumpScreenSnapshot()
                        ?: "Accessibility Service is not enabled."
                }
            }

            "set_alarm" -> withContext(Dispatchers.Main) {
                val hour = args.optInt("hour", 7)
                val minutes = args.optInt("minutes", 0)
                val msg = args.optString("message", "AI Assistant Alarm")
                AppIntents.setAlarm(context, hour, minutes, msg)
                "Alarm set for %02d:%02d.".format(hour, minutes)
            }

            "click_by_text" -> {
                val text = args.optString("text", "")
                if (service == null) {
                    return "Accessibility Service is not enabled."
                }

                if (SafetyGuard.isSensitiveAction(context, text)) {
                    val approved = SafetyGuard.requestUserConfirmation(
                        context = context,
                        actionDescription = "tap '$text'"
                    )
                    if (!approved) {
                        return "Action cancelled by user: refused to tap '$text'."
                    }
                }

                val clicked = withContext(Dispatchers.Main) {
                    service.clickByText(text)
                }
                if (!clicked) {
                    "Could not find clickable element '$text'."
                } else {
                    delay(900)
                    val snapshot = withContext(Dispatchers.Main) {
                        service.dumpScreenSnapshot()
                    }
                    "Clicked '$text'. $snapshot"
                }
            }

            "type_text" -> {
                val text = args.optString("text", "")
                if (service == null) {
                    return "Accessibility Service is not enabled."
                }
                val typed = withContext(Dispatchers.Main) {
                    service.typeIntoFocusedField(text)
                }
                if (!typed) {
                    "No focused or editable text field found. Tap a search or message input box first."
                } else {
                    delay(600)
                    val snapshot = withContext(Dispatchers.Main) {
                        service.dumpScreenSnapshot()
                    }
                    "Typed '$text'. $snapshot"
                }
            }

            "swipe_up" -> {
                if (service == null) {
                    return "Accessibility Service is not enabled."
                }
                withContext(Dispatchers.Main) {
                    service.swipeUp()
                }
                delay(700)
                val snapshot = withContext(Dispatchers.Main) {
                    service.dumpScreenSnapshot()
                }
                "Swiped up on screen. $snapshot"
            }

            else -> "Unknown tool: ${call.name}"
        }
    }
}
