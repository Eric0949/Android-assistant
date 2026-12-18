package com.example.myassistant

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

class FloatingAssistantService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_STOP = "com.example.myassistant.STOP_FLOATING"
        const val ACTION_INCOMING_MESSAGE = "com.example.myassistant.INCOMING_MESSAGE"
        const val EXTRA_SENDER = "sender"
        const val EXTRA_MESSAGE = "message"
        private const val CHANNEL_ID = "assistant_overlay_channel"
        private const val NOTIF_ID = 1001
        var isRunning = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: TextView
    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var isTtsReady = false
    private var isSpeaking = false
    private var isProcessing = false
    private var inActiveConversation = false
    private var cachedAppsList = ""
    private var latestPartialText = ""

    private val commitSpeechRunnable = Runnable {
        if (latestPartialText.isNotBlank() && !isProcessing && !isSpeaking) {
            try {
                speechRecognizer?.stopListening()
            } catch (_: Exception) {
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return
        }
        isRunning = true
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyAssistant::Wake").apply { acquire(3600000L) }
        } catch (_: Exception) {
        }

        createNotificationChannel()
        val notif = buildNotification("Listening for \"${ConversationManager.getWakeWord(this)}\"")
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            stopSelf()
            return
        }

        tts = TextToSpeech(this, this)
        setupBubbleOverlay()
        cachedAppsList = try {
            AppIntents.listInstalledAppNames(this)
        } catch (_: Exception) {
            ""
        }
        recreateSpeechRecognizer()
        mainHandler.postDelayed({ listenNextTurn() }, 350)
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
                if (sender.isNotBlank() && msg.isNotBlank() && !isProcessing && !isSpeaking && LlmClient.isOnline(this)) {
                    wakeScreenIfOff()
                    inActiveConversation = true
                    LlmClient.clearHistory()
                    mainHandler.postDelayed({ speak("Message from $sender: $msg. Want me to reply?", true) }, 250)
                }
            }
        }
        return START_STICKY
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            tts?.setSpeechRate(1.15f)
            isTtsReady = true
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        inActiveConversation = false
        mainHandler.removeCallbacks(commitSpeechRunnable)
        serviceScope.cancel()
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        try {
            if (::bubbleView.isInitialized) windowManager.removeView(bubbleView)
        } catch (_: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun recreateSpeechRecognizer() {
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = try {
            SpeechRecognizer.createSpeechRecognizer(this)
        } catch (_: Exception) {
            null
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
        } catch (_: Exception) {
        }
    }

    private fun setupBubbleOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val sizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 58f, resources.displayMetrics).toInt()
        bubbleView = TextView(this).apply {
            text = "AI"
            setTextColor(Color.WHITE)
            textSize = 15f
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
            sizePx,
            sizePx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 260
        }
        var ix = 0
        var iy = 0
        var tx = 0f
        var ty = 0f
        bubbleView.setOnTouchListener { _, e ->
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
                        windowManager.updateViewLayout(bubbleView, params)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (Math.abs(e.rawX - tx) + Math.abs(e.rawY - ty) < 15f && !isSpeaking && !isProcessing) {
                        inActiveConversation = true
                        listenNextTurn()
                    }
                    true
                }
                else -> false
            }
        }
        try {
            windowManager.addView(bubbleView, params)
        } catch (_: Exception) {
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

    private fun listenNextTurn() {
        if (!isRunning || isSpeaking || isProcessing) return
        if (!LlmClient.isOnline(this)) {
            inActiveConversation = false
            updateBubble("OFF", "#757575")
            mainHandler.postDelayed({ listenNextTurn() }, 3000L)
            return
        }
        mainHandler.post {
            try {
                mainHandler.removeCallbacks(commitSpeechRunnable)
                latestPartialText = ""
                if (speechRecognizer == null) recreateSpeechRecognizer()
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, ConversationManager.getLocale(this@FloatingAssistantService))
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 450L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 400L)
                }
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(p: Bundle?) {
                        updateBubble(
                            if (inActiveConversation) "MIC" else "AI",
                            if (inActiveConversation) "#E53935" else "#1E88E5"
                        )
                    }

                    override fun onPartialResults(partial: Bundle?) {
                        val txt = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()?.trim().orEmpty()
                        if (txt.isNotBlank()) {
                            latestPartialText = txt
                            mainHandler.removeCallbacks(commitSpeechRunnable)
                            mainHandler.postDelayed(commitSpeechRunnable, 450L)
                        }
                    }

                    override fun onResults(r: Bundle?) {
                        mainHandler.removeCallbacks(commitSpeechRunnable)
                        val finalSpoken = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()?.trim().orEmpty().ifEmpty { latestPartialText }
                        latestPartialText = ""
                        handleSpoken(finalSpoken)
                    }

                    override fun onError(e: Int) {
                        mainHandler.removeCallbacks(commitSpeechRunnable)
                        val buffered = latestPartialText
                        latestPartialText = ""
                        if (buffered.isNotBlank() && !isSpeaking && !isProcessing) {
                            handleSpoken(buffered)
                            return
                        }
                        if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == SpeechRecognizer.ERROR_CLIENT) {
                            recreateSpeechRecognizer()
                        }
                        if (!isSpeaking && !isProcessing) {
                            mainHandler.postDelayed({ listenNextTurn() }, 150L)
                        }
                    }

                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(v: Float) {}
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(t: Int, p: Bundle?) {}
                })
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                recreateSpeechRecognizer()
                mainHandler.postDelayed({ listenNextTurn() }, 400L)
            }
        }
    }

    private fun handleSpoken(spoken: String) {
        if (spoken.isBlank()) {
            listenNextTurn()
            return
        }
        val trained = ConversationManager.extractTrainedWakeWord(spoken)
        if (trained != null) {
            ConversationManager.setWakeWord(this, trained)
            inActiveConversation = true
            speak("Got it, I'll wake up when you say $trained.", true)
            return
        }
        if (!inActiveConversation) {
            val wake = ConversationManager.getWakeWord(this)
            if (ConversationManager.containsWakeWord(spoken, wake)) {
                serviceScope.launch {
                    val isOwner = VoiceProfileManager.verifySpeakerMatchesOwner(this@FloatingAssistantService)
                    if (!isOwner) {
                        updateBubble("AI", "#1E88E5")
                        listenNextTurn()
                        return@launch
                    }
                    wakeScreenIfOff()
                    inActiveConversation = true
                    val rem = ConversationManager.stripWakeWord(spoken, wake)
                    if (rem.isBlank()) speak("Yeah? Go ahead.", true) else processQuery(rem)
                }
            } else {
                listenNextTurn()
            }
            return
        }
        if (ConversationManager.isStopPhrase(spoken)) {
            inActiveConversation = false
            LlmClient.clearHistory()
            speak("Okay, talk to you later.", false)
            return
        }
        processQuery(spoken)
    }

    private fun buildCompactContext(query: String): String {
        val lower = query.lowercase()
        val needsApps = listOf("open", "launch", "close", "exit", "search", "play", "watch", "shop", "app", "buksan", "isara").any { lower.contains(it) }
        val needsScreen = needsApps || listOf("tap", "click", "type", "scroll", "swipe", "back", "screen", "pin", "map", "send", "reply", "what", "doing", "pindot").any { lower.contains(it) }
        val sb = StringBuilder()
        sb.append(
            if (needsScreen) {
                AssistantAccessibilityService.instance?.dumpScreenSnapshot(25) ?: "Accessibility inactive."
            } else {
                "Direct voice conversation."
            }
        )
        if (needsApps) {
            if (cachedAppsList.isBlank()) cachedAppsList = AppIntents.listInstalledAppNames(this)
            sb.append(" | Installed apps: ").append(cachedAppsList)
        }
        return sb.toString()
    }

    private fun processQuery(query: String) {
        isProcessing = true
        val badge = when (AgentRouter.selectAgentForQuery(query)) {
            AgentRole.NAVIGATION -> "NAV"
            AgentRole.MESSAGING -> "MSG"
            AgentRole.MEDIA_SHOP -> "MED"
            AgentRole.SYSTEM -> "SYS"
            AgentRole.GENERAL -> "..."
        }
        updateBubble(badge, "#FB8C00")
        serviceScope.launch {
            try {
                val reply = LlmClient.loadFromPrefs(this@FloatingAssistantService)
                    .chatWithTools(this@FloatingAssistantService, query, buildCompactContext(query)) { t, a ->
                        ToolExecutor.executeTool(this@FloatingAssistantService, t, a)
                    }
                isProcessing = false
                speak(reply, inActiveConversation)
            } catch (_: Exception) {
                isProcessing = false
                listenNextTurn()
            }
        }
    }

    private fun speak(text: String, keepListening: Boolean) {
        updateBubble(if (keepListening) "SPK" else "AI", if (keepListening) "#43A047" else "#1E88E5")
        val engine = tts
        if (!isTtsReady || engine == null) {
            listenNextTurn()
            return
        }
        isSpeaking = true
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                isSpeaking = true
            }

            override fun onDone(id: String?) {
                isSpeaking = false
                mainHandler.postDelayed({ listenNextTurn() }, 100L)
            }

            @Deprecated("Deprecated")
            override fun onError(id: String?) {
                isSpeaking = false
                mainHandler.postDelayed({ listenNextTurn() }, 100L)
            }
        })
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "utt")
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
}
