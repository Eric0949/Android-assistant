package com.example.myassistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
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
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class FloatingAssistantService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START_CONVERSATION = "com.example.myassistant.ACTION_START_CONVERSATION"
        const val ACTION_STOP_SERVICE = "com.example.myassistant.ACTION_STOP_SERVICE"
        private const val CHANNEL_ID = "assistant_overlay_channel"
        private const val NOTIF_ID = 1001
        var isRunning = false
    }

    private lateinit var windowManager: WindowManager
    private var bubbleView: TextView? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val handler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var isInConversation = false
    private var isProcessing = false
    private var isListening = false

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("Listening for wake word..."))

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyAndroidAssistant::VoiceWakeLock").apply {
            acquire(60 * 60 * 1000L)
        }

        tts = TextToSpeech(this, this)
        initSpeechRecognizer()
        setupFloatingBubble()

        handler.postDelayed({ startListeningCycle() }, 600)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_CONVERSATION -> {
                isInConversation = true
                updateBubbleAppearance("MIC", "#D32F2F")
                restartListeningNow()
            }
        }
        return START_STICKY
    }

    private fun initSpeechRecognizer() {
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                if (isInConversation) {
                    updateBubbleAppearance("MIC", "#D32F2F")
                } else {
                    updateBubbleAppearance("AI", "#1976D2")
                }
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spoken = matches?.firstOrNull()?.trim().orEmpty()
                if (spoken.isEmpty()) {
                    scheduleNextListen(400)
                    return
                }
                handleSpokenText(spoken)
            }

            override fun onError(error: Int) {
                isListening = false
                if (!isProcessing) {
                    val delayMs = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200L else 500L
                    scheduleNextListen(delayMs)
                }
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isListening = false
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    private fun handleSpokenText(spoken: String) {
        val newWakeWord = ConversationManager.extractNewWakeWordCommand(spoken)
        if (newWakeWord != null) {
            ConversationManager.setWakeWord(this, newWakeWord)
            isInConversation = true
            speakAndContinue("Okay, I will activate when you say $newWakeWord.")
            return
        }

        if (isInConversation && ConversationManager.isStopCommand(spoken)) {
            isInConversation = false
            LlmClient.clearHistory()
            updateNotification("Wake word: \"${ConversationManager.getWakeWord(this)}\"")
            updateBubbleAppearance("AI", "#1976D2")
            speakAndStop("You're welcome! Let me know if you need anything else.")
            return
        }

        val wakeWord = ConversationManager.getWakeWord(this)
        if (!isInConversation) {
            if (ConversationManager.containsWakeWord(spoken, wakeWord)) {
                isInConversation = true
                wakeScreenIfNeeded()
                val remainder = ConversationManager.stripWakeWord(spoken, wakeWord)
                if (remainder.isEmpty()) {
                    speakAndContinue("Yes? How can I help?")
                } else {
                    processUserQuery(remainder)
                }
            } else {
                if (ConversationManager.isAlwaysListening(this)) {
                    scheduleNextListen(300)
                } else {
                    updateBubbleAppearance("AI", "#5E35B1")
                }
            }
            return
        }

        processUserQuery(spoken)
    }

    private fun processUserQuery(query: String) {
        isProcessing = true
        updateBubbleAppearance("...", "#F57C00")
        updateNotification("Thinking: $query")

        serviceScope.launch {
            val screenSnapshot = AssistantAccessibilityService.instance?.dumpScreenSnapshot()
                ?: "Accessibility service inactive."
            val client = LlmClient.loadFromPrefs(this@FloatingAssistantService)

            val reply = client.chatWithTools(
                userPrompt = query,
                screenContext = screenSnapshot
            ) { toolName, argsJson ->
                ToolExecutor.executeTool(this@FloatingAssistantService, toolName, argsJson)
            }

            isProcessing = false
            if (isInConversation) {
                speakAndContinue(reply)
            } else {
                speakAndStop(reply)
            }
        }
    }

    private fun speakAndContinue(text: String) {
        updateNotification("Assistant: $text")
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                handler.post {
                    if (isInConversation) {
                        restartListeningNow()
                    }
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handler.post {
                    if (isInConversation) {
                        restartListeningNow()
                    }
                }
            }
        })
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply_continue")
    }

    private fun speakAndStop(text: String) {
        updateNotification("Wake word: \"${ConversationManager.getWakeWord(this)}\"")
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                handler.post {
                    if (ConversationManager.isAlwaysListening(this@FloatingAssistantService)) {
                        scheduleNextListen(500)
                    } else {
                        updateBubbleAppearance("AI", "#5E35B1")
                    }
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handler.post {
                    if (ConversationManager.isAlwaysListening(this@FloatingAssistantService)) {
                        scheduleNextListen(500)
                    }
                }
            }
        })
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply_stop")
    }

    private fun scheduleNextListen(delayMs: Long) {
        handler.removeCallbacksAndMessages(null)
        if (!isInConversation && !ConversationManager.isAlwaysListening(this)) {
            updateBubbleAppearance("AI", "#5E35B1")
            return
        }
        handler.postDelayed({ startListeningCycle() }, delayMs)
    }

    private fun restartListeningNow() {
        handler.removeCallbacksAndMessages(null)
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {}
        handler.postDelayed({ startListeningCycle() }, 250)
    }

    private fun startListeningCycle() {
        if (isProcessing || isListening) return
        try {
            val locale = ConversationManager.getSpeechLocale(this)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, locale)
                putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("en-PH", "fil-PH", "en-US"))
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            initSpeechRecognizer()
            scheduleNextListen(1000)
        }
    }

    @Suppress("DEPRECATION")
    private fun wakeScreenIfNeeded() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) {
                val screenLock = pm.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                    "MyAndroidAssistant::ScreenWake"
                )
                screenLock.acquire(5000L)
            }
        } catch (_: Exception) {}
    }

    private fun setupFloatingBubble() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val bubble = TextView(this).apply {
            text = "AI"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1976D2"))
                setStroke(4, Color.WHITE)
            }
        }

        val sizePx = (56 * resources.displayMetrics.density).toInt()
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 300
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - touchX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(bubble, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = kotlin.math.abs(event.rawX - touchX)
                    val dy = kotlin.math.abs(event.rawY - touchY)
                    if (dx < 15 && dy < 15) {
                        if (isInConversation) {
                            isInConversation = false
                            tts?.stop()
                            updateBubbleAppearance("AI", "#1976D2")
                            scheduleNextListen(400)
                        } else {
                            isInConversation = true
                            restartListeningNow()
                        }
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        windowManager.addView(bubble, params)
    }

    private fun updateBubbleAppearance(label: String, hexColor: String) {
        handler.post {
            bubbleView?.text = label
            (bubbleView?.background as? GradientDrawable)?.setColor(Color.parseColor(hexColor))
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = java.util.Locale.US
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Assistant Voice Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val stopIntent = Intent(this, FloatingAssistantService::class.java).apply {
            action = ACTION_STOP_SERVICE
        }
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this, 1, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MyAndroidAssistant (Say \"${ConversationManager.getWakeWord(this)}\")")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(statusText: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIF_ID, buildNotification(statusText))
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        speechRecognizer?.destroy()
        tts?.shutdown()
        bubbleView?.let { windowManager.removeView(it) }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
