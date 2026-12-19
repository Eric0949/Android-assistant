package com.example.myassistant

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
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
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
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
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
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
    private lateinit var bubbleView: OrbView
    private var hudOverlayView: UltronOverlayHudView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var speakingAnimator: AnimatorSet? = null
    private var focusRequest: AudioFocusRequest? = null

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

    // Service lifecycle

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
                        "New $appName message from sender: msg. First call open_and_read_chat with app_name appName and sender sender to inspect the full conversation, then call send_chat_reply with a direct reply based strictly on the chat content, and briefly tell me what you sent."
                    } else {
                        "Announce this new $appName message from sender: msg, and ask if I want to reply."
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val params = bubbleParams ?: return
        if (!::bubbleView.isInitialized) return
        val (w, h) = AssistantAccessibilityService.instance?.getLiveScreenSize()
            ?: (resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels)
        params.x = params.x.coerceIn(0, (w - bubbleView.width).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (h - bubbleView.height).coerceAtLeast(0))
        try {
            windowManager.updateViewLayout(bubbleView, params)
        } catch (ignored: Exception) {
        }
    }

    override fun onDestroy() {
        isRunning = false
        stopOrbMotion()
        setUltronHudVisible(false)
        stopLiveSession()
        releaseDuckFocus()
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

    // Overlay & HUD management

    private fun setupBubbleOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val sizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 62f, resources.displayMetrics).toInt()
        bubbleView = OrbView(this).apply {
            setOrbState("#38BDF8", isUnavailable = false)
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
        bubbleParams = params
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

    private fun setUltronHudVisible(show: Boolean) {
        ChatUiBridge.setResponding(show)
        mainHandler.post {
            if (show) {
                if (hudOverlayView == null) {
                    val hPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 68f, resources.displayMetrics).toInt()
                    val wPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 270f, resources.displayMetrics).toInt()
                    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    } else {
                        @Suppress("DEPRECATION")
                        WindowManager.LayoutParams.TYPE_PHONE
                    }
                    val params = WindowManager.LayoutParams(
                        wPx,
                        hPx,
                        type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        PixelFormat.TRANSLUCENT
                    ).apply {
                        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                        y = 140
                    }
                    val view = UltronOverlayHudView(this)
                    try {
                        windowManager.addView(view, params)
                        hudOverlayView = view
                    } catch (ignored: Exception) {
                    }
                } else {
                    hudOverlayView?.visibility = View.VISIBLE
                    hudOverlayView?.invalidate()
                }
            } else {
                hudOverlayView?.visibility = View.GONE
            }
        }
    }

    private fun startOrbMotion() {
        if (!::bubbleView.isInitialized) return
        if (speakingAnimator?.isRunning == true) return
        val scaleX = ObjectAnimator.ofFloat(bubbleView, View.SCALE_X, 1.0f, 1.13f).apply {
            duration = 420L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
        }
        val scaleY = ObjectAnimator.ofFloat(bubbleView, View.SCALE_Y, 1.0f, 1.13f).apply {
            duration = 420L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
        }
        val bobY = ObjectAnimator.ofFloat(bubbleView, View.TRANSLATION_Y, 0f, -10f, 0f, 6f, 0f).apply {
            duration = 920L
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
        }
        speakingAnimator = AnimatorSet().apply {
            playTogether(scaleX, scaleY, bobY)
            start()
        }
    }

    private fun stopOrbMotion() {
        speakingAnimator?.cancel()
        speakingAnimator = null
        if (::bubbleView.isInitialized) {
            bubbleView.scaleX = 1.0f
            bubbleView.scaleY = 1.0f
            bubbleView.translationY = 0f
        }
    }

    private fun updateBubble(hex: String?, unavailable: Boolean = false, responding: Boolean = false) {
        mainHandler.post {
            if (!::bubbleView.isInitialized) return@post
            if (unavailable) {
                stopOrbMotion()
                bubbleView.setOrbState(null, isUnavailable = true)
            } else {
                bubbleView.setOrbState(hex, isUnavailable = false)
                bubbleView.elevation = if (responding) 18f else 14f
                if (responding) startOrbMotion() else stopOrbMotion()
            }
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

    private fun listenForWakeWord() {
        if (!isRunning || liveSessionActive) return
        if (!LlmClient.isOnline(this) || resolveGeminiApiKey().isBlank()) {
            updateBubble(null, unavailable = true, responding = false)
            mainHandler.postDelayed({ listenForWakeWord() }, 3000L)
            return
        }
        if (isMediaPlaying()) {
            updateBubble("#38BDF8", unavailable = false, responding = false)
            mainHandler.postDelayed({ listenForWakeWord() }, 1500L)
            return
        }
        mainHandler.post {
            if (liveSessionActive || isMediaPlaying()) return@post
            try {
                if (speechRecognizer == null) recreateSpeechRecognizer()
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, ConversationManager.getLocale(this@FloatingAssistantService))
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                }
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(p: Bundle?) {
                        if (!liveSessionActive) updateBubble("#38BDF8")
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
                updateBubble("#38BDF8")
                listenForWakeWord()
                return@launch
            }
            val remainder = ConversationManager.stripWakeWord(spoken, wake)
            startLiveSession(remainder)
        }
    }

    // Live session & audio streaming

    private fun startLiveSession(initialPrompt: String) {
        if (liveSessionActive) return
        val apiKey = resolveGeminiApiKey()
        if (!LlmClient.isOnline(this) || apiKey.isBlank()) {
            updateBubble(null, unavailable = true, responding = false)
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
        updateBubble("#FB7185")
        requestDuckFocus()
        initAudioTrack()
        val client = GeminiLiveClient(
            context = this,
            apiKey = apiKey,
            modelId = GeminiLiveClient.DEFAULT_LIVE_MODEL,
            onAudioPcm24k = { pcm ->
                modelSpeaking = true
                liveClient?.setAudioPriority(true)
                lastAudioChunkAt = System.currentTimeMillis()
                updateBubble("#34D399", unavailable = false, responding = true)
                setUltronHudVisible(true)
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
                        setUltronHudVisible(false)
                        if (liveSessionActive) {
                            updateBubble("#FB7185", unavailable = false, responding = false)
                        }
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
                    mainHandler.post {
                        Toast.makeText(
                            this@FloatingAssistantService,
                            "Live: $status",
                            Toast.LENGTH_SHORT
                        ).show()
                        stopLiveSession(markUnavailable = status.startsWith("error") || status.contains("failed"))
                    }
                }
            }
        )
        liveClient = client
        client.connect(initialPrompt)
        startMicStreamLoop(client)
    }

    private fun stopLiveSession(markUnavailable: Boolean = false) {
        if (!liveSessionActive && liveClient == null) return
        liveSessionActive = false
        modelSpeaking = false
        setUltronHudVisible(false)
        micJob?.cancel()
        micJob = null
        liveClient?.disconnect()
        liveClient = null
        releaseAudioTrack()
        releaseDuckFocus()
        if (markUnavailable || !LlmClient.isOnline(this) || resolveGeminiApiKey().isBlank()) {
            updateBubble(null, unavailable = true, responding = false)
        } else {
            updateBubble("#38BDF8", unavailable = false, responding = false)
        }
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
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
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
                        mainHandler.post { stopLiveSession(markUnavailable = true) }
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

    // Audio focus, power & config helpers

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

    // Custom overlay views

    private class OrbView(context: Context) : View(context) {
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val nebulaPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.argb(215, 255, 224, 245)
        }
        private val oval = RectF()
        private val shaderMatrix = Matrix()

        private var unavailable = false
        private var statusColor = Color.parseColor("#38BDF8")

        fun setOrbState(ringHex: String?, isUnavailable: Boolean) {
            unavailable = isUnavailable
            if (ringHex != null) {
                statusColor = Color.parseColor(ringHex)
            }
            alpha = if (isUnavailable) 0.5f else 1.0f
            elevation = if (isUnavailable) 0f else 14f
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val outerR = (minOf(width, height) / 2f) - 4f
            if (outerR <= 4f) return

            if (unavailable) {
                corePaint.shader = null
                corePaint.color = Color.parseColor("#1E293B")
                canvas.drawCircle(cx, cy, outerR, corePaint)
                ringPaint.shader = null
                ringPaint.strokeWidth = 2.5f
                ringPaint.color = Color.parseColor("#334155")
                canvas.drawCircle(cx, cy, outerR - 1.5f, ringPaint)
                return
            }

            val innerR = outerR - 5f
            corePaint.shader = RadialGradient(
                cx,
                cy + innerR * 0.14f,
                innerR,
                intArrayOf(
                    Color.parseColor("#07020E"),
                    Color.parseColor("#1D0530"),
                    Color.parseColor("#6B1178")
                ),
                floatArrayOf(0f, 0.62f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, innerR, corePaint)

            nebulaPaint.shader = RadialGradient(
                cx + innerR * 0.28f,
                cy - innerR * 0.34f,
                innerR * 0.85f,
                intArrayOf(
                    Color.argb(190, 232, 28, 128),
                    Color.argb(120, 147, 51, 234),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, innerR, nebulaPaint)

            val sweep = SweepGradient(
                cx,
                cy,
                intArrayOf(
                    Color.parseColor("#C026D3"),
                    Color.parseColor("#FBCFE8"),
                    Color.parseColor("#F59E0B"),
                    Color.parseColor("#9333EA"),
                    Color.parseColor("#E11D48"),
                    Color.parseColor("#EC4899"),
                    Color.parseColor("#C026D3")
                ),
                null
            )
            shaderMatrix.setRotate(-35f, cx, cy)
            sweep.setLocalMatrix(shaderMatrix)
            rimPaint.shader = sweep
            rimPaint.strokeWidth = 5f
            canvas.drawCircle(cx, cy, innerR - 2.5f, rimPaint)

            highlightPaint.strokeWidth = 2.4f
            oval.set(
                cx - innerR * 0.82f,
                cy - innerR * 0.82f,
                cx + innerR * 0.82f,
                cy + innerR * 0.82f
            )
            canvas.drawArc(oval, 195f, 68f, false, highlightPaint)
            canvas.drawArc(oval, 34f, 44f, false, highlightPaint)

            ringPaint.shader = null
            ringPaint.strokeWidth = 3.5f
            ringPaint.color = statusColor
            canvas.drawCircle(cx, cy, outerR - 1.5f, ringPaint)
        }
    }

    private class UltronOverlayHudView(context: Context) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(232, 18, 5, 8)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.parseColor("#EF4444")
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 5f
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F59E0B")
            textSize = 30f
            typeface = Typeface.MONOSPACE
            isFakeBoldText = true
        }
        private val cardRect = RectF()
        private val arcRect = RectF()
        private var angle = 0f

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            cardRect.set(4f, 4f, width - 4f, height - 4f)
            canvas.drawRoundRect(cardRect, 34f, 34f, bgPaint)
            canvas.drawRoundRect(cardRect, 34f, 34f, borderPaint)

            val cx = height / 2f
            val cy = height / 2f
            val outerR = height * 0.34f
            arcRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
            arcPaint.color = Color.parseColor("#EF4444")
            for (s in listOf(0f, 120f, 240f)) {
                canvas.drawArc(arcRect, angle + s, 72f, false, arcPaint)
            }
            val innerR = height * 0.21f
            arcRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
            arcPaint.color = Color.parseColor("#F59E0B")
            canvas.drawArc(arcRect, -angle * 1.4f, 120f, false, arcPaint)
            canvas.drawArc(arcRect, -angle * 1.4f + 180f, 120f, false, arcPaint)

            canvas.drawText("MAPLE // RESPONDING", height + 12f, cy + 10f, labelPaint)
            if (visibility == View.VISIBLE) {
                angle = (angle + 6f) % 360f
                postInvalidateOnAnimation()
            }
        }
    }
}
