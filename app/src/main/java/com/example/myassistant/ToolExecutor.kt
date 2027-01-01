package com.example.myassistant

import android.content.Context
import android.content.Intent
import android.util.Log
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

object ToolExecutor {

    // Tracks a chat reply that was drafted but not yet sent, so a later
    // "yes" / "send it" confirmation can tap Send without relying on the model.
    @Volatile
    var pendingChatDraft: String? = null
    @Volatile
    var pendingChatDraftAtMs: Long = 0L
    @Volatile
    var pendingChatDraftPackage: String = ""
    @Volatile
    var pendingChatDraftWindowId: Int = -1

    // Called with the draft text when a preview card should show, or null to hide it.
    @Volatile
    var draftPreviewListener: ((String?) -> Unit)? = null

    fun clearPendingChatDraft() {
        pendingChatDraft = null
        pendingChatDraftAtMs = 0L
        pendingChatDraftPackage = ""
        pendingChatDraftWindowId = -1
        draftPreviewListener?.invoke(null)
    }

    // Replaces the draft text after a tone change, keeping the same target screen.
    fun updatePendingDraftText(newText: String) {
        val clean = newText.trim()
        if (clean.isEmpty() || pendingChatDraft == null) return
        pendingChatDraft = clean
        pendingChatDraftAtMs = System.currentTimeMillis()
        draftPreviewListener?.invoke(clean)
    }

    private fun rememberPendingDraft(svc: AssistantAccessibilityService, replyText: String, nowMs: Long) {
        pendingChatDraft = replyText
        pendingChatDraftAtMs = nowMs
        pendingChatDraftPackage = svc.currentForegroundPackage()
            .ifEmpty { AssistantAccessibilityService.lastForegroundPackage }
        pendingChatDraftWindowId = try {
            svc.rootInActiveWindow?.windowId ?: -1
        } catch (ignored: Exception) {
            -1
        }
        draftPreviewListener?.invoke(replyText)
    }

    // The saved draft can only be sent on the same app screen where it was typed.
    fun pendingDraftMatchesForeground(svc: AssistantAccessibilityService): Boolean {
        val savedPkg = pendingChatDraftPackage
        if (savedPkg.isNotBlank()) {
            val fg = svc.currentForegroundPackage().ifEmpty { AssistantAccessibilityService.lastForegroundPackage }
            if (fg.isBlank() || fg != savedPkg) return false
        }
        val savedWin = pendingChatDraftWindowId
        if (savedWin >= 0) {
            val cur = try {
                svc.rootInActiveWindow?.windowId ?: -1
            } catch (ignored: Exception) {
                -1
            }
            if (cur >= 0 && cur != savedWin) return false
        }
        return true
    }

    private class CommandCancelledException : Exception()

    // Ring buffer of the last 5 tool decisions (input + output) for diagnosis.
    private val recentDecisions = ArrayDeque<String>(6)
    fun recentDecisionSummary(): String = recentDecisions.joinToString(" || ")

    suspend fun executeTool(context: Context, name: String, argsJson: String): String {
        val start = System.currentTimeMillis()
        Log.d("MapleTiming", "executeTool $name start args=${argsJson.take(300)}")
        if (CommandCancel.isCancelled()) return "Cancelled by the user. The command was stopped."
        CommandCancel.beginTool()
        val result = try {
            val blocked = Autopilot.beforeTool(context, name)
            if (blocked != null) blocked else executeToolInner(context, name, argsJson)
        } catch (e: CommandCancelledException) {
            "Cancelled by the user. The command was stopped."
        } catch (e: Exception) {
            "Tool $name failed: ${e.message ?: "unknown error"}"
        } finally {
            CommandCancel.endTool()
        }
        val dur = System.currentTimeMillis() - start
        try {
            ActionHistoryStore.log(context, "Tool: $name", "${argsJson.take(120)} -> ${result.take(160)}")
        } catch (ignored: Exception) {
        }
        Log.d("MapleTiming", "executeTool $name done in ${dur}ms result=${result.take(300)}")
        Log.d("MapleDecision", "decision: tool=$name args=${argsJson.take(300)} -> ${result.take(300)}")
        synchronized(recentDecisions) {
            if (recentDecisions.size >= 5) recentDecisions.removeFirst()
            recentDecisions.addLast("$name args=${argsJson.take(200)} -> ${result.take(200)}")
        }
        return result
    }

    private suspend fun toolDelay(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (true) {
            if (CommandCancel.isCancelled()) throw CommandCancelledException()
            val left = end - System.currentTimeMillis()
            if (left <= 0L) break
            delay(minOf(50L, left))
        }
    }

    private suspend fun executeToolInner(context: Context, name: String, argsJson: String): String {
        if (CommandCancel.isCancelled()) throw CommandCancelledException()
        val args = try {
            JSONObject(argsJson)
        } catch (ignored: Exception) {
            JSONObject()
        }

        if (name != "assign_agent") {
            val active = AgentRouter.activeRole
            if (!AgentRouter.isToolAllowed(active, name)) {
                val alternate = AgentRouter.findSpecialistForTool(name)
                if (alternate != null) {
                    AgentRouter.setActiveRole(alternate)
                } else {
                    return "The ${active.title} cannot use $name. Call assign_agent to switch to the right agent first."
                }
            }
        }

        return when (name) {
            // Multi-agent coordination
            "assign_agent" -> {
                val requested = args.optString("agent").trim()
                val task = args.optString("task").trim()
                val role = AgentRouter.resolveAgent(requested.ifBlank { task })
                AgentRouter.setActiveRole(role)
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.updateStatus("${role.title} is working...")
                "Active agent: ${role.title}. ${role.focusPrompt} Allowed tools: ${AgentRouter.allowedToolNames(role).filter { it != "assign_agent" }.joinToString(", ")}. Task: $task"
            }

            // Rich media & search
            "generate_image" -> {
                val prompt = args.optString("prompt").trim()
                if (prompt.isEmpty()) return "No image prompt provided."
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.addUser("Generate image: $prompt")
                val (bmp, caption) = RichMediaHelper.generateImageBitmap(context, prompt)
                if (!quiet) ChatUiBridge.addAssistant(caption, bitmap = bmp)
                if (bmp != null) {
                    withContext(Dispatchers.Main) {
                        val intent = Intent(context, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        context.startActivity(intent)
                    }
                    "Generated image and displayed it in Maple chat: $prompt"
                } else {
                    caption
                }
            }

            "edit_photo" -> {
                val prompt = args.optString("prompt").trim()
                if (prompt.isEmpty()) return "No edit instruction provided."
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.addUser("Edit photo: $prompt")
                val (bmp, caption) = RichMediaHelper.editPhotoBitmap(context, prompt)
                if (!quiet) ChatUiBridge.addAssistant(caption, bitmap = bmp)
                if (bmp != null) {
                    withContext(Dispatchers.Main) {
                        val intent = Intent(context, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        context.startActivity(intent)
                    }
                    "Edited photo and displayed it in Maple chat: $prompt"
                } else {
                    caption
                }
            }

            "generate_video" -> {
                val prompt = args.optString("prompt").trim()
                if (prompt.isEmpty()) return "No video prompt provided."
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.addUser("Generate video: $prompt")
                val (videoUri, caption) = RichMediaHelper.generateShortVideo(context, prompt)
                val cards = if (videoUri != null) {
                    listOf(WebLinkCard(title = "Play generated clip", url = videoUri, isVideo = true))
                } else {
                    emptyList()
                }
                if (!quiet) ChatUiBridge.addAssistant(caption, links = cards)
                if (videoUri != null) {
                    withContext(Dispatchers.Main) {
                        val intent = Intent(context, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        context.startActivity(intent)
                    }
                }
                caption
            }

            "cleanup_photo" -> {
                val action = args.optString("action", "remove_background").lowercase().trim()
                val size = args.optString("size", "2x2").trim()
                val extra = args.optString("prompt", "").trim()
                if (RichMediaHelper.pendingPhotoBitmap == null) {
                    return "Attach or capture a photo first, then ask to clean it up."
                }
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.addUser("Clean up photo: $action")
                val (bmp, caption) = MediaTools.cleanupPhoto(context, action, size, extra)
                if (!quiet) ChatUiBridge.addAssistant(caption, bitmap = bmp)
                if (bmp != null) {
                    openMapleChat(context)
                    "Photo cleaned up ($action) and shown in Maple chat."
                } else {
                    caption
                }
            }

            "edit_video" -> {
                val pathArg = args.optString("path", "").trim()
                val startSec = args.optString("start_sec").toDoubleOrNull() ?: args.optDouble("start_sec", 0.0)
                val endSec = args.optString("end_sec").toDoubleOrNull() ?: args.optDouble("end_sec", 0.0)
                val mute = args.optString("mute", "false").equals("true", ignoreCase = true)
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.addUser("Edit video: cut ${startSec}s to ${endSec}s")
                val (videoUri, caption) = MediaTools.trimVideo(context, pathArg, startSec, endSec, mute)
                val cards = if (videoUri != null) {
                    listOf(WebLinkCard(title = "Play edited clip", url = videoUri, isVideo = true))
                } else {
                    emptyList()
                }
                if (!quiet) ChatUiBridge.addAssistant(caption, links = cards)
                if (videoUri != null) openMapleChat(context)
                caption
            }

            "generate_audio" -> {
                val type = args.optString("type", "voiceover").lowercase().trim()
                val prompt = args.optString("prompt").trim()
                val voice = args.optString("voice", "Kore").trim()
                if (prompt.isEmpty()) return "No audio description or text provided."
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.addUser("Generate ${type}: $prompt")
                val (path, caption) = MediaTools.generateAudio(context, type, prompt, voice)
                if (path != null) MediaTools.playAudio(path)
                if (!quiet) ChatUiBridge.addAssistant(caption)
                caption
            }

            "translate_photo" -> {
                val language = args.optString("language", "English").trim().ifEmpty { "English" }
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.updateStatus("Translating photo text...")
                val (ok, out) = MediaTools.translatePhoto(context, language)
                val reply = if (ok) out else out
                if (!quiet) {
                    if (ok) ChatUiBridge.addUser("Translate photo text to $language")
                    ChatUiBridge.addAssistant(reply)
                    ChatUiBridge.updateStatus("")
                }
                reply
            }

            "read_document" -> {
                val question = args.optString("question", "summarize").trim()
                val pathArg = args.optString("path", "").trim()
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.updateStatus("Reading document...")
                val (ok, out) = MediaTools.readDocument(context, question, pathArg)
                if (!quiet) {
                    if (ok) ChatUiBridge.addUser("Document: $question")
                    ChatUiBridge.addAssistant(out)
                    ChatUiBridge.updateStatus("")
                }
                out
            }

            "edit_document" -> {
                val instruction = args.optString("instruction").trim()
                if (instruction.isEmpty()) return "No edit instruction provided."
                val pathArg = args.optString("path", "").trim()
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.updateStatus("Editing document...")
                val (reply, _) = MediaTools.editDocument(context, instruction, pathArg)
                if (!quiet) {
                    ChatUiBridge.addUser("Edit document: $instruction")
                    ChatUiBridge.addAssistant(reply)
                    ChatUiBridge.updateStatus("")
                }
                reply
            }

            "create_document" -> {
                val type = args.optString("type", "pdf").lowercase().trim()
                val content = args.optString("content").trim()
                if (content.isEmpty()) return "No document content or instructions provided."
                val title = args.optString("title", "").trim()
                val template = args.optString("template", "attached").trim()
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.updateStatus("Creating $type document...")
                val (reply, _) = MediaTools.createDocument(context, type, content, title, template)
                if (!quiet) {
                    ChatUiBridge.addUser("Create $type document: $content")
                    ChatUiBridge.addAssistant(reply)
                    ChatUiBridge.updateStatus("")
                }
                reply
            }

            "web_search" -> {
                val query = args.optString("query").trim()
                if (query.isEmpty()) return "No search query provided."
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.updateStatus("Searching the web...")
                if (!quiet) FloatingAssistantService.showSearchThinking()
                var webResult: WebAiResult? = null
                var failure = ""
                // Show the reply text while the Web AI page is still writing it.
                var lastPartial = ""
                if (!quiet) ChatUiBridge.startStreamingAssistant()
                val res = WebAiBridge.askWebsiteAgent(
                    context = context,
                    prompt = query,
                    onProgress = { status -> if (!quiet) ChatUiBridge.updateStatus(status) },
                    onPartial = { partial ->
                        if (!quiet && partial.isNotBlank() && partial != lastPartial) {
                            lastPartial = partial
                            ChatUiBridge.updateStreamingAssistant(partial)
                        }
                    }
                )
                if (res.ok && res.reply.isNotBlank()) {
                    webResult = res
                } else {
                    failure = res.reply.ifBlank { "Could not get a reply from Web AI." }
                }
                var ok = webResult != null
                var reply = if (ok) webResult!!.reply else "Web search failed: $failure"
                if (ok) {
                    SearchCache.put(context, query, reply)
                } else {
                    val cached = SearchCache.find(context, query)
                    if (cached != null) {
                        ok = true
                        reply = cached
                    }
                }
                if (quiet) {
                    // Stealth keeps the voice muted, but the full result still goes to chat.
                    ChatUiBridge.addAssistant(reply)
                } else {
                    val cards = if (ok) RichMediaHelper.extractLinksFromReply(query, reply) else emptyList()
                    val out = webResult
                    if (out != null) {
                        val mediaCards = cards + out.videos.map { uri ->
                            WebLinkCard(title = "Play Web AI video", url = uri, isVideo = true)
                        }
                        ChatUiBridge.finishStreamingAssistant(
                            reply,
                            bitmap = out.images.firstOrNull(),
                            links = mediaCards,
                            images = if (out.images.size > 1) out.images.drop(1) else emptyList()
                        )
                    } else {
                        ChatUiBridge.finishStreamingAssistant(reply, links = cards)
                    }
                    ChatUiBridge.updateStatus("")
                }
                reply
            }

            "web_search_and_compare" -> {
                val query = args.optString("query").trim()
                if (query.isEmpty()) return "No search query provided."
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.updateStatus("Searching the web...")
                if (!quiet) FloatingAssistantService.showSearchThinking()
                var webResult: WebAiResult? = null
                var failure = ""
                // Show the reply text while the Web AI page is still writing it.
                var lastPartial = ""
                if (!quiet) {
                    ChatUiBridge.addUser(query)
                    ChatUiBridge.startStreamingAssistant()
                }
                val res = WebAiBridge.askWebsiteAgent(
                    context = context,
                    prompt = query,
                    onProgress = { status -> if (!quiet) ChatUiBridge.updateStatus(status) },
                    popupTitle = "Comparing prices",
                    onPartial = { partial ->
                        if (!quiet && partial.isNotBlank() && partial != lastPartial) {
                            lastPartial = partial
                            ChatUiBridge.updateStreamingAssistant(partial)
                        }
                    }
                )
                if (res.ok && res.reply.isNotBlank()) {
                    webResult = res
                } else {
                    failure = res.reply.ifBlank { "Could not get a reply from Web AI." }
                }
                var ok = webResult != null
                var output = if (ok) webResult!!.reply else "Web search failed: $failure"
                if (ok) {
                    SearchCache.put(context, query, output)
                } else {
                    val cached = SearchCache.find(context, query)
                    if (cached != null) {
                        ok = true
                        output = cached
                    }
                }
                if (quiet) {
                    // Stealth keeps the voice muted, but the full result still goes to chat.
                    ChatUiBridge.addAssistant(output)
                } else {
                    val cards = if (ok) RichMediaHelper.extractLinksFromReply(query, output) else emptyList()
                    val out = webResult
                    if (out != null) {
                        val mediaCards = cards + out.videos.map { uri ->
                            WebLinkCard(title = "Play Web AI video", url = uri, isVideo = true)
                        }
                        ChatUiBridge.finishStreamingAssistant(
                            output,
                            bitmap = out.images.firstOrNull(),
                            links = mediaCards,
                            images = if (out.images.size > 1) out.images.drop(1) else emptyList()
                        )
                    } else {
                        ChatUiBridge.finishStreamingAssistant(output, links = cards)
                    }
                    ChatUiBridge.updateStatus("")
                }
                output
            }

            "check_shop_price" -> {
                val product = args.optString("product").trim()
                if (product.isEmpty()) return "No product name provided."
                val store = args.optString("store").trim()
                val quiet = GeminiLiveClient.isStealthActive()
                if (!quiet) ChatUiBridge.updateStatus("Checking prices on Shopee, Lazada, TikTok Shop...")
                if (!quiet) FloatingAssistantService.showSearchThinking()
                val res = WebAiBridge.checkShopPrice(context, product, store) { status ->
                    if (!quiet) ChatUiBridge.updateStatus(status)
                }
                var ok = res.ok && res.reply.isNotBlank()
                var reply = if (ok) res.reply else "Price check failed: ${res.reply.ifBlank { "Could not read prices from the shops." }}"
                if (ok) {
                    SearchCache.put(context, "price $product", reply)
                } else {
                    val cached = SearchCache.find(context, "price $product")
                    if (cached != null) {
                        ok = true
                        reply = cached
                    }
                }
                if (!quiet) {
                    val cards = if (ok) RichMediaHelper.extractLinksFromReply(product, reply) else emptyList()
                    ChatUiBridge.addAssistant(reply, links = cards)
                    ChatUiBridge.updateStatus("")
                }
                reply
            }

            // Chat & messaging
            "open_and_read_chat" -> {
                val appName = args.optString("app_name", "Messenger").trim().ifEmpty { "Messenger" }
                val sender = args.optString("sender").trim()
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
                withContext(Dispatchers.Main) { AppIntents.openApp(context, appName) }
                toolDelay(1400)
                if (sender.isNotBlank()) {
                    withContext(Dispatchers.Main) { svc.clickByTextOrDesc(sender) }
                    toolDelay(1100)
                }
                "Visible $appName chat with $sender:\n${svc.readChatThread(20)}"
            }

            "send_chat_reply" -> {
                val replyText = args.optString("reply_text").trim()
                if (replyText.isEmpty()) return "No reply text provided."
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
                val autoSendOn = StyleMemoryStore.isAutoReplyEnabled(context)
                val userConfirmedNow = args.optString("user_confirmed", "false").equals("true", ignoreCase = true)
                val nowMs = System.currentTimeMillis()

                withContext(Dispatchers.Main) { svc.focusChatInputBox() }
                toolDelay(350)
                val typed = svc.typeTextFluidly(replyText)
                if (!typed) return "Could not type reply into chat box."
                toolDelay(450)

                // Only the reply text can trigger the protected keyword check.
                // Do not test the tool name, because "send" is always a keyword.
                val hitsProtectedKeyword = SafetyGuard.isSensitiveAction(context, replyText)
                // A second message within 10 minutes after any sent message needs hard confirmation.
                val secondSendHard = ActionSafetyGate.shouldForceSecondSendConfirm()
                val needsHardConfirm = hitsProtectedKeyword || secondSendHard

                suspend fun sendNow(): String {
                    toolDelay(700)
                    val sent = withContext(Dispatchers.Main) { svc.tapSendButtonSmart(replyText) }
                    toolDelay(500)
                    if (sent) {
                        ActionSafetyGate.markMessageSent()
                        clearPendingChatDraft()
                        return "Sent reply: $replyText"
                    }
                    rememberPendingDraft(svc, replyText, nowMs)
                    return "Could not tap Send. Drafted: $replyText"
                }

                // Stealth mode: send at once, but never auto-send a protected message.
                val stealthOn = ConversationManager.isStealthModeOn(context)
                if (stealthOn) {
                    if (needsHardConfirm) {
                        rememberPendingDraft(svc, replyText, nowMs)
                        return "Stealth mode: hard confirmation is needed. Reply left as draft without sending: $replyText"
                    }
                    return sendNow()
                }

                if (Autopilot.isEnabled(context)) {
                    val approved = Autopilot.confirmRiskyAction(
                        context,
                        "Send message",
                        "Ready to send: \"$replyText\". Say yes to send."
                    )
                    if (!approved) {
                        rememberPendingDraft(svc, replyText, nowMs)
                        return "Autopilot gate cancelled sending. Reply left as draft: $replyText"
                    }
                    return sendNow()
                }

                // Sending a protected message or a second message in 10 minutes always needs the user's yes.
                if (needsHardConfirm && !userConfirmedNow) {
                    rememberPendingDraft(svc, replyText, nowMs)
                    val reason = if (hitsProtectedKeyword) "protected keyword" else "second message within 10 minutes"
                    return "Drafted reply in chat box: $replyText. Hard confirmation needed ($reason). The user must first allow sending. " +
                        "Read the draft aloud and ask the user to say yes or allow. " +
                        "Maple will send it automatically when the user confirms; do not call send_chat_reply again."
                }

                if (!autoSendOn && !userConfirmedNow) {
                    rememberPendingDraft(svc, replyText, nowMs)
                    return "Auto-reply is OFF. Drafted in chat box without sending: $replyText. " +
                        "Read the draft aloud and ask the user to allow sending. " +
                        "Maple will send it automatically when the user confirms; do not call send_chat_reply again."
                }

                return sendNow()
            }

            "find_nearby_food" -> {
                val food = args.optString("food").trim().ifEmpty { "burger" }
                try {
                    NearbyPlacesManager.findNearby(context, food)
                } catch (e: Exception) {
                    "Could not find nearby food: ${e.message ?: "unknown error"}"
                }
            }

            "find_nearby_places" -> {
                val query = args.optString("query").trim().ifEmpty { "store" }
                try {
                    NearbyPlacesManager.findNearby(context, query)
                } catch (e: Exception) {
                    "Could not find nearby places: ${e.message ?: "unknown error"}"
                }
            }

            // Maps & navigation
            "analyze_active_maps_route" -> {
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
                withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Route options", "Alternate routes", "Overview", "Directions") }
                toolDelay(550)
                svc.selectMotorcycleRouteInPlace(avoidTolls = true)
                toolDelay(450)
                svc.readActiveGoogleMapsRoutes()
            }

            "pick_maps_route_in_place" -> {
                val hint = args.optString("route_hint").trim()
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
                val picked = withContext(Dispatchers.Main) { svc.selectGoogleMapsRouteInPlace(hint) }
                toolDelay(550)
                if (picked) {
                    withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Start", "Go", "Resume") }
                    toolDelay(450)
                    "Switched active Maps route to $hint without reopening Maps. ${svc.readActiveGoogleMapsRoutes()}"
                } else {
                    "Could not tap route $hint directly. ${svc.readActiveGoogleMapsRoutes()}"
                }
            }

            "switch_to_motorcycle_route" -> {
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
                val ok = svc.selectMotorcycleRouteInPlace(avoidTolls = true)
                toolDelay(450)
                val status = svc.readActiveGoogleMapsRoutes()
                if (ok) "Switched Maps to Two-wheeler motorcycle route (tolls avoided). $status"
                else "Two-wheeler tab not visible yet; open Directions or Overview in Maps. $status"
            }

            "change_maps_destination_on_screen" -> {
                val newDest = args.optString("destination").trim()
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility service inactive."
                withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Search along route", "Add stop", "Exit navigation", "Exit", "Close") }
                toolDelay(850)
                withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Search here", "Choose destination", "Search") }
                toolDelay(650)
                if (svc.typeTextFluidly(newDest)) {
                    withContext(Dispatchers.Main) { svc.submitSearchAction() }
                }
                toolDelay(1500)
                withContext(Dispatchers.Main) { svc.clickByTextOrDesc(newDest, "Directions", "Add stop") }
                toolDelay(1200)
                svc.selectMotorcycleRouteInPlace(avoidTolls = true)
                toolDelay(450)
                withContext(Dispatchers.Main) { svc.clickByTextOrDesc("Start") }
                toolDelay(900)
                "Updated Google Maps motorcycle destination on screen to $newDest. ${svc.dumpScreenSnapshot(60)}"
            }

            "navigate_google_maps" -> {
                val dest = args.optString("destination")
                val ok = AppIntents.navigateGoogleMaps(context, dest)
                toolDelay(1600)
                val svc = AssistantAccessibilityService.instance
                svc?.selectMotorcycleRouteInPlace(avoidTolls = true)
                toolDelay(450)
                val screen = svc?.dumpScreenSnapshot(60) ?: ""
                if (ok) "Launched Google Maps motorcycle navigation to $dest. $screen" else "Failed to open Google Maps."
            }

            "drag_map_pin" -> {
                val dx = args.optString("dx").toFloatOrNull() ?: args.optDouble("dx", 0.0).toFloat()
                val dy = args.optString("dy").toFloatOrNull() ?: args.optDouble("dy", 0.0).toFloat()
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility inactive."
                val (liveW, liveH) = svc.getLiveScreenSize()
                val cx = liveW / 2f
                val cy = liveH / 2f
                withContext(Dispatchers.Main) { svc.dragOnScreen(cx, cy, cx - dx, cy - dy, 550) }
                toolDelay(1000)
                "Dragged map by ($dx, $dy). ${svc.dumpScreenSnapshot(60)}"
            }

            // App & media actions
            "resume_last_activity", "play_last_netflix" -> {
                val category = if (name == "play_last_netflix") "netflix" else args.optString("category", "any").lowercase().trim()
                val found = WatchHistoryStore.findLastItem(context, category, args.optString("day", "yesterday"))
                    ?: return "No saved $category activity found yet."
                val (title, pkg) = found
                val svc = AssistantAccessibilityService.instance
                when {
                    pkg.contains("netflix", ignoreCase = true) -> {
                        withContext(Dispatchers.Main) { AppIntents.searchInApp(context, "Netflix", title) }
                        toolDelay(1700)
                        withContext(Dispatchers.Main) { svc?.clickByTextOrDesc(title) == true }
                        toolDelay(1200)
                        withContext(Dispatchers.Main) { svc?.clickByTextOrDesc("Resume", "Play") == true }
                    }
                    pkg.contains("youtube", ignoreCase = true) -> {
                        withContext(Dispatchers.Main) { AppIntents.searchInApp(context, "YouTube", title) }
                        toolDelay(1700)
                        withContext(Dispatchers.Main) { svc?.clickByTextOrDesc(title) == true }
                    }
                    else -> {
                        withContext(Dispatchers.Main) { AppIntents.openApp(context, pkg) }
                        toolDelay(1200)
                        val clicked = withContext(Dispatchers.Main) { svc?.clickByTextOrDesc(title) == true }
                        if (!clicked) {
                            withContext(Dispatchers.Main) { svc?.clickByTextOrDesc("Search or type web address", "Search") == true }
                            toolDelay(600)
                            if (svc?.typeTextFluidly(title) == true) {
                                withContext(Dispatchers.Main) { svc.submitSearchAction() }
                            }
                        }
                    }
                }
                toolDelay(1000)
                "Reopened $title ($category). ${svc?.dumpScreenSnapshot(60).orEmpty()}"
            }

            "open_app" -> {
                val targetApp = args.optString("package_name")
                val key = targetApp.trim().lowercase()
                if (key.contains("maple") || key.contains("interface") || key.contains("floating bubble") || key == "bubble") {
                    openMapleChat(context)
                    toolDelay(400)
                    "Opened Maple chat."
                } else {
                    val ok = withContext(Dispatchers.Main) { AppIntents.openApp(context, targetApp) }
                    toolDelay(1600)
                    val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
                    if (ok) "Opened $targetApp. $screen" else "App $targetApp not found."
                }
            }

            "search_in_app" -> {
                val app = args.optString("app")
                val query = args.optString("query")
                val ok = withContext(Dispatchers.Main) { AppIntents.searchInApp(context, app, query) }
                toolDelay(1800)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
                if (ok) "Searched $query in $app. $screen" else "Could not find app $app."
            }

            // App operating tools (tap the screen to operate each app)
            "operate_youtube" -> {
                val action = args.optString("action", "open").lowercase().trim()
                val query = args.optString("query").trim()
                val svc = AssistantAccessibilityService.instance
                when (action) {
                    "open" -> {
                        val ok = withContext(Dispatchers.Main) { AppIntents.openApp(context, "YouTube") }
                        toolDelay(1600)
                        if (ok) "Opened YouTube. ${svc?.dumpScreenSnapshot(60).orEmpty()}" else "Could not open YouTube."
                    }
                    "search", "play" -> {
                        withContext(Dispatchers.Main) { AppIntents.openApp(context, "YouTube") }
                        toolDelay(1600)
                        withContext(Dispatchers.Main) { svc?.clickByTextOrDesc("Search", "search") }
                        toolDelay(700)
                        if (query.isNotEmpty() && svc?.typeTextFluidly(query) == true) {
                            withContext(Dispatchers.Main) { svc.submitSearchAction() }
                        }
                        toolDelay(2200)
                        if (action == "play") {
                            withContext(Dispatchers.Main) { svc?.clickByTextOrDesc(query) ?: svc?.clickByTextOrDesc("Play") }
                            toolDelay(1800)
                        }
                        "YouTube ${action}: ${query.ifEmpty { "opened" }}. ${svc?.dumpScreenSnapshot(60).orEmpty()}"
                    }
                    else -> "Unknown YouTube action: $action. Use open, search, or play."
                }
            }

            "operate_spotify" -> {
                val action = args.optString("action", "open").lowercase().trim()
                val query = args.optString("query").trim()
                val svc = AssistantAccessibilityService.instance
                when (action) {
                    "open" -> {
                        val ok = withContext(Dispatchers.Main) { AppIntents.openApp(context, "Spotify") }
                        toolDelay(1600)
                        if (ok) "Opened Spotify. ${svc?.dumpScreenSnapshot(60).orEmpty()}" else "Could not open Spotify."
                    }
                    "search", "play" -> {
                        withContext(Dispatchers.Main) { AppIntents.openApp(context, "Spotify") }
                        toolDelay(1600)
                        withContext(Dispatchers.Main) { svc?.clickByTextOrDesc("Search", "search") }
                        toolDelay(700)
                        if (query.isNotEmpty() && svc?.typeTextFluidly(query) == true) {
                            withContext(Dispatchers.Main) { svc.submitSearchAction() }
                        }
                        toolDelay(2200)
                        if (action == "play") {
                            withContext(Dispatchers.Main) { svc?.clickByTextOrDesc(query) }
                            toolDelay(1800)
                        }
                        "Spotify ${action}: ${query.ifEmpty { "opened" }}. ${svc?.dumpScreenSnapshot(60).orEmpty()}"
                    }
                    "next" -> { MediaControllerHelper.controlMedia(context, "next") }
                    "previous" -> { MediaControllerHelper.controlMedia(context, "previous") }
                    "pause", "play_pause", "toggle" -> { MediaControllerHelper.controlMedia(context, "toggle") }
                    else -> "Unknown Spotify action: $action. Use open, search, play, next, previous, pause."
                }
            }

            "operate_messenger" -> {
                val action = args.optString("action", "open").lowercase().trim()
                val target = args.optString("target").trim().ifEmpty { args.optString("contact").trim() }
                val svc = AssistantAccessibilityService.instance
                when (action) {
                    "open" -> {
                        val ok = withContext(Dispatchers.Main) { AppIntents.openApp(context, "Messenger") }
                        toolDelay(1600)
                        if (ok) "Opened Messenger. ${svc?.dumpScreenSnapshot(60).orEmpty()}" else "Could not open Messenger."
                    }
                    "search" -> {
                        withContext(Dispatchers.Main) { AppIntents.openApp(context, "Messenger") }
                        toolDelay(1600)
                        withContext(Dispatchers.Main) { svc?.clickByTextOrDesc("Search", "search") }
                        toolDelay(700)
                        if (target.isNotEmpty() && svc?.typeTextFluidly(target) == true) {
                            toolDelay(1200)
                        }
                        "Messenger search: $target. ${svc?.dumpScreenSnapshot(60).orEmpty()}"
                    }
                    "open_chat" -> {
                        withContext(Dispatchers.Main) { AppIntents.openApp(context, "Messenger") }
                        toolDelay(1600)
                        if (target.isNotEmpty()) {
                            withContext(Dispatchers.Main) { svc?.clickByTextOrDesc(target) }
                            toolDelay(1200)
                        }
                        "Messenger chat with $target. ${svc?.readChatThread(20)}"
                    }
                    else -> "Unknown Messenger action: $action. Use open, search, open_chat."
                }
            }

            "operate_maps" -> {
                val action = args.optString("action", "open").lowercase().trim()
                val query = args.optString("query").trim().ifEmpty { args.optString("destination").trim() }
                val svc = AssistantAccessibilityService.instance
                when (action) {
                    "open" -> {
                        val ok = withContext(Dispatchers.Main) { AppIntents.openApp(context, "Maps") }
                        toolDelay(1600)
                        if (ok) "Opened Google Maps. ${svc?.dumpScreenSnapshot(60).orEmpty()}" else "Could not open Google Maps."
                    }
                    "search" -> {
                        withContext(Dispatchers.Main) { AppIntents.openApp(context, "Maps") }
                        toolDelay(1600)
                        withContext(Dispatchers.Main) { svc?.clickByTextOrDesc("Search here", "Search", "search") }
                        toolDelay(700)
                        if (query.isNotEmpty() && svc?.typeTextFluidly(query) == true) {
                            withContext(Dispatchers.Main) { svc.submitSearchAction() }
                        }
                        toolDelay(2000)
                        "Maps search: $query. ${svc?.dumpScreenSnapshot(60).orEmpty()}"
                    }
                    "navigate" -> {
                        val ok = AppIntents.navigateGoogleMaps(context, query)
                        toolDelay(1600)
                        svc?.selectMotorcycleRouteInPlace(avoidTolls = true)
                        toolDelay(450)
                        if (ok) "Launched Google Maps navigation to $query. ${svc?.dumpScreenSnapshot(60).orEmpty()}" else "Failed to open Google Maps."
                    }
                    else -> "Unknown Maps action: $action. Use open, search, navigate."
                }
            }

            // Clipboard & link tools
            "copy_to_clipboard" -> {
                val text = args.optString("text").trim().ifEmpty { ChatUiBridge.lastAssistantText }
                if (text.isEmpty()) return "No text to copy."
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Maple", text))
                "Copied to clipboard: ${text.take(120)}${if (text.length > 120) "..." else ""}"
            }

            "paste_from_clipboard" -> {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                val clip = cm?.primaryClip
                val text = clip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (text.isEmpty()) return "Clipboard is empty."
                val svc = AssistantAccessibilityService.instance
                val typed = svc?.typeTextFluidly(text) == true
                toolDelay(400)
                if (typed) "Pasted from clipboard: ${text.take(80)}" else "Could not paste; clipboard has: ${text.take(80)}"
            }

            "open_url" -> {
                val url = args.optString("url").trim().ifEmpty { args.optString("link").trim() }
                if (url.isEmpty()) return "No URL provided."
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    "Opened link: $url"
                } catch (e: Exception) {
                    "Could not open link: ${e.message}"
                }
            }

            "copy_screen_text" -> {
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility inactive."
                val text = svc.readScreenText()
                if (text.isEmpty()) return "No text on screen."
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Maple", text))
                "Copied screen text to clipboard (${text.length} chars)."
            }

            "close_app" -> {
                val appName = args.optString("app_name", "").trim()
                val svc = AssistantAccessibilityService.instance ?: return "Accessibility inactive."
                if (appName.isNotEmpty()) {
                    withContext(Dispatchers.Main) { AppIntents.openApp(context, appName) }
                    toolDelay(900)
                }
                if (svc.closeCurrentApp(true)) "Closed ${appName.ifEmpty { "current app" }}." else "Returned Home."
            }

            "media_control" -> MediaControllerHelper.controlMedia(context, args.optString("action", "toggle"))

            "set_alarm" -> {
                val h = args.optInt("hour", 7)
                val m = args.optInt("minute", 0)
                val ok = withContext(Dispatchers.Main) { AppIntents.setAlarm(context, h, m, args.optString("label", "Alarm")) }
                if (ok) "Alarm set for $h:${m.toString().padStart(2, '0')}." else "Could not set alarm."
            }

            // Accessibility & UI gestures
            "read_screen" -> {
                val max = args.optString("max_items").toIntOrNull() ?: 60
                val snap = AssistantAccessibilityService.instance?.dumpScreenSnapshot(max) ?: "Accessibility inactive."
                Log.d("MapleScreenRead", "read_screen tool max=$max snapshot=${snap.take(500)}")
                snap
            }

            "click_by_text" -> {
                val target = args.optString("text")
                val risky = if (Autopilot.isEnabled(context)) {
                    Autopilot.isRiskyButtonText(context, target)
                } else {
                    SafetyGuard.isSensitiveAction(context, target)
                }
                if (risky) {
                    if (Autopilot.isEnabled(context)) {
                        val allowed = Autopilot.confirmRiskyAction(
                            context,
                            "Tap $target",
                            "Ready to tap: \"$target\". Say yes to tap."
                        )
                        if (!allowed) {
                            return "Autopilot gate cancelled tapping $target. The screen is unchanged."
                        }
                    } else if (!SafetyGuard.requestUserConfirmation(context, target)) {
                        return "Cancelled by user safety prompt for $target."
                    }
                }
                val clicked = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.clickByTextOrDesc(target) == true }
                Log.d("MapleDecision", "click_by_text target=\"$target\" clicked=$clicked")
                toolDelay(1100)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
                if (clicked) "Clicked $target. $screen" else "Could not find $target. $screen"
            }

            "tap_xy" -> {
                val x = args.optString("x").toFloatOrNull() ?: args.optDouble("x", 0.0).toFloat()
                val y = args.optString("y").toFloatOrNull() ?: args.optDouble("y", 0.0).toFloat()
                Log.d("MapleCoords", "tap_xy tool raw args x=$x y=$y")
                if (Autopilot.isEnabled(context)) {
                    val label = withContext(Dispatchers.Main) {
                        AssistantAccessibilityService.instance?.labelAtCoordinates(x, y).orEmpty()
                    }
                    Log.d("MapleDecision", "tap_xy labelUnderTap=\"$label\"")
                    if (Autopilot.isRiskyButtonText(context, label)) {
                        val allowed = Autopilot.confirmRiskyAction(
                            context,
                            "Tap $label",
                            "Ready to tap: \"$label\". Say yes to tap."
                        )
                        if (!allowed) {
                            return "Autopilot gate cancelled tapping $label at ($x, $y). The screen is unchanged."
                        }
                    }
                }
                val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.tapAtCoordinates(x, y) == true }
                Log.d("MapleDecision", "tap_xy result ok=$ok at ($x,$y)")
                toolDelay(1000)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
                if (ok) "Tapped ($x, $y). $screen" else "Failed tap."
            }

            "long_press_xy" -> {
                val x = args.optString("x").toFloatOrNull() ?: args.optDouble("x", 0.0).toFloat()
                val y = args.optString("y").toFloatOrNull() ?: args.optDouble("y", 0.0).toFloat()
                val holdMs = longArg(args, "hold_ms", 650L)
                val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.longPressAt(x, y, holdMs) == true }
                toolDelay(holdMs + 250L)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
                if (ok) "Long-pressed ($x, $y). $screen" else "Long-press failed."
            }

            "double_tap_xy" -> {
                val x = numArg(args, "x", 0f)
                val y = numArg(args, "y", 0f)
                val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.doubleTapAt(x, y) == true }
                toolDelay(800)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
                if (ok) "Double-tapped ($x, $y). $screen" else "Double-tap failed."
            }

            "swipe_xy" -> {
                val sx = numArg(args, "start_x", 0f)
                val sy = numArg(args, "start_y", 0f)
                val ex = numArg(args, "end_x", 0f)
                val ey = numArg(args, "end_y", 0f)
                val dur = longArg(args, "duration_ms", 350L).coerceIn(80L, 10000L)
                val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.swipeBetween(sx, sy, ex, ey, dur) == true }
                toolDelay(dur + 300L)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
                if (ok) "Slid finger from ($sx, $sy) to ($ex, $ey) in ${dur}ms. $screen" else "Slide failed."
            }

            "hold_drag_xy" -> {
                val sx = numArg(args, "start_x", 0f)
                val sy = numArg(args, "start_y", 0f)
                val ex = numArg(args, "end_x", 0f)
                val ey = numArg(args, "end_y", 0f)
                val holdMs = longArg(args, "hold_ms", 600L).coerceIn(100L, 5000L)
                val dragMs = longArg(args, "drag_ms", 500L).coerceIn(80L, 10000L)
                val ok = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.holdAndDrag(sx, sy, ex, ey, holdMs, dragMs) == true
                }
                toolDelay(holdMs + dragMs + 300L)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
                if (ok) "Held at ($sx, $sy) for ${holdMs}ms then slid to ($ex, $ey). $screen" else "Hold and drag failed."
            }

            "pinch_xy" -> {
                if (CommandCancel.isCancelled()) throw CommandCancelledException()
                val x = numArg(args, "x", 0.5f)
                val y = numArg(args, "y", 0.5f)
                val scale = numArg(args, "scale", 1.5f)
                val rotate = numArg(args, "rotate_deg", 0f)
                val dur = longArg(args, "duration_ms", 450L).coerceIn(100L, 5000L)
                val ok = withContext(Dispatchers.Main) {
                    AssistantAccessibilityService.instance?.pinchAt(x, y, scale, rotate, dur) == true
                }
                toolDelay(dur + 350L)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
                if (ok) "Pinched at ($x, $y) with scale $scale and rotation ${rotate}deg. $screen" else "Pinch failed."
            }

            "multi_touch_xy" -> {
                val defaultDur = longArg(args, "duration_ms", 400L).coerceIn(40L, 10000L)
                val raw = args.optString("fingers").trim()
                val array = try {
                    org.json.JSONArray(raw)
                } catch (ignored: Exception) {
                    null
                }
                if (array == null || array.length() == 0) {
                    return "Invalid fingers JSON. Example: [{\"x1\":0.3,\"y1\":0.5,\"x2\":0.7,\"y2\":0.5,\"duration_ms\":400}]"
                }
                val strokes = mutableListOf<AssistantAccessibilityService.MultiFingerStroke>()
                for (i in 0 until array.length()) {
                    val o = array.optJSONObject(i) ?: continue
                    val x1 = numArg(o, "x1", Float.NaN)
                    val y1 = numArg(o, "y1", Float.NaN)
                    val x2 = numArg(o, "x2", Float.NaN)
                    val y2 = numArg(o, "y2", Float.NaN)
                    if (!x1.isFinite() || !y1.isFinite() || !x2.isFinite() || !y2.isFinite()) continue
                    strokes.add(
                        AssistantAccessibilityService.MultiFingerStroke(
                            x1, y1, x2, y2,
                            longArg(o, "start_ms", 0L).coerceAtLeast(0L),
                            longArg(o, "duration_ms", defaultDur).coerceIn(40L, 10000L)
                        )
                    )
                }
                if (strokes.isEmpty()) return "No valid finger strokes found in fingers JSON."
                val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.multiTouch(strokes) == true }
                toolDelay(defaultDur + 350L)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
                if (ok) "Ran multi-touch gesture with ${strokes.size} fingers. $screen" else "Multi-touch gesture failed."
            }

            "swipe_screen" -> {
                val dir = args.optString("direction", "up")
                val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.swipeDirection(dir) == true }
                toolDelay(750)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
                if (ok) "Swiped $dir. $screen" else "Swipe failed."
            }

            "swipe_up" -> {
                withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.swipeUp() }
                toolDelay(1000)
                "Swiped up. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""}"
            }

            "type_text" -> {
                val text = args.optString("text")
                val typed = AssistantAccessibilityService.instance?.typeTextFluidly(text) == true
                toolDelay(600)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
                if (typed) "Typed $text. $screen" else "No input field found. $screen"
            }

            "submit_search" -> {
                val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.submitSearchAction() == true }
                toolDelay(1400)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""
                if (ok) "Submitted search. $screen" else "Press search button manually. $screen"
            }

            "go_back" -> {
                withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.navigateBack() }
                toolDelay(900)
                "Navigated back. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""}"
            }

            "system_action" -> {
                val act = args.optString("action")
                val ok = withContext(Dispatchers.Main) { AssistantAccessibilityService.instance?.performSystemAction(act) == true }
                toolDelay(750)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60).orEmpty()
                if (ok) "Ran $act. $screen" else "Could not run $act."
            }

            "wait_and_read_screen" -> {
                val s = (args.optString("seconds").toIntOrNull() ?: args.optInt("seconds", 2)).coerceIn(1, 5)
                toolDelay(s * 1000L)
                "Waited $s seconds. ${AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: ""}"
            }

            // Memory & wake word
            "set_wake_word" -> {
                val w = args.optString("wake_word")
                if (w.isNotBlank()) {
                    ConversationManager.setWakeWord(context, w)
                    "Wake word updated to ${ConversationManager.getWakeWord(context)}."
                } else "No wake word provided."
            }

            "remember_fact" -> {
                val fact = args.optString("fact").trim()
                val category = args.optString("category").trim().ifBlank { "preferences" }
                val keywords = args.optString("keywords").split(',', ';')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val subject = args.optString("subject").trim()
                MemoryStore.addFact(context, fact)
                LongTermMemoryStore.upsert(context, category, fact, keywords, subject)
                "Learned: $fact."
            }

            "save_custom_routine" -> {
                val trig = args.optString("trigger_phrase")
                val steps = args.optString("steps")
                MemoryStore.saveRoutine(context, trig, steps)
                "Saved routine $trig -> $steps."
            }

            // Self upgrade & live screen observe
            "self_upgrade" -> {
                val action = args.optString("action", "list").lowercase().trim()
                when (action) {
                    "add", "update", "save" -> {
                        val title = args.optString("title").trim()
                        val instruction = args.optString("instruction").trim()
                        if (title.isEmpty() || instruction.isEmpty()) {
                            "self_upgrade add needs a title and an instruction."
                        } else {
                            SelfUpgradeStore.upsert(context, title, instruction)
                            GeminiLiveClient.pushSelfUpgrade("[$title] $instruction")
                            "Self-upgrade saved and active now: [$title] $instruction"
                        }
                    }
                    "remove", "delete" -> {
                        val title = args.optString("title").trim()
                        if (SelfUpgradeStore.remove(context, title)) {
                            "Removed self-upgrade: $title"
                        } else {
                            "No self-upgrade matched: $title"
                        }
                    }
                    "persona", "setting", "set" -> {
                        val result = SelfUpgradeStore.applyPersonaSetting(
                            context,
                            args.optString("setting").ifBlank { args.optString("title") },
                            args.optString("value").ifBlank { args.optString("instruction") }
                        )
                        GeminiLiveClient.pushSelfUpgrade(result)
                        result
                    }
                    else -> {
                        val items = SelfUpgradeStore.list(context)
                        if (items.isEmpty()) "No self-upgrades yet."
                        else "Self-upgrades: " + items.joinToString("; ") { "[${it.title}] ${it.instruction}" }
                    }
                }
            }

            "detect_ehs_finding" -> {
                val obs = args.optString("observation").trim()
                val usePhoto = args.optString("use_photo").trim().lowercase() in setOf("true", "1", "yes", "on")
                val bytes = if (usePhoto || obs.isBlank()) {
                    try {
                        PhotoAnalyzer.loadPendingPhotoBytes(context)
                    } catch (ignored: Exception) {
                        null
                    }
                } else null
                val res = if (bytes != null && bytes.isNotEmpty()) {
                    SafetyEnvAnalyzer.inspectPhotoDetailed(
                        context = context,
                        text = obs,
                        jpegBytes = bytes,
                        source = "tool",
                        savePrimary = false
                    )
                } else {
                    SafetyEnvAnalyzer.detectAndPublish(
                        context = context,
                        text = obs,
                        source = "tool",
                        savePrimary = false
                    )
                }
                if (res.findingCount > 1 && res.batchId.isNotBlank()) {
                    withContext(Dispatchers.Main) { SafetyFindingsStore.openPopup(res.batchId) }
                }
                res.reply
            }

            "screen_observe" -> {
                val raw = args.optString("enabled", "on").lowercase().trim()
                val on = raw == "on" || raw == "true" || raw == "yes" || raw == "1"
                MaplePersonaStore.setLiveObserveEnabled(context, on)
                val msg = if (on) {
                    "Live screen observing is ON. Fresh screenshots keep coming during the live session. Speak up only about important changes."
                } else {
                    "Live screen observing is OFF. Screenshots still come only when the screen changes for a tool task."
                }
                GeminiLiveClient.pushSelfUpgrade(msg)
                msg
            }

            else -> "Unknown tool: $name"
        }
    }

    private suspend fun openMapleChat(context: Context) {
        withContext(Dispatchers.Main) {
            try {
                val intent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
            }
        }
    }

    private fun numArg(args: JSONObject, key: String, fallback: Float): Float {
        args.optString(key).toFloatOrNull()?.let { if (it.isFinite()) return it }
        val d = args.optDouble(key, fallback.toDouble()).toFloat()
        return if (d.isFinite()) d else fallback
    }

    private fun longArg(args: JSONObject, key: String, fallback: Long): Long {
        args.optString(key).toLongOrNull()?.let { return it }
        args.optString(key).toDoubleOrNull()?.let { if (it.isFinite()) return it.toLong() }
        return args.optLong(key, fallback)
    }
}
