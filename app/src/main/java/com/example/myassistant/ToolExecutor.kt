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
                delay(1600)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Launched Google Maps navigation to $dest. $screen"
                else "Failed to open Google Maps."
            }

            "open_app" -> {
                val pkgOrName = args.optString("package_name")
                val ok = withContext(Dispatchers.Main) {
                    AppIntents.openApp(context, pkgOrName)
                }
                delay(1600)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Opened $pkgOrName. $screen"
                else "App \"$pkgOrName\" not found on device."
            }

            "search_in_app" -> {
                val app = args.optString("app")
                val query = args.optString("query")
                val ok = withContext(Dispatchers.Main) {
                    AppIntents.searchInApp(context, app, query)
                }
                delay(1800)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Searched \"$query\" in $app. $screen"
                else "Could not find app \"$app\"."
            }

            "close_app" -> {
                val appName = args.optString("app_name", "").trim()
                val svc = AssistantAccessibilityService.instance
                    ?: return "Accessibility service inactive."

                if (appName.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        AppIntents.openApp(context, appName)
                    }
                    delay(900)
                }
                val closed = svc.closeCurrentApp(forceSwipeRecents = true)
                if (closed) "Closed ${appName.ifEmpty { "the current app" }}."
                else "Returned to Home screen."
            }

            "media_control" -> {
                val action = args.optString("action", "toggle")
                MediaControllerHelper.controlMedia(context, action)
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
                delay(1100)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (clicked) "Clicked \"$target\". $screen"
                else "Could not find clickable element matching \"$target\". $screen"
            }

            "tap_xy" -> {
                val x = args.optDouble("x", 0.0).toFloat()
                val y = args.optDouble("y", 0.0).toFloat()
                val ok = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.tapAtCoordinates(x, y) ?: false
                }
                delay(1000)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Tapped at ($x, $y). $screen"
                else "Failed to tap ($x, $y)."
            }

            "drag_map_pin" -> {
                val dx = args.optDouble("dx", 0.0).toFloat()
                val dy = args.optDouble("dy", 0.0).toFloat()
                val svc = AssistantAccessibilityService.instance
                    ?: return "Accessibility service inactive."
                val metrics = svc.resources.displayMetrics
                val cx = metrics.widthPixels / 2f
                val cy = metrics.heightPixels / 2f
                withContext(Dispatchers.Main) {
                    svc.dragOnScreen(cx, cy, cx - dx, cy - dy, 550)
                }
                delay(1000)
                val screen = svc.dumpScreenSnapshot()
                "Dragged map view by ($dx, $dy) to move center pin. $screen"
            }

            "type_text" -> {
                val text = args.optString("text")
                val typed = AssistantAccessibilityService.instance?.typeTextFluidly(text) ?: false
                delay(700)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (typed) "Typed \"$text\" fluidly. $screen"
                else "No editable input field found. $screen"
            }

            "submit_search" -> {
                val ok = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.submitSearchAction() ?: false
                }
                delay(1400)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Submitted search. $screen"
                else "Could not submit IME search; try tapping a Search button on screen. $screen"
            }

            "go_back" -> {
                withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.navigateBack()
                }
                delay(900)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                "Navigated back. $screen"
            }

            "swipe_up" -> {
                withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.swipeUp()
                }
                delay(1000)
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
