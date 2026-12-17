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
import android.os.IBinder
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

class FloatingAssistantService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val CHANNEL_ID = "floating_assistant_channel"
        const val NOTIFICATION_ID = 1001
        var isRunning = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleContainer: FrameLayout
    private lateinit var bubbleLabel: TextView
    private lateinit var bubbleBackground: GradientDrawable
    private lateinit var layoutParams: WindowManager.LayoutParams

    private lateinit var speechRecognizer: SpeechRecognizer
    private lateinit var tts: TextToSpeech
    private lateinit var llmClient: LlmClient
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var isListening = false
    private var isProcessing = false

    override fun onCreate() {
        super.onCreate()
        isRunning = true

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())

        val prefs = getSharedPreferences("assistant_prefs", Context.MODE_PRIVATE)
        llmClient = LlmClient(
            baseUrl = prefs.getString("base_url", "https://api.openai.com/v1") ?: "https://api.openai.com/v1",
            apiKey = prefs.getString("api_key", "") ?: "",
            model = prefs.getString("model_name", "gpt-4o-mini") ?: "gpt-4o-mini"
        )

        tts = TextToSpeech(this, this)
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)

        setupOverlayBubble()
    }

    private fun setupOverlayBubble() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val sizePx = (64 * density).toInt()

        bubbleBackground = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#1A73E8"))
            setStroke((2 * density).toInt(), Color.WHITE)
        }

        bubbleLabel = TextView(this).apply {
            text = "AI"
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
        }

        bubbleContainer = FrameLayout(this).apply {
            background = bubbleBackground
            elevation = 8 * density
            addView(
                bubbleLabel,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        layoutParams = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 300
        }

        attachDragAndClickListener()
        windowManager.addView(bubbleContainer, layoutParams)
    }

    private fun attachDragAndClickListener() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        bubbleContainer.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                        layoutParams.x = initialX + dx
                        layoutParams.y = initialY + dy
                        windowManager.updateViewLayout(bubbleContainer, layoutParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && !isListening && !isProcessing) {
                        refreshApiSettings()
                        startListening()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun refreshApiSettings() {
        val prefs = getSharedPreferences("assistant_prefs", Context.MODE_PRIVATE)
        llmClient.baseUrl = prefs.getString("base_url", "https://api.openai.com/v1") ?: "https://api.openai.com/v1"
        llmClient.apiKey = prefs.getString("api_key", "") ?: ""
        llmClient.model = prefs.getString("model_name", "gpt-4o-mini") ?: "gpt-4o-mini"
    }

    private fun updateBubbleState(label: String, colorHex: String) {
        bubbleLabel.text = label
        bubbleBackground.setColor(Color.parseColor(colorHex))
    }

    private fun startListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
        }

        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                updateBubbleState("...", "#D93025")
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!spoken.isNullOrBlank()) {
                    handleCommand(spoken)
                } else {
                    updateBubbleState("AI", "#1A73E8")
                }
            }

            override fun onError(error: Int) {
                isListening = false
                updateBubbleState("AI", "#1A73E8")
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        speechRecognizer.startListening(intent)
    }

    private fun handleCommand(prompt: String) {
        isProcessing = true
        updateBubbleState("...", "#F9AB00")

        serviceScope.launch {
            try {
                val snapshot = AssistantAccessibilityService.instance?.dumpScreenSnapshot().orEmpty()
                val reply = llmClient.chatWithTools(
                    userPrompt = prompt,
                    initialScreenSnapshot = snapshot
                ) { toolCall ->
                    ToolExecutor.execute(this@FloatingAssistantService, toolCall)
                }
                tts.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "overlay_reply")
            } catch (e: Exception) {
                tts.speak("Sorry, something went wrong.", TextToSpeech.QUEUE_FLUSH, null, "overlay_err")
            } finally {
                isProcessing = false
                updateBubbleState("AI", "#1A73E8")
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Floating AI Assistant",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MyAndroidAssistant Active")
            .setContentText("Tap the floating AI bubble on your screen to speak.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
        }
    }

    override fun onDestroy() {
        isRunning = false
        serviceScope.cancel()
        if (::bubbleContainer.isInitialized) {
            windowManager.removeView(bubbleContainer)
        }
        speechRecognizer.destroy()
        tts.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
