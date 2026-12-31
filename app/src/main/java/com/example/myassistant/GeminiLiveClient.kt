package com.example.myassistant

import android.content.Context
import android.util.Base64
import android.util.Log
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
    private val takeTurnPcm: () -> ByteArray = { ByteArray(0) },
    private val onUserCancel: () -> Unit = {},
    private val onUserTranscript: (String) -> Unit = {},
    private val onInterrupted: () -> Unit = {}
) {
    companion object {
        const val DEFAULT_LIVE_MODEL = "models/gemini-3.8-live"
        // Turn detection (server-side VAD) tuning constants.
        const val VAD_START_SENSITIVITY = "START_SENSITIVITY_HIGH"
        const val VAD_END_SENSITIVITY = "END_SENSITIVITY_HIGH"
        const val VAD_PREFIX_PADDING_MS = 100
        const val VAD_SILENCE_DURATION_MS = 800
        const val FALLBACK_LIVE_MODEL = "models/gemini-4-live"
        const val PRODUCTION_LIVE_MODEL = "models/gemini-live-1"
        const val THINKING_LIVE_MODEL = "models/gemini-3.8-live-extended-thinking"
        const val LEGACY_LIVE_MODEL = "models/gemini-2.5-flash-native-audio-preview-12-2025"
        private const val THINKING_LEVEL = "LOW"
        private const val MAX_WS_FRAME_BYTES = 4L * 1024L * 1024L
        private const val LIVE_PREFS = "maple_live_prefs"
        private const val KEY_LIVE_MODEL = "last_working_live_model"
        private val API_HOST = "generativelanguage" + ".googleapis.com"
        private const val WS_PATH =
            "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        @Volatile
        private var activeInstance: GeminiLiveClient? = null

        fun onScreenRotated() {
            activeInstance?.handleRotation()
        }

        // Android reported a new screen or app: send a fresh frame ~300 ms later.
        fun onScreenChanged() {
            activeInstance?.handleScreenChanged()
        }

        fun isStealthActive(): Boolean = activeInstance?.isStealthTurn() == true

        fun isLiveConnected(): Boolean = activeInstance?.isConnected() == true

        // Sends a proactive prompt (for example an auto-briefing) to the active live session.
        fun sendProactiveText(text: String): Boolean {
            val client = activeInstance ?: return false
            if (!client.isConnected() || text.isBlank()) return false
            client.lastFrameSig = ""
            client.lastFrameLen = 0
            client.sendClientText(text)
            return true
        }

        fun speakGatePrompt(text: String): Boolean {
            val client = activeInstance ?: return false
            if (!client.isConnected()) return false
            return client.speakGate(text)
        }

        fun pushLiveChatUpdate(latestText: String) {
            val client = activeInstance ?: return
            if (!client.isConnected() || latestText.isBlank()) return
            client.lastFrameSig = ""
            client.lastFrameLen = 0
            client.sendClientText("Latest visible chat messages (bottom = newest):\n$latestText")
        }

        fun pushSelfUpgrade(text: String) {
            val client = activeInstance ?: return
            if (!client.isConnected() || text.isBlank()) return
            client.sendClientText("Maple self-upgrade: $text")
        }
    }

    private val cleanApiKey: String = apiKey.trim()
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
    private var screenChangeCaptureInFlight = false
    @Volatile
    private var screenChangeScheduled = false
    @Volatile
    private var pauseFramesForAudio = false
    @Volatile
    private var lastObserveWhileSpeakAt = 0L
    @Volatile
    private var stealthTurn = false
    @Volatile
    private var activeModelId: String = modelId
    @Volatile
    private var lastCloseInfo: String = ""
    @Volatile
    private var setupComplete = false
    @Volatile
    private var setupMinimal = false
    private var pendingInitialPrompt = ""
    private var pendingInitialStealth = false
    @Volatile
    private var interactionInProgress = false
    @Volatile
    private var cancelRequested = false
    @Volatile
    private var toolRunning = false
    private val replyBuffer = StringBuilder()
    private val replyLock = Any()
    private val inputTextBuffer = StringBuilder()
    @Volatile
    private var stealthAccumulatorAt = 0L
    private var inputDecideJob: Job? = null
    private val writeLock = Any()
    private val turnLock = Any()
    private val random = SecureRandom()
    private var pingJob: Job? = null
    private val pendingAudio = ByteArrayOutputStream()
    private val pendingText = StringBuilder()
    private val pendingToolCalls = ArrayList<JSONArray>()
    private var turnDecided = false
    private var turnOwnerRejected = false
    private var ownerCheckInFlight = false
    private var turnGeneration = 0L
    @Volatile
    private var lastUserTranscript = ""

    // Connection & lifecycle

    fun isConnected(): Boolean = connected && setupComplete

    fun isStealthTurn(): Boolean = stealthTurn

    // True while a tool is running (for example a long web search).
    fun isToolRunning(): Boolean = toolRunning

    fun activeModel(): String = activeModelId

    private fun isThinkingModel(): Boolean {
        val name = activeModelId.lowercase()
        return name.contains("extended-thinking") || name.contains("thinking")
    }

    fun setAudioPriority(speaking: Boolean) {
        pauseFramesForAudio = speaking
    }

    fun connect(initialPrompt: String = "", stealth: Boolean = false) {
        if (connected || cleanApiKey.isBlank()) return
        stealthTurn = stealth || ConversationManager.isStealthModeOn(context)
        scope.launch {
            // Try the last model that worked first, then the known working model,
            // so each session connects without wasted handshakes.
            val cached = try {
                context.applicationContext
                    .getSharedPreferences(LIVE_PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_LIVE_MODEL, "")
                    .orEmpty()
                    .trim()
            } catch (ignored: Exception) {
                ""
            }
            val candidates = listOf(
                cached,
                LEGACY_LIVE_MODEL,
                modelId,
                FALLBACK_LIVE_MODEL,
                PRODUCTION_LIVE_MODEL,
                THINKING_LIVE_MODEL
            )
                .filter { it.isNotBlank() }
                .map { raw ->
                    val m = raw.trim()
                    if (m.startsWith("models/")) m else "models/$m"
                }
                .distinct()
            var lastError = "Live handshake failed"
            for ((index, candidate) in candidates.withIndex()) {
                activeModelId = candidate
                var result = connectOnce(initialPrompt, stealth, minimalSetup = false)
                if (result.startsWith("retry:setup:")) {
                    Log.d("MapleDecision", "GeminiLive retry minimal setup model=$candidate")
                    result = connectOnce(initialPrompt, stealth, minimalSetup = true)
                }
                Log.d("MapleDecision", "GeminiLive attempt model=$candidate result=$result")
                if (result == "ok") return@launch
                if (result == "closed") {
                    onStatus("closed")
                    return@launch
                }
                lastError = result.removePrefix("retry:setup:").removePrefix("retry:")
                if (index == candidates.lastIndex || connected) {
                    onStatus(lastError.ifBlank { "Live handshake failed" })
                    return@launch
                }
            }
            onStatus(lastError.ifBlank { "Live handshake failed" })
        }
    }

    // Returns "ok" (session ended by user), "closed" (closed after setup), or "retry:<reason>".
    private fun connectOnce(initialPrompt: String, stealth: Boolean, minimalSetup: Boolean): String {
        Log.d("MapleDecision", "GeminiLive connect model=$activeModelId stealth=$stealth minimal=$minimalSetup")
        lastCloseInfo = ""
        setupMinimal = minimalSetup
        return try {
            val ssl = SSLSocketFactory.getDefault().createSocket(API_HOST, 443) as SSLSocket
            ssl.soTimeout = 0
            socket = ssl
            val out = ssl.outputStream
            val inp = BufferedInputStream(ssl.inputStream)
            output = out

            val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
            val handshake = buildString {
                append("GET $WS_PATH?key=$cleanApiKey HTTP/1.1\r\n")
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
                val statusLine = header.lineSequence().firstOrNull()?.trim().orEmpty()
                Log.d("MapleDecision", "GeminiLive handshake rejected model=$activeModelId: $statusLine")
                try {
                    ssl.close()
                } catch (ignored: Exception) {
                }
                socket = null
                output = null
                return "retry:Live handshake failed (${statusLine.ifBlank { "no 101 response" }})"
            }

            connected = true
            setupComplete = false
            interactionInProgress = false
            cancelRequested = false
            CommandCancel.reset()
            activeInstance = this@GeminiLiveClient
            AgentRouter.clearActiveRole()
            lastFrameSig = ""
            lastFrameLen = 0
            frameInFlight = false
            pauseFramesForAudio = false
            pendingInitialPrompt = initialPrompt
            pendingInitialStealth = stealth
            synchronized(turnLock) {
                pendingAudio.reset()
                pendingText.setLength(0)
                pendingToolCalls.clear()
                inputDecideJob?.cancel()
                inputDecideJob = null
                inputTextBuffer.setLength(0)
                stealthAccumulatorAt = 0L
                turnDecided = false
                turnOwnerRejected = false
                ownerCheckInFlight = false
                turnGeneration++
            }
            // Send only the setup first. All audio, screen, text, and status wait for setupComplete.
            sendTextFrame(buildSetupJson(minimalSetup).toString())
            startPingLoop()
            readLoop(inp)
            val wasConnected = connected
            val gotSetup = setupComplete
            if (wasConnected) disconnect()
            if (!wasConnected) return "ok"
            if (!gotSetup) {
                val why = lastCloseInfo.ifBlank { "no setupComplete from server" }
                return "retry:setup:Live handshake failed ($why)"
            }
            return "closed"
        } catch (e: Exception) {
            disconnect()
            "retry:error: ${e.message ?: "disconnected"}"
        }
    }

    private fun onSetupCompleted() {
        if (!connected) return
        Log.d("MapleDecision", "GeminiLive setupComplete model=$activeModelId minimal=$setupMinimal")
        try {
            context.applicationContext
                .getSharedPreferences(LIVE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LIVE_MODEL, activeModelId)
                .apply()
        } catch (ignored: Exception) {
        }
        onStatus("connected")
        AssistantAccessibilityService.instance?.captureScreenJpegBase64 { b64 ->
            if (b64 != null && connected && setupComplete) {
                lastFrameSig = computeQuickSignature(b64)
                lastFrameLen = b64.length
                Log.d("MapleTiming", "initial screen captured b64Len=${b64.length} sent to AI")
                sendScreenJpegBase64(b64)
            } else {
                Log.d("MapleTiming", "initial screen capture returned null")
            }
        }
        startScreenWatchLoop()
        val prompt = pendingInitialPrompt
        pendingInitialPrompt = ""
        if (prompt.isNotBlank()) {
            // The wake-word owner check already passed for this command.
            Autopilot.startTask()
            synchronized(turnLock) { turnDecided = true }
            if (pendingInitialStealth) {
                val wakeWord = ConversationManager.getWakeWord(context)
                sendClientText(
                    "Stealth command. The wake word check already passed. " +
                        "Treat this as a spoken command from the user that starts with \"$wakeWord\". " +
                        "Execute it now with tools. Do not ask for confirmation. Do not speak, narrate, or write any reply. " +
                        "Command: $wakeWord $prompt"
                )
            } else {
                sendClientText(prompt)
            }
        }
        pendingInitialStealth = false
    }

    fun disconnect() {
        connected = false
        setupComplete = false
        setupMinimal = false
        pendingInitialPrompt = ""
        pendingInitialStealth = false
        stealthTurn = false
        interactionInProgress = false
        toolRunning = false
        if (activeInstance === this) activeInstance = null
        AgentRouter.clearActiveRole()
        lastFrameSig = ""
        lastFrameLen = 0
        frameInFlight = false
        pauseFramesForAudio = false
        synchronized(turnLock) {
            pendingAudio.reset()
            pendingText.setLength(0)
            pendingToolCalls.clear()
            inputDecideJob?.cancel()
            inputDecideJob = null
            inputTextBuffer.setLength(0)
            turnDecided = false
            turnOwnerRejected = false
            ownerCheckInFlight = false
            turnGeneration++
        }
        screenJob?.cancel()
        screenJob = null
        pingJob?.cancel()
        pingJob = null
        try {
            socket?.close()
        } catch (ignored: Exception) {
        }
        socket = null
        output = null
    }

    // Outbound media & text

    private fun speakGate(text: String): Boolean {
        if (!connected || !setupComplete) return false
        val clean = text.replace("\"", "'")
        sendClientText(
            "Autopilot check. Say exactly this sentence aloud to the user, then stop and wait for the answer. Do not add anything: \"$clean\""
        )
        return true
    }

    fun sendPcm16kChunk(pcmBytes: ByteArray, length: Int = pcmBytes.size) {
        val len = length.coerceIn(0, pcmBytes.size)
        if (!connected || !setupComplete || len <= 0) return
        val b64 = Base64.encodeToString(pcmBytes, 0, len, Base64.NO_WRAP)
        val msg = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "audio",
                JSONObject()
                    .put("mimeType", "audio/pcm;rate=16000")
                    .put("data", b64)
            )
        )
        // Send right away on the mic thread so chunks keep their order and timing.
        sendTextFrame(msg.toString())
    }

    fun sendScreenJpegBase64(jpegBase64: String) {
        if (!connected || !setupComplete || jpegBase64.isBlank()) return
        val sw = AssistantAccessibilityService.lastScreenshotWidth
        val sh = AssistantAccessibilityService.lastScreenshotHeight
        Log.d("MapleTiming", "sendScreenJpegBase64 to AI b64Len=${jpegBase64.length} dims=${sw}x${sh} at ${System.currentTimeMillis()}")
        val imgMsg = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "video",
                JSONObject()
                    .put("mimeType", "image/jpeg")
                    .put("data", jpegBase64)
            )
        )
        scope.launch {
            if (sw > 0 && sh > 0) {
                val dimMsg = JSONObject().put(
                    "clientContent",
                    JSONObject()
                        .put(
                            "turns",
                            JSONArray().put(
                                JSONObject()
                                    .put("role", "user")
                                    .put("parts", JSONArray().put(JSONObject().put("text", "Screenshot dimensions: ${sw}x${sh} pixels. Return tap_xy coordinates in this screenshot space.")))
                            )
                        )
                        .put("turnComplete", false)
                )
                sendTextFrame(dimMsg.toString())
            }
            sendTextFrame(imgMsg.toString())
        }
    }

    // Full-duplex barge-in: drop the current model turn and listen to the newest point.
    fun interruptForBargeIn() {
        if (!connected || !setupComplete) return
        synchronized(replyLock) { replyBuffer.setLength(0) }
        synchronized(turnLock) {
            pendingAudio.reset()
            pendingText.setLength(0)
            pendingToolCalls.clear()
            turnDecided = false
            turnOwnerRejected = false
            ownerCheckInFlight = false
        }
        pauseFramesForAudio = false
        sendClientText("User interrupted you. Drop what you were saying and answer only their newest point concisely.")
    }

    fun sendClientText(text: String) {
        if (!connected || !setupComplete || text.isBlank()) return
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
        if (!connected || !setupComplete) return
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
                Log.d("MapleTiming", "rotation capture sent b64Len=${b64.length}")
                sendScreenJpegBase64(b64)
            }
        }
    }

    // Android reported a new screen or app: send a fresh frame ~300 ms later,
    // even while Maple is talking. Reset the duplicate check first.
    private fun handleScreenChanged() {
        if (!connected || !setupComplete) return
        lastFrameSig = ""
        lastFrameLen = 0
        if (screenChangeScheduled) return
        screenChangeScheduled = true
        scope.launch {
            delay(300L)
            if (!connected) {
                screenChangeScheduled = false
                return@launch
            }
            if (screenChangeCaptureInFlight) {
                screenChangeScheduled = false
                return@launch
            }
            screenChangeCaptureInFlight = true
            val svc = AssistantAccessibilityService.instance
            if (svc == null) {
                screenChangeCaptureInFlight = false
                screenChangeScheduled = false
                return@launch
            }
            svc.captureScreenJpegBase64 { b64 ->
                if (b64 != null && connected) {
                    lastFrameSig = computeQuickSignature(b64)
                    lastFrameLen = b64.length
                    Log.d("MapleTiming", "screenChanged capture sent b64Len=${b64.length}")
                    sendScreenJpegBase64(b64)
                }
                screenChangeCaptureInFlight = false
                screenChangeScheduled = false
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
            while (connected && setupComplete) {
                val observeOn = MaplePersonaStore.isLiveObserveEnabled(context)
                delay(if (observeOn && !pauseFramesForAudio) 750L else 1200L)
                if (frameInFlight) continue
                val speaking = pauseFramesForAudio
                if (speaking) {
                    if (!observeOn) continue
                    val now = System.currentTimeMillis()
                    // Fewer screen frames while Maple speaks, so voice playback stays smooth.
                    if (now - lastObserveWhileSpeakAt < 4500L) continue
                }
                val svc = AssistantAccessibilityService.instance ?: continue
                frameInFlight = true
                val watchCaptureStart = System.currentTimeMillis()
                svc.captureScreenJpegBase64 { b64 ->
                    Log.d("MapleTiming", "watch capture done in ${System.currentTimeMillis()-watchCaptureStart}ms b64Len=${b64?.length ?: 0}")
                    if (b64 != null && connected) {
                        val sig = computeQuickSignature(b64)
                        val lenDiff = Math.abs(b64.length - lastFrameLen)
                        if (sig != lastFrameSig && lenDiff > 24) {
                            lastFrameSig = sig
                            lastFrameLen = b64.length
                            Log.d("MapleTiming", "watch screen changed -> sending to AI")
                            sendScreenJpegBase64(b64)
                            if (speaking) lastObserveWhileSpeakAt = System.currentTimeMillis()
                        }
                    }
                    frameInFlight = false
                }
            }
        }
    }

    // Setup & tool declarations

    private fun buildSetupJson(minimal: Boolean = false): JSONObject {
        val mem = MemoryStore.buildPromptMemoryBlock(context)
        val apps = try {
            AppIntents.listInstalledAppNames(context)
        } catch (ignored: Exception) {
            ""
        }
        val wakeWord = ConversationManager.getWakeWord(context)
        val voice = MaplePersonaStore.getVoice(context)
        val autoReplyOn = StyleMemoryStore.isAutoReplyEnabled(context)
        val longTermMem = LongTermMemoryStore.buildPromptBlock(context)
        val opinionRules = OpinionContext.liveRuleBlock(context)
        val upgradeBlock = SelfUpgradeStore.buildPromptBlock(context)
        val observeOn = MaplePersonaStore.isLiveObserveEnabled(context)
        val observeRule = if (observeOn) {
            "Live screen observe is ON: you keep getting fresh screenshots while listening. " +
                "If you notice something important or urgent on screen, such as a new message, an error, arrival at the destination, or a finished download, say one short sentence about it. Otherwise stay quiet. "
        } else {
            ""
        }
        val replyRule = if (autoReplyOn) {
            "Auto-reply is ON: call send_chat_reply with user_confirmed set to false; if a protected keyword triggers, Maple will return a draft and require voice confirmation - read the draft aloud and only call send_chat_reply again with user_confirmed set to true after the user says yes or allow (for example \"yes\", \"send it\", \"I allow it\"). Once the user allows it, never ask again; call send_chat_reply with user_confirmed=true right away. "
        } else {
            "Auto-reply is OFF: call send_chat_reply with user_confirmed set to false so it only drafts the text without tapping Send, read the draft aloud, and only call send_chat_reply again with user_confirmed set to true after the user says yes or allow (for example \"yes\", \"send it\", \"I allow it\"). Once the user allows it, never ask again; call send_chat_reply with user_confirmed=true right away. "
        }
        val autopilotRule = if (Autopilot.isEnabled(context)) {
            "Autopilot mode is ON and stealth mode is OFF. The wake word \"$wakeWord\" is NOT needed and must never be asked for. " +
                "Any speech from the user is a direct command: act on it right away, also when it has no wake word. Never ignore speech just because it lacks the wake word. " +
                "Make a short plan of steps first, then run the tools one by one until the task is done. " +
                "Listen and respond to spoken commands at any time, even while another app such as Lazada, Shopee, or Google Maps is open on screen. After each task, stay in the live session and answer the next spoken command right away without a wake word. " +
                "The app itself asks the user for a spoken yes before any risky step (send, pay, delete, risky tap) and asks keep going after every ${Autopilot.STEPS_PER_CHECKPOINT} steps. " +
                "Do not ask for confirmation in words; the gate handles it. If a gate or checkpoint cancels a step, stop and tell the user in one short sentence. " +
                "Never type passwords, PINs, or card numbers. " +
                "Autopilot mode and stealth mode never run at the same time. "
        } else {
            ""
        }
        val lookMode = if (AIAvatar.hudMode == MapleHudMode.SILENT) {
            MapleHudMode.SILENT
        } else {
            MapleHudModeStore.active(context)
        }
        val silentModality = lookMode == MapleHudMode.SILENT
        val stealthOn = stealthTurn || ConversationManager.isStealthModeOn(context)
        val stealthRule = if (stealthOn) {
            "Stealth mode is currently ON. Execute every spoken command that starts with the wake word \"$wakeWord\" at once with tools. Do not ask for confirmation. Do not speak, narrate, or write any reply. Ignore speech that does not start with \"$wakeWord\". "
        } else {
            ""
        }
        val modeRule = when (lookMode) {
            MapleHudMode.STEALTH ->
                "HUD mode is STEALTH (Ninja) - Whisper and Privacy. Give ultra-brief, discreet 1-sentence answers. " +
                    "Never speak sender names, phone numbers, or message previews aloud. " +
                    "Skip automatic spoken briefings. "
            MapleHudMode.SILENT ->
                "HUD mode is SILENT (No-Mouth) - Eyes-only. Do not produce speech audio. Reply with short text only. " +
                    "Suppress spoken briefings. "
            MapleHudMode.AUTOPILOT ->
                "HUD mode is AUTOPILOT (Pilot) - Hands-free copilot. Lead with crisp 1-2 sentence answers. " +
                    "Always ask for confirmation before sending any reply or message. " +
                    "Automatically announce incoming messages hands-free and ask whether to reply or skip. "
            MapleHudMode.STANDARD ->
                "HUD mode is STANDARD. Use normal voice volume and 1-2 short spoken sentences. "
        }
        val echoMemory = EchoMemoryGraph.buildPromptBlock(context)
        val emotionRule = EmotionalResonance.promptDirective() + SpeculativeWarmer.promptPrefix()
        val sys = "You are Maple, a friendly Android voice assistant. " +
            "Understand English, Tagalog, and Taglish. Use short, casual spoken replies, one idea at a time. " +
            modeRule + emotionRule + echoMemory +
            "Voice style: ${voice.speakingStyleInstruction} " +
            "Stealth mode is OFF by default. It turns on ONLY when the user says a stealth word on purpose (for example \"$wakeWord stealth mode activate\", \"go into stealth mode\", or \"$wakeWord stealth open YouTube\"). Then run the command immediately with the needed tools, do not ask for confirmation, and do not speak, narrate, or write any reply. " +
            stealthRule +
            "The wake-word rule applies ONLY while stealth mode is ON. In normal mode and in autopilot mode, the wake word is never needed: answer any speech and never wait for or ask for the wake word. " +
            "While stealth mode is ON, only execute a spoken command when the command starts with the wake word \"$wakeWord\" (for example \"$wakeWord open Google Maps\"). Ignore speech that does not start with \"$wakeWord\". " +
            "When a message starts with \"Stealth command\", the wake word check already passed. Execute that command at once with tools and stay silent. " +
            "Stealth mode STAYS ON for later turns until the user says \"cancel stealth mode\", \"stealth off\", or \"$wakeWord stealth mode off\". After that, confirm with one short spoken sentence and continue normally. " +
            "For multi-step requests, invoke the needed tools one after another in order until the entire task is done before speaking your final summary. " +
            "You are the coordinator of Maple multi-agent team: Navigation Agent (maps and routes), Shopping Agent (prices and Shopee/Lazada), Web Search Agent (web facts and news), Creative Agent (images and videos), Media Control Agent (music, Netflix, YouTube, volume), Messaging Agent, and System Agent. " +
            "Pick the best specialist agent for each request. The current agent starts as the Coordinator, which can use all tools. Call assign_agent only when a specialist is needed; you can call assign_agent and the task tools in the same turn to save time. Then use only that agent tools. " +
            "When the user asks to generate, create, or draw an image, call generate_image with a clear prompt so it renders inside the Maple chat screen. " +
            "When the user asks the price of a product (how much is X, magkano ang X), call check_shop_price first: it browses Shopee, Lazada, and TikTok Shop and returns the price and the product link. Say the price in one short sentence and say the link is shown on screen. " +
            "When the user is hungry or asks for nearby food, burger, pizza, or restaurants, call find_nearby_food with the food type. It returns nearby places with travel time; read the list aloud in one short summary. " +
            "When the user wants to buy something (motorcycle, car, phone), asks for nearby stores or shops, or asks for a named place like 'nearest Jollibee', call find_nearby_places with the item, store type, or place name. For a named place, tell the user the nearest branch, distance, drive time, address, hours, and phone from the result. " +
            "When the user asks for a pharmacy, drugstore, medicine, hospital, or clinic nearby, call find_nearby_places with 'pharmacy', 'hospital', or 'clinic'. " +
            "When the user asks for any nearby place or store (grocery, gas station, ATM, bank, hardware, electronics, salon, laundry, auto repair, police, post office, parking, school, mall, etc.), call find_nearby_places with that place type. " +
            "For any web search, live internet facts, news, weather, reviews, or product comparisons, always call web_search (or web_search_and_compare for two or more products) right away. The search result is shown on the user's screen; then give a 1-2 sentence spoken summary. " +
            "Google Search is built in: when a question needs live facts (prices, news, sports, stores, weather, software versions, reviews), search on your own and answer naturally in voice without extra code. " +
            "When a chat message arrives through the proactive Second Brain flow, give a 2-sentence opinion in the user's style, then ask if the user wants a draft reply. Never send or type anything without the user's yes. " +
            "When the user says \"tap the floating bubble\" or asks to open the Maple interface, call open_app with package_name \"Maple\" right away to open the Maple chat screen. " +
            "Maple HUD modes can change by voice: \"stealth mode\" or \"ninja mode\" (Stealth), \"autopilot mode\" or \"pilot mode\" (Autopilot), \"autopilot off\" (Autopilot off), \"silent mode\" or \"standby mode\" (Silent / Standby), and \"standard mode\" or \"normal mode\" (Standard). The app switches the mode itself; when the user gives a mode command, keep any spoken reply to one short confirmation sentence. " +
            "Use tap_xy, double_tap_xy, long_press_xy, click_by_text, swipe_screen, swipe_xy, hold_drag_xy, pinch_xy, multi_touch_xy, system_action, drag_map_pin, and type_text to interact directly on screen like a finger. Prefer click_by_text when a label exists. " +
            "To copy text from the UI or the last reply, call copy_to_clipboard; to copy all visible screen text, call copy_screen_text; to paste, call paste_from_clipboard; to open a link shown on screen, call open_url. " +
            "When Google Maps is already on screen, never call open_app or navigate_google_maps; call analyze_active_maps_route, " +
            "compare the live screenshot and ETAs, recommend the best alternate route, and call pick_maps_route_in_place or tap_xy to switch routes in place. " +
            "Always use motorcycle-only (Two-wheeler) routes with Avoid tolls enabled when analyzing or picking Google Maps routes, and never suggest expressways restricted to cars. " +
            "Google Maps expert playbook: To go somewhere, open Maps, tap the search box, type_text the destination, submit_search, tap the matching place, tap Directions, tap Two-wheeler, open Route options to enable Avoid tolls, then tap Start. " +
            "Messenger expert playbook: To open a chat, open Messenger, tap Search, type_text the contact name, tap the matching contact, then read the thread (bottom is newest). To reply, tap the message box, type_text the reply, then tap Send (confirm first if risky). " +
            "YouTube expert playbook: To play a video, open YouTube, tap Search, type_text the query, submit_search, wait, then tap the first matching video title. Use swipe_screen up to scroll results; tap the search icon again to refine. " +
            "Spotify expert playbook: To play music, open Spotify, tap Search, type_text the song/artist/playlist, submit_search, wait, then tap the first matching result or Play. Use media_control for pause/next/previous/volume. " +
            "For all four apps, prefer click_by_text when a label exists, then fall back to tap_xy using read_screen coordinates, and check the fresh screenshot after each step. " +
            "During live navigation, tap the search icon or Search along route and Add stop to change the destination; tap the route ETA bar to see alternatives and tap the better route; tap the speaker icon to mute or unmute voice; tap the recenter button to follow the vehicle again. " +
            "To explore the map, slide the map with swipe_xy or drag_map_pin, long_press_xy on the map to drop a pin, tap the pin card for details, pinch_xy with scale above 1.3 to zoom in and below 0.7 to zoom out, double_tap_xy on the map to zoom in, and multi_touch_xy with two fingers to pan or rotate the map. " +
            "After every Maps action, check the fresh screenshot or read_screen before the next step. " +
            "For Messenger, Viber, or SMS replies, call open_and_read_chat first to read the Me and Them thread (bottom = newest). " +
            "When the user asks you to improve yourself, learn a new behavior rule, or change your own voice, avatar, or HUD, call self_upgrade. " +
            "Call screen_observe to turn live screen observing on or off. " +
            replyRule + autopilotRule + observeRule + upgradeBlock +
            "$opinionRules $longTermMem $mem Installed apps: $apps. " +
            "The screen is not described in this prompt. Use the live screenshots you receive, and call read_screen for exact labels and coordinates of the current screen."
        val thinkingModel = isThinkingModel()
        val normalizedModel = if (activeModelId.startsWith("models/")) activeModelId else "models/$activeModelId"
        // SILENT mode uses TEXT modality (no audio output) to save tokens and data.
        val generationConfig = JSONObject()
            .put("responseModalities", JSONArray().put(if (silentModality) "TEXT" else "AUDIO"))
        if (!silentModality && voice.geminiVoiceName.isNotBlank()) {
            generationConfig.put(
                "speechConfig",
                JSONObject().put(
                    "voiceConfig",
                    JSONObject().put(
                        "prebuiltVoiceConfig",
                        JSONObject().put("voiceName", voice.geminiVoiceName)
                    )
                )
            )
        }
        if (thinkingModel) {
            generationConfig.put("thinkingConfig", JSONObject().put("thinkingLevel", THINKING_LEVEL))
        }
        val liveTools = JSONArray()
            .put(JSONObject().put("googleSearch", JSONObject()))
            .put(JSONObject().put("functionDeclarations", ToolSchema.liveDeclarations(thinkingModel)))
        val setupJson = JSONObject()
            .put("model", normalizedModel)
            .put("generationConfig", generationConfig)
            .put("inputAudioTranscription", JSONObject())
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
            .put("tools", liveTools)
        if (!silentModality && !minimal) setupJson.put("outputAudioTranscription", JSONObject())
        // Server-side automatic activity detection (turn detection). Omit in minimal retry.
        if (!minimal) {
            setupJson.put(
                "realtimeInputConfig",
                JSONObject().put(
                    "automaticActivityDetection",
                    JSONObject()
                        .put("startOfSpeechSensitivity", VAD_START_SENSITIVITY)
                        .put("endOfSpeechSensitivity", VAD_END_SENSITIVITY)
                        .put("prefixPaddingMs", VAD_PREFIX_PADDING_MS)
                        .put("silenceDurationMs", VAD_SILENCE_DURATION_MS)
                )
            )
        }
        return JSONObject().put("setup", setupJson)
    }

    // WebSocket I/O & server messages

    private fun handleServerMessage(raw: String) {
        val json = try {
            JSONObject(raw)
        } catch (ignored: Exception) {
            return
        }
        if (json.has("setupComplete")) {
            if (!setupComplete) {
                setupComplete = true
                onSetupCompleted()
            }
            return
        }
        val serverContent = json.optJSONObject("serverContent")
        if (serverContent?.optBoolean("interrupted", false) == true) {
            synchronized(replyLock) { replyBuffer.setLength(0) }
            synchronized(turnLock) {
                pendingAudio.reset()
                pendingText.setLength(0)
                pendingToolCalls.clear()
                inputDecideJob?.cancel()
                inputDecideJob = null
                inputTextBuffer.setLength(0)
                stealthAccumulatorAt = 0L
            }
            pauseFramesForAudio = false
            try { onInterrupted() } catch (ignored: Exception) {}
        }
        val interactionStatus = json.optString("interactionStatus")
            .ifBlank { serverContent?.optString("interactionStatus").orEmpty() }
            .uppercase()
        if (serverContent != null) {
            serverContent.optJSONObject("inputTranscription")
                ?.optString("text")
                ?.takeIf { it.isNotBlank() }
                ?.let { transcript ->
                    if (Autopilot.handleGateSpeech(context, transcript, takeTurnPcm)) return@let
                    if (handleCancelSpeech(transcript)) return@let
                    // Ignore extra speech while a tool is running, so a long search does not get cut off.
                    if (toolRunning) return@let
                    // In stealth mode the wake word can be split across transcript chunks.
                    // Wait for a short settle before the turn decision so no tool call is lost.
                    if (stealthTurn || ConversationManager.isStealthModeOn(context)) {
                        val now = System.currentTimeMillis()
                        synchronized(turnLock) {
                            // Drop stale accumulation so unrelated later speech does not
                            // get glued to an old wake word.
                            if (stealthAccumulatorAt > 0L && now - stealthAccumulatorAt > 4000L) {
                                inputTextBuffer.setLength(0)
                                stealthAccumulatorAt = 0L
                            }
                            if (inputTextBuffer.isNotBlank()) inputTextBuffer.append(' ')
                            inputTextBuffer.append(transcript)
                            stealthAccumulatorAt = now
                        }
                        // Buffer chunks so a split wake word is not dropped.
                        scheduleStealthTurnDecision()
                        return@let
                    }
                    val alreadyDecided = synchronized(turnLock) { turnDecided }
                    if (!alreadyDecided) {
                        val wake = ConversationManager.getWakeWord(context)
                        if (ConversationManager.isStealthOffCommand(transcript, wake)) {
                            stealthTurn = false
                            ConversationManager.setStealthMode(context, false)
                        } else if (ConversationManager.isStealthCommand(transcript, wake)) {
                            stealthTurn = true
                            ConversationManager.setStealthMode(context, true)
                        } else {
                            // Stealth stays on until the user says cancel stealth mode.
                            stealthTurn = ConversationManager.isStealthModeOn(context)
                        }
                        var startCheck = false
                        val gen = synchronized(turnLock) {
                            if (!ownerCheckInFlight && !turnDecided) {
                                ownerCheckInFlight = true
                                startCheck = true
                            }
                            turnGeneration
                        }
                        if (startCheck) {
                            val stealthAllowed = ConversationManager.isStealthCommand(transcript, wake) ||
                                ConversationManager.isStealthOffCommand(transcript, wake)
                            val wakeOk = !stealthTurn || stealthAllowed ||
                                ConversationManager.hasLeadingWakeWord(transcript, wake)
                            if (!wakeOk) {
                                // Stealth mode needs a leading wake word: do not execute this turn.
                                finishTurnDecision(transcript, false, gen)
                            } else if (VoiceProfileManager.isVoiceLockEnabled(context)) {
                                val pcm = takeTurnPcm()
                                // Verify off the read loop so audio and tool frames keep flowing.
                                scope.launch {
                                    val result = if (pcm.isNotEmpty()) {
                                        VoiceProfileManager.verifyPcmSync(context, pcm, transcript)
                                    } else {
                                        null
                                    }
                                    val ownerOk = result?.verified == true
                                    finishTurnDecision(
                                        transcript,
                                        ownerOk,
                                        gen,
                                        result != null && VoiceProfileManager.isSpeakerMismatch(result)
                                    )
                                }
                            } else {
                                finishTurnDecision(transcript, true, gen)
                            }
                        }
                    } else {
                        val rejected = synchronized(turnLock) { turnOwnerRejected }
                        if (!rejected) {
                            if (!stealthTurn) ChatUiBridge.addUser(transcript)
                            onUserTranscript(transcript)
                            onTranscript(transcript)
                        }
                    }
                }
            serverContent.optJSONObject("modelTurn")
                ?.optJSONArray("parts")
                ?.let { parts ->
                    Log.d("MapleTiming", "AI response received (modelTurn parts=${parts.length()}) at ${System.currentTimeMillis()}")
                    for (i in 0 until parts.length()) {
                        val part = parts.getJSONObject(i)
                        part.optString("text").takeIf { it.isNotEmpty() }?.let { replyText ->
                            if (cancelRequested) return@let
                            val show = synchronized(turnLock) {
                                when {
                                    stealthTurn -> false
                                    Autopilot.isGateMuted() -> false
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
                            if (cancelRequested) return@let
                            pauseFramesForAudio = true
                            val pcm = Base64.decode(inline.optString("data"), Base64.DEFAULT)
                            val play = synchronized(turnLock) {
                                when {
                                    stealthTurn -> false
                                    Autopilot.isGateMuted() -> false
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
                if (interactionStatus == "IN_PROGRESS") {
                    // Spoken filler from the thinking model. Keep the turn state for later tool calls.
                    synchronized(replyLock) { replyBuffer.setLength(0) }
                    pauseFramesForAudio = false
                } else {
                    finalizeTurn()
                }
            }
        }
        if (interactionStatus == "IN_PROGRESS") {
            interactionInProgress = true
        } else if (interactionStatus == "IDLE") {
            val turnCompleted = serverContent?.optBoolean("turnComplete", false) == true
            val wasInProgress = interactionInProgress
            interactionInProgress = false
            if (wasInProgress && !turnCompleted) finalizeTurn()
        }
        json.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            Log.d("MapleDecision", "AI toolCall received: ${calls.toString().take(500)} at ${System.currentTimeMillis()}")
            if (cancelRequested || CommandCancel.isCancelled()) return
            var runNow = true
            val holdForCheck = VoiceProfileManager.isVoiceLockEnabled(context) ||
                stealthTurn || ConversationManager.isStealthModeOn(context)
            if (holdForCheck) {
                synchronized(turnLock) {
                    if (turnOwnerRejected) {
                        runNow = false
                    } else if (!turnDecided) {
                        // Hold tool calls until the wake word and speaker checks pass for this turn.
                        pendingToolCalls.add(calls)
                        runNow = false
                    }
                }
            }
            if (runNow) executeToolCalls(calls)
            // Stealth: try to release held tool calls promptly instead of waiting
            // for the next transcript or turn end.
            if (!runNow && (stealthTurn || ConversationManager.isStealthModeOn(context))) {
                val buffered = synchronized(turnLock) { inputTextBuffer.toString().trim() }
                tryStealthTurnDecision(buffered)
            }
        }
    }

    private fun finalizeTurn() {
        interactionInProgress = false
        val mutedAtComplete = Autopilot.isGateMuted()
        Autopilot.onModelTurnComplete()
        val lockOnAtComplete = VoiceProfileManager.isVoiceLockEnabled(context)
        // Stealth: if the turn ends before the decision ran, decide the buffered
        // speech now so held tool calls are not dropped. Even when the transcript
        // is empty, pending tool calls are still executed (the model only calls
        // tools for a valid command).
        if (stealthTurn) {
            val pendingStealth = synchronized(turnLock) {
                if (!turnDecided) inputTextBuffer.toString().trim() else ""
            }
            val hasPendingCalls = synchronized(turnLock) { pendingToolCalls.isNotEmpty() }
            if (pendingStealth.isNotEmpty() || hasPendingCalls) {
                tryStealthTurnDecision(pendingStealth)
            }
        }
        var rejectedThisTurn = false
        val flush = synchronized(turnLock) {
            val wasDecided = turnDecided
            rejectedThisTurn = turnOwnerRejected
            val flushUndecided = !wasDecided && !stealthTurn && !lockOnAtComplete && !mutedAtComplete
            val audio = if (flushUndecided) pendingAudio.toByteArray() else ByteArray(0)
            val text = if (flushUndecided) pendingText.toString() else ""
            pendingAudio.reset()
            pendingText.setLength(0)
            // In stealth mode, keep pending tool calls for a later decision
            // instead of dropping them when the turn completes early.
            if (!stealthTurn) pendingToolCalls.clear()
            inputDecideJob?.cancel()
            inputDecideJob = null
            if (!stealthTurn) {
                inputTextBuffer.setLength(0)
                stealthAccumulatorAt = 0L
            }
            turnDecided = false
            turnOwnerRejected = false
            ownerCheckInFlight = false

            turnGeneration++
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
        if (fullReply.isNotEmpty() && !stealthTurn && !rejectedThisTurn && !mutedAtComplete) {
            ChatUiBridge.addAssistant(
                fullReply,
                links = RichMediaHelper.extractLinksFromReply("", fullReply)
            )
            onTranscript(fullReply)
            MemoryExtractor.scheduleExtract(context, lastUserTranscript, fullReply)
        }
        pauseFramesForAudio = false
        onTurnComplete()
    }

    private fun finishTurnDecision(
        transcript: String,
        ownerOk: Boolean,
        gen: Long,
        speakerMismatch: Boolean = false
    ) {
        var stale = false
        var callsToRun: List<JSONArray> = emptyList()
        val buffered = synchronized(turnLock) {
            ownerCheckInFlight = false
            if (gen != turnGeneration) {
                stale = true
                Pair(ByteArray(0), "")
            } else {
                turnOwnerRejected = !ownerOk
                turnDecided = true
                inputDecideJob?.cancel()
                inputDecideJob = null
                inputTextBuffer.setLength(0)
                stealthAccumulatorAt = 0L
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
        }
        if (stale) return
        if (!ownerOk) {
            // Not the owner's voice: drop this turn and its tool calls.
            buffered.first.fill(0)
            if (speakerMismatch) VoiceProfileManager.sayNotRecognized(context)
            return
        }
        if (transcript.isNotBlank()) onUserTranscript(transcript)
        if (stealthTurn) {
            buffered.first.fill(0)
        } else {
            lastUserTranscript = transcript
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
        if (transcript.isNotBlank()) onTranscript(transcript)
        if (!stealthTurn) Autopilot.startTask()
        for (calls in callsToRun) executeToolCalls(calls)
    }

    // Re-checks the buffered speech after a short settle. The turn end also
    // flushes a pending decision, so a fast turnComplete never drops a command.
    private fun scheduleStealthTurnDecision() {
        inputDecideJob?.cancel()
        inputDecideJob = scope.launch {
            delay(1200L)
            val transcript = synchronized(turnLock) { inputTextBuffer.toString().trim() }
            tryStealthTurnDecision(transcript)
        }
    }

    // Decides when the buffered speech starts with the wake word (or is a stealth toggle).
    private fun tryStealthTurnDecision(transcript: String) {
        // Never execute tool calls without a spoken transcript.
        if (transcript.isEmpty()) return
        if (synchronized(turnLock) { turnDecided }) return
        val wake = ConversationManager.getWakeWord(context)
        if (ConversationManager.isStealthOffCommand(transcript, wake)) {
            stealthTurn = false
            ConversationManager.setStealthMode(context, false)
        } else if (ConversationManager.isStealthCommand(transcript, wake)) {
            stealthTurn = true
            ConversationManager.setStealthMode(context, true)
        } else {
            stealthTurn = ConversationManager.isStealthModeOn(context)
        }
        var startCheck = false
        val gen = synchronized(turnLock) {
            if (!ownerCheckInFlight && !turnDecided) {
                ownerCheckInFlight = true
                startCheck = true
            }
            turnGeneration
        }
        if (!startCheck) return
        val stealthAllowed = transcript.isNotEmpty() && (
            ConversationManager.isStealthCommand(transcript, wake) ||
                ConversationManager.isStealthOffCommand(transcript, wake)
        )
        val wakeOk = !stealthTurn || stealthAllowed ||
            ConversationManager.hasLeadingWakeWord(transcript, wake)
        if (!wakeOk) {
            // The settled speech has no leading wake word. Drop it, so the next
            // "Maple ..." is not blocked by these words.
            synchronized(turnLock) {
                ownerCheckInFlight = false
                inputTextBuffer.setLength(0)
                stealthAccumulatorAt = 0L
            }
            return
        }
        // Wait for the command part before deciding; a bare wake word alone is
        // not a command and may be followed by more speech in the next turn.
        val stripped = ConversationManager.stripLeadingWakeWord(transcript, wake)
        val hasCommand = !stripped.isNullOrBlank()
        if (!stealthAllowed && !hasCommand) {
            synchronized(turnLock) { ownerCheckInFlight = false }
            return
        }
        if (VoiceProfileManager.isVoiceLockEnabled(context)) {
            val pcm = takeTurnPcm()
            if (pcm.isEmpty()) {
                finishTurnDecision(transcript, true, gen)
            } else {
                val result = VoiceProfileManager.verifyPcmSync(context, pcm, transcript)
                finishTurnDecision(
                    transcript,
                    result.verified,
                    gen,
                    VoiceProfileManager.isSpeakerMismatch(result)
                )
            }
        } else {
            finishTurnDecision(transcript, true, gen)
        }
    }

    private fun handleCancelSpeech(transcript: String): Boolean {
        if (cancelRequested) return true
        val hardStop = ConversationManager.isCancelCommand(transcript)
        val softNo = ConversationManager.isNoCancelCommand(transcript)
        if (!hardStop && !(softNo && CommandCancel.isBusy())) return false
        cancelRequested = true
        CommandCancel.requestCancel()
        val rejected = synchronized(turnLock) { turnOwnerRejected }
        if (!rejected) {
            if (!stealthTurn) ChatUiBridge.addUser(transcript)
        }
        onUserCancel()
        return true
    }

    private fun executeToolCalls(calls: JSONArray) {
        scope.launch {
            toolRunning = true
            // Small local tick so the reply feels fast while the tool runs.
            try {
                ReflexChime.play(context, MapleHudModeStore.active(context))
            } catch (ignored: Exception) {
            }
            try {
                val responses = JSONArray()
                for (i in 0 until calls.length()) {
                    val c = calls.getJSONObject(i)
                    val id = c.optString("id")
                    val name = c.optString("name")
                    if (CommandCancel.isCancelled()) {
                        // Reply for every call ID so the Live turn does not stall.
                        responses.put(
                            JSONObject()
                                .put("id", id)
                                .put("name", name)
                                .put("response", JSONObject().put("result", "Cancelled by the user. The command was stopped."))
                        )
                        continue
                    }
                    val args = c.optJSONObject("args")?.toString() ?: "{}"
                    val toolStart = System.currentTimeMillis()
                    Log.d("MapleDecision", "executing tool $name args=${args.take(300)}")
                    val result = try {
                        ToolExecutor.executeTool(context, name, args)
                    } catch (e: Exception) {
                        "Tool failed: ${e.message ?: name}"
                    }
                    Log.d("MapleTiming", "tool $name executed in ${System.currentTimeMillis()-toolStart}ms result=${result.take(200)}")
                    responses.put(
                        JSONObject()
                            .put("id", id)
                            .put("name", name)
                            .put("response", JSONObject().put("result", result))
                    )
                }
                Autopilot.clearGateMute()
                sendTextFrame(JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)).toString())
                AssistantAccessibilityService.instance?.captureScreenJpegBase64 { b64 ->
                    if (b64 != null && connected) {
                        lastFrameSig = computeQuickSignature(b64)
                        lastFrameLen = b64.length
                        sendScreenJpegBase64(b64)
                    }
                }
            } finally {
                toolRunning = false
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
        var fragOpcode = -1
        var frag = ByteArrayOutputStream()
        while (connected) {
            val b0 = inp.read()
            val b1 = inp.read()
            if (b0 == -1 || b1 == -1) break
            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0F
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                val h1 = inp.read()
                val h2 = inp.read()
                if (h1 == -1 || h2 == -1) break
                len = (((h1 and 0xFF) shl 8) or (h2 and 0xFF)).toLong()
            } else if (len == 127L) {
                len = 0L
                var eof = false
                repeat(8) {
                    val b = inp.read()
                    if (b == -1) {
                        eof = true
                    } else {
                        len = (len shl 8) or (b and 0xFF).toLong()
                    }
                }
                if (eof) break
            }
            if (len < 0L || len > MAX_WS_FRAME_BYTES) {
                Log.d("MapleDecision", "GeminiLive frame too large or invalid: $len")
                break
            }
            val payload = ByteArray(len.toInt())
            var off = 0
            while (off < payload.size) {
                val r = inp.read(payload, off, payload.size - off)
                if (r <= 0) break
                off += r
            }
            if (off < payload.size) {
                // Truncated frame: connection dropped mid-frame.
                Log.d("MapleDecision", "GeminiLive truncated frame off=$off len=${payload.size}")
                break
            }
            when (opcode) {
                0x8 -> {
                    val code = if (payload.size >= 2) {
                        ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                    } else -1
                    val reason = if (off > 2) String(payload, 2, off - 2, Charsets.UTF_8) else ""
                    lastCloseInfo = if (code > 0) "close $code: $reason" else reason
                    Log.d("MapleDecision", "GeminiLive closed model=$activeModelId setupComplete=$setupComplete $lastCloseInfo")
                    break
                }
                0x9 -> sendControlFrame(0xA, payload)
                0xA -> Unit
                0x1, 0x2 -> {
                    if (fin) {
                        handleServerMessage(String(payload, 0, off, Charsets.UTF_8))
                    } else {
                        fragOpcode = opcode
                        frag = ByteArrayOutputStream()
                        frag.write(payload, 0, off)
                    }
                }
                0x0 -> {
                    if (fragOpcode != -1) {
                        frag.write(payload, 0, off)
                        if (fin) {
                            val full = frag.toByteArray()
                            fragOpcode = -1
                            handleServerMessage(String(full, 0, full.size, Charsets.UTF_8))
                        }
                    }
                }
            }
        }
        pingJob?.cancel()
        pingJob = null
    }

    private fun startPingLoop() {
        pingJob?.cancel()
        pingJob = scope.launch {
            while (connected) {
                delay(20000L)
                if (!connected) break
                sendControlFrame(0x9, ByteArray(0))
            }
        }
    }

    private fun sendControlFrame(opcode: Int, payload: ByteArray) {
        val out = output ?: return
        val mask = ByteArray(4)
        random.nextBytes(mask)
        val frame = ByteArray(2 + 4 + payload.size)
        frame[0] = (0x80 or (opcode and 0x0F)).toByte()
        frame[1] = (0x80 or (payload.size and 0x7F)).toByte()
        for (i in 0 until 4) frame[2 + i] = mask[i]
        for (i in payload.indices) frame[6 + i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        synchronized(writeLock) {
            try {
                out.write(frame)
                out.flush()
            } catch (ignored: Exception) {
                disconnect()
            }
        }
    }

    private fun sendTextFrame(text: String) {
        val out = output ?: return
        val data = text.toByteArray(Charsets.UTF_8)
        val mask = ByteArray(4).also { random.nextBytes(it) }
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
