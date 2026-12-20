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
import android.graphics.RectF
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
        const val ACTION_TOGGLE_SLEEP = "com.example.myassistant.TOGGLE_SLEEP"
        const val ACTION_TOGGLE_STANDBY = "com.example.myassistant.TOGGLE_STANDBY"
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

    private class UltronTopHudView(context: Context) : View(context) {
        private data class Vec3(val x: Float, val y: Float, val z: Float)
        private data class Projected(val sx: Float, val sy: Float, val depth: Float)

        private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val coreGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ovalRect = RectF()
        private val centerPinRect = RectF()

        private val nodes: List<Vec3>
        private val edges: List<Pair<Int, Int>>
        private val projected = ArrayList<Projected>(68)

        private var yaw = 0f
        private var pitch = 0.24f
        private var ringAngle = 0f
        private var pulsePhase = 0f
        private var mode = HudMode.HIDDEN
        private var compactMode = false

        init {
            val count = 64
            val goldenAngle = Math.PI * (3.0 - Math.sqrt(5.0))
            val pts = ArrayList<Vec3>(count)
            for (i in 0 until count) {
                val y = 1f - (i.toFloat() / (count - 1).toFloat()) * 2f
                val ringR = Math.sqrt((1.0 - y * y).coerceAtLeast(0.0)).toFloat()
                val theta = goldenAngle * i
                pts.add(
                    Vec3(
                        x = (Math.cos(theta) * ringR).toFloat(),
                        y = y,
                        z = (Math.sin(theta) * ringR).toFloat()
                    )
                )
            }
            nodes = pts

            val links = ArrayList<Pair<Int, Int>>()
            val maxDistSq = 0.34f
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

        fun setState(newMode: HudMode, compact: Boolean) {
            mode = newMode
            compactMode = compact
            visibility = if (newMode == HudMode.HIDDEN) View.GONE else View.VISIBLE
            invalidate()
        }

        private fun project3D(
            x: Float,
            y: Float,
            z: Float,
            cx: Float,
            cy: Float,
            radius: Float,
            cosY: Float,
            sinY: Float,
            cosX: Float,
            sinX: Float,
            camDist: Float = 2.8f
        ): Projected {
            val x1 = x * cosY + z * sinY
            val z1 = -x * sinY + z * cosY
            val y2 = y * cosX - z1 * sinX
            val z2 = y * sinX + z1 * cosX
            val persp = camDist / (camDist - z2)
            return Projected(
                sx = cx + x1 * radius * persp,
                sy = cy + y2 * radius * persp,
                depth = ((z2 + 1f) * 0.5f).coerceIn(0f, 1f)
            )
        }

        private fun drawTriangle3D(
            canvas: Canvas,
            scale: Float,
            phaseOffsetRad: Double,
            zPlane: Float,
            cx: Float,
            cy: Float,
            baseRadius: Float,
            cosY: Float,
            sinY: Float,
            cosX: Float,
            sinX: Float,
            strokeW: Float,
            color: Int,
            tipFlareColor: Int?
        ) {
            val pts = Array(3) { idx ->
                val a = phaseOffsetRad + idx * (2.0 * Math.PI / 3.0)
                val lx = (Math.cos(a) * scale).toFloat()
                val ly = (Math.sin(a) * scale).toFloat()
                project3D(lx, ly, zPlane, cx, cy, baseRadius, cosY, sinY, cosX, sinX)
            }
            edgePaint.strokeWidth = strokeW
            edgePaint.color = color
            for (i in 0 until 3) {
                val p1 = pts[i]
                val p2 = pts[(i + 1) % 3]
                canvas.drawLine(p1.sx, p1.sy, p2.sx, p2.sy, edgePaint)
            }
            if (tipFlareColor != null) {
                nodePaint.color = tipFlareColor
                for (p in pts) {
                    canvas.drawCircle(p.sx, p.sy, 3.2f + p.depth * 3.4f, nodePaint)
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (mode == HudMode.HIDDEN) return

            val responding = mode == HudMode.RESPONDING
            val preset = HudThemeStore.getColorPreset(context)
            val style = HudThemeStore.getDisplayStyle(context)
            val showProjector = HudThemeStore.isProjectorEnabled(context)

            val mainColor = if (responding) preset.primaryHex else preset.secondaryHex
            val altColor = if (responding) preset.secondaryHex else preset.primaryHex
            val hiColor = preset.highlightHex

            val mainR = Color.red(mainColor)
            val mainG = Color.green(mainColor)
            val mainB = Color.blue(mainColor)
            val altR = Color.red(altColor)
            val altG = Color.green(altColor)
            val altB = Color.blue(altColor)
            val hiR = Color.red(hiColor)
            val hiG = Color.green(hiColor)
            val hiB = Color.blue(hiColor)

            val cx = width / 2f

            if (compactMode) {
                val cy = height / 2f
                val r = (minOf(width, height) * 0.38f) *
                    (1f + Math.sin(pulsePhase.toDouble()).toFloat() * (if (responding) 0.08f else 0.04f))
                solidPaint.color = mainColor
                canvas.drawCircle(cx, cy, r, solidPaint)
                arcPaint.strokeWidth = 3f
                arcPaint.color = hiColor
                ovalRect.set(cx - r * 0.62f, cy - r * 0.62f, cx + r * 0.62f, cy + r * 0.62f)
                canvas.drawArc(ovalRect, ringAngle, 110f, false, arcPaint)
                canvas.drawArc(ovalRect, ringAngle + 180f, 110f, false, arcPaint)
                ringAngle = (ringAngle + if (responding) 7f else 3.5f) % 360f
                pulsePhase += if (responding) 0.16f else 0.08f
                postInvalidateOnAnimation()
                return
            }

            canvas.drawColor(Color.argb(232, 5, 2, 4))

            val cy = if (showProjector) height * 0.43f else height * 0.48f
            val breathe = 1f + Math.sin(pulsePhase.toDouble()).toFloat() * (if (responding) 0.055f else 0.028f)
            val baseRadius = (minOf(width, height) * 0.31f) * breathe

            auraPaint.shader = RadialGradient(
                cx,
                cy,
                baseRadius * 1.55f,
                intArrayOf(
                    Color.argb(120, mainR, mainG, mainB),
                    Color.argb(52, altR, altG, altB),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, baseRadius * 1.55f, auraPaint)

            if (showProjector) {
                val baseCenterY = (cy + baseRadius * 1.38f).coerceAtMost(height * 0.87f)
                val baseRx = baseRadius * 0.94f
                val baseRy = baseRadius * 0.21f
                beamPaint.shader = RadialGradient(
                    cx,
                    baseCenterY,
                    baseRadius * 0.95f,
                    intArrayOf(
                        Color.argb(230, hiR, hiG, hiB),
                        Color.argb(120, mainR, mainG, mainB),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.35f, 1f),
                    Shader.TileMode.CLAMP
                )
                ovalRect.set(cx - baseRadius * 0.28f, cy + baseRadius * 0.55f, cx + baseRadius * 0.28f, baseCenterY + 12f)
                canvas.drawOval(ovalRect, beamPaint)

                val ringScales = floatArrayOf(1.00f, 0.84f, 0.66f, 0.48f, 0.28f)
                for (idx in ringScales.indices) {
                    val s = ringScales[idx]
                    val rx = baseRx * s
                    val ry = baseRy * s
                    ovalRect.set(cx - rx, baseCenterY - ry, cx + rx, baseCenterY + ry)
                    arcPaint.strokeWidth = if (idx % 2 == 0) 3.4f else 2.0f
                    arcPaint.color = Color.argb(220 - idx * 18, mainR, mainG, mainB)
                    val dir = if (idx % 2 == 0) 1f else -1.5f
                    for (seg in 0 until 3) {
                        canvas.drawArc(ovalRect, ringAngle * dir + seg * 120f, 92f, false, arcPaint)
                    }
                }

                nodePaint.color = Color.argb(245, hiR, hiG, hiB)
                centerPinRect.set(
                    cx - baseRx * 0.14f,
                    baseCenterY - baseRy * 0.26f,
                    cx + baseRx * 0.14f,
                    baseCenterY + baseRy * 0.26f
                )
                canvas.drawOval(centerPinRect, nodePaint)
            }

            val cosY = Math.cos(yaw.toDouble()).toFloat()
            val sinY = Math.sin(yaw.toDouble()).toFloat()
            val cosX = Math.cos(pitch.toDouble()).toFloat()
            val sinX = Math.sin(pitch.toDouble()).toFloat()

            if (style == HudDisplayStyle.HEXAGRAM || style == HudDisplayStyle.NEURAL_SPHERE) {
                projected.clear()
                for (n in nodes) {
                    projected.add(project3D(n.x, n.y, n.z, cx, cy, baseRadius, cosY, sinY, cosX, sinX))
                }
                for ((a, b) in edges) {
                    val pa = projected[a]
                    val pb = projected[b]
                    val avgDepth = (pa.depth + pb.depth) * 0.5f
                    val alpha = (42 + avgDepth * 190).toInt().coerceIn(35, 235)
                    edgePaint.strokeWidth = 1.0f + avgDepth * 2.1f
                    edgePaint.color = if (avgDepth > 0.58f) {
                        Color.argb(alpha, mainR, mainG, mainB)
                    } else {
                        Color.argb(alpha, altR, altG, altB)
                    }
                    canvas.drawLine(pa.sx, pa.sy, pb.sx, pb.sy, edgePaint)
                }
                for (p in projected) {
                    val r = 1.8f + p.depth * 3.8f
                    val alpha = (80 + p.depth * 175).toInt().coerceIn(75, 255)
                    nodePaint.color = if (p.depth > 0.72f) {
                        Color.argb(alpha, hiR, hiG, hiB)
                    } else {
                        Color.argb(alpha, mainR, mainG, mainB)
                    }
                    canvas.drawCircle(p.sx, p.sy, r, nodePaint)
                }
            }

            if (style == HudDisplayStyle.ORBITAL_RINGS) {
                val multipliers = floatArrayOf(1.02f, 0.84f, 0.66f, 0.48f)
                for (i in multipliers.indices) {
                    val r = baseRadius * multipliers[i]
                    ovalRect.set(cx - r, cy - r, cx + r, cy + r)
                    arcPaint.strokeWidth = if (i % 2 == 0) 5.2f else 3.0f
                    arcPaint.color = if (i % 2 == 0) {
                        Color.argb(235, mainR, mainG, mainB)
                    } else {
                        Color.argb(215, altR, altG, altB)
                    }
                    val dir = if (i % 2 == 0) 1f else -1.45f
                    val count = if (i % 2 == 0) 4 else 3
                    val span = if (i % 2 == 0) 58f else 82f
                    for (seg in 0 until count) {
                        canvas.drawArc(ovalRect, ringAngle * dir + seg * (360f / count), span, false, arcPaint)
                    }
                }
            }

            if (style == HudDisplayStyle.HEXAGRAM) {
                val outerFrameR = baseRadius * 0.64f
                ovalRect.set(cx - outerFrameR, cy - outerFrameR, cx + outerFrameR, cy + outerFrameR)
                arcPaint.strokeWidth = 4.0f
                arcPaint.color = Color.argb(235, mainR, mainG, mainB)
                for (s in 0 until 6) {
                    canvas.drawArc(ovalRect, ringAngle * 0.9f + s * 60f, 44f, false, arcPaint)
                }
                val starSpin = Math.toRadians((ringAngle * 1.15f).toDouble()) - Math.PI / 2.0
                val tipFlare = Color.argb(245, hiR, hiG, hiB)
                drawTriangle3D(
                    canvas, 0.56f, starSpin, 0.06f, cx, cy, baseRadius,
                    cosY, sinY, cosX, sinX, 4.2f, Color.argb(245, hiR, hiG, hiB), tipFlare
                )
                drawTriangle3D(
                    canvas, 0.56f, starSpin + Math.PI, -0.06f, cx, cy, baseRadius,
                    cosY, sinY, cosX, sinX, 4.2f, Color.argb(240, mainR, mainG, mainB), tipFlare
                )
                val nestedSpin = -Math.toRadians((ringAngle * 1.6f).toDouble()) - Math.PI / 2.0
                drawTriangle3D(
                    canvas, 0.39f, nestedSpin, 0.03f, cx, cy, baseRadius,
                    cosY, sinY, cosX, sinX, 2.3f, Color.argb(210, altR, altG, altB), null
                )
                drawTriangle3D(
                    canvas, 0.39f, nestedSpin + Math.PI, -0.03f, cx, cy, baseRadius,
                    cosY, sinY, cosX, sinX, 2.3f, Color.argb(215, hiR, hiG, hiB), null
                )
            }

            val coreScale = if (style == HudDisplayStyle.MINIMAL_CORE) 0.52f else 0.25f
            coreGlowPaint.shader = RadialGradient(
                cx,
                cy,
                baseRadius * coreScale,
                intArrayOf(
                    Color.argb(245, hiR, hiG, hiB),
                    Color.argb(225, mainR, mainG, mainB),
                    Color.argb(90, altR, altG, altB),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.42f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, baseRadius * coreScale, coreGlowPaint)

            arcPaint.strokeWidth = 3.2f
            arcPaint.color = Color.argb(245, hiR, hiG, hiB)
            canvas.drawCircle(cx, cy, baseRadius * (if (style == HudDisplayStyle.MINIMAL_CORE) 0.34f else 0.145f), arcPaint)
            nodePaint.color = Color.argb(245, 16, 8, 12)
            canvas.drawCircle(cx, cy, baseRadius * 0.052f, nodePaint)
            nodePaint.color = Color.argb(255, mainR, mainG, mainB)
            canvas.drawCircle(cx, cy, baseRadius * 0.018f, nodePaint)

            yaw += if (responding) 0.042f else 0.019f
            pitch = 0.24f + Math.sin((yaw * 0.55f).toDouble()).toFloat() * 0.14f
            ringAngle = (ringAngle + if (responding) 2.2f else 0.95f) % 360f
            pulsePhase += if (responding) 0.15f else 0.06f
            postInvalidateOnAnimation()
        }
    }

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
    private var isSleeping = false

    @Volatile
    private var isStandby = false

    @Volatile
    private var modelSpeaking = false

    @Volatile
    private var lastAudioChunkAt = 0L

    @Volatile
    private var pendingSinglePressAt = 0L
    private var pendingSinglePressRunnable: Runnable? = null

    // Lifecycle & service commands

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
            ACTION_TOGGLE_STANDBY -> {
                if (isStandby) exitStandbyMode(startLiveNow = false) else enterStandbyMode()
            }
            ACTION_TOGGLE_SLEEP -> {
                if (isSleeping) exitSleepMode(startLiveNow = false) else enterSleepMode()
            }
            ACTION_START_LIVE -> {
                if (liveSessionActive) {
                    stopLiveSession()
                } else {
                    isStandby = false
                    exitSleepMode(startLiveNow = true)
                }
            }
            ACTION_INCOMING_MESSAGE -> {
                if (isSleeping || isStandby) return START_NOT_STICKY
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

    // Notification & overlay HUD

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
        val standbyPending = PendingIntent.getService(
            this,
            4,
            Intent(this, FloatingAssistantService::class.java).apply { action = ACTION_TOGGLE_STANDBY },
            PendingIntent.FLAG_IMMUTABLE
        )
        val sleepPending = PendingIntent.getService(
            this,
            3,
            Intent(this, FloatingAssistantService::class.java).apply { action = ACTION_TOGGLE_SLEEP },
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
            .addAction(android.R.drawable.ic_lock_silent_mode, if (isStandby) "Active" else "Standby", standbyPending)
            .addAction(android.R.drawable.ic_lock_idle_alarm, if (isSleeping) "Wake" else "Sleep", sleepPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    private fun refreshNotification() {
        val wakeWord = ConversationManager.getWakeWord(this)
        val status = when {
            isSleeping -> "Sleeping — double-press headset or tap Wake"
            isStandby -> "Standby (silent) — say $wakeWord or double-press headset"
            else -> "Say $wakeWord or double-press headset button"
        }
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(status))
        } catch (ignored: Exception) {
        }
    }

    private fun setupTopHudOverlay() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 0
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
            val compact = isOtherAppOpen()
            if (mode != HudMode.HIDDEN && params != null) {
                val targetW = if (compact) {
                    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 56f, resources.displayMetrics).toInt()
                } else {
                    WindowManager.LayoutParams.MATCH_PARENT
                }
                val targetH = if (compact) {
                    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 56f, resources.displayMetrics).toInt()
                } else {
                    WindowManager.LayoutParams.MATCH_PARENT
                }
                val targetY = if (compact) {
                    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 10f, resources.displayMetrics).toInt()
                } else {
                    0
                }
                if (params.width != targetW || params.height != targetH || params.y != targetY) {
                    params.width = targetW
                    params.height = targetH
                    params.y = targetY
                    try {
                        windowManager.updateViewLayout(view, params)
                    } catch (ignored: Exception) {
                    }
                }
            }
            view.setState(mode, compact)
        }
    }

    // Headset & audio routing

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
                triggerWakeFromHeadsetDoublePress()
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

    private fun triggerWakeFromHeadsetDoublePress() {
        when {
            isSleeping -> exitSleepMode(startLiveNow = true)
            isStandby -> exitStandbyMode(startLiveNow = true)
            liveSessionActive -> stopLiveSession()
            else -> startLiveSession("")
        }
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

    // Modes & wake word recognition

    private fun isStandbyCommand(text: String): Boolean {
        val lower = text.trim().lowercase()
        val phrases = listOf(
            "standby mode", "enter standby", "go on standby",
            "silent mode", "quiet mode", "tahimik muna"
        )
        return lower == "standby" || phrases.any { lower.contains(it) }
    }

    private fun isExitStandbyCommand(candidates: List<String>): Boolean {
        val phrases = listOf("exit standby", "standby off", "active mode", "leave standby")
        return candidates.any { raw ->
            val lower = raw.trim().lowercase()
            phrases.any { lower.contains(it) }
        }
    }

    private fun enterStandbyMode() {
        isStandby = true
        isSleeping = false
        if (liveSessionActive) {
            stopLiveSession()
        }
        setHudMode(HudMode.HIDDEN)
        refreshNotification()
        mainHandler.postDelayed({ listenForWakeWord() }, 250L)
    }

    private fun exitStandbyMode(startLiveNow: Boolean = false, initialPrompt: String = "") {
        isStandby = false
        refreshNotification()
        if (startLiveNow) {
            startLiveSession(initialPrompt)
        } else {
            mainHandler.postDelayed({ listenForWakeWord() }, 250L)
        }
    }

    private fun isSleepCommand(text: String): Boolean {
        val lower = text.trim().lowercase()
        val phrases = listOf(
            "go to sleep", "sleep mode", "maple sleep", "enter sleep",
            "take a nap", "tulog ka muna", "matulog ka"
        )
        return lower == "sleep" || lower == "tulog" || phrases.any { lower.contains(it) }
    }

    private fun isWakeFromSleepCommand(candidates: List<String>, wake: String): Boolean {
        val wakePhrases = listOf("wake up", "gising", "resume maple", "exit sleep")
        return candidates.any { raw ->
            val lower = raw.trim().lowercase()
            wakePhrases.any { lower.contains(it) } &&
                (lower.contains(wake.lowercase()) || lower.contains("maple") || lower.contains("mapel"))
        }
    }

    private fun enterSleepMode() {
        isSleeping = true
        isStandby = false
        if (liveSessionActive) {
            stopLiveSession()
        }
        setHudMode(HudMode.HIDDEN)
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (ignored: Exception) {
        }
        speechRecognizer = null
        refreshNotification()
    }

    private fun exitSleepMode(startLiveNow: Boolean = false) {
        if (!isSleeping && !startLiveNow) return
        isSleeping = false
        refreshNotification()
        if (startLiveNow) {
            startLiveSession("")
        } else {
            mainHandler.postDelayed({ listenForWakeWord() }, 250L)
        }
    }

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
        if (!isRunning || liveSessionActive || isSleeping) return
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
            if (liveSessionActive || isSleeping || isMediaPlaying()) return@post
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
                        if (!liveSessionActive && !isSleeping && hit != null) {
                            if (!isStandby) {
                                setHudMode(HudMode.LISTENING, "WAKE DETECTED")
                            }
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
                        if (liveSessionActive || isSleeping) return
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
        if (isSleeping) {
            if (isWakeFromSleepCommand(candidates, wake)) {
                exitSleepMode(startLiveNow = true)
            }
            return
        }
        if (isStandby) {
            if (isExitStandbyCommand(candidates)) {
                exitStandbyMode(startLiveNow = true)
                return
            }
            val wakeHit = matchesWakeWordAccurate(candidates, wake)
            if (wakeHit == null) {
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
                val remainder = ConversationManager.stripWakeWord(wakeHit, wake)
                exitStandbyMode(startLiveNow = true, initialPrompt = remainder)
            }
            return
        }
        if (isStandbyCommand(first)) {
            enterStandbyMode()
            return
        }
        if (isSleepCommand(first)) {
            enterSleepMode()
            return
        }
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

    // Live session & mic streaming

    private fun startLiveSession(initialPrompt: String) {
        if (liveSessionActive) return
        isSleeping = false
        isStandby = false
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
                if (isStandbyCommand(text)) {
                    mainHandler.post { enterStandbyMode() }
                } else if (isSleepCommand(text)) {
                    mainHandler.post { enterSleepMode() }
                } else if (ConversationManager.isStopPhrase(text)) {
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
        if (!isSleeping) {
            mainHandler.postDelayed({ listenForWakeWord() }, 300L)
        }
    }

    // Device & key helpers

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
}
