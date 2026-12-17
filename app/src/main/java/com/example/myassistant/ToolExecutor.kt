package com.example.myassistant

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

object ToolExecutor {

    suspend fun executeTool(context: Context, name: String, argsJson: String): String {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            JSONObject()
        }

        return when (name) {
            "navigate_google_maps" -> {
                val dest = args.optString("destination")
                val ok = withContext(Dispatchers.Main) {
                    AppIntents.navigateGoogleMaps(context, dest)
                }
                delay(1500)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Launched Google Maps navigation to $dest. $screen"
                else "Failed to open Google Maps."
            }

            "open_app" -> {
                val pkg = args.optString("package_name")
                val ok = withContext(Dispatchers.Main) {
                    AppIntents.openApp(context, pkg)
                }
                delay(1600)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Opened $pkg. $screen"
                else "App package $pkg not installed."
            }

            "set_alarm" -> {
                val hour = args.optInt("hour", 7)
                val minute = args.optInt("minute", 0)
                val label = args.optString("label", "Assistant Alarm")
                val ok = withContext(Dispatchers.Main) {
                    AppIntents.setAlarm(context, hour, minute, label)
                }
                if (ok) "Alarm set for $hour:${minute.toString().padStart(2, '0')}."
                else "Could not set alarm."
            }

            "click_by_text" -> {
                val target = args.optString("text")
                if (SafetyGuard.isSensitiveAction(context, target)) {
                    val approved = SafetyGuard.requestUserConfirmation(context, target)
                    if (!approved) {
                        return "Action cancelled by user safety prompt for \"$target\"."
                    }
                }
                val clicked = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.clickByText(target) ?: false
                }
                delay(1200)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (clicked) "Clicked \"$target\". $screen"
                else "Could not find clickable element matching \"$target\". $screen"
            }

            "type_text" -> {
                val text = args.optString("text")
                val typed = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.typeIntoFocusedField(text) ?: false
                }
                delay(900)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (typed) "Typed \"$text\". $screen"
                else "No editable input field focused. $screen"
            }

            "swipe_up" -> {
                withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.swipeUp()
                }
                delay(1100)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                "Swiped up on screen. $screen"
            }

            "wait_and_read_screen" -> {
                val seconds = args.optInt("seconds", 2).coerceIn(1, 5)
                delay(seconds * 1000L)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                "Waited $seconds seconds. $screen"
            }

            "set_wake_word" -> {
                val newWord = args.optString("wake_word")
                if (newWord.isNotBlank()) {
                    ConversationManager.setWakeWord(context, newWord)
                    "Wake word updated to \"${ConversationManager.getWakeWord(context)}\"."
                } else {
                    "No wake word provided."
                }
            }

            else -> "Unknown tool: $name"
        }
    }
}
