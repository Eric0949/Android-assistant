package com.example.myassistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

class FloatingAssistantService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_STOP = "com.example.myassistant.STOP_FLOATING"
        private const val CHANNEL_ID = "assistant_overlay_channel"
        private const val NOTIF_ID = 1001
        var isRunning = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: TextView
    private lateinit var tts: TextToSpeech
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var isTtsReady = false
    private var inActiveConversation = false
    private var isProcessing = false

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        acquireWakeLock()
        createNotificationChannel()
        startForeground(
            NOTIF_ID,
            buildNotification("Listening for \"${ConversationManager.getWakeWord(this)}\"")
        )

        tts = TextToSpeech(this, this)
        setupBubbleOverlay()
        initSpeechRecognizer()
        mainHandler.postDelayed({ startListeningCycle() }, 600)
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyAssistant::VoiceWakeLock").apply {
            acquire(60 * 60 * 1000L)
        }
    }

    private fun wakeScreenIfOff() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) {
            @Suppress("DEPRECATION")
            val screenLock = pm.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "MyAssistant::ScreenWake"
            )
            screenLock.acquire(5000L)
        }
    }

    private fun setupBubbleOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val sizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, 58f, resources.displayMetrics
        ).toInt()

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
            y = 260
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        bubbleView.setOnTouchListener { _, event ->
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
                    windowManager.updateViewLayout(bubbleView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = Math.abs(event.rawX - touchX) + Math.abs(event.rawY - touchY)
                    if (moved < 15f) {
                        inActiveConversation = true
                        startListeningCycle()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(bubbleView, params)
    }

    private fun updateBubbleState(label: String, hexColor: String) {
        mainHandler.post {
            if (::bubbleView.isInitialized) {
                bubbleView.text = label
                (bubbleView.background as? GradientDrawable)?.setColor(Color.parseColor(hexColor))
            }
        }
    }

    private fun initSpeechRecognizer() {
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
    }

    private fun startListeningCycle() {
        if (isProcessing) return
        mainHandler.post {
            try {
                if (speechRecognizer == null) initSpeechRecognizer()
                val localeTag = ConversationManager.getLocale(this)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                }

                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        if (inActiveConversation) {
                            updateBubbleState("MIC", "#E53935")
                        } else {
                            updateBubbleState("AI", "#1E88E5")
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()?.trim().orEmpty()
                        handleSpokenText(spoken)
                    }

                    override fun onError(error: Int) {
                        if (!isProcessing) {
                            mainHandler.postDelayed({ startListeningCycle() }, 500)
                        }
                    }

                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                mainHandler.postDelayed({ startListeningCycle() }, 1000)
            }
        }
    }

    private fun handleSpokenText(spoken: String) {
        if (spoken.isBlank()) {
            startListeningCycle()
            return
        }

        val trainedWake = ConversationManager.extractTrainedWakeWord(spoken)
        if (trainedWake != null) {
            ConversationManager.setWakeWord(this, trainedWake)
            inActiveConversation = true
            speakAndContinue("Okay, I will activate when you say $trainedWake. How can I help?")
            return
        }

        if (!inActiveConversation) {
            val wake = ConversationManager.getWakeWord(this)
            if (ConversationManager.containsWakeWord(spoken, wake)) {
                wakeScreenIfOff()
                inActiveConversation = true
                val remainder = ConversationManager.stripWakeWord(spoken, wake)
                if (remainder.isBlank()) {
                    speakAndContinue("Yes? I'm listening.")
                } else {
                    processUserQuery(remainder)
                }
            } else {
                startListeningCycle()
            }
            return
        }

        if (ConversationManager.isStopPhrase(spoken)) {
            inActiveConversation = false
            LlmClient.clearHistory()
            updateBubbleState("AI", "#1E88E5")
            speakOnce("Goodbye! Say ${ConversationManager.getWakeWord(this)} anytime.")
            return
        }

        processUserQuery(spoken)
    }

    private fun processUserQuery(query: String) {
        isProcessing = true
        updateBubbleState("...", "#FB8C00")

        serviceScope.launch {
            val installedApps = AppIntents.listInstalledAppNames(this@FloatingAssistantService)
            val screenSnapshot = AssistantAccessibilityService.instance?.dumpScreenSnapshot()
                ?: "Accessibility service inactive."
            val fullContext = "$screenSnapshot | Installed apps: $installedApps"
            val client = LlmClient.loadFromPrefs(this@FloatingAssistantService)
            val reply = client.chatWithTools(query, fullContext) { toolName, argsJson ->
                ToolExecutor.executeTool(this@FloatingAssistantService, toolName, argsJson)
            }
            isProcessing = false
            if (inActiveConversation) {
                speakAndContinue(reply)
            } else {
                speakOnce(reply)
            }
        }
    }

    private fun speakAndContinue(text: String) {
        updateBubbleState("SPK", "#43A047")
        if (!isTtsReady) {
            startListeningCycle()
            return
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (inActiveConversation) {
                    startListeningCycle()
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (inActiveConversation) {
                    startListeningCycle()
                }
            }
        })
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "conv_turn")
    }

    private fun speakOnce(text: String) {
        updateBubbleState("AI", "#1E88E5")
        if (isTtsReady) {
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    startListeningCycle()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    startListeningCycle()
                }
            })
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "single_turn")
        } else {
            startListeningCycle()
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            isTtsReady = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Assistant Voice Service",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(status: String): Notification {
        val stopIntent = Intent(this, FloatingAssistantService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("MyAndroidAssistant")
            .setContentText(status)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        inActiveConversation = false
        serviceScope.cancel()
        speechRecognizer?.destroy()
        tts.shutdown()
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

    override fun onBind(intent: Intent?): IBinder? = null
}
```[cite: 1]

### What was fixed
* **`catch (: Exception)` → `catch (_: Exception)`**: Two `catch` blocks in `onDestroy()` were missing the `_` wildcard[cite: 1].
* **Indentation & braces**: Restored proper formatting from `processUserQuery` through `onBind` so the file compiles cleanly[cite: 1].

If you hit another compiler error from GitHub Actions, paste the error lines here and I'll track down the next one.
