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
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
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
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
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
        const val ACTION_INCOMING_MESSAGE = "com.example.myassistant.INCOMING_MESSAGE"
        const val EXTRA_SENDER = "sender"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_APP_NAME = "app_name"
        private const val CHANNEL_ID = "assistant_overlay_channel"
        private const val NOTIF_ID = 1001
        private const val MIC_RATE = 16000
        private const val SPK_RATE = 24000
        var isRunning = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: TextView
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null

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

    // --- Service Lifecycle ---

    override fun onCreate() {
        super.onCreate()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return
        }
        isRunning = true
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyAssistant::Wake").apply {
                acquire(3600000L)
            }
        } catch (ignored: Exception) {
        }

        createNotificationChannel()
        val notif = buildNotification("Say " + ConversationManager.getWakeWord(this) + " to start Live voice")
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

        setupBubbleOverlay()
        recreateSpeechRecognizer()
        mainHandler.postDelayed({ listenForWakeWord() }, 300L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_INCOMING_MESSAGE -> {
                val sender = intent.getStringExtra(EXTRA_SENDER).orEmpty()
                val msg = intent.getStringExtra(EXTRA_MESSAGE).orEmpty()
                val appName = intent.getStringExtra(EXTRA_APP_NAME).orEmpty().ifEmpty { "Messenger" }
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
        stopLiveSession()
        serviceScope.cancel()
        try {
            speechRecognizer?.destroy()
        } catch (ignored: Exception) {
        }
        try {
            if (::bubbleView.isInitialized) windowManager.removeView(bubbleView)
        } catch (ignored: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (ignored: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // --- Notification & Power ---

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
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return b.setContentTitle("MyAndroidAssistant")
            .setContentText(status)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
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

    // --- Overlay Bubble ---

    private fun setupBubbleOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val sizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 58f, resources.displayMetrics).toInt()
        bubbleView = TextView(this).apply {
            text = "AI"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1E88E5"))
                setStroke(4, Color.WHITE)
            }
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            sizePx, sizePx, type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 260
        }
        var ix = 0
        var iy = 0
        var tx = 0f
        var ty = 0f
        bubbleView.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    ix = params.x
                    iy = params.y
                    tx = e.rawX
                    ty = e.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = ix + (e.rawX - tx).toInt()
                    params.y = iy + (e.rawY - ty).toInt()
                    try {
                        windowManager.updateViewLayout(v, params)
                    } catch (ignored: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (Math.abs(e.rawX - tx) + Math.abs(e.rawY - ty) < 15f) {
                        if (liveSessionActive) {
                            stopLiveSession()
                        } else {
                            startLiveSession("")
                        }
                    }
                    true
                }
                else -> false
            }
        }
        try {
            windowManager.addView(bubbleView, params)
        } catch (ignored: Exception) {
            stopSelf()
        }
    }

    private fun updateBubble(label: String, hex: String) {
        mainHandler.post {
            if (::bubbleView.isInitialized) {
                bubbleView.text = label
                (bubbleView.background as? GradientDrawable)?.setColor(Color.parseColor(hex))
            }
        }
    }

    // --- Wake Word Recognition ---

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

    private fun listenForWakeWord() {
        if (!isRunning || liveSessionActive) return
        if (!LlmClient.isOnline(this)) {
            updateBubble("OFF", "#757575")
            mainHandler.postDelayed({ listenForWakeWord() }, 3000L)
            return
        }
        mainHandler.post {
            if (liveSessionActive) return@post
            try {
                if (speechRecognizer == null) recreateSpeechRecognizer()
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, ConversationManager.getLocale(this@FloatingAssistantService))
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                }
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(p: Bundle?) {
                        if (!liveSessionActive) updateBubble("AI", "#1E88E5")
                    }

                    override fun onPartialResults(partial: Bundle?) {
                        val txt = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()?.trim().orEmpty()
                        val wake = ConversationManager.getWakeWord(this@FloatingAssistantService)
                        if (!liveSessionActive && ConversationManager.containsWakeWord(txt, wake)) {
                            try {
                                speechRecognizer?.stopListening()
                            } catch (ignored: Exception) {
                            }
                        }
                    }

                    override fun onResults(r: Bundle?) {
                        val spoken = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()?.trim().orEmpty()
                        handleWakeResult(spoken)
                    }

                    override fun onError(e: Int) {
                        if (liveSessionActive) return
                        if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == SpeechRecognizer.ERROR_CLIENT) {
                            recreateSpeechRecognizer()
                        }
                        mainHandler.postDelayed({ listenForWakeWord() }, 200L)
                    }

                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(v: Float) {}
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(t: Int, p: Bundle?) {}
                })
                speechRecognizer?.startListening(intent)
            } catch (ignored: Exception) {
                recreateSpeechRecognizer()
                mainHandler.postDelayed({ listenForWakeWord() }, 400L)
            }
        }
    }

    private fun handleWakeResult(spoken: String) {
        if (liveSessionActive) return
        if (spoken.isBlank()) {
            listenForWakeWord()
            return
        }
        val trained = ConversationManager.extractTrainedWakeWord(spoken)
        if (trained != null) {
            ConversationManager.setWakeWord(this, trained)
            listenForWakeWord()
            return
        }
        val wake = ConversationManager.getWakeWord(this)
        if (!ConversationManager.containsWakeWord(spoken, wake)) {
            listenForWakeWord()
            return
        }
        serviceScope.launch {
            val isOwner = VoiceProfileManager.verifySpeakerMatchesOwner(this@FloatingAssistantService)
            if (!isOwner) {
                updateBubble("AI", "#1E88E5")
                listenForWakeWord()
                return@launch
            }
            val remainder = ConversationManager.stripWakeWord(spoken, wake)
            startLiveSession(remainder)
        }
    }

    // --- Live Session & Audio ---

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

    private fun startLiveSession(initialPrompt: String) {
        if (liveSessionActive) return
        if (!LlmClient.isOnline(this)) {
            updateBubble("OFF", "#757575")
            listenForWakeWord()
            return
        }
        val apiKey = resolveGeminiApiKey()
        if (apiKey.isBlank()) {
            updateBubble("KEY", "#E53935")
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
        updateBubble("LIVE", "#E53935")
        initAudioTrack()
        val client = GeminiLiveClient(
            context = this,
            apiKey = apiKey,
            modelId = GeminiLiveClient.DEFAULT_LIVE_MODEL,
            onAudioPcm24k = { pcm ->
                modelSpeaking = true
                lastAudioChunkAt = System.currentTimeMillis()
                updateBubble("SPK", "#43A047")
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
                        if (liveSessionActive) updateBubble("LIVE", "#E53935")
                    }
                }
            },
            onTranscript = { text ->
                if (ConversationManager.isStopPhrase(text)) {
                    mainHandler.post { stopLiveSession() }
                }
            },
            onStatus = { status ->
                if (status != "connected") {
                    mainHandler.post { stopLiveSession() }
                }
            }
        )
        liveClient = client
        client.connect(initialPrompt)
        startMicStreamLoop(client)
    }

    private fun stopLiveSession() {
        if (!liveSessionActive && liveClient == null) return
        liveSessionActive = false
        modelSpeaking = false
        micJob?.cancel()
        micJob = null
        liveClient?.disconnect()
        liveClient = null
        releaseAudioTrack()
        updateBubble("AI", "#1E88E5")
        mainHandler.postDelayed({ listenForWakeWord() }, 300L)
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
                    MediaRecorder.AudioSource.MIC,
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
}
