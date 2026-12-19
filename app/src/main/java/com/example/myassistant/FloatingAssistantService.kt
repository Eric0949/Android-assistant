package com.example.myassistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class FloatingAssistantService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.myassistant.STOP_FLOATING"
        const val ACTION_START_LIVE = "com.example.myassistant.START_LIVE"
        const val ACTION_INCOMING_MESSAGE = "com.example.myassistant.INCOMING_MESSAGE"
        const val EXTRA_SENDER = "sender"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_APP_NAME = "app_name"
        private const val CHANNEL_ID = "assistant_overlay_channel"
        private const val NOTIF_ID = 1001
        private const val MIC_RATE = 16000
        private const val SPK_RATE = 24000
        private const val DOUBLE_PRESS_WINDOW_MS = 420L
        var isRunning = false
    }

    private enum class HudMode { HIDDEN, LISTENING, RESPONDING }

    private lateinit var windowManager: WindowManager
    private var hudOverlayView: UltronTopHudView? = null
    private var hudLayoutParams: WindowManager.LayoutParams? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null
    private var mediaSession: MediaSession? = null

    private var liveClient: GeminiLiveClient? = null
    private var micJob: Job? = null
    private var audioTrack: AudioTrack? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var liveSessionActive = false
    @Volatile
    private var modelSpeaking = false
    @Volatile
    private var lastAudioChunkAt = 0L
    @Volatile
    private var pendingSinglePressAt = 0L
    private var pendingSinglePressRunnable: Runnable? = null

    // Service lifecycle

    override fun onCreate() {
        super.onCreate()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return
        }
        isRunning = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyAssistant::Wake").apply {
                acquire(3600000L)
            }
        } catch (ignored: Exception) {
        }
        createNotificationChannel()
        val notif = buildNotification("Say " + ConversationManager.getWakeWord(this) + " or double-press headset button")
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (ignored: Exception) {
            stopSelf()
            return
        }
        setupTopHudOverlay()
        setupHeadsetMediaSession()
        recreateSpeechRecognizer()
        mainHandler.postDelayed({ listenForWakeWord() }, 300L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            Intent.ACTION_MEDIA_BUTTON -> {
                handleHeadsetKeyIntent(intent)
            }
            ACTION_START_LIVE -> {
                if (liveSessionActive) {
                    stopLiveSession()
                } else {
                    startLiveSession("")
                }
            }
            ACTION_INCOMING_MESSAGE -> {
                val sender = intent.getStringExtra(EXTRA_SENDER).orEmpty().trim()
                val msg = intent.getStringExtra(EXTRA_MESSAGE).orEmpty().trim()
                val appName = intent.getStringExtra(EXTRA_APP_NAME).orEmpty().trim().ifEmpty { "Messenger" }
                if (sender.isNotBlank() && msg.isNotBlank() && LlmClient.isOnline(this)) {
                    val prompt = if (StyleMemoryStore.isAutoReplyEnabled(this)) {
                        "New $appName message from $sender: $msg. First call open_and_read_chat with app_name $appName and sender $sender to inspect the full conversation, then call send_chat_reply with a direct reply based strictly on the chat content, and briefly tell me what you sent."
                    } else {
                        "Announce this new $appName message from $sender: $msg, and ask if I want to reply."
                    }
                    if (liveSessionActive) {
                        liveClient?.sendClientText(prompt)
                    } else {
                        startLiveSession(prompt)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        pendingSinglePressRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSinglePressRunnable = null
        pendingSinglePressAt = 0L
        setHudMode(HudMode.HIDDEN)
        stopLiveSession()
        routeBluetoothMic(false)
        releaseDuckFocus()
        try {
            mediaSession?.isActive = false
            mediaSession?.release()
        } catch (ignored: Exception) {
        }
        mediaSession = null
        serviceScope.cancel()
        try {
            speechRecognizer?.destroy()
        } catch (ignored: Exception) {
        }
        try {
            hudOverlayView?.let { windowManager.removeView(it) }
        } catch (ignored: Exception) {
        }
        hudOverlayView = null
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (ignored: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // Overlay HUD management

    private fun setupTopHudOverlay() {
        val sizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 168f, resources.displayMetrics).toInt()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 18f, resources.displayMetrics).toInt()
        }
        val view = UltronTopHudView(this).apply {
            visibility = View.GONE
        }
        try {
            windowManager.addView(view, params)
            hudOverlayView = view
            hudLayoutParams = params
        } catch (ignored: Exception) {
        }
    }

    private fun setHudMode(mode: HudMode, detail: String = "") {
        ChatUiBridge.setResponding(mode != HudMode.HIDDEN)
        mainHandler.post {
            val view = hudOverlayView ?: return@post
            val params = hudLayoutParams
            if (mode != HudMode.HIDDEN && params != null) {
                val compact = isOtherAppOpen()
                val targetDp = if (compact) 88f else 168f
                val targetPx = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP,
                    targetDp,
                    resources.displayMetrics
                ).toInt()
                if (params.width != targetPx || params.height != targetPx) {
                    params.width = targetPx
                    params.height = targetPx
                    params.y = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP,
                        if (compact) 10f else 18f,
                        resources.displayMetrics
                    ).toInt()
                    try {
                        windowManager.updateViewLayout(view, params)
                    } catch (ignored: Exception) {
                    }
                }
            }
            view.setState(mode, detail)
        }
    }

    private fun getHomeLauncherPackage(): String {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        return resolved?.activityInfo?.packageName.orEmpty()
    }

    private fun isOtherAppOpen(): Boolean {
        val activePkg = AssistantAccessibilityService.instance
            ?.rootInActiveWindow
            ?.packageName
            ?.toString()
            .orEmpty()
        if (activePkg.isEmpty() || activePkg == packageName || activePkg == getHomeLauncherPackage()) {
            return false
        }
        return true
    }

    // Headset & media button handling

    private fun setupHeadsetMediaSession() {
        try {
            val session = MediaSession(this, "MapleHeadsetTrigger")
            val state = PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE
                )
                .setState(PlaybackState.STATE_PAUSED, 0L, 1.0f)
                .build()
            session.setPlaybackState(state)
            val mediaBtnPending = PendingIntent.getService(
                this,
                2,
                Intent(this, FloatingAssistantService::class.java).apply {
                    action = Intent.ACTION_MEDIA_BUTTON
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            session.setMediaButtonReceiver(mediaBtnPending)
            session.setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    return handleHeadsetKeyIntent(mediaButtonIntent)
                }
                override fun onPlay() {
                    registerHeadsetPress(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                }
                override fun onPause() {
                    registerHeadsetPress(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                }
            })
            session.isActive = true
            mediaSession = session
        } catch (ignored: Exception) {
        }
    }

    private fun handleHeadsetKeyIntent(intent: Intent): Boolean {
        val keyEvent: KeyEvent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }
        if (keyEvent == null || keyEvent.action != KeyEvent.ACTION_DOWN || keyEvent.repeatCount > 0) {
            return false
        }
        return when (keyEvent.keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_VOICE_ASSIST -> {
                registerHeadsetPress(keyEvent.keyCode)
                true
            }
            else -> false
        }
    }

    private fun registerHeadsetPress(keyCode: Int) {
        val now = System.currentTimeMillis()
        if (pendingSinglePressAt > 0L && (now - pendingSinglePressAt) <= DOUBLE_PRESS_WINDOW_MS) {
            pendingSinglePressRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingSinglePressRunnable = null
            pendingSinglePressAt = 0L
            mainHandler.post {
                if (liveSessionActive) {
                    stopLiveSession()
                } else {
                    startLiveSession("")
                }
            }
            return
        }
        pendingSinglePressAt = now
        val forwardSingle = Runnable {
            pendingSinglePressAt = 0L
            pendingSinglePressRunnable = null
            forwardSinglePressToMediaApp(keyCode)
        }
        pendingSinglePressRunnable = forwardSingle
        mainHandler.postDelayed(forwardSingle, DOUBLE_PRESS_WINDOW_MS)
    }

    private fun forwardSinglePressToMediaApp(keyCode: Int) {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val forwardCode = if (keyCode == KeyEvent.KEYCODE_HEADSETHOOK || keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            } else {
                keyCode
            }
            val now = System.currentTimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, forwardCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now + 20L, KeyEvent.ACTION_UP, forwardCode, 0))
        } catch (ignored: Exception) {
        }
    }

    // Wake word recognition

    private fun recreateSpeechRecognizer() {
        try {
            speechRecognizer?.destroy()
        } catch (ignored: Exception) {
        }
        speechRecognizer = try {
            SpeechRecognizer.createSpeechRecognizer(this)
        } catch (ignored: Exception) {
            null
        }
    }

    private fun matchesWakeWordAccurate(candidates: List<String>, wake: String): String? {
        val normalizedWake = wake.trim().lowercase()
        val phoneticAliases = if (normalizedWake == "maple") {
            listOf("maple", "mapel", "maypel", "mabel", "maipel", "hey maple", "ok maple")
        } else {
            listOf(normalizedWake, "hey $normalizedWake", "ok $normalizedWake")
        }
        for (item in candidates) {
            val clean = item.trim()
            if (clean.isEmpty()) continue
            val lower = clean.lowercase()
            if (ConversationManager.containsWakeWord(clean, wake) ||
                phoneticAliases.any { lower.contains(it) }
            ) {
                return clean
            }
        }
        return null
    }

    private fun listenForWakeWord() {
        if (!isRunning || liveSessionActive) return
        setHudMode(HudMode.HIDDEN)
        if (!LlmClient.isOnline(this) || resolveGeminiApiKey().isBlank()) {
            mainHandler.postDelayed({ listenForWakeWord() }, 3000L)
            return
        }
        if (isMediaPlaying()) {
            mainHandler.postDelayed({ listenForWakeWord() }, 1500L)
            return
        }
        mainHandler.post {
            if (liveSessionActive || isMediaPlaying()) return@post
            try {
                if (speechRecognizer == null) recreateSpeechRecognizer()
                val locale = ConversationManager.getLocale(this@FloatingAssistantService)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, locale)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                }
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(p: Bundle?) {
                        if (!liveSessionActive) setHudMode(HudMode.HIDDEN)
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onPartialResults(partial: Bundle?) {
                        val list = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val wake = ConversationManager.getWakeWord(this@FloatingAssistantService)
                        val hit = matchesWakeWordAccurate(list, wake)
                        if (!liveSessionActive && hit != null) {
                            setHudMode(HudMode.LISTENING, "WAKE DETECTED")
                            try {
                                speechRecognizer?.stopListening()
                            } catch (ignored: Exception) {
                            }
                        }
                    }
                    override fun onResults(r: Bundle?) {
                        val list = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        handleWakeCandidates(list)
                    }
                    override fun onError(e: Int) {
                        if (liveSessionActive) return
                        setHudMode(HudMode.HIDDEN)
                        if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == SpeechRecognizer.ERROR_CLIENT) {
                            recreateSpeechRecognizer()
                        }
                        mainHandler.postDelayed({ listenForWakeWord() }, 280L)
                    }
                    override fun onRmsChanged(v: Float) {}
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(t: Int, p: Bundle?) {}
                })
                speechRecognizer?.startListening(intent)
            } catch (ignored: Exception) {
                recreateSpeechRecognizer()
                mainHandler.postDelayed({ listenForWakeWord() }, 450L)
            }
        }
    }

    private fun handleWakeCandidates(candidates: List<String>) {
        if (liveSessionActive) return
        if (candidates.isEmpty()) {
            listenForWakeWord()
            return
        }
        val first = candidates.first().trim()
        val trained = ConversationManager.extractTrainedWakeWord(first)
        if (trained != null) {
            ConversationManager.setWakeWord(this, trained)
            listenForWakeWord()
            return
        }
        val wake = ConversationManager.getWakeWord(this)
        val matched = matchesWakeWordAccurate(candidates, wake)
        if (matched == null) {
            listenForWakeWord()
            return
        }
        serviceScope.launch {
            val isOwner = VoiceProfileManager.verifySpeakerMatchesOwner(this@FloatingAssistantService)
            if (!isOwner) {
                setHudMode(HudMode.HIDDEN)
                listenForWakeWord()
                return@launch
            }
            val remainder = ConversationManager.stripWakeWord(matched, wake)
            startLiveSession(remainder)
        }
    }

    // Live session & audio streaming

    private fun startLiveSession(initialPrompt: String) {
        if (liveSessionActive) return
        val apiKey = resolveGeminiApiKey()
        if (!LlmClient.isOnline(this) || apiKey.isBlank()) {
            setHudMode(HudMode.HIDDEN)
            mainHandler.postDelayed({ listenForWakeWord() }, 2000L)
            return
        }
        wakeScreenIfOff()
        liveSessionActive = true
        modelSpeaking = false
        try {
            speechRecognizer?.destroy()
        } catch (ignored: Exception) {
        }
        speechRecognizer = null
        setHudMode(HudMode.LISTENING, "SPEAK COMMAND")
        requestDuckFocus()
        routeBluetoothMic(true)
        initAudioTrack()
        val client = GeminiLiveClient(
            context = this,
            apiKey = apiKey,
            modelId = GeminiLiveClient.DEFAULT_LIVE_MODEL,
            onAudioPcm24k = { pcm ->
                modelSpeaking = true
                liveClient?.setAudioPriority(true)
                lastAudioChunkAt = System.currentTimeMillis()
                setHudMode(HudMode.RESPONDING, "VOICE SYNTHESIS")
                try {
                    audioTrack?.write(pcm, 0, pcm.size)
                } catch (ignored: Exception) {
                }
            },
            onTurnComplete = {
                serviceScope.launch {
                    delay(250L)
                    if (System.currentTimeMillis() - lastAudioChunkAt >= 200L) {
                        modelSpeaking = false
                        liveClient?.setAudioPriority(false)
                        if (liveSessionActive) {
                            setHudMode(HudMode.LISTENING, "READY FOR NEXT COMMAND")
                        } else {
                            setHudMode(HudMode.HIDDEN)
                        }
                    }
                }
            },
            onTranscript = { text ->
                if (ConversationManager.isStopPhrase(text)) {
                    mainHandler.post { stopLiveSession() }
                } else if (liveSessionActive) {
                    setHudMode(
                        if (modelSpeaking) HudMode.RESPONDING else HudMode.LISTENING,
                        text
                    )
                }
            },
            onStatus = { status ->
                if (status != "connected") {
                    mainHandler.post {
                        Toast.makeText(
                            this@FloatingAssistantService,
                            "Live: $status",
                            Toast.LENGTH_SHORT
                        ).show()
                        stopLiveSession()
                    }
                }
            }
        )
        liveClient = client
        client.connect(initialPrompt)
        startMicStreamLoop(client)
    }

    private fun stopLiveSession() {
        liveSessionActive = false
        modelSpeaking = false
        setHudMode(HudMode.HIDDEN)
        micJob?.cancel()
        micJob = null
        liveClient?.disconnect()
        liveClient = null
        releaseAudioTrack()
        routeBluetoothMic(false)
        releaseDuckFocus()
        mainHandler.postDelayed({ listenForWakeWord() }, 300L)
    }

    @SuppressLint("MissingPermission")
    private fun startMicStreamLoop(client: GeminiLiveClient) {
        micJob?.cancel()
        micJob = serviceScope.launch(Dispatchers.IO) {
            delay(150L)
            val minBuf = AudioRecord.getMinBufferSize(
                MIC_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)
            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    MIC_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            } catch (ignored: Exception) {
                return@launch
            }
            val buf = ByteArray(3200)
            try {
                recorder.startRecording()
                while (isActive && liveSessionActive) {
                    if (!LlmClient.isOnline(this@FloatingAssistantService)) {
                        mainHandler.post { stopLiveSession() }
                        break
                    }
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0 && !modelSpeaking && client.isConnected()) {
                        client.sendPcm16kChunk(buf.copyOf(read))
                    }
                }
            } catch (ignored: Exception) {
            } finally {
                try {
                    recorder.stop()
                } catch (ignored: Exception) {
                }
                try {
                    recorder.release()
                } catch (ignored: Exception) {
                }
            }
        }
    }

    private fun initAudioTrack() {
        releaseAudioTrack()
        val minBuf = AudioTrack.getMinBufferSize(
            SPK_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SPK_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .apply { play() }
    }

    private fun releaseAudioTrack() {
        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (ignored: Exception) {
        }
        audioTrack = null
    }

    // Audio routing, focus, power & config helpers

    private fun routeBluetoothMic(enable: Boolean) {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (enable) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val btDevice = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                    }
                    if (btDevice != null) {
                        am.setCommunicationDevice(btDevice)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    if (am.isBluetoothScoAvailableOffCall) {
                        am.startBluetoothSco()
                        am.isBluetoothScoOn = true
                    }
                }
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am.clearCommunicationDevice()
                } else {
                    @Suppress("DEPRECATION")
                    am.isBluetoothScoOn = false
                    @Suppress("DEPRECATION")
                    am.stopBluetoothSco()
                }
                am.mode = AudioManager.MODE_NORMAL
            }
        } catch (ignored: Exception) {
        }
    }

    private fun resolveGeminiApiKey(): String {
        val prefs = getSharedPreferences("llm_prefs", Context.MODE_PRIVATE)
        val primaryUrl = prefs.getString("base_url", "").orEmpty()
        val primaryKey = prefs.getString("api_key", "").orEmpty().trim()
        if (primaryKey.isNotBlank() && (primaryUrl.isBlank() || primaryUrl.contains("googleapis"))) {
            return primaryKey
        }
        val poolMatch = ApiPoolManager.getAllEndpoints(this)
            .firstOrNull { ep -> ep.baseUrl.contains("googleapis") && ep.apiKey.isNotBlank() }
        return poolMatch?.apiKey ?: primaryKey
    }

    private fun isMediaPlaying(): Boolean {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.isMusicActive
    }

    private fun requestDuckFocus() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            )
        }
    }

    private fun releaseDuckFocus() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
    }

    private fun wakeScreenIfOff() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) {
                @Suppress("DEPRECATION")
                pm.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                    "MyAssistant::ScreenWake"
                ).acquire(5000L)
            }
        } catch (ignored: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Assistant Voice", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(status: String): Notification {
        val stopPending = PendingIntent.getService(
            this,
            0,
            Intent(this, FloatingAssistantService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        val listenPending = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingAssistantService::class.java).apply { action = ACTION_START_LIVE },
            PendingIntent.FLAG_IMMUTABLE
        )
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return b.setContentTitle("Maple Ultron HUD")
            .setContentText(status)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_btn_speak_now, "Listen", listenPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    // Custom overlay view

    private class UltronTopHudView(context: Context) : View(context) {
        private data class Vec3(val x: Float, val y: Float, val z: Float)
        private data class Projected(val sx: Float, val sy: Float, val depth: Float)

        private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val coreGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        private val nodes: List<Vec3>
        private val edges: List<Pair<Int, Int>>
        private val projected = ArrayList<Projected>(36)

        private var yaw = 0f
        private var pitch = 0.35f
        private var pulsePhase = 0f
        private var mode = HudMode.HIDDEN

        init {
            val count = 34
            val goldenAngle = Math.PI * (3.0 - Math.sqrt(5.0))
            val pts = ArrayList<Vec3>(count)
            for (i in 0 until count) {
                val y = 1f - (i.toFloat() / (count - 1).toFloat()) * 2f
                val ringR = Math.sqrt((1.0 - y * y).coerceAtLeast(0.0)).toFloat()
                val theta = goldenAngle * i
                val x = (Math.cos(theta) * ringR).toFloat()
                val z = (Math.sin(theta) * ringR).toFloat()
                pts.add(Vec3(x, y, z))
            }
            nodes = pts

            val links = ArrayList<Pair<Int, Int>>()
            val maxDistSq = 0.56f
            for (i in 0 until count) {
                for (j in i + 1 until count) {
                    val dx = pts[i].x - pts[j].x
                    val dy = pts[i].y - pts[j].y
                    val dz = pts[i].z - pts[j].z
                    if (dx * dx + dy * dy + dz * dz <= maxDistSq) {
                        links.add(i to j)
                    }
                }
            }
            edges = links
        }

        fun setState(newMode: HudMode, detail: String = "") {
            mode = newMode
            visibility = if (newMode == HudMode.HIDDEN) View.GONE else View.VISIBLE
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (mode == HudMode.HIDDEN) return

            val responding = mode == HudMode.RESPONDING
            val cx = width / 2f
            val cy = height / 2f
            val breathe = 1f + Math.sin(pulsePhase.toDouble()).toFloat() * (if (responding) 0.09f else 0.04f)
            val baseRadius = (minOf(width, height) * 0.39f) * breathe

            val coreR = if (responding) 245 else 239
            val coreG = if (responding) 158 else 68
            val coreB = if (responding) 11 else 68

            val accentR = if (responding) 239 else 245
            val accentG = if (responding) 68 else 158
            val accentB = if (responding) 68 else 11

            auraPaint.shader = RadialGradient(
                cx,
                cy,
                baseRadius * 1.28f,
                intArrayOf(
                    Color.argb(if (responding) 110 else 72, coreR, coreG, coreB),
                    Color.argb(28, accentR, accentG, accentB),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, baseRadius * 1.28f, auraPaint)

            val cosY = Math.cos(yaw.toDouble()).toFloat()
            val sinY = Math.sin(yaw.toDouble()).toFloat()
            val cosX = Math.cos(pitch.toDouble()).toFloat()
            val sinX = Math.sin(pitch.toDouble()).toFloat()
            val cameraDist = 2.85f

            projected.clear()
            for (n in nodes) {
                val x1 = n.x * cosY + n.z * sinY
                val z1 = -n.x * sinY + n.z * cosY
                val y2 = n.y * cosX - z1 * sinX
                val z2 = n.y * sinX + z1 * cosX

                val persp = cameraDist / (cameraDist - z2)
                val sx = cx + x1 * baseRadius * persp
                val sy = cy + y2 * baseRadius * persp
                val depth = ((z2 + 1f) * 0.5f).coerceIn(0f, 1f)
                projected.add(Projected(sx, sy, depth))
            }

            for ((a, b) in edges) {
                val pa = projected[a]
                val pb = projected[b]
                val avgDepth = (pa.depth + pb.depth) * 0.5f
                val alpha = (35 + avgDepth * 195).toInt().coerceIn(25, 235)
                edgePaint.strokeWidth = 1.1f + avgDepth * 2.1f
                edgePaint.color = if (avgDepth > 0.62f) {
                    Color.argb(alpha, coreR, coreG, coreB)
                } else {
                    Color.argb(alpha, accentR, accentG, accentB)
                }
                canvas.drawLine(pa.sx, pa.sy, pb.sx, pb.sy, edgePaint)
            }

            for (p in projected) {
                val r = 2.1f + p.depth * 3.8f
                val alpha = (65 + p.depth * 190).toInt().coerceIn(60, 255)
                nodePaint.color = if (p.depth > 0.72f) {
                    Color.argb(alpha, 255, 236, 200)
                } else {
                    Color.argb(alpha, coreR, coreG, coreB)
                }
                canvas.drawCircle(p.sx, p.sy, r, nodePaint)
            }

            coreGlowPaint.shader = RadialGradient(
                cx,
                cy,
                baseRadius * 0.34f,
                intArrayOf(
                    Color.argb(if (responding) 210 else 150, 255, 224, 178),
                    Color.argb(if (responding) 130 else 80, coreR, coreG, coreB),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, baseRadius * 0.34f, coreGlowPaint)

            yaw += if (responding) 0.048f else 0.022f
            pitch = 0.32f + Math.sin((yaw * 0.6f).toDouble()).toFloat() * 0.18f
            pulsePhase += if (responding) 0.18f else 0.07f
            postInvalidateOnAnimation()
        }
    }
}
