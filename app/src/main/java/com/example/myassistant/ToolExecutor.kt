package com.example.myassistant

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object ToolExecutor {

    suspend fun executeTool(context: Context, name: String, argsJson: String): String {
        val args = try {
            JSONObject(argsJson)
        } catch (ignored: Exception) {
            JSONObject()
        }

        return when (name) {
            // Media & web search
            "generate_image" -> executeGenerateImage(context, args)
            "web_search_and_compare" -> executeWebSearchAndCompare(context, args)
            "media_control" -> MediaControllerHelper.controlMedia(context, args.optString("action", "toggle"))

            // Chat & messaging
            "open_and_read_chat" -> executeOpenAndReadChat(context, args)
            "send_chat_reply" -> executeSendChatReply(args, context)

            // Maps & navigation
            "analyze_active_maps_route" -> executeAnalyzeActiveMapsRoute()
            "pick_maps_route_in_place" -> executePickMapsRouteInPlace(args)
            "switch_to_motorcycle_route" -> executeSwitchToMotorcycleRoute()
            "change_maps_destination_on_screen" -> executeChangeMapsDestinationOnScreen(args)
            "navigate_google_maps" -> executeNavigateGoogleMaps(context, args)
            "drag_map_pin" -> executeDragMapPin(args)

            // Screen inspection & gestures
            "read_screen" -> executeReadScreen(args)
            "wait_and_read_screen" -> executeWaitAndReadScreen(args)
            "click_by_text" -> executeClickByText(context, args)
            "tap_xy" -> executeTapXy(args)
            "long_press_xy" -> executeLongPressXy(args)
            "swipe_screen" -> executeSwipeScreen(args)
            "swipe_up" -> executeSwipeUp()
            "type_text" -> executeTypeText(args)
            "submit_search" -> executeSubmitSearch()
            "go_back" -> executeGoBack()
            "system_action" -> executeSystemAction(args)

            // Apps & routines
            "open_app" -> executeOpenApp(context, args)
            "search_in_app" -> executeSearchInApp(context, args)
            "close_app" -> executeCloseApp(context, args)
            "resume_last_activity", "play_last_netflix" -> executeResumeLastActivity(context, name, args)
            "set_alarm" -> executeSetAlarm(context, args)
            "set_wake_word" -> executeSetWakeWord(context, args)
            "remember_fact" -> executeRememberFact(context, args)
            "save_custom_routine" -> executeSaveCustomRoutine(context, args)

            else -> "Unknown tool: $name"
        }
    }

    // Media & web search

    private suspend fun executeGenerateImage(context: Context, args: JSONObject): String {
        val prompt = args.optString("prompt").trim()
        if (prompt.isEmpty()) return "No image prompt provided."
        ChatUiBridge.addUser("Generate image: $prompt")
        val (bmp, caption) = RichMediaHelper.generateImageBitmap(context, prompt)
        ChatUiBridge.addAssistant(caption, bitmap = bmp)
        if (bmp != null) {
            withContext(Dispatchers.Main) {
                val intent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                context.startActivity(intent)
            }
            return "Generated image and displayed it in Maple chat: $prompt"
        }
        return caption
    }

    private suspend fun executeWebSearchAndCompare(context: Context, args: JSONObject): String {
        val query = args.optString("query").trim()
        if (query.isEmpty()) return "No search query provided."
        val prefs = context.getSharedPreferences("llm_prefs", Context.MODE_PRIVATE)
        val primaryUrl = prefs.getString("base_url", "").orEmpty()
        val primaryKey = prefs.getString("api_key", "").orEmpty().trim()
        val savedModel = prefs.getString("model", LlmClient.DEFAULT_MODEL)
            .orEmpty()
            .trim()
            .removePrefix("models/")
            .ifBlank { LlmClient.DEFAULT_MODEL }
        val apiKey = if (primaryKey.isNotBlank() && (primaryUrl.isBlank() || primaryUrl.contains("googleapis"))) {
            primaryKey
        } else {
            ApiPoolManager.getAllEndpoints(context)
                .firstOrNull { it.baseUrl.contains("googleapis") && it.apiKey.isNotBlank() }
                ?.apiKey ?: primaryKey
        }
        if (apiKey.isBlank()) return "Missing Google AI Studio key in API Pool."

        return withContext(Dispatchers.IO) {
            val host = "generativelanguage" + ".googleapis.com"
            val prompt = "Search the live web in the Philippines (PHP prices when relevant) and answer clearly. " +
                "If comparing products, compare price, key specs, pros, cons, and best pick: $query"
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                .put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))

            val queue = mutableListOf(savedModel, "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash")
            val tried = mutableSetOf<String>()
            var discoveredAdded = false
            var lastErr = "Live web search failed with HTTP 404."

            while (queue.isNotEmpty()) {
                val candidateModel = queue.removeAt(0).trim().removePrefix("models/")
                if (candidateModel.isEmpty() || !tried.add(candidateModel)) continue
                val endpoint = "https://$host/v1beta/models/$candidateModel:generateContent?key=$apiKey"
                try {
                    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json")
                        connectTimeout = 10000
                        readTimeout = 25000
                        doOutput = true
                    }
                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) {
                        lastErr = "Live web search failed with HTTP $code ($candidateModel)."
                        if (code == 404 && !discoveredAdded) {
                            discoveredAdded = true
                            LlmClient.findWorkingGenerateContentModel(apiKey)?.let { found ->
                                if (!tried.contains(found)) queue.add(0, found)
                            }
                            continue
                        }
                        if (code == 404) continue
                        return@withContext lastErr
                    }
                    val candidate = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                    val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
                    val answer = buildString {
                        if (parts != null) {
                            for (i in 0 until parts.length()) {
                                append(parts.optJSONObject(i)?.optString("text").orEmpty())
                            }
                        }
                    }.trim()
                    val chunks = candidate?.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
                    val urls = mutableListOf<String>()
                    if (chunks != null) {
                        for (i in 0 until chunks.length()) {
                            val uri = chunks.optJSONObject(i)?.optJSONObject("web")?.optString("uri").orEmpty()
                            if (uri.isNotBlank() && !urls.contains(uri) && urls.size < 4) urls.add(uri)
                        }
                    }
                    val formatted = if (urls.isEmpty()) answer else "$answer\nSources: ${urls.joinToString(" ")}"
                    ChatUiBridge.addUser(query)
                    ChatUiBridge.addAssistant(
                        answer,
                        links = RichMediaHelper.extractLinksFromReply(query, formatted)
                    )
                    return@withContext formatted
                } catch (e: Exception) {
                    lastErr = "Live web search error: ${e.message ?: "network issue"}"
                }
            }
            lastErr
        }
    }

    // Chat & messaging

    private suspend fun executeOpenAndReadChat(context: Context, args: JSONObject): String {
        val appName = args.optString("app_name", "Messenger").trim().ifEmpty { "Messenger" }
        val sender = args.optString("sender").trim()
        val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
        withContext(Dispatchers.Main) { AppIntents.openApp(context, appName) }
        delay(1400)
        if (sender.isNotBlank()) {
            withContext(Dispatchers.Main) { svc.clickByTextOrDesc(sender) }
            delay(1100)
        }
        return "Visible $appName chat with $sender:\n${svc.readChatThread(20)}"
    }

    private suspend fun executeSendChatReply(args: JSONObject, context: Context): String {
        val replyText = args.optString("reply_text").trim()
        val forceSend = args.optString("send_now", "true").equals("true", ignoreCase = true)
        val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
        withContext(Dispatchers.Main) { svc.focusChatInputBox() }
        delay(350)
        val typed = svc.typeTextFluidly(replyText)
        delay(450)
        val sent = if (typed && (forceSend || StyleMemoryStore.isAutoReplyEnabled(context))) {
            withContext(Dispatchers.Main) { svc.tapSendButtonSmart() }
        } else false
        delay(500)
        return if (sent) "Sent reply: $replyText" else "Drafted reply: $replyText"
    }

    // Maps & navigation

    private suspend fun executeAnalyzeActiveMapsRoute(): String {
        val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
        withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Route options", "Alternate routes", "Overview", "Directions") }
        delay(550)
        svc.selectMotorcycleRouteInPlace(avoidTolls = true)
        delay(450)
        return svc.readActiveGoogleMapsRoutes()
    }

    private suspend fun executePickMapsRouteInPlace(args: JSONObject): String {
        val hint = args.optString("route_hint").trim()
        val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
        val picked = withContext(Dispatchers.Main) { svc.selectGoogleMapsRouteInPlace(hint) }
        delay(550)
        return if (picked) {
            withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Start", "Go", "Resume") }
            delay(450)
            "Switched active Maps route to $hint without reopening Maps. ${svc.readActiveGoogleMapsRoutes()}"
        } else {
            "Could not tap route $hint directly. ${svc.readActiveGoogleMapsRoutes()}"
        }
    }

    private suspend fun executeSwitchToMotorcycleRoute(): String {
        val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
        val ok = svc.selectMotorcycleRouteInPlace(avoidTolls = true)
        delay(450)
        val status = svc.readActiveGoogleMapsRoutes()
        return if (ok) "Switched Maps to Two-wheeler motorcycle route (tolls avoided). $status"
        else "Two-wheeler tab not visible yet; open Directions or Overview in Maps. $status"
    }

    private suspend fun executeChangeMapsDestinationOnScreen(args: JSONObject): String {
        val newDest = args.optString("destination").trim()
        val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
        withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Search along route", "Add stop", "Exit navigation", "Exit", "Close") }
        delay(850)
        withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Search here", "Choose destination", "Search") }
        delay(650)
        if (svc.typeTextFluidly(newDest)) {
            withContext(Dispatchers.Main) { svc.submitSearchAction() }
        }
        delay(1500)
        withContext(Dispatchers.Main) { svc.clickByTextOrDesc(newDest, "Directions", "Add stop") }
        delay(1200)
        svc.selectMotorcycleRouteInPlace(avoidTolls = true)
        delay(450)
        withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Start") }
        delay(900)
        return "Updated Google Maps motorcycle destination on screen to $newDest. ${svc.dumpScreenSnapshot(60)}"
    }

    private suspend fun executeNavigateGoogleMaps(context: Context, args: JSONObject): String {
        val dest = args.optString("destination")
        val ok = AppIntents.navigateGoogleMaps(context, dest)
        delay(1600)
        val svc = AssistantAccessibilityService.instance
        svc?.selectMotorcycleRouteInPlace(avoidTolls = true)
        delay(450)
        val screen = svc?.dumpScreenSnapshot(60) ?: ""
        return if (ok) "Launched Google Maps motorcycle navigation to $dest. $screen" else "Failed to open Google Maps."
    }

    private suspend fun executeDragMapPin(args: JSONObject): String {
        val dx = args.optString("dx").toFloatOrNull() ?: args.optDouble("dx", 0.0).toFloat()
        val dy = args.optString("dy").toFloatOrNull() ?: args.optDouble("dy", 0.0).toFloat()
        val svc = AssistantAccessibilityService.instance ?: return "Accessibility inactive."
        val (liveW, liveH) = svc.getLiveScreenSize()
        val cx = liveW / 2f
        val cy = liveH / 2f
        withContext(Dispatchers.Main) { svc.dragOnScreen(cx, cy, cx - dx, cy - dy, 550) }
        delay(1000)
        return "Dragged map by ($dx, $dy). ${svc.dumpScreenSnapshot(60)}"
    }

    // Screen inspection & gestures

    private fun executeReadScreen(args: JSONObject): String {
        val max = args.optString("max_items").toIntOrNull() ?: 60
        return AssistantAccessibilityService.instance?.dumpScreenSnapshot(max) ?: "Accessibility inactive."
    }

    private suspend fun executeWaitAndReadScreen(args: JSONObject): String {
        val s = (args.optString("seconds").toIntOrNull() ?: args.optInt("seconds", 2)).coerceIn(1, 5)
        delay(s * 1000L)
        return "Waited $s seconds. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""}"
    }

    private suspend fun executeClickByText(context: Context, args: JSONObject): String {
        val target = args.optString("text")
        if (SafetyGuard.isSensitiveAction(context, target) && !SafetyGuard.requestUserConfirmation(context, target)) {
            return "Cancelled by user safety prompt for $target."
        }
        val clicked = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.clickByTextOrDesc(target) == true }
        delay(1100)
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
        return if (clicked) "Clicked $target. $screen" else "Could not find $target. $screen"
    }

    private suspend fun executeTapXy(args: JSONObject): String {
        val x = args.optString("x").toFloatOrNull() ?: args.optDouble("x", 0.0).toFloat()
        val y = args.optString("y").toFloatOrNull() ?: args.optDouble("y", 0.0).toFloat()
        val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.tapAtCoordinates(x, y) == true }
        delay(1000)
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
        return if (ok) "Tapped ($x, $y). $screen" else "Failed tap."
    }

    private suspend fun executeLongPressXy(args: JSONObject): String {
        val x = args.optString("x").toFloatOrNull() ?: args.optDouble("x", 0.0).toFloat()
        val y = args.optString("y").toFloatOrNull() ?: args.optDouble("y", 0.0).toFloat()
        val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.longPressAt(x, y) == true }
        delay(850)
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
        return if (ok) "Long-pressed ($x, $y). $screen" else "Long-press failed."
    }

    private suspend fun executeSwipeScreen(args: JSONObject): String {
        val dir = args.optString("direction", "up")
        val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.swipeDirection(dir) == true }
        delay(750)
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
        return if (ok) "Swiped $dir. $screen" else "Swipe failed."
    }

    private suspend fun executeSwipeUp(): String {
        withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.swipeUp() }
        delay(1000)
        return "Swiped up. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""}"
    }

    private suspend fun executeTypeText(args: JSONObject): String {
        val text = args.optString("text")
        val typed = AssistantAccessibilityService.instance?.typeTextFluidly(text) == true
        delay(600)
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
        return if (typed) "Typed $text. $screen" else "No input field found. $screen"
    }

    private suspend fun executeSubmitSearch(): String {
        val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.submitSearchAction() == true }
        delay(1400)
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
        return if (ok) "Submitted search. $screen" else "Press search button manually. $screen"
    }

    private suspend fun executeGoBack(): String {
        withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.navigateBack() }
        delay(900)
        return "Navigated back. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""}"
    }

    private suspend fun executeSystemAction(args: JSONObject): String {
        val act = args.optString("action")
        val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.performSystemAction(act) == true }
        delay(750)
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
        return if (ok) "Ran $act. $screen" else "Could not run $act."
    }

    // Apps & routines

    private suspend fun executeOpenApp(context: Context, args: JSONObject): String {
        val targetApp = args.optString("package_name")
        val ok = withContext(Dispatchers.Main) { AppIntents.openApp(context, targetApp) }
        delay(1600)
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
        return if (ok) "Opened $targetApp. $screen" else "App $targetApp not found."
    }

    private suspend fun executeSearchInApp(context: Context, args: JSONObject): String {
        val app = args.optString("app")
        val query = args.optString("query")
        val ok = withContext(Dispatchers.Main) { AppIntents.searchInApp(context, app, query) }
        delay(1800)
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
        return if (ok) "Searched $query in $app. $screen" else "Could not find app $app."
    }

    private suspend fun executeCloseApp(context: Context, args: JSONObject): String {
        val appName = args.optString("app_name", "").trim()
        val svc = AssistantAccessibilityService.instance ?: return "Accessibility inactive."
        if (appName.isNotEmpty()) {
            withContext(Dispatchers.Main) { AppIntents.openApp(context, appName) }
            delay(900)
        }
        return if (svc.closeCurrentApp(true)) "Closed ${appName.ifEmpty { "current app" }}." else "Returned Home."
    }

    private suspend fun executeResumeLastActivity(context: Context, name: String, args: JSONObject): String {
        val category = if (name == "play_last_netflix") "netflix" else args.optString("category", "any").lowercase().trim()
        val found = WatchHistoryStore.findLastItem(context, category, args.optString("day", "yesterday"))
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
                val clicked = withContext(Dispatchers.Main) { svc?.clickByTextOrDesc(title) == true }
                if (!clicked) {
                    withContext(Dispatchers.Main) { svc?.clickByTextOrDesc("Search or type web address", "Search") == true }
                    delay(600)
                    if (svc?.typeTextFluidly(title) == true) {
                        withContext(Dispatchers.Main) { svc.submitSearchAction() }
                    }
                }
            }
        }
        delay(1000)
        return "Reopened $title ($category). ${svc?.dumpScreenSnapshot(60).orEmpty()}"
    }

    private suspend fun executeSetAlarm(context: Context, args: JSONObject): String {
        val h = args.optInt("hour", 7)
        val m = args.optInt("minute", 0)
        val ok = withContext(Dispatchers.Main) { AppIntents.setAlarm(context, h, m, args.optString("label", "Alarm")) }
        return if (ok) "Alarm set for $h:${m.toString().padStart(2, '0')}." else "Could not set alarm."
    }

    private fun executeSetWakeWord(context: Context, args: JSONObject): String {
        val w = args.optString("wake_word")
        return if (w.isNotBlank()) {
            ConversationManager.setWakeWord(context, w)
            "Wake word updated to ${ConversationManager.getWakeWord(context)}."
        } else "No wake word provided."
    }

    private fun executeRememberFact(context: Context, args: JSONObject): String {
        val fact = args.optString("fact")
        MemoryStore.addFact(context, fact)
        return "Learned: $fact."
    }

    private fun executeSaveCustomRoutine(context: Context, args: JSONObject): String {
        val trig = args.optString("trigger_phrase")
        val steps = args.optString("steps")
        MemoryStore.saveRoutine(context, trig, steps)
        return "Saved routine $trig -> $steps."
    }
}
