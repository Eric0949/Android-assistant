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
        } catch (ignored: Exception) {
            JSONObject()
        }

        return when (name) {
            "open_and_read_chat" -> {
                val appName = args.optString("app_name", "Messenger").trim().ifEmpty { "Messenger" }
                val sender = args.optString("sender").trim()
                val svc = AssistantAccessibilityService.instance
                    ?: return "Accessibility service inactive."
                withContext(Dispatchers.Main) {
                    AppIntents.openApp(context, appName)
                }
                delay(1400)
                if (sender.isNotBlank()) {
                    withContext(Dispatchers.Main) {
                        svc.clickByTextOrDesc(sender)
                    }
                    delay(1100)
                }
                val thread = svc.readChatThread(20)
                "Visible $appName chat with $sender:\n$thread"
            }

            "send_chat_reply" -> {
                val replyText = args.optString("reply_text").trim()
                val forceSend = args.optString("send_now", "true").equals("true", ignoreCase = true)
                val svc = AssistantAccessibilityService.instance
                    ?: return "Accessibility service inactive."
                withContext(Dispatchers.Main) {
                    svc.focusChatInputBox()
                }
                delay(350)
                val typed = svc.typeTextFluidly(replyText)
                delay(450)
                val shouldSend = typed && (forceSend || StyleMemoryStore.isAutoReplyEnabled(context))
                val sent = if (shouldSend) {
                    withContext(Dispatchers.Main) {
                        svc.tapSendButtonSmart()
                    }
                } else {
                    false
                }
                delay(500)
                if (sent) {
                    "Sent reply: $replyText"
                } else {
                    "Drafted reply: $replyText"
                }
            }

            "analyze_active_maps_route" -> {
                val svc = AssistantAccessibilityService.instance
                    ?: return "Accessibility service inactive."
                withContext(Dispatchers.Main) {
                    svc.clickByTextOrDesc("Route options", "Alternate routes", "Overview", "Directions")
                }
                delay(550)
                withContext(Dispatchers.Main) {
                    svc.selectMotorcycleRouteInPlace(avoidTolls = true)
                }
                delay(450)
                svc.readActiveGoogleMapsRoutes()
            }

            "pick_maps_route_in_place" -> {
                val hint = args.optString("route_hint").trim()
                val svc = AssistantAccessibilityService.instance
                    ?: return "Accessibility service inactive."
                val picked = withContext(Dispatchers.Main) {
                    svc.selectGoogleMapsRouteInPlace(hint)
                }
                delay(550)
                if (picked) {
                    withContext(Dispatchers.Main) {
                        svc.clickByTextOrDesc("Start", "Go", "Resume")
                    }
                    delay(450)
                    "Switched active Maps route to $hint without reopening Maps. ${svc.readActiveGoogleMapsRoutes()}"
                } else {
                    "Could not tap route $hint directly. ${svc.readActiveGoogleMapsRoutes()}"
                }
            }

            "switch_to_motorcycle_route" -> {
                val svc = AssistantAccessibilityService.instance
                    ?: return "Accessibility service inactive."
                val ok = withContext(Dispatchers.Main) {
                    svc.selectMotorcycleRouteInPlace(avoidTolls = true)
                }
                delay(450)
                val status = svc.readActiveGoogleMapsRoutes()
                if (ok) {
                    "Switched Maps to Two-wheeler motorcycle route (tolls avoided). $status"
                } else {
                    "Two-wheeler tab not visible yet; open Directions or Overview in Maps. $status"
                }
            }

            "swipe_screen" -> {
                val dir = args.optString("direction", "up")
                val ok = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.swipeDirection(dir) == true
                }
                delay(750)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(25).orEmpty()
                if (ok) "Swiped $dir. $screen" else "Swipe failed."
            }

            "long_press_xy" -> {
                val x = args.optString("x").toFloatOrNull() ?: args.optDouble("x", 0.0).toFloat()
                val y = args.optString("y").toFloatOrNull() ?: args.optDouble("y", 0.0).toFloat()
                val ok = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.longPressAt(x, y) == true
                }
                delay(850)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(25).orEmpty()
                if (ok) "Long-pressed ($x, $y). $screen" else "Long-press failed."
            }

            "system_action" -> {
                val act = args.optString("action")
                val ok = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.performSystemAction(act) == true
                }
                delay(750)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(25).orEmpty()
                if (ok) "Ran $act. $screen" else "Could not run $act."
            }

            "resume_last_activity", "play_last_netflix" -> {
                val category = if (name == "play_last_netflix") {
                    "netflix"
                } else {
                    args.optString("category", "any").lowercase().trim()
                }
                val day = args.optString("day", "yesterday")
                val found = WatchHistoryStore.findLastItem(context, category, day)
                    ?: return "No saved $category activity found yet."

                val (title, pkg) = found
                val svc = AssistantAccessibilityService.instance
                when {
                    pkg.contains("netflix", ignoreCase = true) -> {
                        withContext(Dispatchers.Main) { AppIntents.searchInApp(context, "Netflix", title) }
                        delay(1700)
                        withContext(Dispatchers.Main) { svc?.clickByTextOrDesc(title) == true }
                        delay(1200)
                        withContext(Dispatchers.Main) { svc?.clickByTextOrDesc("Resume", "Play") == true }
                    }
                    pkg.contains("youtube", ignoreCase = true) -> {
                        withContext(Dispatchers.Main) { AppIntents.searchInApp(context, "YouTube", title) }
                        delay(1700)
                        withContext(Dispatchers.Main) { svc?.clickByTextOrDesc(title) == true }
                    }
                    else -> {
                        withContext(Dispatchers.Main) { AppIntents.openApp(context, pkg) }
                        delay(1200)
                        val clickedDirectly = withContext(Dispatchers.Main) {
                            svc?.clickByTextOrDesc(title) == true
                        }
                        if (!clickedDirectly) {
                            withContext(Dispatchers.Main) {
                                svc?.clickByTextOrDesc("Search or type web address", "Search") == true
                            }
                            delay(600)
                            if (svc?.typeTextFluidly(title) == true) {
                                withContext(Dispatchers.Main) { svc.submitSearchAction() }
                            }
                        }
                    }
                }
                delay(1000)
                "Reopened $title ($category). ${svc?.dumpScreenSnapshot(25).orEmpty()}"
            }

            "change_maps_destination_on_screen" -> {
                val newDest = args.optString("destination").trim()
                val svc = AssistantAccessibilityService.instance
                    ?: return "Accessibility service inactive."
                withContext(Dispatchers.Main) {
                    svc.clickByTextOrDesc(
                        "Search along route", "Add stop", "Exit navigation", "Exit", "Close"
                    )
                }
                delay(850)
                withContext(Dispatchers.Main) {
                    svc.clickByTextOrDesc("Search here", "Choose destination", "Search")
                }
                delay(650)
                if (svc.typeTextFluidly(newDest)) {
                    withContext(Dispatchers.Main) { svc.submitSearchAction() }
                }
                delay(1500)
                withContext(Dispatchers.Main) {
                    svc.clickByTextOrDesc(newDest, "Directions", "Add stop")
                }
                delay(1200)
                withContext(Dispatchers.Main) {
                    svc.selectMotorcycleRouteInPlace(avoidTolls = true)
                }
                delay(450)
                withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Start") }
                delay(900)
                "Updated Google Maps motorcycle destination on screen to $newDest. ${svc.dumpScreenSnapshot(25)}"
            }

            "read_screen" -> {
                val max = args.optString("max_items").toIntOrNull() ?: 25
                AssistantAccessibilityService.instance?.dumpScreenSnapshot(max) ?: "Accessibility inactive."
            }

            "navigate_google_maps" -> {
                val dest = args.optString("destination")
                val ok = AppIntents.navigateGoogleMaps(context, dest)
                delay(1600)
                val svc = AssistantAccessibilityService.instance
                withContext(Dispatchers.Main) {
                    svc?.selectMotorcycleRouteInPlace(avoidTolls = true)
                }
                delay(450)
                val screen = svc?.dumpScreenSnapshot(25) ?: ""
                if (ok) "Launched Google Maps motorcycle navigation to $dest. $screen" else "Failed to open Google Maps."
            }

            "open_app" -> {
                val pkg = args.optString("package_name")
                val ok = withContext(Dispatchers.Main) { AppIntents.openApp(context, pkg) }
                delay(1600)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(25) ?: ""
                if (ok) "Opened $pkg. $screen" else "App $pkg not found."
            }

            "search_in_app" -> {
                val app = args.optString("app")
                val query = args.optString("query")
                val ok = withContext(Dispatchers.Main) { AppIntents.searchInApp(context, app, query) }
                delay(1800)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(25) ?: ""
                if (ok) "Searched $query in $app. $screen" else "Could not find app $app."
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
                val ok = withContext(Dispatchers.Main) {
                    AppIntents.setAlarm(context, h, m, args.optString("label", "Alarm"))
                }
                if (ok) "Alarm set for $h:${m.toString().padStart(2, '0')}." else "Could not set alarm."
            }

            "click_by_text" -> {
                val target = args.optString("text")
                if (SafetyGuard.isSensitiveAction(context, target) &&
                    !SafetyGuard.requestUserConfirmation(context, target)
                ) {
                    return "Cancelled by user safety prompt for $target."
                }
                val clicked = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.clickByTextOrDesc(target) == true
                }
                delay(1100)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(25) ?: ""
                if (clicked) "Clicked $target. $screen" else "Could not find $target. $screen"
            }

            "tap_xy" -> {
                val x = args.optString("x").toFloatOrNull() ?: args.optDouble("x", 0.0).toFloat()
                val y = args.optString("y").toFloatOrNull() ?: args.optDouble("y", 0.0).toFloat()
                val ok = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.tapAtCoordinates(x, y) == true
                }
                delay(1000)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(25) ?: ""
                if (ok) "Tapped ($x, $y). $screen" else "Failed tap."
            }

            "drag_map_pin" -> {
                val dx = args.optString("dx").toFloatOrNull() ?: args.optDouble("dx", 0.0).toFloat()
                val dy = args.optString("dy").toFloatOrNull() ?: args.optDouble("dy", 0.0).toFloat()
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility inactive."
                val (liveW, liveH) = svc.getLiveScreenSize()
                val cx = liveW / 2f
                val cy = liveH / 2f
                withContext(Dispatchers.Main) { svc.dragOnScreen(cx, cy, cx - dx, cy - dy, 550) }
                delay(1000)
                "Dragged map by ($dx, $dy). ${svc.dumpScreenSnapshot(25)}"
            }

            "type_text" -> {
                val text = args.optString("text")
                val typed = AssistantAccessibilityService.instance?.typeTextFluidly(text) == true
                delay(600)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(25) ?: ""
                if (typed) "Typed $text. $screen" else "No input field found. $screen"
            }

            "submit_search" -> {
                val ok = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.submitSearchAction() == true
                }
                delay(1400)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(25) ?: ""
                if (ok) "Submitted search. $screen" else "Press search button manually. $screen"
            }

            "go_back" -> {
                withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.navigateBack() }
                delay(900)
                "Navigated back. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot(25) ?: ""}"
            }

            "swipe_up" -> {
                withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.swipeUp() }
                delay(1000)
                "Swiped up. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot(25) ?: ""}"
            }

            "wait_and_read_screen" -> {
                val s = (args.optString("seconds").toIntOrNull() ?: args.optInt("seconds", 2)).coerceIn(1, 5)
                delay(s * 1000L)
                "Waited $s seconds. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot(25) ?: ""}"
            }

            "set_wake_word" -> {
                val w = args.optString("wake_word")
                if (w.isNotBlank()) {
                    ConversationManager.setWakeWord(context, w)
                    "Wake word updated to ${ConversationManager.getWakeWord(context)}."
                } else {
                    "No wake word provided."
                }
            }

            "remember_fact" -> {
                val fact = args.optString("fact")
                MemoryStore.addFact(context, fact)
                "Learned: $fact."
            }

            "save_custom_routine" -> {
                val trig = args.optString("trigger_phrase")
                val steps = args.optString("steps")
                MemoryStore.saveRoutine(context, trig, steps)
                "Saved routine $trig -> $steps."
            }

            else -> "Unknown tool: $name"
        }
    }
}
