package com.example.myassistant

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

class GeminiLiveClient(
    private val context: Context,
    private val apiKey: String,
    private val modelId: String = DEFAULT_LIVE_MODEL,
    private val onAudioPcm24k: (ByteArray) -> Unit,
    private val onTurnComplete: () -> Unit,
    private val onTranscript: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val takeTurnPcm: () -> ByteArray = { ByteArray(0) }
) {
    companion object {
        const val DEFAULT_LIVE_MODEL = "models/gemini-2.5-flash-native-audio-preview-12-2025"
        private val API_HOST = "generativelanguage" + ".googleapis.com"
        private const val WS_PATH =
            "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        @Volatile
        private var activeInstance: GeminiLiveClient? = null

        fun onScreenRotated() {
            activeInstance?.handleRotation()
        }

        fun isStealthActive(): Boolean = activeInstance?.isStealthTurn() == true

        fun pushLiveChatUpdate(latestText: String) {
            val client = activeInstance ?: return
            if (!client.connected || latestText.isBlank()) return
            client.lastFrameSig = ""
            client.lastFrameLen = 0
            client.sendClientText("Latest visible chat messages (bottom = newest):\n$latestText")
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: SSLSocket? = null
    private var output: OutputStream? = null
    private var screenJob: Job? = null

    @Volatile
    private var connected = false
    @Volatile
    private var lastFrameSig = ""
    @Volatile
    private var lastFrameLen = 0
    @Volatile
    private var frameInFlight = false
    @Volatile
    private var pauseFramesForAudio = false
    @Volatile
    private var stealthTurn = false
    private val replyBuffer = StringBuilder()
    private val replyLock = Any()
    private val writeLock = Any()
    private val turnLock = Any()
    private val pendingAudio = ByteArrayOutputStream()
    private val pendingText = StringBuilder()
    private val pendingToolCalls = ArrayList<JSONArray>()
    private var turnDecided = false
    private var turnOwnerRejected = false

    // Connection & lifecycle

    fun isConnected(): Boolean = connected

    fun isStealthTurn(): Boolean = stealthTurn

    fun setAudioPriority(speaking: Boolean) {
        pauseFramesForAudio = speaking
    }

    fun connect(initialPrompt: String = "", stealth: Boolean = false) {
        if (connected || apiKey.isBlank()) return
        stealthTurn = stealth
        scope.launch {
            try {
                val ssl = SSLSocketFactory.getDefault().createSocket(API_HOST, 443) as SSLSocket
                ssl.soTimeout = 0
                socket = ssl
                val out = ssl.outputStream
                val inp = BufferedInputStream(ssl.inputStream)
                output = out

                val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
                val wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
                val handshake = buildString {
                    append("GET $WS_PATH?key=$apiKey HTTP/1.1\r\n")
                    append("Host: $API_HOST\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: $wsKey\r\n")
                    append("Sec-WebSocket-Version: 13\r\n\r\n")
                }
                out.write(handshake.toByteArray(Charsets.UTF_8))
                out.flush()

                val header = readHttpHeaders(inp)
                if (!header.contains("101")) {
                    onStatus("Live handshake failed")
                    disconnect()
                    return@launch
                }

                connected = true
                activeInstance = this@GeminiLiveClient
                lastFrameSig = ""
                lastFrameLen = 0
                frameInFlight = false
                pauseFramesForAudio = false
                synchronized(turnLock) {
                    pendingAudio.reset()
                    pendingText.setLength(0)
                    pendingToolCalls.clear()
                    turnDecided = false
                    turnOwnerRejected = false
                }
                sendTextFrame(buildSetupJson().toString())
                AssistantAccessibilityService.instance?.captureScreenJpegBase64 { b64 ->
                    if (b64 != null && connected) {
                        lastFrameSig = computeQuickSignature(b64)
                        lastFrameLen = b64.length
                        sendScreenJpegBase64(b64)
                    }
                }
                startScreenWatchLoop()
                if (initialPrompt.isNotBlank()) {
                    if (stealth) {
                        sendClientText("Stealth command. Execute it now with tools and do not ask for confirmation. Do not speak, narrate, or write any reply. Command: $initialPrompt")
                    } else {
                        synchronized(turnLock) { turnDecided = true }
                        sendClientText(initialPrompt)
                    }
                }
                onStatus("connected")
                readLoop(inp)
            } catch (e: Exception) {
                onStatus("error: ${e.message ?: "disconnected"}")
                disconnect()
            }
        }
    }

    fun disconnect() {
        connected = false
        if (activeInstance === this) activeInstance = null
        lastFrameSig = ""
        lastFrameLen = 0
        frameInFlight = false
        pauseFramesForAudio = false
        synchronized(turnLock) {
            pendingAudio.reset()
            pendingText.setLength(0)
            pendingToolCalls.clear()
            turnDecided = false
            turnOwnerRejected = false
        }
        screenJob?.cancel()
        screenJob = null
        try {
            socket?.close()
        } catch (ignored: Exception) {
        }
        socket = null
        output = null
    }

    // Outbound media & text

    fun sendPcm16kChunk(pcmBytes: ByteArray) {
        if (!connected || pcmBytes.isEmpty()) return
        val b64 = Base64.encodeToString(pcmBytes, Base64.NO_WRAP)
        val msg = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "mediaChunks",
                JSONArray().put(
                    JSONObject()
                        .put("mimeType", "audio/pcm;rate=16000")
                        .put("data", b64)
                )
            )
        )
        scope.launch { sendTextFrame(msg.toString()) }
    }

    fun sendScreenJpegBase64(jpegBase64: String) {
        if (!connected || jpegBase64.isBlank()) return
        val msg = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "mediaChunks",
                JSONArray().put(
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", jpegBase64)
                )
            )
        )
        scope.launch { sendTextFrame(msg.toString()) }
    }

    fun sendClientText(text: String) {
        if (!connected || text.isBlank()) return
        if (!stealthTurn) synchronized(turnLock) { if (!turnDecided) turnDecided = true }
        val msg = JSONObject().put(
            "clientContent",
            JSONObject()
                .put(
                    "turns",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", text)))
                    )
                )
                .put("turnComplete", true)
        )
        scope.launch { sendTextFrame(msg.toString()) }
    }

    // Screen watching & rotation

    private fun handleRotation() {
        if (!connected) return
        lastFrameSig = ""
        lastFrameLen = 0
        val svc = AssistantAccessibilityService.instance ?: return
        val (w, h) = svc.getLiveScreenSize()
        val orient = svc.getOrientationLabel()
        sendClientText("Screen rotated to $orient (${w}x${h}). Use coordinates within 0..$w by 0..$h.")
        svc.captureScreenJpegBase64 { b64 ->
            if (b64 != null && connected) {
                lastFrameSig = computeQuickSignature(b64)
                lastFrameLen = b64.length
                sendScreenJpegBase64(b64)
            }
        }
    }

    private fun computeQuickSignature(b64: String): String {
        val sb = StringBuilder(32)
        val step = (b64.length / 32).coerceAtLeast(1)
        var i = 0
        while (i < b64.length && sb.length < 32) {
            sb.append(b64[i])
            i += step
        }
        return sb.toString()
    }

    private fun startScreenWatchLoop() {
        screenJob?.cancel()
        screenJob = scope.launch {
            while (connected) {
                delay(1050L)
                if (frameInFlight || pauseFramesForAudio) continue
                val svc = AssistantAccessibilityService.instance ?: continue
                frameInFlight = true
                svc.captureScreenJpegBase64 { b64 ->
                    if (b64 != null && connected) {
                        val sig = computeQuickSignature(b64)
                        val lenDiff = Math.abs(b64.length - lastFrameLen)
                        if (sig != lastFrameSig && lenDiff > 24) {
                            lastFrameSig = sig
                            lastFrameLen = b64.length
                            sendScreenJpegBase64(b64)
                        }
                    }
                    frameInFlight = false
                }
            }
        }
    }

    // Setup & tool declarations

    private fun buildSetupJson(): JSONObject {
        val mem = MemoryStore.buildPromptMemoryBlock(context)
        val apps = try {
            AppIntents.listInstalledAppNames(context)
        } catch (ignored: Exception) {
            ""
        }
        val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60) ?: "Accessibility inactive."
        val wakeWord = ConversationManager.getWakeWord(context)
        val autoReplyOn = StyleMemoryStore.isAutoReplyEnabled(context)
        val replyRule = if (autoReplyOn) {
            "Auto-reply is ON: call send_chat_reply with user_confirmed set to false; if a protected keyword triggers, wait for the user's confirmation. "
        } else {
            "Auto-reply is OFF: call send_chat_reply with user_confirmed set to false so it only drafts the text without tapping Send, read the draft aloud, and only call send_chat_reply again with user_confirmed set to true after the user explicitly confirms. "
        }
        val sys = "You are Maple, a concise Android voice assistant receiving full-height screen images (including BottomElements) and controlling apps directly. " +
            "Understand English, Tagalog, and Taglish. Reply in 1-2 short spoken sentences. " +
            "Stealth mode: if the user starts a command with the wake word \"$wakeWord\" at the very start (for example \"$wakeWord open YouTube\"), run the command immediately with the needed tools, do not ask for confirmation, and do not speak, narrate, or write any reply. " +
            "If the user says \"stealth off\", \"cancel stealth\", or \"$wakeWord stealth off\", stealth mode is canceled: confirm with one short spoken sentence and continue normally. " +
            "For multi-step requests, invoke the needed tools one after another in order until the entire task is done before speaking your final summary. " +
            "When the user asks to generate, create, or draw an image, call generate_image with a clear prompt so it renders inside the Maple chat screen. " +
            "For any web search, live internet facts, news, weather, current PHP prices, reviews, or product comparisons, always call web_search (or web_search_and_compare for two or more products) right away. The search result is shown on the user's screen; then give a 1-2 sentence spoken summary. " +
            "Use tap_xy, double_tap_xy, long_press_xy, click_by_text, swipe_screen, swipe_xy, hold_drag_xy, pinch_xy, multi_touch_xy, system_action, drag_map_pin, and type_text to interact directly on screen like a finger. Prefer click_by_text when a label exists. " +
            "When Google Maps is already on screen, never call open_app or navigate_google_maps; call analyze_active_maps_route, " +
            "compare the live screenshot and ETAs, recommend the best alternate route, and call pick_maps_route_in_place or tap_xy to switch routes in place. " +
            "Always use motorcycle-only (Two-wheeler) routes with Avoid tolls enabled when analyzing or picking Google Maps routes, and never suggest expressways restricted to cars. " +
            "Google Maps expert playbook: To go somewhere, open Maps, tap the search box, type_text the destination, submit_search, tap the matching place, tap Directions, tap Two-wheeler, open Route options to enable Avoid tolls, then tap Start. " +
            "During live navigation, tap the search icon or Search along route and Add stop to change the destination; tap the route ETA bar to see alternatives and tap the better route; tap the speaker icon to mute or unmute voice; tap the recenter button to follow the vehicle again. " +
            "To explore the map, slide the map with swipe_xy or drag_map_pin, long_press_xy on the map to drop a pin, tap the pin card for details, pinch_xy with scale above 1.3 to zoom in and below 0.7 to zoom out, double_tap_xy on the map to zoom in, and multi_touch_xy with two fingers to pan or rotate the map. " +
            "After every Maps action, check the fresh screenshot or read_screen before the next step. " +
            "For Messenger, Viber, or SMS replies, call open_and_read_chat first to read the Me and Them thread (bottom = newest). " +
            replyRule +
            "$mem Installed apps: $apps. Current screen: $screen"
        val normalizedModel = if (modelId.startsWith("models/")) modelId else "models/$modelId"
        return JSONObject().put(
            "setup",
            JSONObject()
                .put("model", normalizedModel)
                .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")))
                .put("inputAudioTranscription", JSONObject())
                .put("outputAudioTranscription", JSONObject())
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
                .put("tools", JSONObject().put("functionDeclarations", buildDeclarations()))
        )
    }

    private fun buildDeclarations(): JSONArray {
        fun fn(name: String, desc: String, props: JSONObject, req: List<String>) = JSONObject()
            .put("name", name)
            .put("description", desc)
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", props)
                    .put("required", JSONArray(req))
            )
        fun str(d: String) = JSONObject().put("type", "STRING").put("description", d)
        return JSONArray()
            .put(fn("generate_image", "Generate an image with Gemini and show it inside the Maple chat UI", JSONObject().put("prompt", str("Detailed image description")), listOf("prompt")))
            .put(fn("web_search", "Search the live web with Google and show the result on the user's screen", JSONObject().put("query", str("Search query")), listOf("query")))
            .put(fn("web_search_and_compare", "Search the live web for current facts, PHP prices, reviews, and multi-product comparisons, and show the result on the user's screen", JSONObject().put("query", str("Search query or products to compare")), listOf("query")))
            .put(fn("open_and_read_chat", "Open a Messenger, Viber, or Messages SMS thread and read visible Me and Them messages", JSONObject().put("app_name", str("Messenger, Viber, or Messages")).put("sender", str("Contact name or phone number")), listOf("app_name", "sender")))
            .put(fn("send_chat_reply", "Type a reply inside the open chat based strictly on what was discussed; respects auto-reply setting and protected keyword checks", JSONObject().put("reply_text", str("Relevant reply based on the chat content")).put("user_confirmed", str("true only after the user explicitly says yes/send it; otherwise false")), listOf("reply_text")))
            .put(fn("analyze_active_maps_route", "Inspect the currently open Google Maps route and alternate ETA options in Two-wheeler mode without reopening Maps", JSONObject().put("confirm", str("true")), listOf("confirm")))
            .put(fn("pick_maps_route_in_place", "Tap an alternate route label or road name directly inside the open Google Maps screen", JSONObject().put("route_hint", str("Road name, ETA text, or faster")), listOf("route_hint")))
            .put(fn("switch_to_motorcycle_route", "Switch the open Google Maps screen to Two-wheeler motorcycle mode and enable Avoid tolls without reopening Maps", JSONObject().put("confirm", str("true")), listOf("confirm")))
            .put(fn("read_screen", "Capture a live screenshot and read TopElements and BottomElements labels and coordinates", JSONObject().put("max_items", str("60")), listOf("max_items")))
            .put(fn("open_app", "Open any installed app by name or package", JSONObject().put("package_name", str("App name")), listOf("package_name")))
            .put(fn("search_in_app", "Search inside Netflix, YouTube, Facebook, TikTok, Lazada, or Shopee", JSONObject().put("app", str("App")).put("query", str("Query")), listOf("app", "query")))
            .put(fn("close_app", "Close active or named app", JSONObject().put("app_name", str("App or empty")), listOf("app_name")))
            .put(fn("resume_last_activity", "Resume the last Netflix movie, YouTube video, or browser article", JSONObject().put("category", str("netflix, youtube, article, or any")).put("day", str("yesterday, today, or any")), listOf("category", "day")))
            .put(fn("change_maps_destination_on_screen", "Tap Google Maps UI mid-trip to type and start a new destination", JSONObject().put("destination", str("New destination")), listOf("destination")))
            .put(fn("navigate_google_maps", "Start navigation in Google Maps", JSONObject().put("destination", str("Place")), listOf("destination")))
            .put(fn("media_control", "Control playback or volume", JSONObject().put("action", str("play, pause, toggle, next, previous, volume_up, volume_down, mute")), listOf("action")))
            .put(fn("click_by_text", "Tap visible button, text, or icon description on screen", JSONObject().put("text", str("Visible text or icon label")), listOf("text")))
            .put(fn("tap_xy", "Tap exact screen coordinates", JSONObject().put("x", str("X pixel, 0..1000 norm, or 0..1 ratio")).put("y", str("Y pixel, 0..1000 norm, or 0..1 ratio")), listOf("x", "y")))
            .put(fn("long_press_xy", "Press and hold at exact screen coordinates", JSONObject().put("x", str("X pixel, 0..1000 norm, or 0..1 ratio")).put("y", str("Y pixel, 0..1000 norm, or 0..1 ratio")).put("hold_ms", str("Hold time in milliseconds, default 650")), listOf("x", "y")))
            .put(fn("double_tap_xy", "Double-tap exact screen coordinates, for example to zoom in Google Maps", JSONObject().put("x", str("X pixel, 0..1000 norm, or 0..1 ratio")).put("y", str("Y pixel, 0..1000 norm, or 0..1 ratio")), listOf("x", "y")))
            .put(fn("swipe_screen", "Swipe up, down, left, or right in any app", JSONObject().put("direction", str("up, down, left, or right")), listOf("direction")))
            .put(fn("swipe_xy", "Slide one finger from a start point to an end point, for example to pan the Google Maps map", JSONObject().put("start_x", str("Start X pixel, 0..1000 norm, or 0..1 ratio")).put("start_y", str("Start Y pixel, 0..1000 norm, or 0..1 ratio")).put("end_x", str("End X pixel, 0..1000 norm, or 0..1 ratio")).put("end_y", str("End Y pixel, 0..1000 norm, or 0..1 ratio")).put("duration_ms", str("Slide time in milliseconds, default 350")), listOf("start_x", "start_y", "end_x", "end_y")))
            .put(fn("hold_drag_xy", "Press and hold at a point, then slide to another point without lifting the finger", JSONObject().put("start_x", str("Start X pixel, 0..1000 norm, or 0..1 ratio")).put("start_y", str("Start Y pixel, 0..1000 norm, or 0..1 ratio")).put("end_x", str("End X pixel, 0..1000 norm, or 0..1 ratio")).put("end_y", str("End Y pixel, 0..1000 norm, or 0..1 ratio")).put("hold_ms", str("Hold time before dragging in milliseconds, default 600")).put("drag_ms", str("Drag time in milliseconds, default 500")), listOf("start_x", "start_y", "end_x", "end_y")))
            .put(fn("pinch_xy", "Two-finger pinch zoom and optional rotate at a screen point; use for Google Maps zoom", JSONObject().put("x", str("Center X pixel, 0..1000 norm, or 0..1 ratio")).put("y", str("Center Y pixel, 0..1000 norm, or 0..1 ratio")).put("scale", str("Above 1 zooms in, below 1 zooms out; default 1.5")).put("rotate_deg", str("Optional rotation in degrees, default 0")).put("duration_ms", str("Gesture time in milliseconds, default 450")), listOf("x", "y", "scale")))
            .put(fn("multi_touch_xy", "Run up to 5 simultaneous finger slides (multi-touch) for two-finger pan, rotate, or multi-finger gestures", JSONObject().put("fingers", str("JSON array of fingers: [{\\\"x1\\\":0.3,\\\"y1\\\":0.5,\\\"x2\\\":0.7,\\\"y2\\\":0.5,\\\"start_ms\\\":0,\\\"duration_ms\\\":400}]")).put("duration_ms", str("Default time per finger in milliseconds, default 400")), listOf("fingers")))
            .put(fn("system_action", "Run Android global action", JSONObject().put("action", str("home, back, recents, notifications, or quick_settings")), listOf("action")))
            .put(fn("drag_map_pin", "Pan the map to reposition the pin", JSONObject().put("dx", str("Horizontal pixels")).put("dy", str("Vertical pixels")), listOf("dx", "dy")))
            .put(fn("type_text", "Type text into the focused input field", JSONObject().put("text", str("Text")), listOf("text")))
            .put(fn("submit_search", "Press keyboard Enter or Search key", JSONObject().put("confirm", str("true")), listOf("confirm")))
            .put(fn("go_back", "Press Android Back button", JSONObject().put("confirm", str("true")), listOf("confirm")))
            .put(fn("swipe_up", "Swipe up to scroll or advance video", JSONObject().put("direction", str("up")), listOf("direction")))
            .put(fn("wait_and_read_screen", "Wait 1-5 seconds then read the screen", JSONObject().put("seconds", str("2")), listOf("seconds")))
            .put(fn("remember_fact", "Save user preference, contact, or habit", JSONObject().put("fact", str("Fact")), listOf("fact")))
            .put(fn("save_custom_routine", "Save a reusable multi-step routine", JSONObject().put("trigger_phrase", str("Trigger")).put("steps", str("Steps")), listOf("trigger_phrase", "steps")))
    }

    // WebSocket I/O & server messages

    private fun handleServerMessage(raw: String) {
        val json = try {
            JSONObject(raw)
        } catch (ignored: Exception) {
            return
        }
        val serverContent = json.optJSONObject("serverContent")
        if (serverContent != null) {
            serverContent.optJSONObject("inputTranscription")
                ?.optString("text")
                ?.takeIf { it.isNotBlank() }
                ?.let { transcript ->
                    val alreadyDecided = synchronized(turnLock) { turnDecided }
                    if (!alreadyDecided) {
                        val wake = ConversationManager.getWakeWord(context)
                        if (ConversationManager.isStealthOffCommand(transcript, wake)) {
                            stealthTurn = false
                        } else if (ConversationManager.hasLeadingWakeWord(transcript, wake)) {
                            stealthTurn = true
                        }
                        var ownerOk = true
                        if (VoiceProfileManager.isVoiceLockEnabled(context)) {
                            val pcm = takeTurnPcm()
                            ownerOk = pcm.isNotEmpty() &&
                                VoiceProfileManager.verifyPcmSync(context, pcm, transcript).verified
                        }
                        var callsToRun: List<JSONArray> = emptyList()
                        val buffered = synchronized(turnLock) {
                            turnOwnerRejected = !ownerOk
                            turnDecided = true
                            if (ownerOk) {
                                callsToRun = ArrayList(pendingToolCalls)
                            }
                            pendingToolCalls.clear()
                            val audio = pendingAudio.toByteArray()
                            val text = pendingText.toString()
                            pendingAudio.reset()
                            pendingText.setLength(0)
                            Pair(audio, text)
                        }
                        if (!ownerOk) {
                            // Not the owner's voice: drop this turn and its tool calls.
                            buffered.first.fill(0)
                        } else {
                            if (stealthTurn) {
                                buffered.first.fill(0)
                            } else {
                                if (buffered.first.isNotEmpty()) onAudioPcm24k(buffered.first)
                                if (buffered.second.isNotEmpty()) {
                                    ChatUiBridge.addAssistant(
                                        buffered.second,
                                        links = RichMediaHelper.extractLinksFromReply("", buffered.second)
                                    )
                                    onTranscript(buffered.second)
                                }
                                ChatUiBridge.addUser(transcript)
                            }
                            onTranscript(transcript)
                            for (calls in callsToRun) executeToolCalls(calls)
                        }
                    } else {
                        val rejected = synchronized(turnLock) { turnOwnerRejected }
                        if (!rejected) {
                            if (!stealthTurn) ChatUiBridge.addUser(transcript)
                            onTranscript(transcript)
                        }
                    }
                }
            serverContent.optJSONObject("modelTurn")
                ?.optJSONArray("parts")
                ?.let { parts ->
                    for (i in 0 until parts.length()) {
                        val part = parts.getJSONObject(i)
                        part.optString("text").takeIf { it.isNotEmpty() }?.let { replyText ->
                            val show = synchronized(turnLock) {
                                when {
                                    stealthTurn -> false
                                    turnOwnerRejected -> false
                                    turnDecided -> true
                                    else -> {
                                        pendingText.append(replyText)
                                        false
                                    }
                                }
                            }
                            if (show) {
                                ChatUiBridge.addAssistant(
                                    replyText,
                                    links = RichMediaHelper.extractLinksFromReply("", replyText)
                                )
                                onTranscript(replyText)
                            }
                        }
                        val inline = part.optJSONObject("inlineData")
                        if (inline != null && inline.optString("mimeType").startsWith("audio/pcm")) {
                            pauseFramesForAudio = true
                            val pcm = Base64.decode(inline.optString("data"), Base64.DEFAULT)
                            val play = synchronized(turnLock) {
                                when {
                                    stealthTurn -> false
                                    turnOwnerRejected -> false
                                    turnDecided -> true
                                    else -> {
                                        pendingAudio.write(pcm)
                                        false
                                    }
                                }
                            }
                            if (play) onAudioPcm24k(pcm)
                        }
                    }
                }
            serverContent.optJSONObject("outputTranscription")
                ?.optString("text")
                ?.takeIf { it.isNotBlank() }
                ?.let { chunk ->
                    synchronized(replyLock) { replyBuffer.append(chunk) }
                }
            if (serverContent.optBoolean("turnComplete", false)) {
                val lockOnAtComplete = VoiceProfileManager.isVoiceLockEnabled(context)
                var rejectedThisTurn = false
                val flush = synchronized(turnLock) {
                    val wasDecided = turnDecided
                    rejectedThisTurn = turnOwnerRejected
                    val flushUndecided = !wasDecided && !stealthTurn && !lockOnAtComplete
                    val audio = if (flushUndecided) pendingAudio.toByteArray() else ByteArray(0)
                    val text = if (flushUndecided) pendingText.toString() else ""
                    pendingAudio.reset()
                    pendingText.setLength(0)
                    pendingToolCalls.clear()
                    turnDecided = false
                    turnOwnerRejected = false
                    Pair(audio, text)
                }
                if (flush.first.isNotEmpty()) onAudioPcm24k(flush.first)
                if (flush.second.isNotEmpty()) {
                    ChatUiBridge.addAssistant(
                        flush.second,
                        links = RichMediaHelper.extractLinksFromReply("", flush.second)
                    )
                    onTranscript(flush.second)
                }
                val fullReply = synchronized(replyLock) {
                    val t = replyBuffer.toString().trim()
                    replyBuffer.setLength(0)
                    t
                }
                if (fullReply.isNotEmpty() && !stealthTurn && !rejectedThisTurn) {
                    ChatUiBridge.addAssistant(
                        fullReply,
                        links = RichMediaHelper.extractLinksFromReply("", fullReply)
                    )
                    onTranscript(fullReply)
                }
                pauseFramesForAudio = false
                onTurnComplete()
            }
        }
        json.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            var runNow = true
            if (VoiceProfileManager.isVoiceLockEnabled(context)) {
                synchronized(turnLock) {
                    if (turnOwnerRejected) {
                        runNow = false
                    } else if (!turnDecided) {
                        // Hold tool calls until the speaker is verified for this turn.
                        pendingToolCalls.add(calls)
                        runNow = false
                    }
                }
            }
            if (runNow) executeToolCalls(calls)
        }
    }

    private fun executeToolCalls(calls: JSONArray) {
        scope.launch {
            val responses = JSONArray()
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i)
                val id = c.optString("id")
                val name = c.getString("name")
                val args = c.optJSONObject("args")?.toString() ?: "{}"
                val result = ToolExecutor.executeTool(context, name, args)
                responses.put(
                    JSONObject()
                        .put("id", id)
                        .put("name", name)
                        .put("response", JSONObject().put("result", result))
                )
            }
            sendTextFrame(JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)).toString())
            AssistantAccessibilityService.instance?.captureScreenJpegBase64 { b64 ->
                if (b64 != null && connected) {
                    lastFrameSig = computeQuickSignature(b64)
                    lastFrameLen = b64.length
                    sendScreenJpegBase64(b64)
                }
            }
        }
    }

    private fun readHttpHeaders(inp: InputStream): String {
        val buf = ByteArrayOutputStream()
        var state = 0
        while (true) {
            val b = inp.read()
            if (b == -1) break
            buf.write(b)
            state = when {
                b == '\r'.code && (state == 0 || state == 2) -> state + 1
                b == '\n'.code && (state == 1 || state == 3) -> state + 1
                else -> 0
            }
            if (state == 4) break
        }
        return buf.toString("UTF-8")
    }

    private fun readLoop(inp: InputStream) {
        while (connected) {
            val b0 = inp.read()
            val b1 = inp.read()
            if (b0 == -1 || b1 == -1) break
            val opcode = b0 and 0x0F
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                len = (((inp.read() and 0xFF) shl 8) or (inp.read() and 0xFF)).toLong()
            } else if (len == 127L) {
                len = 0L
                repeat(8) { len = (len shl 8) or (inp.read() and 0xFF).toLong() }
            }
            val payload = ByteArray(len.toInt())
            var off = 0
            while (off < payload.size) {
                val r = inp.read(payload, off, payload.size - off)
                if (r <= 0) break
                off += r
            }
            if (opcode == 0x8) break
            if (opcode == 0x1 || opcode == 0x2) {
                handleServerMessage(String(payload, 0, off, Charsets.UTF_8))
            }
        }
        val wasConnected = connected
        disconnect()
        if (wasConnected) onStatus("closed")
    }

    private fun sendTextFrame(text: String) {
        val out = output ?: return
        val data = text.toByteArray(Charsets.UTF_8)
        val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
        val frame = ByteArrayOutputStream()
        frame.write(0x81)
        when {
            data.size <= 125 -> frame.write(0x80 or data.size)
            data.size <= 65535 -> {
                frame.write(0x80 or 126)
                frame.write((data.size shr 8) and 0xFF)
                frame.write(data.size and 0xFF)
            }
            else -> {
                frame.write(0x80 or 127)
                val l = data.size.toLong()
                for (shift in 56 downTo 0 step 8) frame.write(((l shr shift) and 0xFF).toInt())
            }
        }
        frame.write(mask)
        for (i in data.indices) frame.write(data[i].toInt() xor mask[i % 4].toInt())
        synchronized(writeLock) {
            try {
                out.write(frame.toByteArray())
                out.flush()
            } catch (ignored: Exception) {
                disconnect()
            }
        }
    }
}
