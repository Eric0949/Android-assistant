package com.example.myassistant

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

object ToolExecutor {

    suspend fun executeTool(context: Context, name: String, argsJson: String): String {
        val args = try { JSONObject(argsJson) } catch (_: Exception) { JSONObject() }

        return when (name) {
            "navigate_google_maps" -> {
                val dest = args.optString("destination")
                val ok = AppIntents.navigateGoogleMaps(context, dest)
                delay(1600)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Launched Google Maps navigation to $dest. $screen" else "Failed to open Google Maps."
            }
            "open_app" -> {
                val pkg = args.optString("package_name")
                val ok = withContext(Dispatchers.Main) { AppIntents.openApp(context, pkg) }
                delay(1600)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Opened $pkg. $screen" else "App \"$pkg\" not found."
            }
            "search_in_app" -> {
                val app = args.optString("app")
                val query = args.optString("query")
                val ok = withContext(Dispatchers.Main) { AppIntents.searchInApp(context, app, query) }
                delay(1800)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Searched \"$query\" in $app. $screen" else "Could not find app \"$app\"."
            }
            "close_app" -> {
                val appName = args.optString("app_name", "").trim()
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility inactive."
                if (appName.isNotEmpty()) {
                    withContext(Dispatchers.Main) { AppIntents.openApp(context, appName) }
                    delay(900)
                }
                val closed = svc.closeCurrentApp(true)
                if (closed) "Closed ${appName.ifEmpty { "current app" }}." else "Returned Home."
            }
            "media_control" -> MediaControllerHelper.controlMedia(context, args.optString("action", "toggle"))
            "set_alarm" -> {
                val h = args.optInt("hour", 7)
                val m = args.optInt("minute", 0)
                val ok = withContext(Dispatchers.Main) { AppIntents.setAlarm(context, h, m, args.optString("label", "Alarm")) }
                if (ok) "Alarm set for $h:${m.toString().padStart(2, '0')}." else "Could not set alarm."
            }
            "click_by_text" -> {
                val target = args.optString("text")
                if (SafetyGuard.isSensitiveAction(context, target) && !SafetyGuard.requestUserConfirmation(context, target)) {
                    return "Cancelled by user safety prompt for \"$target\"."
                }
                val clicked = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.clickByText(target) ?: false }
                delay(1100)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (clicked) "Clicked \"$target\". $screen" else "Could not find \"$target\". $screen"
            }
            "tap_xy" -> {
                val x = args.optDouble("x", 0.0).toFloat()
                val y = args.optDouble("y", 0.0).toFloat()
                val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.tapAtCoordinates(x, y) ?: false }
                delay(1000)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Tapped ($x, $y). $screen" else "Failed tap."
            }
            "drag_map_pin" -> {
                val dx = args.optDouble("dx", 0.0).toFloat()
                val dy = args.optDouble("dy", 0.0).toFloat()
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility inactive."
                val m = svc.resources.displayMetrics
                val cx = m.widthPixels / 2f; val cy = m.heightPixels / 2f
                withContext(Dispatchers.Main) { svc.dragOnScreen(cx, cy, cx - dx, cy - dy, 550) }
                delay(1000)
                "Dragged map by ($dx, $dy). ${svc.dumpScreenSnapshot()}"
            }
            "type_text" -> {
                val text = args.optString("text")
                val typed = AssistantAccessibilityService.instance?.typeTextFluidly(text) ?: false
                delay(600)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (typed) "Typed \"$text\". $screen" else "Typing stopped or no input field found. $screen"
            }
            "submit_search" -> {
                val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.submitSearchAction() ?: false }
                delay(1400)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""
                if (ok) "Submitted search. $screen" else "Press search button manually. $screen"
            }
            "go_back" -> {
                withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.navigateBack() }
                delay(900)
                "Navigated back. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""}"
            }
            "swipe_up" -> {
                withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.swipeUp() }
                delay(1000)
                "Swiped up. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""}"
            }
            "wait_and_read_screen" -> {
                val s = args.optInt("seconds", 2).coerceIn(1, 5)
                delay(s * 1000L)
                "Waited $s seconds. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot() ?: ""}"
            }
            "set_wake_word" -> {
                val w = args.optString("wake_word")
                if (w.isNotBlank()) {
                    ConversationManager.setWakeWord(context, w)
                    "Wake word updated to \"${ConversationManager.getWakeWord(context)}\"."
                } else "No wake word provided."
            }
            "remember_fact" -> {
                val fact = args.optString("fact")
                MemoryStore.addFact(context, fact)
                "Learned: \"$fact\"."
            }
            "save_custom_routine" -> {
                val trig = args.optString("trigger_phrase")
                val steps = args.optString("steps")
                MemoryStore.saveRoutine(context, trig, steps)
                "Saved routine \"$trig\" -> $steps."
            }
            "propose_code_upgrade" -> {
                GitHubSelfCoder.proposeCodeUpgrade(
                    context,
                    args.optString("file_path"),
                    args.optString("kotlin_code"),
                    args.optString("summary")
                )
            }
            else -> "Unknown tool: $name"
        }
    }
}
