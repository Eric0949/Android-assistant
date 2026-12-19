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
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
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
        var isRunning = false
    }

    private enum class HudMode { HIDDEN, LISTENING, RESPONDING }

    private lateinit var windowManager: WindowManager
    private var hudOverlayView: UltronTopHudView? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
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
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyAssistant::Wake").apply {
                acquire(3600000L)
            }
        } catch (ignored: Exception) {
        }

        createNotificationChannel()
        val notif = buildNotification("Say " + ConversationManager.getWakeWord(this) + " to activate Ultron HUD")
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
        recreateSpeechRecognizer()
        mainHandler.postDelayed({ listenForWakeWord() }, 300L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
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
        setHudMode(HudMode.HIDDEN)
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
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (ignored: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // Overlay HUD management

    private fun setupTopHudOverlay() {
        val heightPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 84f, resources.displayMetrics).toInt()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            heightPx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.FILL_HORIZONTAL
            y = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 28f, resources.displayMetrics).toInt()
        }
        val view = UltronTopHudView(this).apply {
            visibility = View.GONE
        }
        try {
            windowManager.addView(view, params)
            hudOverlayView = view
        } catch (ignored: Exception) {
        }
    }

    private fun setHudMode(mode: HudMode, detail: String = "") {
        ChatUiBridge.setResponding(mode != HudMode.HIDDEN)
        mainHandler.post {
            hudOverlayView?.setState(mode, detail)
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
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 5f
        }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 2f
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 32f
            typeface = Typeface.MONOSPACE
            isFakeBoldText = true
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FCA5A5")
            textSize = 23f
            typeface = Typeface.MONOSPACE
        }
        private val cardRect = RectF()
        private val arcRect = RectF()
        private var angle = 0f
        private var mode = HudMode.HIDDEN
        private var subtitle = "NEURAL LINK ACTIVE"

        fun setState(newMode: HudMode, detail: String = "") {
            mode = newMode
            if (detail.isNotBlank()) {
                subtitle = detail.take(34)
            }
            visibility = if (newMode == HudMode.HIDDEN) View.GONE else View.VISIBLE
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (mode == HudMode.HIDDEN) return

            val responding = mode == HudMode.RESPONDING
            val primaryColor = if (responding) Color.parseColor("#F59E0B") else Color.parseColor("#EF4444")
            val secondaryColor = if (responding) Color.parseColor("#EF4444") else Color.parseColor("#F59E0B")

            cardRect.set(24f, 14f, width - 24f, height - 10f)
            bgPaint.shader = LinearGradient(
                cardRect.left,
                0f,
                cardRect.right,
                0f,
                intArrayOf(
                    Color.argb(235, 16, 4, 7),
                    Color.argb(242, 34, 8, 14),
                    Color.argb(235, 16, 4, 7)
                ),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(cardRect, 28f, 28f, bgPaint)

            borderPaint.color = primaryColor
            canvas.drawRoundRect(cardRect, 28f, 28f, borderPaint)

            val cx = cardRect.left + (cardRect.height() * 0.56f)
            val cy = cardRect.centerY()
            val outerR = cardRect.height() * 0.36f

            arcRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
            arcPaint.color = primaryColor
            for (s in listOf(0f, 120f, 240f)) {
                canvas.drawArc(arcRect, angle + s, 72f, false, arcPaint)
            }

            val innerR = cardRect.height() * 0.22f
            arcRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
            arcPaint.color = secondaryColor
            canvas.drawArc(arcRect, -angle * 1.45f, 118f, false, arcPaint)
            canvas.drawArc(arcRect, -angle * 1.45f + 180f, 118f, false, arcPaint)

            val textX = cx + outerR + 24f
            titlePaint.color = primaryColor
            val headline = if (responding) "MAPLE // RESPONDING" else "MAPLE // LISTENING"
            canvas.drawText(headline, textX, cy - 4f, titlePaint)
            canvas.drawText(subtitle, textX, cy + 26f, subPaint)

            val barLeft = cardRect.right - 130f
            val barCount = 8
            for (i in 0 until barCount) {
                val phase = Math.sin(Math.toRadians((angle * 2.5f + i * 42f).toDouble())).toFloat()
                val amp = ((phase + 1f) * 0.5f) * (cardRect.height() * 0.32f) + 6f
                val bx = barLeft + i * 13f
                tickPaint.color = if (i % 2 == 0) primaryColor else secondaryColor
                canvas.drawLine(bx, cy - amp, bx, cy + amp, tickPaint)
            }

            angle = (angle + if (responding) 7.5f else 4.5f) % 360f
            postInvalidateOnAnimation()
        }
    }
}
