package com.example.myassistant

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.sqrt

class FloatingAssistantService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.myassistant.STOP_FLOATING"
        // Hard emergency stop: cancels any pending action, clears overlays and hides the HUD.
        const val ACTION_EMERGENCY_STOP = "com.example.myassistant.EMERGENCY_STOP"
        // Clears the click-through visual guide overlay.
        const val ACTION_CLEAR_GUIDE = "com.example.myassistant.CLEAR_GUIDE"
        const val ACTION_START_LIVE = "com.example.myassistant.START_LIVE"
        const val ACTION_TOGGLE_SLEEP = "com.example.myassistant.TOGGLE_SLEEP"
        const val ACTION_TOGGLE_STANDBY = "com.example.myassistant.TOGGLE_STANDBY"
        const val ACTION_INCOMING_MESSAGE = "com.example.myassistant.INCOMING_MESSAGE"
        const val ACTION_AUTOPILOT_START = "com.example.myassistant.AUTOPILOT_START"
        const val ACTION_TOGGLE_LOCAL_AI = "com.example.myassistant.TOGGLE_LOCAL_AI"
        const val ACTION_TOGGLE_VOICE_LOCK = "com.example.myassistant.TOGGLE_VOICE_LOCK"
        const val ACTION_ANALYZE_PHOTO = "com.example.myassistant.ANALYZE_PHOTO"
        // One-tap safety report export (PDF + CSV) and share sheet.
        const val ACTION_EXPORT_SAFETY_REPORT = "com.example.myassistant.EXPORT_SAFETY_REPORT"
        // Scam Shield text scan. Uses EXTRA_SCAN_TEXT, or the live screen text when empty.
        const val ACTION_SCAN_TEXT = "com.example.myassistant.SCAN_TEXT"
        // AUTOPILOT field snap hook for a hardware button, volume double-tap, or Bluetooth earbud.
        // Send with EXTRA_PHOTO_URI or EXTRA_PHOTO_PATH (latest camera frame). Maple runs the
        // safety analyzer in the background, saves the finding to the safety log, and speaks
        // only Severity + Finding + Corrective Action. Calls are throttled for thermal and RAM safety.
        const val ACTION_FIELD_SNAP_ANALYZE = "com.example.myassistant.FIELD_SNAP_ANALYZE"
        // Mode-synced voice waves: toggle wave HUD, set wave style, set wave theme.
        const val ACTION_TOGGLE_WAVE_HUD = "com.example.myassistant.TOGGLE_WAVE_HUD"
        const val ACTION_SET_WAVE_STYLE = "com.example.myassistant.SET_WAVE_STYLE"
        const val ACTION_SET_HUD_THEME = "com.example.myassistant.SET_HUD_THEME"
        const val EXTRA_WAVE_STYLE = "wave_style"
        const val EXTRA_HUD_THEME = "hud_theme"
        const val EXTRA_PHOTO_URI = "photo_uri"
        const val EXTRA_PHOTO_PATH = "photo_path"
        const val EXTRA_PHOTO_QUESTION = "photo_question"
        const val EXTRA_SCAN_TEXT = "scan_text"
        const val EXTRA_DATE_KEY = "date_key"
        const val EXTRA_SCAM_LEVEL = "scam_level"
        const val EXTRA_SCAM_WARNING = "scam_warning"
        const val EXTRA_SENDER = "sender"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_APP_NAME = "app_name"
        private const val CHANNEL_ID = "assistant_overlay_channel"
        private const val NOTIF_ID = 1001
        private const val PREFS_STATE = "maple_service_state"
        private const val KEY_IS_STANDBY = "persisted_standby"
        private const val KEY_VOICE_LOCK_BYPASSED = "voice_lock_bypassed"
        private const val KEY_BUBBLE_RIGHT = "floating_bubble_dock_right"
        private const val KEY_BUBBLE_Y_DP = "floating_bubble_y_dp"
        private const val BUBBLE_SIZE_DP = 40f
        private const val BUBBLE_EDGE_MARGIN_DP = 8f
        private const val MIC_RATE = 16000
        private const val SPK_RATE = 24000
        // Stream mic input in small chunks: 20 ms at 16 kHz, 16-bit mono.
        private const val MIC_CHUNK_MS = 20
        private const val MIC_CHUNK_BYTES = MIC_RATE * 2 * MIC_CHUNK_MS / 1000
        private const val DOUBLE_PRESS_WINDOW_MS = 420L
        private val MEDIA_FOREGROUND_PACKAGES = setOf(
            "com.facebook.katana", "com.facebook.lite", "com.facebook.orca",
            "com.instagram.android", "com.instagram.lite",
            "com.google.android.youtube", "com.google.android.apps.youtube.music",
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
            "com.netflix.mediaclient", "com.spotify.music",
            "tv.twitch.android.app"
        )
        var isRunning = false

        @Volatile
        private var activeInstance: FloatingAssistantService? = null
        @Volatile
        private var appInForeground = false

        // True while the Maple activity is visible; the floating bubble hides then.
        fun setAppInForeground(context: Context, inForeground: Boolean) {
            appInForeground = inForeground
            activeInstance?.mainHandler?.post { activeInstance?.applyBubbleVisibility() }
        }

        fun isLiveSessionActive(): Boolean = activeInstance?.liveSessionActive == true

        fun cancelLiveSession() {
            activeInstance?.mainHandler?.post { activeInstance?.stopLiveSession() }
        }

        fun onForegroundAppChanged() {
            activeInstance?.handleForegroundAppChanged()
        }

        // While a web search runs: switch the floating bubble to THINKING (violet ring).
        fun showSearchThinking() {
            activeInstance?.mainHandler?.post {
                activeInstance?.setHudMode(HudMode.THINKING, "CHECKING THAT...")
            }
        }

        // Autopilot was turned ON: drop a saved standby state and start listening now.
        fun onAutopilotEnabled(context: Context) {
            val app = context.applicationContext
            app.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_IS_STANDBY, false)
                .apply()
            activeInstance?.mainHandler?.post { activeInstance?.resumeForAutopilot() }
        }

        // Autopilot was turned OFF: restore Standard mode and stop the pilot session.
        fun onAutopilotDisabled(context: Context) {
            val app = context.applicationContext
            MapleHudModeStore.setActive(app, MapleHudMode.STANDARD)
            activeInstance?.mainHandler?.post { activeInstance?.handleAutopilotDisabled() }
        }

        // Repaint the overlay after wave settings change in the app UI.
        fun refreshWaveHudView() {
            activeInstance?.mainHandler?.post { activeInstance?.hudOverlayView?.refreshVisualConfig() }
        }
    }

    private enum class HudMode { HIDDEN, LISTENING, THINKING, RESPONDING, STEALTH, SILENT }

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
        private var liveHudStyle = MaplePersonaStore.getLiveHud(context)
        private var hudAvatarStyle = MaplePersonaStore.getAvatar(context)
        private val modePalette = IntArray(4)
        init {
            MaplePersonaStore.refreshAvatarRuntime(context)
        }
        private var stealthLook = false
        private var silentLook = false
        private var autopilotLook = false
        private var ghostLabel = ""
        private var hudConfig = HudVisualizer.config(context)
        private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        @Volatile
        private var liveAudioLevel = 0f
        private var smoothedAudioLevel = 0f

        init {
            ModeLookStore.load(context)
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
            liveHudStyle = MaplePersonaStore.getLiveHud(context)
            hudAvatarStyle = MaplePersonaStore.getAvatar(context)
            hudConfig = HudVisualizer.config(context)
            ModeLookStore.load(context)
            visibility = if (newMode == HudMode.HIDDEN) View.GONE else View.VISIBLE
            invalidate()
        }

        fun setAudioLevel(level: Float) {
            liveAudioLevel = level.coerceIn(0f, 1f)
            if (liveAudioLevel > 0.02f || mode == HudMode.RESPONDING || mode == HudMode.THINKING) {
                postInvalidateOnAnimation()
            }
        }

        // Reload wave settings after a voice command or side-channel intent.
        fun refreshVisualConfig() {
            hudConfig = HudVisualizer.config(context)
            hudAvatarStyle = MaplePersonaStore.getAvatar(context)
            MaplePersonaStore.refreshAvatarRuntime(context)
            invalidate()
        }

        // Ghost Bubble badge: a tiny one-word halo label (TRANSLATE / SAVE / SET / COMPARE).
        fun setGhostBadge(label: String?) {
            val clean = label.orEmpty()
            if (clean != ghostLabel) {
                ghostLabel = clean
                invalidate()
            }
        }

        private fun syncModeLook() {
            val lookMode = AIAvatar.hudMode
            stealthLook = lookMode == MapleHudMode.STEALTH
            silentLook = lookMode == MapleHudMode.SILENT
            autopilotLook = lookMode == MapleHudMode.AUTOPILOT
            val src = when {
                stealthLook -> modeColors(Color.parseColor("#35F5B8"))
                silentLook -> modeColors(Color.parseColor("#9EC6E8"), 0.90f)
                autopilotLook -> intArrayOf(
                    Color.parseColor("#5CE1FF"),
                    Color.parseColor("#FFD67A"),
                    Color.parseColor("#5CE1FF"),
                    Color.parseColor("#FFD67A")
                )
                else -> intArrayOf(
                    Color.parseColor("#58E8FF"),
                    Color.WHITE,
                    Color.parseColor("#78E1FF"),
                    Color.parseColor("#3AA0FF")
                )
            }
            for (i in 0 until 4) modePalette[i] = src[i]
            // Emotional Resonance: cool slate-cyan glow when the user sounds rushed.
            if (lookMode == MapleHudMode.STANDARD) {
                EmotionalResonance.standardTint()?.let { tint ->
                    val tinted = modeColors(tint)
                    for (i in 0 until 4) modePalette[i] = tinted[i]
                }
            }
        }

        private fun withAlpha(rgb: Int, alpha: Int): Int = Color.argb(
            alpha.coerceIn(0, 255), Color.red(rgb), Color.green(rgb), Color.blue(rgb)
        )

        private fun modeColors(base: Int, brightness: Float = 1f): IntArray = intArrayOf(
            ModeLookStore.tone(base, 0f, brightness),
            ModeLookStore.tone(base, 0.05f, 0.62f * brightness),
            ModeLookStore.tone(base, 0.35f, brightness),
            ModeLookStore.tone(base, 0f, 0.42f * brightness)
        )

        private fun drawModeMark(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
            val mark: ModeMark
            val base: Int
            val bright: Float
            if (stealthLook) {
                mark = ModeLookStore.stealthMark
                base = Color.parseColor("#35F5B8")
                bright = 1f
            } else if (silentLook) {
                mark = ModeLookStore.silentMark
                base = Color.parseColor("#9EC6E8")
                bright = 0.95f
            } else if (autopilotLook) {
                mark = ModeLookStore.normalMark
                base = Color.parseColor("#FFD67A")
                bright = 1f
            } else {
                mark = ModeLookStore.normalMark
                base = Color.parseColor("#58E8FF")
                bright = 1f
            }
            if (mark == ModeMark.NONE) return
            val markColor = ModeLookStore.tone(base, 0.45f, bright)
            val shadow = Color.argb(70, 0, 0, 0)
            when (mark) {
                ModeMark.SLASH -> {
                    val half = radius * 0.32f
                    edgePaint.strokeWidth = (radius * 0.10f).coerceAtLeast(3.4f)
                    edgePaint.color = shadow
                    canvas.drawLine(cx - half, cy + half, cx + half, cy - half, edgePaint)
                    edgePaint.strokeWidth = (radius * 0.055f).coerceAtLeast(2.2f)
                    edgePaint.color = markColor
                    canvas.drawLine(cx - half, cy + half, cx + half, cy - half, edgePaint)
                }
                ModeMark.BAR -> {
                    val half = radius * 0.30f
                    edgePaint.strokeWidth = (radius * 0.10f).coerceAtLeast(3.4f)
                    edgePaint.color = shadow
                    canvas.drawLine(cx - half, cy + 2f, cx + half, cy + 2f, edgePaint)
                    edgePaint.strokeWidth = (radius * 0.06f).coerceAtLeast(2.4f)
                    edgePaint.color = markColor
                    canvas.drawLine(cx - half, cy, cx + half, cy, edgePaint)
                }
                ModeMark.DOT -> {
                    nodePaint.color = shadow
                    canvas.drawCircle(cx, cy + 2f, radius * 0.15f, nodePaint)
                    nodePaint.color = markColor
                    canvas.drawCircle(cx, cy, radius * 0.13f, nodePaint)
                }
                ModeMark.NONE -> Unit
            }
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

        private fun drawSiriOrb(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            radius: Float,
            responding: Boolean,
            thinking: Boolean
        ) {
            val colors = modePalette
            val auraColor = when {
                stealthLook -> withAlpha(ModeLookStore.stealthColor, 70)
                silentLook -> withAlpha(ModeLookStore.silentColor, 50)
                !ModeLookStore.isNormalDefault() -> withAlpha(ModeLookStore.normalColor, 70)
                else -> Color.argb(70, 120, 120, 255)
            }
            auraPaint.shader = RadialGradient(
                cx, cy, radius * 2.0f,
                intArrayOf(auraColor, Color.TRANSPARENT),
                floatArrayOf(0.25f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius * 2.0f, auraPaint)
            val energy = when {
                silentLook -> 0.12f
                stealthLook -> 0.35f
                responding -> 1f
                thinking -> 0.6f
                else -> 0.25f
            }
            for (i in colors.indices) {
                val dir = if (i % 2 == 0) 1f else -0.8f
                val angle = pulsePhase * dir + i * (Math.PI * 0.5).toFloat()
                val ox = cx + Math.cos(angle.toDouble()).toFloat() * radius * 0.38f
                val oy = cy + Math.sin(angle.toDouble()).toFloat() * radius * 0.34f
                val col = colors[i]
                val r = radius * (1.02f + energy * 0.12f + smoothedAudioLevel * 0.10f)
                auraPaint.shader = RadialGradient(
                    ox, oy, r,
                    intArrayOf(
                        Color.argb(238, Color.red(col), Color.green(col), Color.blue(col)),
                        Color.argb(170, Color.red(col), Color.green(col), Color.blue(col)),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(ox, oy, r, auraPaint)
            }
            coreGlowPaint.shader = RadialGradient(
                cx, cy, radius * 0.62f,
                intArrayOf(
                    Color.argb(215, 255, 255, 255),
                    Color.argb(90, 255, 255, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius * 0.62f, coreGlowPaint)
        }

        private fun shouldAnimateNextFrame(responding: Boolean, thinking: Boolean): Boolean =
            responding || thinking || liveAudioLevel > 0.02f || smoothedAudioLevel > 0.02f ||
                EmotionalResonance.isAmberPulsing()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (mode == HudMode.HIDDEN) return
            syncModeLook()
            smoothedAudioLevel += (liveAudioLevel - smoothedAudioLevel) * 0.28f
            liveAudioLevel *= 0.90f
            val responding = mode == HudMode.RESPONDING
            val thinking = mode == HudMode.THINKING
            val cx = width / 2f
            val lookMode = AIAvatar.hudMode
            val cfg = hudConfig
            if (compactMode) {
                val cy = height / 2f
                val bubbleRadius = minOf(width, height) * (0.38f + if (responding) smoothedAudioLevel * 0.08f else 0f)
                val showWave = cfg.bubbleWaveEnabled || cfg.waveOnlyMode
                val drawAvatar = !cfg.waveOnlyMode && (!showWave || cfg.overlayWaveOnAvatar)
                if (showWave && drawAvatar) {
                    // Wave behind the 3D Data Mesh / avatar.
                    HudVisualizer.drawWave(
                        canvas, cx, cy, bubbleRadius * 0.96f, lookMode, cfg,
                        smoothedAudioLevel, pulsePhase, responding, thinking
                    )
                    drawLiveHud(canvas, cx, cy, bubbleRadius, responding, thinking)
                } else if (showWave) {
                    HudVisualizer.drawWave(
                        canvas, cx, cy, bubbleRadius, lookMode, cfg,
                        smoothedAudioLevel, pulsePhase, responding, thinking
                    )
                } else {
                    drawLiveHud(canvas, cx, cy, bubbleRadius, responding, thinking)
                }
                // Amber pulse when an incoming chat sounds tense or frustrated.
                if (EmotionalResonance.isAmberPulsing()) {
                    val amberPulse = 0.5f + 0.5f * Math.sin(pulsePhase.toDouble() * 2.2).toFloat()
                    arcPaint.strokeWidth = minOf(width, height) * 0.045f
                    arcPaint.color = Color.argb((120 + 110 * amberPulse).toInt(), 255, 190, 90)
                    val rr = bubbleRadius * (1.28f + 0.08f * amberPulse)
                    ovalRect.set(cx - rr, cy - rr, cx + rr, cy + rr)
                    canvas.drawArc(ovalRect, ringAngle * 2f, 240f, false, arcPaint)
                }
                if (ghostLabel.isNotEmpty() && !stealthLook) drawGhostBadge(canvas, cx, cy, bubbleRadius)
                ringAngle = (ringAngle + if (responding) 7f else if (thinking) 5.2f else 3.5f) % 360f
                pulsePhase += when {
                    responding -> 0.14f + smoothedAudioLevel * 0.08f
                    thinking -> 0.11f
                    else -> 0.07f
                }
                if (shouldAnimateNextFrame(responding, thinking)) postInvalidateOnAnimation()
                return
            }
            // Full-screen Live HUD: backdrop, mode wave, optional avatar, and status label.
            HudVisualizer.drawBackdrop(canvas, width.toFloat(), height.toFloat(), cfg)
            val stateText = when {
                responding -> "RESPONDING"
                thinking -> "THINKING"
                else -> "LISTENING"
            }
            val arcHud = hudAvatarStyle == MapleAvatarStyle.ARC_REACTOR
            val ultronHud = hudAvatarStyle == MapleAvatarStyle.ULTRON_CORE
            val framedHud = arcHud || ultronHud
            if (framedHud) {
                HudCoreDesigns.drawHudFrame(
                    canvas, lookMode, width.toFloat(), height.toFloat(),
                    pulsePhase, responding, thinking, stateText, ultron = ultronHud
                )
            }
            val cy = height * 0.36f
            val breathe = 1f + Math.sin(pulsePhase.toDouble()).toFloat() * 0.05f
            val baseRadius = minOf(width, height) * 0.20f * (breathe + smoothedAudioLevel * 0.10f) * cfg.scale
            if (cfg.waveOnlyMode) {
                HudVisualizer.drawWave(
                    canvas, cx, cy, baseRadius, lookMode, cfg,
                    smoothedAudioLevel, pulsePhase, responding, thinking
                )
            } else if (cfg.overlayWaveOnAvatar) {
                HudVisualizer.drawWave(
                    canvas, cx, cy, baseRadius * 1.2f, lookMode, cfg,
                    smoothedAudioLevel, pulsePhase, responding, thinking
                )
                drawLiveHud(canvas, cx, cy, baseRadius, responding, thinking)
            } else {
                drawLiveHud(canvas, cx, cy, baseRadius, responding, thinking)
                if (ultronHud) {
                    HudCoreDesigns.drawUltronSpikes(
                        canvas, cx, height * 0.80f,
                        minOf(width * 0.38f, height * 0.17f), height * 0.105f,
                        lookMode, pulsePhase, smoothedAudioLevel, responding
                    )
                } else {
                    HudVisualizer.drawWave(
                        canvas, cx, cy + baseRadius * 1.35f, baseRadius * 0.85f, lookMode, cfg,
                        smoothedAudioLevel, pulsePhase, responding, thinking
                    )
                }
            }
            if (!framedHud) {
                HudVisualizer.drawStatusLabel(canvas, cx, height.toFloat(), lookMode, cfg, stateText)
            }
            ringAngle = (ringAngle + if (responding) 2.2f else 0.95f) % 360f
            pulsePhase += when {
                responding -> 0.15f
                thinking -> 0.10f
                else -> 0.06f
            }
            if (shouldAnimateNextFrame(responding, thinking)) postInvalidateOnAnimation()
        }

        private fun drawGhostBadge(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
            val size = (radius * 0.30f).coerceAtLeast(15f)
            badgeTextPaint.textSize = size
            val padH = size * 0.55f
            val padV = size * 0.30f
            val tw = badgeTextPaint.measureText(ghostLabel)
            val bw = tw + padH * 2f
            val bh = size + padV * 2f
            val left = cx - bw / 2f
            val top = (cy + radius * 0.95f).coerceAtMost(height - bh - 1f)
            ovalRect.set(left, top, left + bw, top + bh)
            badgeBgPaint.color = Color.argb(225, 16, 20, 30)
            canvas.drawRoundRect(ovalRect, bh / 2f, bh / 2f, badgeBgPaint)
            arcPaint.strokeWidth = 2f
            arcPaint.color = Color.argb(230, 120, 225, 255)
            canvas.drawRoundRect(ovalRect, bh / 2f, bh / 2f, arcPaint)
            val baseline = top + bh / 2f - (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
            badgeTextPaint.color = Color.parseColor("#CFF6FF")
            canvas.drawText(ghostLabel, cx, baseline, badgeTextPaint)
        }

        private fun drawLiveHud(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            radius: Float,
            responding: Boolean,
            thinking: Boolean
        ) {
            // The live HUD is always the Data Mesh bubble.
            drawAvatarBubble(canvas, cx, cy, radius, responding, thinking)
            drawModeMark(canvas, cx, cy, radius * 0.55f)
        }

        private fun drawAvatarBubble(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            radius: Float,
            responding: Boolean,
            thinking: Boolean
        ) {
            val isDataMesh = hudAvatarStyle == MapleAvatarStyle.DATA_MESH || hudAvatarStyle == MapleAvatarStyle.HOLO
            val primary = when (AIAvatar.hudMode) {
                MapleHudMode.STEALTH -> Color.parseColor("#35F5B8")
                MapleHudMode.SILENT -> Color.parseColor("#9EC6E8")
                MapleHudMode.AUTOPILOT -> Color.parseColor("#5CE1FF")
                else -> when {
                    isDataMesh && thinking -> Color.parseColor("#A292FF")
                    isDataMesh && responding -> Color.parseColor("#78E1FF")
                    isDataMesh -> Color.parseColor("#58E8FF")
                    responding -> Color.parseColor("#FFAE19")
                    else -> Color.parseColor("#E08A12")
                }
            }
            val accent = when (AIAvatar.hudMode) {
                MapleHudMode.STEALTH -> Color.parseColor("#D8FFF4")
                MapleHudMode.SILENT -> Color.parseColor("#EAF4FF")
                MapleHudMode.AUTOPILOT -> Color.parseColor("#FFD67A")
                else -> if (isDataMesh) Color.WHITE else Color.parseColor("#FFF4D2")
            }
            val coreStyle = if (HudCoreDesigns.isDesign(hudAvatarStyle)) hudAvatarStyle else MapleAvatarStyle.DATA_MESH
            MaplePersonaStore.drawFloatingBubble(
                canvas = canvas,
                style = coreStyle,
                cx = cx,
                cy = cy,
                bubbleRadius = radius,
                responding = responding,
                phase = pulsePhase,
                primaryColor = primary,
                accentColor = accent
            )
        }

        private fun drawNeonRings(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            radius: Float,
            responding: Boolean,
            thinking: Boolean
        ) {
            val colors = modePalette
            val energy = when {
                responding -> 1f
                thinking -> 0.6f
                else -> 0.25f
            }
            val auraBase = when {
                stealthLook -> ModeLookStore.stealthColor
                silentLook -> ModeLookStore.silentColor
                !ModeLookStore.isNormalDefault() -> ModeLookStore.normalColor
                else -> Color.rgb(120, 120, 255)
            }
            auraPaint.shader = RadialGradient(
                cx, cy, radius * 1.6f,
                intArrayOf(withAlpha(auraBase, 60 + (energy * 70).toInt()), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius * 1.6f, auraPaint)
            val ringR = radius * (0.86f + smoothedAudioLevel * 0.10f)
            arcPaint.strokeCap = Paint.Cap.ROUND
            for (i in colors.indices) {
                val r = ringR * (1f - i * 0.15f)
                ovalRect.set(cx - r, cy - r, cx + r, cy + r)
                val dir = if (i % 2 == 0) 1f else -1f
                val start = ringAngle * dir * (1f + i * 0.35f) + i * 70f
                val sweep = when {
                    responding -> 150f
                    thinking -> 100f
                    else -> 64f
                }
                arcPaint.strokeWidth = (radius * (0.10f - i * 0.014f)).coerceAtLeast(2.4f)
                val c = colors[i]
                arcPaint.color = Color.argb(235, Color.red(c), Color.green(c), Color.blue(c))
                canvas.drawArc(ovalRect, start, sweep, false, arcPaint)
            }
            coreGlowPaint.shader = RadialGradient(
                cx, cy, radius * 0.36f,
                intArrayOf(Color.argb(235, 255, 255, 255), Color.argb(80, 180, 200, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius * (0.30f + energy * 0.08f + smoothedAudioLevel * 0.06f), coreGlowPaint)
        }

        private fun drawPulseDot(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            radius: Float,
            responding: Boolean,
            thinking: Boolean
        ) {
            val color = when {
                stealthLook -> ModeLookStore.stealthColor
                silentLook -> ModeLookStore.silentColor
                !ModeLookStore.isNormalDefault() -> ModeLookStore.normalColor
                thinking -> Color.rgb(191, 90, 242)
                responding -> Color.rgb(255, 55, 95)
                else -> Color.rgb(10, 132, 255)
            }
            val pulse = 0.75f + 0.25f * Math.sin(pulsePhase.toDouble()).toFloat()
            auraPaint.shader = RadialGradient(
                cx, cy, radius * 1.5f,
                intArrayOf(Color.argb(if (responding) 170 else 100, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius * 1.5f, auraPaint)
            val dotR = radius * (0.26f + smoothedAudioLevel * 0.14f + (if (responding) 0.10f else 0f)) * pulse
            nodePaint.color = Color.argb(70, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawCircle(cx, cy, dotR * 1.9f, nodePaint)
            coreGlowPaint.shader = RadialGradient(
                cx, cy, dotR,
                intArrayOf(Color.WHITE, color),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, dotR, coreGlowPaint)
            arcPaint.strokeWidth = (radius * 0.045f).coerceAtLeast(2f)
            arcPaint.color = Color.argb(200, Color.red(color), Color.green(color), Color.blue(color))
            val rr = radius * (0.72f + if (thinking) 0.06f * pulse else 0f)
            ovalRect.set(cx - rr, cy - rr, cx + rr, cy + rr)
            canvas.drawArc(ovalRect, ringAngle, if (thinking) 120f else 220f, false, arcPaint)
        }

        private fun drawVoiceWave(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            radius: Float,
            responding: Boolean,
            thinking: Boolean
        ) {
            val colors = modePalette
            val auraBase = when {
                stealthLook -> ModeLookStore.stealthColor
                silentLook -> ModeLookStore.silentColor
                !ModeLookStore.isNormalDefault() -> ModeLookStore.normalColor
                else -> Color.rgb(140, 140, 255)
            }
            coreGlowPaint.shader = RadialGradient(
                cx, cy, radius * 1.4f,
                intArrayOf(withAlpha(auraBase, 60), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius * 1.4f, coreGlowPaint)
            val bars = 7
            val gap = radius * 0.30f
            val totalW = gap * (bars - 1)
            val barW = gap * 0.52f
            val amp = when {
                responding -> 0.25f + smoothedAudioLevel * 0.75f
                thinking -> 0.35f
                else -> 0.18f
            }
            for (i in 0 until bars) {
                val idx = Math.abs(i - bars / 2).toFloat()
                val shape = (1f - idx / (bars / 2f + 0.5f)).coerceAtLeast(0.25f)
                val wobble = 0.55f + 0.45f * Math.abs(Math.sin((pulsePhase * 1.6 + i * 0.55).toDouble()).toFloat())
                val h = radius * (0.14f + shape * wobble * amp * 1.25f) * 2f
                val left = cx - totalW / 2f + i * gap - barW / 2f
                val top = cy - h / 2f
                val c = colors[i % colors.size]
                nodePaint.color = Color.argb(240, Color.red(c), Color.green(c), Color.blue(c))
                canvas.drawRoundRect(left, top, left + barW, top + h, barW / 2f, barW / 2f, nodePaint)
            }
        }

        private fun legacyHudDraw(canvas: Canvas) {
            if (mode == HudMode.HIDDEN) return

            smoothedAudioLevel += (liveAudioLevel - smoothedAudioLevel) * 0.28f
            liveAudioLevel *= 0.90f

            val responding = mode == HudMode.RESPONDING || mode == HudMode.STEALTH
            val thinking = mode == HudMode.THINKING
            val cx = width / 2f

            if (compactMode) {
                val cy = height / 2f
                val audioBounce = if (responding) smoothedAudioLevel * 0.09f else 0f
                val bubbleRadius = minOf(width, height) * (0.34f + audioBounce)
                val compactAvatar = MaplePersonaStore.getAvatar(context)

                val primaryCol = when {
                    compactAvatar == MapleAvatarStyle.DATA_MESH && thinking -> Color.parseColor("#A292FF")
                    compactAvatar == MapleAvatarStyle.DATA_MESH && responding -> Color.parseColor("#78E1FF")
                    compactAvatar == MapleAvatarStyle.DATA_MESH -> Color.parseColor("#58E8FF")
                    responding -> Color.parseColor("#F59E0B")
                    else -> Color.parseColor("#DC2626")
                }
                val accentCol = when {
                    compactAvatar == MapleAvatarStyle.DATA_MESH -> Color.parseColor("#FFFFFF")
                    responding -> Color.parseColor("#FEF3C7")
                    else -> Color.parseColor("#FCA5A5")
                }

                MaplePersonaStore.drawFloatingBubble(
                    canvas = canvas,
                    style = compactAvatar,
                    cx = cx,
                    cy = cy,
                    bubbleRadius = bubbleRadius,
                    responding = responding,
                    phase = pulsePhase,
                    primaryColor = primaryCol,
                    accentColor = accentCol
                )
                ringAngle = (ringAngle + if (responding) 7f else if (thinking) 5.2f else 3.5f) % 360f
                pulsePhase += when {
                    responding -> 0.14f + smoothedAudioLevel * 0.08f
                    thinking -> 0.11f
                    else -> 0.07f
                }
                if (shouldAnimateNextFrame(responding, thinking)) postInvalidateOnAnimation()
                return
            }

            val avatarStyle = MaplePersonaStore.getAvatar(context)
            val isDataMesh = avatarStyle == MapleAvatarStyle.DATA_MESH
            if (isDataMesh) {
                canvas.drawColor(Color.argb(236, 2, 5, 14))
            } else {
                canvas.drawColor(Color.argb(232, 5, 2, 1))
            }
            val cy = height * 0.43f
            val breathe = 1f + Math.sin(pulsePhase.toDouble()).toFloat() *
                (if (responding) 0.045f + smoothedAudioLevel * 0.04f else 0.025f)
            val baseRadius = (minOf(width, height) * (if (isDataMesh) 0.36f else 0.31f)) * breathe
            if (avatarStyle != MapleAvatarStyle.HOLO) {
                val primaryColor = if (isDataMesh) {
                    if (thinking) Color.argb(245, 162, 146, 255) else Color.argb(245, 132, 206, 255)
                } else {
                    Color.argb(245, 255, if (responding) 186 else 128, if (responding) 42 else 22)
                }
                val accentColor = if (isDataMesh) {
                    Color.argb(255, 232, 248, 255)
                } else {
                    Color.argb(255, 255, 224, 130)
                }
                MaplePersonaStore.drawAvatar(
                    canvas = canvas,
                    style = avatarStyle,
                    cx = cx,
                    cy = cy,
                    radius = baseRadius,
                    responding = responding,
                    phase = pulsePhase,
                    primaryColor = primaryColor,
                    accentColor = accentColor
                )
                yaw += if (responding) 0.042f else 0.019f
                ringAngle = (ringAngle + if (responding) 2.2f else 0.95f) % 360f
                pulsePhase += when {
                    responding -> 0.14f + smoothedAudioLevel * 0.06f
                    thinking -> 0.10f
                    else -> 0.06f
                }
                if (shouldAnimateNextFrame(responding, thinking)) postInvalidateOnAnimation()
                return
            }

            val goldR = 255
            val goldG = if (responding) 186 else 128
            val goldB = if (responding) 42 else 22
            val deepR = if (responding) 234 else 210
            val deepG = if (responding) 88 else 46
            val deepB = 12
            auraPaint.shader = RadialGradient(
                cx,
                cy,
                baseRadius * 1.55f,
                intArrayOf(
                    Color.argb(120, goldR, goldG, goldB),
                    Color.argb(52, deepR, deepG, deepB),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, baseRadius * 1.55f, auraPaint)
            val baseCenterY = (cy + baseRadius * 1.38f).coerceAtMost(height * 0.87f)
            val baseRx = baseRadius * 0.94f
            val baseRy = baseRadius * 0.21f
            beamPaint.shader = RadialGradient(
                cx,
                baseCenterY,
                baseRadius * 0.95f,
                intArrayOf(
                    Color.argb(235, 255, 236, 168),
                    Color.argb(125, goldR, goldG, goldB),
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
                arcPaint.color = Color.argb(220 - idx * 18, goldR, goldG, goldB)
                val dir = if (idx % 2 == 0) 1f else -1.5f
                for (seg in 0 until 3) {
                    canvas.drawArc(ovalRect, ringAngle * dir + seg * 120f, 92f, false, arcPaint)
                }
            }
            nodePaint.color = Color.argb(245, 255, 246, 205)
            centerPinRect.set(
                cx - baseRx * 0.14f,
                baseCenterY - baseRy * 0.26f,
                cx + baseRx * 0.14f,
                baseCenterY + baseRy * 0.26f
            )
            canvas.drawOval(centerPinRect, nodePaint)
            val cosY = Math.cos(yaw.toDouble()).toFloat()
            val sinY = Math.sin(yaw.toDouble()).toFloat()
            val cosX = Math.cos(pitch.toDouble()).toFloat()
            val sinX = Math.sin(pitch.toDouble()).toFloat()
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
                    Color.argb(alpha, goldR, goldG, goldB)
                } else {
                    Color.argb(alpha, deepR, deepG, deepB)
                }
                canvas.drawLine(pa.sx, pa.sy, pb.sx, pb.sy, edgePaint)
            }
            for (p in projected) {
                val r = 1.8f + p.depth * 3.8f
                val alpha = (80 + p.depth * 175).toInt().coerceIn(75, 255)
                nodePaint.color = if (p.depth > 0.72f) {
                    Color.argb(alpha, 255, 244, 210)
                } else {
                    Color.argb(alpha, goldR, goldG, goldB)
                }
                canvas.drawCircle(p.sx, p.sy, r, nodePaint)
            }
            val outerFrameR = baseRadius * 0.64f
            ovalRect.set(cx - outerFrameR, cy - outerFrameR, cx + outerFrameR, cy + outerFrameR)
            arcPaint.strokeWidth = 4.0f
            arcPaint.color = Color.argb(235, goldR, goldG, goldB)
            for (s in 0 until 6) {
                canvas.drawArc(ovalRect, ringAngle * 0.9f + s * 60f, 44f, false, arcPaint)
            }
            val starSpin = Math.toRadians((ringAngle * 1.15f).toDouble()) - Math.PI / 2.0
            val tipFlare = Color.argb(245, 255, 245, 200)
            drawTriangle3D(
                canvas, 0.56f, starSpin, 0.06f, cx, cy, baseRadius,
                cosY, sinY, cosX, sinX, 4.2f, Color.argb(245, 255, 212, 96), tipFlare
            )
            drawTriangle3D(
                canvas, 0.56f, starSpin + Math.PI, -0.06f, cx, cy, baseRadius,
                cosY, sinY, cosX, sinX, 4.2f, Color.argb(240, goldR, goldG, goldB), tipFlare
            )
            val nestedSpin = -Math.toRadians((ringAngle * 1.6f).toDouble()) - Math.PI / 2.0
            drawTriangle3D(
                canvas, 0.39f, nestedSpin, 0.03f, cx, cy, baseRadius,
                cosY, sinY, cosX, sinX, 2.3f, Color.argb(210, deepR, deepG, deepB), null
            )
            drawTriangle3D(
                canvas, 0.39f, nestedSpin + Math.PI, -0.03f, cx, cy, baseRadius,
                cosY, sinY, cosX, sinX, 2.3f, Color.argb(215, 255, 224, 130), null
            )
            coreGlowPaint.shader = RadialGradient(
                cx,
                cy,
                baseRadius * 0.25f,
                intArrayOf(
                    Color.argb(245, 255, 248, 210),
                    Color.argb(225, goldR, goldG, goldB),
                    Color.argb(90, deepR, deepG, deepB),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.42f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, baseRadius * 0.25f, coreGlowPaint)
            arcPaint.strokeWidth = 3.2f
            arcPaint.color = Color.argb(245, 255, 232, 145)
            canvas.drawCircle(cx, cy, baseRadius * 0.145f, arcPaint)
            nodePaint.color = Color.argb(245, 38, 12, 2)
            canvas.drawCircle(cx, cy, baseRadius * 0.052f, nodePaint)
            nodePaint.color = Color.argb(255, 255, 210, 85)
            canvas.drawCircle(cx, cy, baseRadius * 0.018f, nodePaint)
            yaw += if (responding) 0.042f else 0.019f
            pitch = 0.24f + Math.sin((yaw * 0.55f).toDouble()).toFloat() * 0.14f
            ringAngle = (ringAngle + if (responding) 2.2f else 0.95f) % 360f
            pulsePhase += if (responding) 0.15f else 0.06f
            if (shouldAnimateNextFrame(responding, thinking)) postInvalidateOnAnimation()
        }
    }

    private lateinit var windowManager: WindowManager
    private var hudOverlayView: UltronTopHudView? = null
    private var hudLayoutParams: WindowManager.LayoutParams? = null
    private var liveCardView: View? = null
    private var draftCardView: View? = null
    private var draftCardBody: TextView? = null
    private var draftCardLabel: TextView? = null
    private var liveCardParams: WindowManager.LayoutParams? = null
    private var liveCardTitle: TextView? = null
    private var liveCardBody: TextView? = null
    private var liveCardExpanded = false
    private val hideLiveCardRunnable = Runnable { hideLiveCard() }
    private var lastLiveCardText = ""
    private var snapAnimator: ValueAnimator? = null
    private var isCompactOverlay = false
    @Volatile
    private var currentHudMode = HudMode.HIDDEN
    private var hudLayoutRefresh: Runnable? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var briefingReceiver: BroadcastReceiver? = null
    private var lastMorningBriefingCheckAt = 0L
    private var lastGhostPollAt = 0L
    private var lastAutoModeCheckAt = 0L
    private var lastQuietCheckAt = 0L
    private var lastQueueFlushAt = 0L
    private var lastBillCheckAt = 0L
    private var lastQuietReason = ""
    private var lastEmotionNudgeAt = 0L
    private var lastBubbleTapAt = 0L
    private var bubbleTapRunnable: Runnable? = null
    private var warmTimeoutTask: Runnable? = null
    @Volatile
    private var lastUserSpeechAt = 0L
    @Volatile
    private var lastChimeAt = 0L
    @Volatile
    private var bargeSpeechStart = 0L
    @Volatile
    private var wasSpeakingForLatency = false
    @Volatile
    private var lastSpeechEndedAt = 0L
    @Volatile
    private var lastBargeAt = 0L
    @Volatile
    private var lastAudioWriteAt = 0L
    private var mediaSession: MediaSession? = null
    private var liveClient: GeminiLiveClient? = null
    private var micJob: Job? = null
    private var audioTrack: AudioTrack? = null
    private val turnPcmLock = Any()
    private val turnPcm = ByteArrayOutputStream()
    private val playbackQueue = LinkedBlockingQueue<ByteArray>(128)
    @Volatile
    private var playbackGeneration = 0L
    private var playbackThread: Thread? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var isDestroying = false
    @Volatile
    private var liveSessionActive = false
    @Volatile
    private var liveConnected = false
    @Volatile
    private var continuousConversation = false
    @Volatile
    private var isSleeping = false
    @Volatile
    private var isStandby = false
    @Volatile
    private var returnToStandbyAfterTurn = false
    @Volatile
    private var modelSpeaking = false
    @Volatile
    private var btScoRouted = false
    @Volatile
    private var lastAudioChunkAt = 0L
    @Volatile
    private var lastLiveErrorToastAt = 0L
    @Volatile
    private var consecutiveCloseCount = 0
    @Volatile
    private var pendingSinglePressAt = 0L
    @Volatile
    private var pendingSinglePressRunnable: Runnable? = null
    @Volatile
    private var lastFieldSnapAt = 0L
    private val fieldSnapMinIntervalMs = 8000L
    @Volatile
    private var wakePausedForMedia = false
    private val wakeMediaGuard = object : Runnable {
        override fun run() {
            if (isRunning && !isDestroying) {
                syncWakeWithMedia()
                maybeStartAutopilotSession()
                val now = System.currentTimeMillis()
                if (now - lastMorningBriefingCheckAt >= 300000L) {
                    lastMorningBriefingCheckAt = now
                    ContextBriefingManager.maybeMorningBriefing(this@FloatingAssistantService, currentLookMode())
                }
                if (now - lastAutoModeCheckAt >= 10000L) {
                    lastAutoModeCheckAt = now
                    maybeAutoMode()
                }
                if (now - lastQuietCheckAt >= 15000L) {
                    lastQuietCheckAt = now
                    maybeQuietMode()
                }
                if (now - lastQueueFlushAt >= 15000L) {
                    lastQueueFlushAt = now
                    maybeAnswerQueuedQuestion()
                }
                if (now - lastBillCheckAt >= 300000L) {
                    lastBillCheckAt = now
                    maybeBillReminder()
                }
                if (!liveSessionActive && !isSleeping && !isStandby && now - lastGhostPollAt >= 4500L) {
                    lastGhostPollAt = now
                    refreshGhostPrediction()
                }
            }
            mainHandler.postDelayed(this, 900L)
        }
    }

    // Smart battery / temperature quiet mode: goes to Silent mode once per cause.
    private fun maybeQuietMode() {
        if (MaplePower.isStopped(this) || isDestroying) return
        val reason = BatteryQuietMode.quietReason(this)
        if (reason == null) {
            lastQuietReason = ""
            return
        }
        if (reason == lastQuietReason || isStandby || isSleeping) return
        lastQuietReason = reason
        ActionHistoryStore.log(this, "Quiet mode", reason)
        Toast.makeText(this, "Quiet mode: $reason", Toast.LENGTH_SHORT).show()
        enterStandbyMode()
    }

    // Answers saved offline questions when the connection is back.
    private fun maybeAnswerQueuedQuestion() {
        if (MaplePower.isStopped(this) || isDestroying) return
        if (liveSessionActive || isSleeping || isStandby || modelSpeaking) return
        if (!LlmClient.isOnline(this)) return
        val next = OfflineQuestionQueue.popNext(this) ?: return
        runLocalAiTurn(next)
    }

    private fun maybeBillReminder() {
        if (isStandby || isSleeping) return
        val mode = currentLookMode()
        if (mode == MapleHudMode.STEALTH || mode == MapleHudMode.SILENT) return
        val text = BillTracker.dueReminder(this) ?: return
        ActionHistoryStore.log(this, "Bill reminder", text.take(120))
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    // --- Lifecycle ---

    override fun onCreate() {
        super.onCreate()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return
        }
        isDestroying = false
        isRunning = true
        activeInstance = this
        // The service starts only when the user starts it, so clear the stop flag.
        MaplePower.setStopped(this, false)
        // Autopilot listens without wake word, so a saved standby state does not apply.
        isStandby = getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
            .getBoolean(KEY_IS_STANDBY, false) && !Autopilot.isEnabled(this)
        continuousConversation = false
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyAssistant::Wake").apply {
                // Keep the CPU awake while the assistant runs. A timed lock (1 hour)
                // expired and let Android stop the service in silent/standby mode.
                setReferenceCounted(false)
                acquire()
            }
        } catch (ignored: Exception) {
        }
        createNotificationChannel()
        val wakeWord = ConversationManager.getWakeWord(this)
        val initialText = if (isStandby) {
            "Silent mode — say $wakeWord to resume"
        } else if (Autopilot.isEnabled(this)) {
            "Autopilot on — speak any command"
        } else {
            "Say $wakeWord once for continuous chat"
        }
        val notif = buildNotification(initialText)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                try {
                    // Microphone type lets Maple hear the user while another app is open.
                    startForeground(
                        NOTIF_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                } catch (ignored: Exception) {
                    // Background start: keep the overlay service without the microphone type.
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                }
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (ignored: Exception) {
            stopSelf()
            return
        }
        setupTopHudOverlay()
        if (LocalAiBridge.isEnabled(this) && !isStandby &&
            MapleHudModeStore.active(this) == MapleHudMode.STEALTH
        ) {
            MapleHudModeStore.setActive(this, MapleHudMode.STANDARD)
            AIAvatar.setHudMode(MapleHudMode.STANDARD)
        }
        OfflineCommandEngine.warmupTts(this)
        setHudMode(HudMode.HIDDEN)
        ActionSafetyGate.setEmergencyStopHook {
            mainHandler.post {
                if (isDestroying) return@post
                GuideOverlay.clear()
                ActionSafetyGate.cancelPending()
                stopLiveSession()
                setHudMode(HudMode.HIDDEN)
                OfflineCommandEngine.speak(this@FloatingAssistantService, "Stopped.")
                if (!liveSessionActive && !isSleeping) listenForWakeWord()
            }
        }
        registerBriefingReceivers()
        CameraVisionActivity.resultListener = { text ->
            mainHandler.post {
                if (!isDestroying) {
                    showLiveCard(text)
                    if (!AIAvatar.silentMode) AIAvatar.speak(text, this@FloatingAssistantService)
                }
            }
        }
        ToolExecutor.draftPreviewListener = { draft ->
            mainHandler.post {
                if (draft == null) hideDraftPreviewCard() else showDraftPreviewCard(draft)
            }
        }
        setupHeadsetMediaSession()
        syncMediaSessionWithPlayback()
        mainHandler.postDelayed({ listenForWakeWord() }, 300L)
        mainHandler.postDelayed(wakeMediaGuard, 600L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                MaplePower.setStopped(this, true)
                CommandCancel.requestCancel()
                stopSelf()
                return START_STICKY
            }
            ACTION_EMERGENCY_STOP -> {
                ActionSafetyGate.triggerEmergencyStop()
                return START_STICKY
            }
            ACTION_CLEAR_GUIDE -> {
                GuideOverlay.clear()
                return START_STICKY
            }
            Intent.ACTION_MEDIA_BUTTON -> {
                handleHeadsetKeyIntent(intent)
            }
            ACTION_TOGGLE_STANDBY -> {
                if (MaplePower.isStopped(this)) {
                    MaplePower.setStopped(this, false)
                    isStandby = false
                    isSleeping = false
                    saveStandbyState(false)
                    refreshNotification()
                    mainHandler.postDelayed({ listenForWakeWord() }, 250L)
                } else if (isStandby) {
                    AutoModeChoreographer.noteManualMode(this)
                    exitStandbyMode(startLiveNow = false)
                } else {
                    enterStandbyMode()
                }
            }
            ACTION_AUTOPILOT_START -> {
                resumeForAutopilot()
            }
            ACTION_TOGGLE_LOCAL_AI -> {
                val next = !LocalAiBridge.isEnabled(this)
                LocalAiBridge.setEnabled(this, next)
                if (next) {
                    isStandby = false
                    isSleeping = false
                    saveStandbyState(false)
                    if (btScoRouted) routeBluetoothMic(false)
                    setHudMode(HudMode.HIDDEN)
                    MapleHudModeStore.setActive(this, MapleHudMode.STANDARD)
                    AIAvatar.setHudMode(MapleHudMode.STANDARD)
                }
                Toast.makeText(
                    this,
                    if (next) "Local AI ON (STANDARD mode + live web)" else "Local AI mode OFF",
                    Toast.LENGTH_SHORT
                ).show()
                refreshNotification()
            }
            ACTION_TOGGLE_VOICE_LOCK -> {
                val next = !isVoiceLockBypassed()
                setVoiceLockBypassed(next)
                Toast.makeText(
                    this,
                    if (next) "Voice Lock bypassed (temporarily OFF)" else "Voice Lock active (ON)",
                    Toast.LENGTH_SHORT
                ).show()
            }
            ACTION_ANALYZE_PHOTO -> {
                if (isSleeping) return START_STICKY
                val rawQuestion = VoiceGlossary.apply(
                    this,
                    intent.getStringExtra(EXTRA_PHOTO_QUESTION).orEmpty().trim()
                )
                val question = rawQuestion.ifBlank { "What is the safety finding in this photo?" }
                val uriText = intent.getStringExtra(EXTRA_PHOTO_URI).orEmpty().trim()
                val pathText = intent.getStringExtra(EXTRA_PHOTO_PATH).orEmpty().trim()
                val safety = PhotoAnalyzer.isSafetyQuestion(question)
                setHudMode(HudMode.THINKING, if (safety) "SAFETY CHECK" else "PHOTO AI")
                serviceScope.launch(Dispatchers.IO) {
                    val bytes: ByteArray? = when {
                        uriText.isNotBlank() -> PhotoAnalyzer.prepareJpegFromUri(
                            this@FloatingAssistantService,
                            Uri.parse(uriText)
                        )
                        pathText.isNotBlank() -> PhotoAnalyzer.prepareJpegFromUri(
                            this@FloatingAssistantService,
                            Uri.fromFile(File(pathText))
                        )
                        else -> PhotoAnalyzer.loadPendingPhotoBytes(this@FloatingAssistantService)
                    }
                    if (bytes != null && bytes.isNotEmpty()) {
                        PhotoAnalyzer.savePendingPhoto(this@FloatingAssistantService, bytes)
                        mainHandler.post {
                            if (isDestroying) return@post
                            runPhotoAnalysis(bytes, question)
                        }
                    } else {
                        mainHandler.post {
                            if (isDestroying) return@post
                            val behavior = MaplePersonaStore.getActiveModeBehavior()
                            if (behavior.muteVoice) {
                                setHudMode(HudMode.LISTENING, if (safety) "SAFETY CHECK" else "PHOTO AI")
                            } else {
                                setHudMode(
                                    HudMode.RESPONDING,
                                    if (safety) "SAFETY FINDING" else "PHOTO RESULT"
                                )
                            }
                            OfflineCommandEngine.speak(
                                this@FloatingAssistantService,
                                "I could not read that photo. Take or pick the photo again."
                            )
                            mainHandler.postDelayed({
                                if (isDestroying) return@postDelayed
                                setHudMode(HudMode.HIDDEN)
                                listenForWakeWord()
                            }, 1600L)
                        }
                    }
                }
                return START_STICKY
            }
            ACTION_EXPORT_SAFETY_REPORT -> {
                if (MaplePower.isStopped(this)) return START_STICKY
                val dateKey = intent.getStringExtra(EXTRA_DATE_KEY).orEmpty().trim()
                    .ifBlank { SafetyReportManager.todayKey() }
                handleSafetyReportCommand(dateKey)
                return START_STICKY
            }
            ACTION_SCAN_TEXT -> {
                if (MaplePower.isStopped(this)) return START_STICKY
                handleScamScanCommand(intent.getStringExtra(EXTRA_SCAN_TEXT).orEmpty())
                return START_STICKY
            }
            ACTION_FIELD_SNAP_ANALYZE -> {
                handleFieldSnapAnalyze(intent)
                return START_STICKY
            }
            ACTION_TOGGLE_SLEEP -> {
                if (isSleeping) exitSleepMode(startLiveNow = false) else enterSleepMode()
            }
            ACTION_START_LIVE -> {
                if (MaplePower.isStopped(this)) {
                    MaplePower.setStopped(this, false)
                }
                if (liveSessionActive) {
                    enterStandbyMode()
                } else {
                    isStandby = false
                    saveStandbyState(false)
                    exitSleepMode(startLiveNow = true)
                }
            }
            ACTION_TOGGLE_WAVE_HUD -> {
                val nextWaveOnly = !HudVisualizer.config(this).waveOnlyMode
                HudVisualizer.setWaveOnlyMode(this, nextWaveOnly)
                HudVisualizer.setBubbleWaveEnabled(this, true)
                refreshWaveHud()
                Toast.makeText(
                    this,
                    if (nextWaveOnly) "Wave HUD ON" else "Avatar HUD ON",
                    Toast.LENGTH_SHORT
                ).show()
                return START_STICKY
            }
            ACTION_SET_WAVE_STYLE -> {
                val style = WaveStyle.from(intent.getStringExtra(EXTRA_WAVE_STYLE))
                HudVisualizer.setWaveStyle(this, style)
                HudVisualizer.setBubbleWaveEnabled(this, true)
                refreshWaveHud()
                Toast.makeText(this, "Wave style: ${style.label}", Toast.LENGTH_SHORT).show()
                return START_STICKY
            }
            ACTION_SET_HUD_THEME -> {
                val theme = WaveColorTheme.from(intent.getStringExtra(EXTRA_HUD_THEME))
                HudVisualizer.setTheme(this, theme)
                refreshWaveHud()
                Toast.makeText(this, "Wave theme: ${theme.label}", Toast.LENGTH_SHORT).show()
                return START_STICKY
            }
            ACTION_INCOMING_MESSAGE -> {
                if (MaplePower.isStopped(this)) return START_STICKY
                val sender = intent.getStringExtra(EXTRA_SENDER).orEmpty().trim()
                val msg = intent.getStringExtra(EXTRA_MESSAGE).orEmpty().trim()
                val appName = intent.getStringExtra(EXTRA_APP_NAME).orEmpty().trim().ifEmpty { "Messenger" }
                if (sender.isBlank() || msg.isBlank()) return START_STICKY
                // OTP / promo spam filter runs before any mode speaks or hides a message.
                if (ContextBriefingManager.isOtpOrPromo(sender, msg)) return START_STICKY
                val mode = currentLookMode()
                // Scam Shield warning from the notification listener. No link is ever opened.
                val scamLevel = intent.getStringExtra(EXTRA_SCAM_LEVEL).orEmpty()
                if (scamLevel == ScamShield.LEVEL_HIGH_RISK || scamLevel == ScamShield.LEVEL_CAUTION) {
                    if (!isSleeping && (mode == MapleHudMode.STANDARD || mode == MapleHudMode.AUTOPILOT)) {
                        val warn = if (scamLevel == ScamShield.LEVEL_HIGH_RISK) {
                            "Warning: possible scam in $appName message. Do not tap any link."
                        } else {
                            "Caution: check the link in $appName message."
                        }
                        Toast.makeText(this, warn, Toast.LENGTH_LONG).show()
                    }
                }
                val tenseChat = EmotionalResonance.analyzeIncomingChat(msg)
                if (tenseChat && !isSleeping) {
                    Toast.makeText(
                        this,
                        "Careful - they sound frustrated. Want a calmer reply?",
                        Toast.LENGTH_LONG
                    ).show()
                }
                // VIP contacts break through SILENT / STEALTH. OTP and spam are already blocked.
                val vip = ContextBriefingManager.isVip(this, sender)
                if (mode == MapleHudMode.SILENT) {
                    ContextBriefingManager.cacheMessage(this, appName, sender, msg)
                    if (!isSleeping) {
                        val text = if (vip) {
                            "VIP $appName message from $sender"
                        } else {
                            "Message saved (Silent mode)"
                        }
                        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
                    }
                    if (vip && liveSessionActive) {
                        liveClient?.sendClientText("VIP $appName message from $sender: $msg. Announce it quietly in one short sentence.")
                    }
                    return START_STICKY
                }
                if (mode == MapleHudMode.STEALTH) {
                    ContextBriefingManager.cacheMessage(this, appName, sender, msg)
                    if (!isSleeping) {
                        val text = if (vip) {
                            "VIP $appName message from $sender"
                        } else {
                            "New message hidden (Stealth mode)"
                        }
                        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
                    }
                    if (vip && liveSessionActive) {
                        liveClient?.sendClientText("VIP $appName message from $sender: $msg. Announce it discreetly in one short sentence.")
                    }
                    return START_STICKY
                }
                if (isSleeping || isStandby) return START_STICKY
                if (!LlmClient.isOnline(this)) return START_STICKY
                ContextBriefingManager.cacheMessage(this, appName, sender, msg)
                if (mode == MapleHudMode.AUTOPILOT && !ContextBriefingManager.shouldAnnounceInAutopilot(this, sender)) {
                    // Non-VIP sender in Autopilot: keep it in the context cache only.
                    Toast.makeText(this, "Message saved", Toast.LENGTH_SHORT).show()
                    return START_STICKY
                }
                val autoReplyOn = StyleMemoryStore.isAutoReplyEnabled(this)
                if (autoReplyOn) {
                    val prompt = "New $appName message from $sender: $msg. Call open_and_read_chat with app_name $appName and sender $sender to inspect the full conversation, then call send_chat_reply with a direct reply based strictly on the chat content. Do not speak or announce the sent reply."
                    if (liveSessionActive) {
                        liveClient?.sendClientText(prompt)
                    } else {
                        startLiveSession(prompt)
                    }
                } else if (mode == MapleHudMode.AUTOPILOT) {
                    // Autopilot: hands-free announcement that asks whether to reply or skip.
                    val vipTag = if (ContextBriefingManager.isVip(this, sender)) " A VIP sender." else ""
                    val tenseNote = if (tenseChat) " The message sounds tense or frustrated; stay calm and suggest a calm reply." else ""
                    val prompt = "Incoming $appName message from $sender: $msg.$vipTag$tenseNote " +
                        "Announce it to the user hands-free in one crisp sentence, then ask whether to reply or skip. " +
                        "Do not send or type anything until the user confirms."
                    if (liveSessionActive) {
                        liveClient?.sendClientText(prompt)
                    } else {
                        startLiveSession(prompt)
                    }
                } else {
                    // Proactive Second Brain flow: read chat, pull memories, web check, then a 2-sentence opinion.
                    serviceScope.launch {
                        val prompt = SecondBrain.buildIncomingPrompt(
                            context = this@FloatingAssistantService,
                            appName = appName,
                            sender = sender,
                            message = msg,
                            onStatus = { status ->
                                if (!GeminiLiveClient.isStealthActive()) ChatUiBridge.updateStatus(status)
                            }
                        )
                        mainHandler.post {
                            if (liveSessionActive) {
                                liveClient?.sendClientText(prompt)
                            } else {
                                startLiveSession(prompt)
                            }
                        }
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isDestroying = true
        isRunning = false
        if (activeInstance === this) activeInstance = null
        ActionSafetyGate.setEmergencyStopHook(null)
        GuideOverlay.clear()
        snapAnimator?.cancel()
        snapAnimator = null
        hudLayoutRefresh?.let { mainHandler.removeCallbacks(it) }
        hudLayoutRefresh = null
        pendingSinglePressRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSinglePressRunnable = null
        pendingSinglePressAt = 0L
        mainHandler.removeCallbacksAndMessages(null)
        ChatUiBridge.liveAssistantListener = null
        ChatUiBridge.liveStatusListener = null
        try {
            liveCardView?.let { windowManager.removeView(it) }
        } catch (ignored: Exception) {
        }
        liveCardView = null
        liveCardParams = null
        liveCardTitle = null
        liveCardBody = null
        ToolExecutor.draftPreviewListener = null
        try {
            draftCardView?.let { windowManager.removeView(it) }
        } catch (ignored: Exception) {
        }
        draftCardView = null
        draftCardBody = null
        draftCardLabel = null
        unregisterBriefingReceivers()
        CameraVisionActivity.resultListener = null
        bubbleTapRunnable?.let { mainHandler.removeCallbacks(it) }
        bubbleTapRunnable = null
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
        releaseSpeechRecognizer()
        try {
            hudOverlayView?.let { windowManager.removeView(it) }
        } catch (ignored: Exception) {
        }
        hudOverlayView = null
        hudLayoutParams = null
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (ignored: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // --- Notification & State Helpers ---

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
            MaplePower.isStopped(this) -> "Stopped — tap Active to start"
            isSleeping -> "Sleeping — tap Wake in notification"
            isStandby -> "Silent mode — say $wakeWord to resume"
            Autopilot.isEnabled(this) -> "Autopilot on — speak any command"
            continuousConversation -> "Continuous chat active (say quiet to silence)"
            else -> "Say $wakeWord once for continuous chat"
        }
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(status))
        } catch (ignored: Exception) {
        }
    }

    private fun saveStandbyState(enabled: Boolean) {
        getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_IS_STANDBY, enabled)
            .apply()
    }

    private fun getHomeLauncherPackage(): String {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        return resolved?.activityInfo?.packageName.orEmpty()
    }

    private fun isOtherAppOpen(): Boolean {
        val activePkg = AssistantAccessibilityService.lastForegroundPackage.ifEmpty {
            AssistantAccessibilityService.instance
                ?.rootInActiveWindow
                ?.packageName
                ?.toString()
                .orEmpty()
        }
        if (activePkg.isEmpty() || activePkg == packageName || activePkg == getHomeLauncherPackage()) {
            return false
        }
        return true
    }

    private fun handleForegroundAppChanged() {
        syncWakeWithMedia()
        if (isDestroying || currentHudMode == HudMode.HIDDEN) return
        hudLayoutRefresh?.let { mainHandler.removeCallbacks(it) }
        val refresh = Runnable {
            hudLayoutRefresh = null
            if (!isDestroying && currentHudMode != HudMode.HIDDEN) {
                applyHudState(currentHudMode)
            }
        }
        hudLayoutRefresh = refresh
        mainHandler.postDelayed(refresh, 350L)
    }

    private fun resolveGeminiApiKey(): String {
        val prefs = SecurePrefs.get(this, "llm_prefs")
        val primaryUrl = prefs.getString("base_url", "").orEmpty()
        val primaryKey = prefs.getString("api_key", "").orEmpty().trim()
        if (primaryKey.isNotBlank() && (primaryUrl.isBlank() || primaryUrl.contains("googleapis"))) {
            return primaryKey
        }
        val poolMatch = ApiPoolManager.getAllEndpoints(this)
            .firstOrNull { ep -> ep.baseUrl.contains("googleapis") && ep.apiKey.isNotBlank() }
        return poolMatch?.apiKey ?: primaryKey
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

    private fun dpToPx(dp: Float): Int {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics).toInt()
    }

    // --- Overlay & Bubble HUD ---

    @SuppressLint("ClickableViewAccessibility")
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
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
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
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        val touchSlop = dpToPx(8f)
        view.setOnTouchListener { _, event ->
            if (!isCompactOverlay) return@setOnTouchListener false
            val lp = hudLayoutParams ?: return@setOnTouchListener false
            val dm = resources.displayMetrics
            val bubblePx = bubbleSizePx()
            val marginPx = dpToPx(BUBBLE_EDGE_MARGIN_DP)
            val minY = dpToPx(44f)
            val maxY = (dm.heightPixels - bubblePx - dpToPx(72f)).coerceAtLeast(minY)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    initX = lp.x
                    initY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    // The bubble is fixed at top-center; dragging is disabled.
                    moved = false
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        val dockRight = (lp.x + bubblePx / 2) >= dm.widthPixels / 2
                        val targetX = if (dockRight) {
                            (dm.widthPixels - bubblePx - marginPx).coerceAtLeast(marginPx)
                        } else {
                            marginPx
                        }
                        getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
                            .edit()
                            .putBoolean(KEY_BUBBLE_RIGHT, dockRight)
                            .putFloat(KEY_BUBBLE_Y_DP, lp.y / dm.density)
                            .apply()
                        snapBubbleToX(view, lp, targetX)
                    } else {
                        val tapAt = System.currentTimeMillis()
                        val prevTap = lastBubbleTapAt
                        lastBubbleTapAt = tapAt
                        bubbleTapRunnable?.let { mainHandler.removeCallbacks(it) }
                        if (tapAt - prevTap in 1..320L) {
                            // Double-tap the bubble: Live Camera / "Show Me" vision.
                            lastBubbleTapAt = 0L
                            launchCameraVision("")
                        } else {
                            val run = Runnable {
                                bubbleTapRunnable = null
                                // Ghost Bubble: a tap runs the predicted action. Otherwise open Maple.
                                val ghost = GhostBubblePredictor.current
                                if (ghost != null) {
                                    GhostBubblePredictor.current = null
                                    hudOverlayView?.setGhostBadge(null)
                                    executeGhostPrediction(ghost)
                                } else {
                                    // Messenger-style shortcut: tap the floating bubble to open the Maple screen.
                                    openMapleInterface()
                                }
                            }
                            bubbleTapRunnable = run
                            mainHandler.postDelayed(run, 300L)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        try {
            windowManager.addView(view, params)
            hudOverlayView = view
            hudLayoutParams = params
        } catch (ignored: Exception) {
        }
    }

    // Messenger-style shortcut: open the Maple chat screen from the floating bubble or a voice command.
    private fun openMapleInterface() {
        hideLiveCard()
        AppIntents.openMapleInterface(this)
    }

    private fun snapBubbleToX(view: View, lp: WindowManager.LayoutParams, targetX: Int) {
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(lp.x, targetX).apply {
            duration = 260L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                lp.x = anim.animatedValue as Int
                try {
                    if (view.isAttachedToWindow) {
                        windowManager.updateViewLayout(view, lp)
                    }
                } catch (ignored: Exception) {
                }
            }
            start()
        }
    }

    // Current look mode: SILENT while on standby, otherwise the saved active mode.
    private fun currentLookMode(): MapleHudMode = MapleHudModeStore.lookMode(this, isStandby)

    // Bubble size follows the mode: STANDARD 1.0x, STEALTH 0.78x, SILENT 0.88x, AUTOPILOT 1.05x.
    private fun bubbleSizePx(): Int = dpToPx(BUBBLE_SIZE_DP * currentLookMode().bubbleScale)

    // Caps or mutes Maple voice output per mode without touching the system media volume.
    private fun applyModeAudioVolume() {
        val vol = currentLookMode().voiceVolume
        try {
            audioTrack?.setVolume(vol)
        } catch (ignored: Exception) {
        }
    }

    private fun registerBriefingReceivers() {
        if (briefingReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (isDestroying || MaplePower.isStopped(this@FloatingAssistantService)) return
                when (intent?.action) {
                    Intent.ACTION_BATTERY_LOW ->
                        ContextBriefingManager.onLowBattery(this@FloatingAssistantService, currentLookMode())
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        AutoModeChoreographer.noteBluetooth(this@FloatingAssistantService, true)
                        ContextBriefingManager.onBluetoothConnected(this@FloatingAssistantService, currentLookMode())
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED ->
                        AutoModeChoreographer.noteBluetooth(this@FloatingAssistantService, false)
                }
            }
        }
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_LOW)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            registerReceiver(receiver, filter)
            briefingReceiver = receiver
        } catch (ignored: Exception) {
        }
    }

    private fun unregisterBriefingReceivers() {
        val receiver = briefingReceiver ?: return
        briefingReceiver = null
        try {
            unregisterReceiver(receiver)
        } catch (ignored: Exception) {
        }
    }

    private fun setHudMode(mode: HudMode, detail: String = "") {
        // Standby (Silent) always shows the SILENT mode; other modes use the saved active mode.
        AIAvatar.setHudMode(MapleHudModeStore.lookMode(this, isStandby))
        applyModeAudioVolume()
        val effectiveMode = when {
            isSleeping || isDestroying -> HudMode.HIDDEN
            isStandby -> HudMode.SILENT
            else -> mode
        }
        currentHudMode = effectiveMode
        ChatUiBridge.setResponding(
            effectiveMode != HudMode.HIDDEN &&
                effectiveMode != HudMode.STEALTH &&
                effectiveMode != HudMode.SILENT
        )
        mainHandler.post {
            if (isDestroying) return@post
            // Emotional Resonance: auto-dim the HUD when the user sounds tired.
            hudOverlayView?.alpha = if (EmotionalResonance.isDimmed()) 0.62f else 1f
            applyHudState(effectiveMode)
        }
    }

    private fun applyHudState(effectiveMode: HudMode) {
            val view = hudOverlayView ?: return
            val params = hudLayoutParams
            // The live HUD stays as a floating bubble at all times.
            val compact = true
            if ((effectiveMode != HudMode.HIDDEN || !appInForeground) && params != null) {
                val modeBubblePx = bubbleSizePx()
                val switchingLayout = (isCompactOverlay != compact) ||
                    (compact && params.gravity != (Gravity.TOP or Gravity.CENTER_HORIZONTAL)) ||
                    (compact && (params.width != modeBubblePx || params.height != modeBubblePx)) ||
                    (compact && (params.x != 0 || params.y != statusBarHeightPx() + dpToPx(8f))) ||
                    (!compact && params.width != WindowManager.LayoutParams.MATCH_PARENT)
                if (switchingLayout) {
                    snapAnimator?.cancel()
                    isCompactOverlay = compact
                    if (compact) {
                        // Small 40dp button fixed at top-center, below the status bar / cutout.
                        val bubblePx = modeBubblePx
                        params.width = bubblePx
                        params.height = bubblePx
                        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        params.x = 0
                        params.y = statusBarHeightPx() + dpToPx(8f)
                        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                    } else {
                        params.width = WindowManager.LayoutParams.MATCH_PARENT
                        params.height = WindowManager.LayoutParams.MATCH_PARENT
                        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        params.x = 0
                        params.y = 0
                        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    }
                    try {
                        if (view.isAttachedToWindow) {
                            windowManager.updateViewLayout(view, params)
                        }
                    } catch (ignored: Exception) {
                    }
                }
            } else if (effectiveMode == HudMode.HIDDEN && params != null) {
                isCompactOverlay = false
                if ((params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0) {
                    params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    try {
                        if (view.isAttachedToWindow) {
                            windowManager.updateViewLayout(view, params)
                        }
                    } catch (ignored: Exception) {
                    }
                }
            }
            // Hide the bubble while the Maple app is open; show it only in the background.
            view.visibility = if (appInForeground) View.GONE else View.VISIBLE
            val visualMode = if (effectiveMode == HudMode.HIDDEN && !appInForeground && !isSleeping && !isDestroying) {
                HudMode.LISTENING
            } else {
                effectiveMode
            }
            view.setState(visualMode, compact)
    }

    private fun applyBubbleVisibility() {
        val view = hudOverlayView ?: return
        view.visibility = if (appInForeground) View.GONE else View.VISIBLE
        if (!appInForeground) {
            applyHudState(currentHudMode)
        }
    }

    private fun statusBarHeightPx(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val base = if (id > 0) resources.getDimensionPixelSize(id) else dpToPx(24f)
        return maxOf(base, dpToPx(24f))
    }

    // --- Modes (Standby & Sleep) ---

    private fun isStandbyCommand(text: String): Boolean {
        val lower = text.trim().lowercase()
        val phrases = listOf(
            "silent mode", "quiet mode", "standby mode",
            "enter standby", "go on standby", "go quiet",
            "be quiet", "stay silent", "tahimik muna", "tahimik"
        )
        return lower == "quiet" || lower == "silent" || lower == "standby" ||
            phrases.any { lower.contains(it) }
    }

    // Turn autopilot on from the UI: clear stop and standby, then listen at once.
    private fun resumeForAutopilot() {
        if (isDestroying) return
        if (MaplePower.isStopped(this)) MaplePower.setStopped(this, false)
        isStandby = false
        isSleeping = false
        saveStandbyState(false)
        refreshNotification()
        AIAvatar.setHudMode(MapleHudModeStore.lookMode(this, isStandby))
        if (liveSessionActive) {
            setHudMode(currentHudMode)
        } else {
            setHudMode(HudMode.HIDDEN)
            mainHandler.postDelayed({ listenForWakeWord() }, 250L)
        }
    }

    // Autopilot was turned OFF: restore Standard mode and stop the autopilot live session.
    private fun handleAutopilotDisabled() {
        if (isDestroying) return
        MapleHudModeStore.setActive(this, MapleHudMode.STANDARD)
        if (liveSessionActive) {
            stopLiveSession(unexpectedClose = false)
        } else if (!isStandby && !isSleeping) {
            setHudMode(HudMode.HIDDEN)
        }
        refreshNotification()
    }

    // --- Voice Mode Commands (Standard, Stealth, Silent, Autopilot on/off) ---

    private enum class VoiceModeCommand { STANDARD, STEALTH, SILENT, AUTOPILOT_ON, AUTOPILOT_OFF }

    private fun normalizeVoicePhrase(raw: String): String {
        val wake = ConversationManager.getWakeWord(this)
        var text = raw.trim().lowercase().trim('.', '!', '?', ',', ';', ':', '-')
        val stripped = ConversationManager.stripLeadingWakeWord(text, wake)
        if (!stripped.isNullOrBlank()) {
            text = stripped.trim().lowercase().trim('.', '!', '?', ',', ';', ':', '-')
        }
        text = text
            .replace(
                Regex("^(?:please|can you|could you|(?:hey |ok |okay |oi )?(?:maple|mapel|maypel|mabel|maipel|maypol|mapol))\\s+"),
                ""
            )
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.', '!', '?', ',', ';', ':', '-')
        return text
    }

    private fun detectVoiceModeCommand(raw: String): VoiceModeCommand? {
        val phrase = normalizeVoicePhrase(raw)
        if (phrase.isEmpty()) return null
        val autopilotOff = setOf(
            "autopilot off", "pilot off", "pilot mode off", "autopilot mode off",
            "turn off autopilot", "turn off pilot mode", "switch off autopilot",
            "disable autopilot", "stop autopilot", "cancel autopilot", "exit autopilot",
            "deactivate autopilot", "autopilot disabled", "pilot mode disable", "autopilot mode disable"
        )
        if (phrase in autopilotOff) return VoiceModeCommand.AUTOPILOT_OFF
        val stealthOff = setOf(
            "stealth off", "stealth mode off", "cancel stealth mode", "cancel stealth",
            "exit stealth", "exit stealth mode", "disable stealth", "turn off stealth",
            "turn off stealth mode"
        )
        if (phrase in stealthOff) return VoiceModeCommand.STANDARD
        val autopilotOn = setOf(
            "autopilot mode", "pilot mode", "autopilot on", "pilot on", "autopilot mode on",
            "pilot mode on", "turn on autopilot", "turn on pilot mode", "switch on autopilot",
            "enable autopilot", "start autopilot", "activate autopilot", "go autopilot",
            "autopilot", "pilot mode activate", "autopilot mode activate"
        )
        if (phrase in autopilotOn) return VoiceModeCommand.AUTOPILOT_ON
        val stealthOn = setOf(
            "stealth mode", "ninja mode", "stealth mode on", "ninja mode on",
            "activate stealth mode", "enter stealth mode", "go stealth", "stealth on",
            "ninja", "stealth mode activate", "ninja data mesh", "stealth data mesh",
            "ninja mode activate"
        )
        if (phrase in stealthOn) return VoiceModeCommand.STEALTH
        val silent = setOf(
            "silent mode", "silent mode on", "standby mode", "quiet mode", "go silent",
            "enter silent mode", "enter standby", "standby", "silent", "tahimik muna",
            "tahimik", "be quiet", "stay silent", "go on standby", "go quiet"
        )
        if (phrase in silent) return VoiceModeCommand.SILENT
        val standard = setOf(
            "standard mode", "normal mode", "standard", "normal", "standard mode on",
            "normal mode on", "default mode", "standard data mesh", "normal data mesh",
            "switch to standard", "switch to normal", "standard mode activate"
        )
        if (phrase in standard) return VoiceModeCommand.STANDARD
        return null
    }

    private fun applyVoiceModeCommand(cmd: VoiceModeCommand, fromWake: Boolean) {
        // Undo Stack: snapshot the mode state before it changes.
        val oldActive = MapleHudModeStore.active(this)
        val oldAuto = Autopilot.isEnabled(this)
        val oldStealth = ConversationManager.isStealthModeOn(this)
        UndoStack.push(this, UndoStack.Kind.MODE, "${oldActive.id}|$oldAuto|$oldStealth", "mode change")
        // A manual mode switch pauses automatic mode choreography for a short time.
        AutoModeChoreographer.noteManualMode(this)
        when (cmd) {
            VoiceModeCommand.SILENT -> {
                enterStandbyMode()
            }
            VoiceModeCommand.AUTOPILOT_OFF -> {
                if (MaplePower.isStopped(this)) MaplePower.setStopped(this, false)
                val wasOn = Autopilot.isEnabled(this)
                if (wasOn) {
                    Autopilot.setEnabled(this, false)
                } else {
                    MapleHudModeStore.setActive(this, MapleHudMode.STANDARD)
                    setHudMode(HudMode.HIDDEN)
                }
                AIAvatar.speak("Autopilot mode is off.", this)
            }
            VoiceModeCommand.AUTOPILOT_ON -> {
                if (MaplePower.isStopped(this)) MaplePower.setStopped(this, false)
                if (!Autopilot.isEnabled(this)) {
                    Autopilot.setEnabled(this, true)
                } else {
                    isStandby = false
                    isSleeping = false
                    MapleHudModeStore.setActive(this, MapleHudMode.AUTOPILOT)
                    setHudMode(if (liveSessionActive) currentHudMode else HudMode.HIDDEN)
                    if (!liveSessionActive) {
                        mainHandler.postDelayed({ listenForWakeWord() }, 250L)
                    }
                }
                if (liveSessionActive) {
                    mainHandler.postDelayed({
                        if (liveSessionActive) liveClient?.sendClientText(
                            "Maple mode update: Autopilot mode is now ON and stealth mode is OFF. " +
                                "The wake word is not needed. Run tasks step by step; the app handles spoken yes gates and checkpoints. " +
                                "Reply with one short sentence confirming autopilot is on."
                        )
                    }, 900L)
                }
                if (fromWake && !liveSessionActive) {
                    AIAvatar.speak("Autopilot mode is on.", this)
                }
            }
            VoiceModeCommand.STEALTH -> {
                if (MaplePower.isStopped(this)) MaplePower.setStopped(this, false)
                // Leaving standby/sleep so the HUD can show the new mode.
                isStandby = false
                isSleeping = false
                saveStandbyState(false)
                ConversationManager.setStealthMode(this, true)
                if (liveSessionActive) {
                    setHudMode(HudMode.STEALTH)
                } else if (!isStandby && !isSleeping) {
                    continuousConversation = true
                    startLiveSession("", true)
                }
            }
            VoiceModeCommand.STANDARD -> {
                if (MaplePower.isStopped(this)) MaplePower.setStopped(this, false)
                // Leaving standby/sleep so the HUD can show the new mode.
                isStandby = false
                isSleeping = false
                saveStandbyState(false)
                val wasAutopilot = Autopilot.isEnabled(this)
                if (wasAutopilot) {
                    Autopilot.setEnabled(this, false)
                }
                ConversationManager.setStealthMode(this, false)
                MapleHudModeStore.setActive(this, MapleHudMode.STANDARD)
                if (liveSessionActive) {
                    setHudMode(if (modelSpeaking) HudMode.RESPONDING else HudMode.LISTENING, "STANDARD MODE")
                    mainHandler.postDelayed({
                        if (liveSessionActive) liveClient?.sendClientText(
                            "Maple mode update: Standard mode is now ON. Autopilot and stealth are OFF. " +
                                "Reply with one short sentence confirming standard mode."
                        )
                    }, 700L)
                } else if (wasAutopilot) {
                    setHudMode(HudMode.HIDDEN)
                    AIAvatar.speak("Standard mode.", this)
                } else if (fromWake) {
                    continuousConversation = true
                    startLiveSession("Maple mode is now Standard mode. Confirm with one short sentence.")
                } else {
                    setHudMode(HudMode.HIDDEN)
                    AIAvatar.speak("Standard mode.", this)
                }
            }
        }
    }

    private fun handleLiveModeCommand(raw: String) {
        val cmd = detectVoiceModeCommand(raw) ?: return
        applyVoiceModeCommand(cmd, fromWake = false)
    }

    // Mode-synced voice wave commands (wake-word gated at each call site).
    private fun applyWaveVoiceCommand(raw: String, speak: Boolean = true): Boolean {
        val phrase = normalizeVoicePhrase(raw)
        if (phrase.isEmpty()) return false
        if (phrase in setOf("voice wave mode", "wave mode", "wave hud", "voice wave", "waveform")) {
            HudVisualizer.setBubbleWaveEnabled(this, true)
            HudVisualizer.setWaveOnlyMode(this, true)
            refreshWaveHud()
            if (speak) AIAvatar.speak("Voice wave mode.", this)
            return true
        }
        if (phrase in setOf("avatar mode", "avatar hud", "show avatar", "back to avatar")) {
            HudVisualizer.setWaveOnlyMode(this, false)
            HudVisualizer.setBubbleWaveEnabled(this, false)
            refreshWaveHud()
            if (speak) AIAvatar.speak("Avatar mode.", this)
            return true
        }
        val style = when (phrase) {
            "sine wave", "ribbon sine", "ribbon sine wave", "sine" -> WaveStyle.RIBBON_SINE
            "bars wave", "bar wave", "spectrum bars", "bars", "spectrum" -> WaveStyle.SPECTRUM_BARS
            "breath wave", "breath horizon", "breath line", "breath" -> WaveStyle.BREATH_LINE
            "radar wave", "pilot radar", "pilot radar eq", "radar" -> WaveStyle.RADAR_EQ
            "pulse wave", "heartbeat wave", "heartbeat ecg", "heartbeat", "pulse", "ecg" -> WaveStyle.HEARTBEAT_ECG
            "auto wave", "auto mode wave", "auto wave mode", "auto wave style" -> WaveStyle.AUTO_MODE
            else -> null
        }
        if (style != null) {
            HudVisualizer.setWaveStyle(this, style)
            HudVisualizer.setBubbleWaveEnabled(this, true)
            refreshWaveHud()
            if (speak) AIAvatar.speak("${style.label} on.", this)
            return true
        }
        val theme = when (phrase) {
            "cyan theme", "cyan wave", "electric cyan" -> WaveColorTheme.ELECTRIC_CYAN
            "emerald theme", "green theme", "emerald wave" -> WaveColorTheme.NEON_EMERALD
            "gold theme", "amber theme", "gold wave" -> WaveColorTheme.SOLAR_GOLD
            "violet theme", "purple theme", "violet wave" -> WaveColorTheme.CYBER_VIOLET
            "red theme", "crimson theme", "crimson pulse" -> WaveColorTheme.CRIMSON_PULSE
            "white theme", "ice theme", "ice white" -> WaveColorTheme.ICE_WHITE
            "auto theme", "auto color", "auto wave theme" -> WaveColorTheme.AUTO_MODE
            else -> null
        }
        if (theme != null) {
            HudVisualizer.setTheme(this, theme)
            refreshWaveHud()
            if (speak) AIAvatar.speak("${theme.label} theme on.", this)
            return true
        }
        return false
    }

    private fun refreshWaveHud() {
        mainHandler.post { hudOverlayView?.refreshVisualConfig() }
    }

    // --- Next-Gen Maple: Dual-Brain, Shadow Mode, Emotional Resonance, Ghost Bubble, Auto-Mode ---

    // Reflex Brain runs on-device before the Deep Brain wakes. Shadow Mode runs first.
    // Returns true when the command is fully handled without a cloud live session.
    private suspend fun tryFastPathOrDebate(prompt: String, stealth: Boolean): Boolean {
        // Apply the custom glossary before any command match.
        val clean = VoiceGlossary.apply(this, prompt).trim()
        if (clean.isBlank()) return false
        if (CopilotDebate.isDebateCommand(clean)) {
            runDebate(clean)
            return true
        }
        MissionQueue.handleSaveMacro(this, clean)?.let { msg ->
            mainHandler.post {
                if (!stealth) {
                    showLiveCard(msg)
                    if (!AIAvatar.silentMode) AIAvatar.speak(msg, this@FloatingAssistantService)
                }
                if (!liveSessionActive && !isStandby && !isSleeping) {
                    mainHandler.postDelayed({ listenForWakeWord() }, 1200L)
                }
            }
            return true
        }
        MissionQueue.findMacro(this, clean)?.let { (name, steps) ->
            runMission(steps, "Macro: $name")
            return true
        }
        // Built-in SO1-SO4 and PCO reference guide (job descriptions, reports, laws).
        SafetyEnvReference.referenceAnswer(clean)?.let { msg ->
            mainHandler.post {
                if (!stealth) {
                    showLiveCard(msg)
                    if (!AIAvatar.silentMode) AIAvatar.speak(msg, this@FloatingAssistantService)
                }
                if (!liveSessionActive && !isStandby && !isSleeping) {
                    mainHandler.postDelayed({ listenForWakeWord() }, 1200L)
                }
            }
            return true
        }
        // Safety report voice triggers (PDF export + share).
        if (SafetyReportManager.isReportCommand(clean)) {
            handleSafetyReportCommand(SafetyReportManager.todayKey())
            return true
        }
        // SAFETY and ENVIRONMENTAL finding detection + one-tap save (text, voice, checklist).
        SafetyEnvAnalyzer.handleCommandWithAi(this, clean)?.let { result ->
            mainHandler.post {
                if (!stealth) {
                    showLiveCard(result.reply)
                    if (!AIAvatar.silentMode) AIAvatar.speak(result.reply, this@FloatingAssistantService)
                    if (result.findingCount > 1 && result.batchId.isNotBlank()) {
                        SafetyFindingsStore.openPopup(result.batchId)
                    }
                }
                if (!liveSessionActive && !isStandby && !isSleeping) {
                    mainHandler.postDelayed({ listenForWakeWord() }, 1400L)
                }
            }
            return true
        }
        // Screen-Eye context reader and PH Scam Shield voice checks.
        if (ScreenEyeHelper.isCommand(clean)) {
            handleScreenEyeCommand(clean)
            return true
        }
        if (ScamShield.isScamQuestion(clean)) {
            handleScamScanCommand("")
            return true
        }
        if (isVisionCommand(clean)) {
            launchCameraVision(clean)
            return true
        }
        if (MissionQueue.isMission(clean)) {
            runMission(MissionQueue.splitSteps(clean), null)
            return true
        }
        if (DualBrainRouter.route(clean) == DualBrainRouter.Brain.REFLEX) {
            val reflex = DualBrainRouter.tryReflex(this, clean)
            if (reflex != null) {
                if (!stealth) {
                    mainHandler.post {
                        val behavior = MaplePersonaStore.getActiveModeBehavior()
                        if (!behavior.hideMessagePreviews) showLiveCard(reflex)
                        // Honors SILENT mute and STEALTH preview hiding.
                        OfflineCommandEngine.speak(this@FloatingAssistantService, reflex)
                        if (!isStandby && !isSleeping && !behavior.hideMessagePreviews && !behavior.muteVoice) {
                            setHudMode(HudMode.RESPONDING, reflex)
                        }
                        mainHandler.postDelayed({
                            if (!liveSessionActive) listenForWakeWord()
                        }, 1400L)
                    }
                }
                return true
            }
        }
        return false
    }

    // 40 ms mode-matched synthesized wake chime (deduped for 600 ms).
    private fun playWakeChime() {
        val now = System.currentTimeMillis()
        if (now - lastChimeAt < 600L) return
        lastChimeAt = now
        ReflexChime.play(this, currentLookMode())
    }

    private fun isVisionCommand(raw: String): Boolean {
        val t = raw.lowercase().trim().trim('.', '!', '?', ',')
        return t == "look at this" || t == "maple look at this" || t == "show me" ||
            t == "look" || t == "scan this" || t == "read this" || t == "translate this" ||
            t == "what is this" || t.startsWith("look at ") || t.startsWith("show me ") ||
            t == "what's this"
    }

    private fun launchCameraVision(prompt: String) {
        try {
            val generic = prompt.lowercase().trim().trim('.', '!', '?', ',') in setOf(
                "look at this", "maple look at this", "show me", "look", "scan this",
                "read this", "translate this", "what is this", "what's this"
            )
            startActivity(
                Intent(this, CameraVisionActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                    if (!generic && prompt.isNotBlank()) putExtra(CameraVisionActivity.EXTRA_PROMPT, prompt)
                }
            )
        } catch (ignored: Exception) {
        }
    }

    // Multi-Step Mission Queue: runs local steps fast, cloud steps for the rest, with progress ticks.
    private suspend fun runMission(steps: List<String>, label: String?) {
        if (steps.isEmpty()) return
        val stealth = ConversationManager.isStealthModeOn(this)
        val results = ArrayList<String>()
        for ((index, step) in steps.withIndex()) {
            mainHandler.post {
                if (!stealth && !isStandby && !isSleeping) {
                    setHudMode(HudMode.THINKING, "STEP ${index + 1}/${steps.size}")
                    showLiveCard("Step ${index + 1}/${steps.size}: ${step.take(60)}", status = true)
                }
            }
            val result = executeMissionStep(step) ?: continue
            results.add(result)
        }
        val summary = (if (label != null) "$label done. " else "Mission done. ") +
            results.joinToString(" ")
        mainHandler.post {
            if (!stealth) {
                showLiveCard(summary, status = false)
                if (!AIAvatar.silentMode) AIAvatar.speak(summary, this@FloatingAssistantService)
            }
            if (!liveSessionActive && !isStandby && !isSleeping) {
                mainHandler.postDelayed({ listenForWakeWord() }, 1400L)
            }
        }
    }

    private suspend fun executeMissionStep(step: String): String? {
        val modeCmd = detectVoiceModeCommand(step)
        if (modeCmd != null) {
            mainHandler.post { applyVoiceModeCommand(modeCmd, fromWake = false) }
            return "Mode set: $step."
        }
        if (applyWaveVoiceCommand(step, speak = false)) {
            return "Wave updated: $step."
        }
        val local = DualBrainRouter.tryReflex(this, step)
        if (local != null) return local
        val screen = try {
            AssistantAccessibilityService.instance?.dumpScreenSnapshot(12).orEmpty()
        } catch (ignored: Exception) {
            ""
        }
        return try {
            LlmClient.loadFromPrefs(this).chatWithTools(this, step, screen) { _, _ ->
                "Tool not available in mission."
            }.take(160)
        } catch (e: Exception) {
            "Step failed: ${e.message}"
        }
    }

    // Barge-in: flush model audio, reset levels/HUD, and listen to the newest point at once.
    private fun bargeIn(client: GeminiLiveClient) {
        val now = System.currentTimeMillis()
        if (now - lastBargeAt < 1000L) return
        lastBargeAt = now
        modelSpeaking = false
        liveClient?.setAudioPriority(false)
        playbackQueue.clear()
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.play()
        } catch (ignored: Exception) {
        }
        hudOverlayView?.setAudioLevel(0f)
        AIAvatar.setAudioLevel(0f)
        AIAvatar.setState("listening")
        mainHandler.post {
            if (!isDestroying && liveSessionActive) {
                if (liveClient?.isStealthTurn() == true) setHudMode(HudMode.STEALTH)
                else setHudMode(HudMode.LISTENING, "LISTENING")
            }
        }
        client.interruptForBargeIn()
    }

    private fun computeCaptureRms(pcm: ByteArray, len: Int): Float {
        var sumSq = 0.0
        var count = 0
        var i = 0
        while (i + 1 < len) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort() / 32768.0
            sumSq += sample * sample
            count++
            i += 2
        }
        if (count == 0) return 0f
        return sqrt(sumSq / count).toFloat()
    }

    // Warm Follow-Up Window: keep the live session open for 20 s, then disconnect cleanly.
    private fun scheduleWarmTimeout() {
        warmTimeoutTask?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            warmTimeoutTask = null
            if (!liveSessionActive || isDestroying || isStandby) return@Runnable
            if (modelSpeaking) {
                scheduleWarmTimeout()
                return@Runnable
            }
            val now = System.currentTimeMillis()
            val lastActivity = maxOf(lastUserSpeechAt, lastAudioChunkAt)
            if (now - lastActivity >= 19000L) {
                stopLiveSession(unexpectedClose = false)
            } else {
                scheduleWarmTimeout()
            }
        }
        warmTimeoutTask = task
        mainHandler.postDelayed(task, 20000L)
    }

    private suspend fun runDebate(raw: String) {
        val subject = CopilotDebate.extractSubject(raw)
        val stealth = ConversationManager.isStealthModeOn(this)
        if (!stealth && !isStandby && !isSleeping) {
            setHudMode(HudMode.THINKING, "DEBATE")
        }
        val script = CopilotDebate.buildScript(this, subject)
        mainHandler.post {
            ChatUiBridge.addAssistant(script.fullText, links = emptyList())
            if (!stealth) CopilotDebate.speakScript(this@FloatingAssistantService, script)
            if (!liveSessionActive && !isStandby && !isSleeping) {
                mainHandler.postDelayed({ listenForWakeWord() }, 1200L)
            }
        }
    }

    // Emotional Resonance: late-night nudge (throttled).
    private fun maybeNudgeEmotion() {
        if (EmotionalResonance.mood != EmotionalResonance.Mood.TIRED) return
        val now = System.currentTimeMillis()
        if (now - lastEmotionNudgeAt < 60000L) return
        lastEmotionNudgeAt = now
        Toast.makeText(this, "Late night. Say silent mode if you want quiet.", Toast.LENGTH_SHORT).show()
    }

    // Ghost Bubble: reads the screen and shows a one-word action badge on the bubble.
    private fun refreshGhostPrediction() {
        val svc = AssistantAccessibilityService.instance
        if (svc == null) {
            if (GhostBubblePredictor.current != null) {
                GhostBubblePredictor.current = null
                hudOverlayView?.setGhostBadge(null)
            }
            return
        }
        val pkg = svc.currentForegroundPackage()
        if (pkg.isBlank() || pkg == packageName) return
        AutoModeChoreographer.noteForeground(this, pkg)
        val snap = try {
            svc.dumpScreenSnapshot(36)
        } catch (ignored: Exception) {
            ""
        }
        val pred = GhostBubblePredictor.predict(snap, pkg)
        val old = GhostBubblePredictor.current
        if (pred?.action != old?.action) {
            GhostBubblePredictor.current = pred
            mainHandler.post { hudOverlayView?.setGhostBadge(pred?.label) }
        }
    }

    private fun executeGhostPrediction(pred: GhostBubblePredictor.Prediction) {
        val prompt = GhostBubblePredictor.buildPrompt(pred)
        val stealth = ConversationManager.isStealthModeOn(this)
        if (liveSessionActive) {
            liveClient?.sendClientText(prompt)
            return
        }
        if (isStandby) {
            exitStandbyMode(startLiveNow = true, initialPrompt = prompt, stealth = stealth)
        } else if (isSleeping) {
            exitSleepMode(startLiveNow = true)
        } else {
            startLiveSession(prompt, stealth)
        }
    }

    // Auto-Mode Choreography: switches modes from phone signals while idle.
    private fun maybeAutoMode() {
        if (liveSessionActive || isSleeping || isDestroying) return
        val desired = AutoModeChoreographer.desiredMode(this) ?: return
        if (desired == MapleHudMode.SILENT && isStandby) return
        if (desired == currentLookMode() && !(desired == MapleHudMode.SILENT)) return
        applyAutoMode(desired)
    }

    private fun applyAutoMode(mode: MapleHudMode) {
        if (MaplePower.isStopped(this)) return
        when (mode) {
            MapleHudMode.SILENT -> if (!isStandby) enterStandbyMode()
            MapleHudMode.AUTOPILOT -> {
                if (isStandby) exitStandbyMode(startLiveNow = false)
                if (!Autopilot.isEnabled(this)) {
                    Autopilot.setEnabled(this, true)
                } else {
                    ConversationManager.setStealthMode(this, false)
                    MapleHudModeStore.setActive(this, MapleHudMode.AUTOPILOT)
                    setHudMode(HudMode.HIDDEN)
                }
            }
            MapleHudMode.STEALTH -> {
                if (isStandby) exitStandbyMode(startLiveNow = false)
                if (Autopilot.isEnabled(this)) Autopilot.disableForStealth(this)
                ConversationManager.setStealthMode(this, true)
                MapleHudModeStore.setActive(this, MapleHudMode.STEALTH)
                if (!liveSessionActive) setHudMode(HudMode.HIDDEN)
            }
            MapleHudMode.STANDARD -> {
                if (isStandby) exitStandbyMode(startLiveNow = false)
                if (Autopilot.isEnabled(this)) Autopilot.setEnabled(this, false)
                ConversationManager.setStealthMode(this, false)
                MapleHudModeStore.setActive(this, MapleHudMode.STANDARD)
                if (!liveSessionActive) setHudMode(HudMode.HIDDEN)
            }
        }
    }

    // Full stop: cancel running work, end live voice, and stop wake-word listening.
    // Maple stays silent until the user starts it again or taps Active.
    private fun stopEverything() {
        MaplePower.setStopped(this, true)
        CommandCancel.requestCancel()
        isStandby = false
        isSleeping = false
        continuousConversation = false
        returnToStandbyAfterTurn = false
        saveStandbyState(false)
        releaseSpeechRecognizer()
        if (liveSessionActive) {
            stopLiveSession(unexpectedClose = false)
        }
        micJob?.cancel()
        micJob = null
        AIAvatar.setState("idle")
        setHudMode(HudMode.HIDDEN)
        refreshNotification()
    }

    private fun enterStandbyMode() {
        if (isStandby) return
        try {
        isStandby = true
        isSleeping = false
        continuousConversation = false
        returnToStandbyAfterTurn = false
        saveStandbyState(true)
        val wasLive = liveSessionActive
        if (wasLive) {
            // stopLiveSession starts the wake listener when it ends.
            stopLiveSession(unexpectedClose = false)
        }
        MaplePower.setStopped(this, false)
        AIAvatar.setState("idle")
        setHudMode(HudMode.HIDDEN)
        refreshNotification()
        // Two listen starts in a row make the recognizer busy and drop the wake word.
        if (!wasLive) mainHandler.post { listenForWakeWord() }
        } catch (e: Exception) {
            android.util.Log.e("MapleVoice", "enterStandbyMode failed: ${e.message}", e)
            isStandby = false
            saveStandbyState(false)
            mainHandler.post { listenForWakeWord() }
        }
    }

    private fun exitStandbyMode(startLiveNow: Boolean = false, initialPrompt: String = "", stealth: Boolean = false) {
        isStandby = false
        continuousConversation = true
        saveStandbyState(false)
        refreshNotification()
        if (startLiveNow) {
            startLiveSession(initialPrompt, stealth)
        } else {
            mainHandler.postDelayed({ listenForWakeWord() }, 250L)
        }
    }

    private fun isOpenInterfaceVoiceCommand(text: String): Boolean {
        val wake = ConversationManager.getWakeWord(this)
        val spoken = text.trim()
        val cleaned = ConversationManager.stripLeadingWakeWord(spoken, wake)
            ?.ifBlank { spoken } ?: spoken
        return AppIntents.isOpenInterfaceCommand(cleaned)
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
        continuousConversation = false
        returnToStandbyAfterTurn = false
        saveStandbyState(false)
        if (liveSessionActive) {
            stopLiveSession(unexpectedClose = false)
        }
        AIAvatar.setState("idle")
        setHudMode(HudMode.HIDDEN)
        releaseSpeechRecognizer()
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

    // --- Wake Word & Speech Recognition ---

    private fun releaseSpeechRecognizer() {
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (ignored: Exception) {
        }
        speechRecognizer = null
    }

    private fun recreateSpeechRecognizer() {
        releaseSpeechRecognizer()
        speechRecognizer = try {
            SpeechRecognizer.createSpeechRecognizer(this)
        } catch (ignored: Exception) {
            null
        }
    }

    // In stealth mode a command only counts when it starts with the wake word,
    // for example "Maple open Google Maps". Normal mode keeps the old behavior.
    private fun matchesWakeWordAccurate(candidates: List<String>, wake: String): String? {
        val stealth = ConversationManager.isStealthModeOn(this)
        val normalizedWake = wake.trim().lowercase()
        val phoneticAliases = if (normalizedWake == "maple") {
            listOf("maple", "mapel", "maypel", "mabel", "maipel", "maypol", "mapol", "hey maple", "ok maple")
        } else {
            listOf(normalizedWake, "hey $normalizedWake", "ok $normalizedWake")
        }
        for (item in candidates) {
            val clean = item.trim()
            if (clean.isEmpty()) continue
            if (stealth) {
                if (ConversationManager.hasLeadingWakeWord(clean, wake)) return clean
            } else {
                val lower = clean.lowercase()
                if (ConversationManager.containsWakeWord(clean, wake) ||
                    phoneticAliases.any { lower.contains(it) }
                ) {
                    return clean
                }
            }
        }
        return null
    }

    private fun isMediaPlaying(): Boolean {
        return try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.isMusicActive
        } catch (ignored: Exception) {
            false
        }
    }

    private fun isMediaAppInForeground(): Boolean =
        AssistantAccessibilityService.lastForegroundPackage in MEDIA_FOREGROUND_PACKAGES

    // Speech recognition pauses video and music on many phones. Stop the wake-word
    // listener while media plays or a media app is open, then resume when it stops.
    // Autopilot mode: start and keep the live session so Maple hears commands
    // at any time, also while another app (Lazada, Shopee, Google Maps) is open.
    private fun maybeStartAutopilotSession() {
        if (MaplePower.isStopped(this)) return
        if (!Autopilot.isEnabled(this)) return
        if (isDestroying || isSleeping || isStandby || liveSessionActive) return
        if (ConversationManager.isStealthModeOn(this)) return
        if (!LlmClient.isOnline(this) || resolveGeminiApiKey().isBlank()) return
        startLiveSession("")
    }

    private fun syncWakeWithMedia() {
        if (MaplePower.isStopped(this)) return
        if (isDestroying || liveSessionActive || isSleeping) return
        if (isMediaPlaying() || isMediaAppInForeground()) {
            if (!wakePausedForMedia) {
                wakePausedForMedia = true
                if (speechRecognizer != null) releaseSpeechRecognizer()
            }
        } else if (wakePausedForMedia) {
            wakePausedForMedia = false
            listenForWakeWord()
        }
    }

    private fun listenForWakeWord() {
        if (MaplePower.isStopped(this)) return
        if (!isRunning || isDestroying || liveSessionActive || isSleeping) return
        // Autopilot mode listens continuously. No wake word is needed.
        if (Autopilot.isEnabled(this) && !isStandby &&
            !ConversationManager.isStealthModeOn(this)
        ) {
            startLiveSession("")
            return
        }
        if (isMediaPlaying() || isMediaAppInForeground()) {
            syncWakeWithMedia()
            mainHandler.postDelayed({ listenForWakeWord() }, 1000L)
            return
        }
        wakePausedForMedia = false
        syncMediaSessionWithPlayback()
        AIAvatar.setState(if (isStandby) "idle" else "listening")
        setHudMode(HudMode.HIDDEN)
        if (!LlmClient.isOnline(this) || resolveGeminiApiKey().isBlank()) {
            mainHandler.postDelayed({ listenForWakeWord() }, 3000L)
            return
        }
        mainHandler.post {
            if (isDestroying || liveSessionActive || isSleeping) return@post
            try {
                if (speechRecognizer == null) recreateSpeechRecognizer()
                val locale = ConversationManager.getLocale(this@FloatingAssistantService)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, locale)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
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
                                playWakeChime()
                                setHudMode(HudMode.THINKING, "THINKING")
                            }
                            try {
                                speechRecognizer?.stopListening()
                            } catch (ignored: Exception) {
                            }
                        } else if (!liveSessionActive && !isSleeping && !isStandby) {
                            // Speculative Pre-Warming from partial speech.
                            val partialText = list.firstOrNull().orEmpty()
                            if (partialText.isNotBlank() &&
                                SpeculativeWarmer.onPartial(this@FloatingAssistantService, partialText) != null
                            ) {
                                setHudMode(HudMode.THINKING, "THINKING")
                            }
                        }
                    }
                    override fun onResults(r: Bundle?) {
                        val list = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        handleWakeCandidates(list)
                    }
                    override fun onError(e: Int) {
                        if (isDestroying || liveSessionActive || isSleeping) return
                        setHudMode(HudMode.HIDDEN)
                        if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                            e == SpeechRecognizer.ERROR_CLIENT ||
                            e == SpeechRecognizer.ERROR_AUDIO
                        ) {
                            recreateSpeechRecognizer()
                        }
                        mainHandler.postDelayed({ listenForWakeWord() }, 320L)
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
        if (MaplePower.isStopped(this)) return
        if (isDestroying || liveSessionActive) return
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
        val lowerFirst = first.lowercase()
        if (continuousConversation) {
            val endPhrases = listOf("thank you", "thanks", "that's all", "thats all", "that is all", "yun lang")
            if (endPhrases.any { lowerFirst.contains(it) }) {
                continuousConversation = false
                setHudMode(HudMode.HIDDEN)
                OfflineCommandEngine.speak(this, "Done. Say Maple to start again.")
                mainHandler.postDelayed({ listenForWakeWord() }, 400L)
                return
            }
        }

        if (lowerFirst.contains("local ai mode") || lowerFirst.contains("use local ai")) {
            LocalAiBridge.setEnabled(this, true)
            isStandby = false
            isSleeping = false
            saveStandbyState(false)
            if (btScoRouted) routeBluetoothMic(false)
            MapleHudModeStore.setActive(this, MapleHudMode.STANDARD)
            AIAvatar.setHudMode(MapleHudMode.STANDARD)
            setHudMode(HudMode.HIDDEN)
            OfflineCommandEngine.speak(this, "Local AI on, standard mode.")
            mainHandler.postDelayed({ listenForWakeWord() }, 250L)
            return
        }
        if (lowerFirst.contains("cloud mode") || lowerFirst.contains("use gemini live")) {
            LocalAiBridge.setEnabled(this, false)
            OfflineCommandEngine.speak(this, "Cloud Gemini Live on.")
            mainHandler.postDelayed({ listenForWakeWord() }, 250L)
            return
        }
        // "tap the floating bubble" opens the Maple interface from any mode except sleep.
        if (!isSleeping) {
            val stealthOn = ConversationManager.isStealthModeOn(this)
            val openHit = candidates.firstOrNull { raw ->
                val spoken = raw.trim()
                if (spoken.isEmpty()) return@firstOrNull false
                if (stealthOn && !ConversationManager.hasLeadingWakeWord(spoken, wake)) {
                    return@firstOrNull false
                }
                val cleaned = ConversationManager.stripLeadingWakeWord(spoken, wake)
                    ?.ifBlank { spoken } ?: spoken
                AppIntents.isOpenInterfaceCommand(cleaned)
            }
            if (openHit != null) {
                openMapleInterface()
                mainHandler.postDelayed({ listenForWakeWord() }, 250L)
                return
            }
        }
        if (isSleeping) {
            if (isWakeFromSleepCommand(candidates, wake)) {
                continuousConversation = true
                exitSleepMode(startLiveNow = true)
            }
            return
        }
        // Strict silent/quiet mode: ONLY the wake word ("Maple") cancels it
        if (isStandby) {
            val wakeHit = matchesWakeWordAccurate(candidates, wake)
            if (wakeHit == null) {
                setHudMode(HudMode.HIDDEN)
                listenForWakeWord()
                return
            }
            // Silent mode asks the user to say only the wake word. That leaves no
            // speech for a fresh mic capture, so skip the extra capture on a bare
            // wake word and let the live turn check the voice on the command audio.
            val wakeRemainder = (ConversationManager.stripLeadingWakeWord(wakeHit, wake)
                ?: ConversationManager.stripWakeWord(wakeHit, wake)).trim()
            val bareWake = wakeRemainder.isEmpty()
            val verifyAtWake = !bareWake || LocalAiBridge.isEnabled(this)
            serviceScope.launch {
                val isOwner = if (!verifyAtWake || isVoiceLockBypassed()) true else VoiceProfileManager.verifySpeakerMatchesOwner(
                    this@FloatingAssistantService,
                    spokenTranscript = wakeHit
                )
                if (!isOwner) {
                    if (!VoiceProfileManager.isRejectionOnCooldown()) {
                        VoiceProfileManager.markRejectionAnnounced()
                        Toast.makeText(this@FloatingAssistantService, "Voice lock mismatch — try closer mic, re-enroll, or toggle Voice Lock off", Toast.LENGTH_SHORT).show()
                    }
                    setHudMode(HudMode.HIDDEN)
                    mainHandler.postDelayed({ listenForWakeWord() }, 2000L)
                    return@launch
                }
                // A hand wake from Silent mode pauses automatic mode switches.
                AutoModeChoreographer.noteManualMode(this@FloatingAssistantService)
                val standbyModeCmd = detectVoiceModeCommand(wakeHit)
                if (standbyModeCmd != null) {
                    if (standbyModeCmd == VoiceModeCommand.SILENT) {
                        listenForWakeWord()
                        return@launch
                    }
                    exitStandbyMode(startLiveNow = false)
                    applyVoiceModeCommand(standbyModeCmd, fromWake = true)
                    return@launch
                }
                if (applyWaveVoiceCommand(wakeHit)) return@launch
                val remainder = ConversationManager.stripLeadingWakeWord(wakeHit, wake)
                    ?: ConversationManager.stripWakeWord(wakeHit, wake)
                val stealth = applyStealthCommand(wakeHit, wake)
                val prompt = if (stealth || ConversationManager.isStealthOffCommand(wakeHit, wake)) {
                    ConversationManager.stripStealthKeyword(wakeHit, wake).ifBlank { remainder }
                } else remainder
                returnToStandbyAfterTurn = false
                exitStandbyMode(startLiveNow = true, initialPrompt = prompt, stealth = stealth)
            }
            return
        }
        if (candidates.any { isStandbyCommand(it) }) {
            enterStandbyMode()
            return
        }
        if (isSleepCommand(first)) {
            enterSleepMode()
            return
        }
        // Normal mode: once active, no wake word is required for follow-ups.
        // Stealth mode: every command must start with the wake word.
        if (continuousConversation) {
            // In stealth mode any candidate can hold the wake word, not only the first one.
            val spoken = if (ConversationManager.isStealthModeOn(this)) {
                matchesWakeWordAccurate(candidates, wake) ?: run {
                    listenForWakeWord()
                    return
                }
            } else {
                first
            }
            playWakeChime()
            serviceScope.launch {
                val isOwner = if (isVoiceLockBypassed()) true else VoiceProfileManager.verifySpeakerMatchesOwner(
                    this@FloatingAssistantService,
                    spokenTranscript = spoken
                )
                if (!isOwner) {
                    if (!VoiceProfileManager.isRejectionOnCooldown()) {
                        VoiceProfileManager.markRejectionAnnounced()
                        Toast.makeText(this@FloatingAssistantService, "Voice lock mismatch — try closer mic, re-enroll, or toggle Voice Lock off", Toast.LENGTH_SHORT).show()
                    }
                    setHudMode(HudMode.HIDDEN)
                    mainHandler.postDelayed({ listenForWakeWord() }, 2000L)
                    return@launch
                }
                val contModeCmd = detectVoiceModeCommand(spoken)
                if (contModeCmd != null) {
                    applyVoiceModeCommand(contModeCmd, fromWake = true)
                    return@launch
                }
                if (applyWaveVoiceCommand(spoken)) return@launch
                val cleaned = ConversationManager.stripLeadingWakeWord(spoken, wake)
                    ?: ConversationManager.stripWakeWord(spoken, wake).ifBlank { spoken }
                val stealth = applyStealthCommand(spoken, wake)
                val prompt = if (stealth || ConversationManager.isStealthOffCommand(spoken, wake)) {
                    ConversationManager.stripStealthKeyword(spoken, wake).ifBlank { cleaned }
                } else cleaned
                if (tryFastPathOrDebate(prompt, stealth)) return@launch
                startLiveSession(prompt, stealth)
            }
            return
        }
        val matched = matchesWakeWordAccurate(candidates, wake)
        if (matched == null) {
            listenForWakeWord()
            return
        }
        playWakeChime()
        serviceScope.launch {
            val isOwner = if (isVoiceLockBypassed()) true else VoiceProfileManager.verifySpeakerMatchesOwner(
                this@FloatingAssistantService,
                spokenTranscript = matched
            )
            if (!isOwner) {
                if (!VoiceProfileManager.isRejectionOnCooldown()) {
                    VoiceProfileManager.markRejectionAnnounced()
                    Toast.makeText(this@FloatingAssistantService, "Voice lock mismatch — try closer mic, re-enroll, or toggle Voice Lock off", Toast.LENGTH_SHORT).show()
                }
                setHudMode(HudMode.HIDDEN)
                mainHandler.postDelayed({ listenForWakeWord() }, 2000L)
                return@launch
            }
            continuousConversation = true
            val wakeModeCmd = detectVoiceModeCommand(matched)
            if (wakeModeCmd != null) {
                applyVoiceModeCommand(wakeModeCmd, fromWake = true)
                return@launch
            }
            if (applyWaveVoiceCommand(matched)) return@launch
            val remainder = ConversationManager.stripLeadingWakeWord(matched, wake)
                ?: ConversationManager.stripWakeWord(matched, wake)
            val stealth = applyStealthCommand(matched, wake)
            val prompt = if (stealth || ConversationManager.isStealthOffCommand(matched, wake)) {
                ConversationManager.stripStealthKeyword(matched, wake).ifBlank { remainder }
            } else remainder
            if (tryFastPathOrDebate(prompt, stealth)) return@launch
            startLiveSession(prompt, stealth)
        }
    }

    // Turns sticky stealth mode on or off from the spoken command.
    // Returns true when stealth is active for this turn.
    private fun applyStealthCommand(spoken: String, wake: String): Boolean {
        if (ConversationManager.isStealthOffCommand(spoken, wake)) {
            ConversationManager.setStealthMode(this, false)
            return false
        }
        if (ConversationManager.isStealthCommand(spoken, wake)) {
            ConversationManager.setStealthMode(this, true)
            return true
        }
        return ConversationManager.isStealthModeOn(this)
    }

    // --- Live Session & Audio ---

    // Photo & Safety Inspection Analyzer: routes the image through Web AI (zero API key).
    private fun runPhotoAnalysis(jpegBytes: ByteArray, question: String, fieldSnap: Boolean = false) {
        if (MaplePower.isStopped(this) || isDestroying) return
        val safety = PhotoAnalyzer.isSafetyQuestion(question)
        // Route photo safety/EHS inspections through the strict-JSON EHS analyzer.
        if (question.isBlank() || safety || EhsKnowledge.looksLikeEhsInspection(question)) {
            runEhsPhotoAnalysis(jpegBytes, question, fieldSnap)
            return
        }
        releaseSpeechRecognizer()
        isSleeping = false
        setHudMode(HudMode.THINKING, if (safety) "SAFETY CHECK" else "PHOTO AI")
        serviceScope.launch(Dispatchers.IO) {
            val res = PhotoAnalyzer.analyzeBytes(
                context = this@FloatingAssistantService,
                jpegBytes = jpegBytes,
                question = question,
                onlineAvailable = LlmClient.isOnline(this@FloatingAssistantService),
                onStatusUpdate = { status ->
                    mainHandler.post {
                        if (!isDestroying) {
                            setHudMode(HudMode.THINKING, status.uppercase(Locale.US).take(32))
                            if (!MaplePersonaStore.getActiveModeBehavior().hideMessagePreviews) {
                                showLiveCard(status, status = true)
                            }
                        }
                    }
                }
            )
            // Every successful safety scan goes into the live safety log automatically.
            if (res.ok && res.isSafetyInspection && res.reply.isNotBlank()) {
                try {
                    val saved = SafetyReportManager.recordScan(
                        context = this@FloatingAssistantService,
                        reply = res.reply,
                        photoBytes = jpegBytes
                    )
                    val parsed = SafetyEnvAnalyzer.parseFindings(res.reply)
                    if (parsed.isNotEmpty()) {
                        val batchId = SafetyFindingsStore.publish(
                            findings = parsed,
                            savedReportIds = listOf(saved?.id)
                        )
                        if (parsed.size > 1) {
                            mainHandler.post { SafetyFindingsStore.openPopup(batchId) }
                        }
                    }
                    // Attach the next field snap to the open checklist item.
                    InspectionChecklist.attachPhoto(this@FloatingAssistantService, jpegBytes)
                } catch (ignored: Exception) {
                }
            }
            val replyText = if (fieldSnap && res.ok && res.reply.isNotBlank()) {
                SafetyReportManager.buildConciseFieldReply(res.reply)
            } else {
                res.reply
            }
            mainHandler.post {
                if (isDestroying) return@post
                val behavior = MaplePersonaStore.getActiveModeBehavior()
                if (behavior.muteVoice) {
                    setHudMode(HudMode.LISTENING, if (safety) "SAFETY CHECK" else "PHOTO AI")
                } else {
                    setHudMode(HudMode.RESPONDING, if (safety) "SAFETY FINDING" else "PHOTO RESULT")
                }
                if (res.ok && res.isSafetyInspection && res.reply.isNotBlank()) {
                    val alertLines = res.reply.lines()
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .take(4)
                    if (alertLines.isNotEmpty()) {
                        GuideOverlay.showSafetyAlert(
                            this@FloatingAssistantService,
                            "Safety Alert",
                            alertLines
                        )
                    }
                }
                if (replyText.isNotBlank()) {
                    if (!fieldSnap && !behavior.hideMessagePreviews) showLiveCard(replyText, status = false)
                    OfflineCommandEngine.speak(this@FloatingAssistantService, replyText)
                }
                mainHandler.postDelayed({
                    if (isDestroying) return@postDelayed
                    setHudMode(HudMode.HIDDEN)
                    listenForWakeWord()
                }, estimateSpeakDelayMs(res.reply))
            }
        }
    }

    // EHS photo inspection: EhsKnowledge AI analyzer with offline fallback, numbered cards, and pop-up.
    private fun runEhsPhotoAnalysis(jpegBytes: ByteArray, question: String, fieldSnap: Boolean) {
        if (MaplePower.isStopped(this) || isDestroying) return
        releaseSpeechRecognizer()
        isSleeping = false
        setHudMode(HudMode.THINKING, "EHS INSPECTION")
        serviceScope.launch(Dispatchers.IO) {
            val res = SafetyEnvAnalyzer.inspectPhotoDetailed(
                context = this@FloatingAssistantService,
                text = question,
                jpegBytes = jpegBytes,
                source = "photo",
                savePrimary = true
            )
            if (res.findingCount > 0) {
                try {
                    InspectionChecklist.attachPhoto(this@FloatingAssistantService, jpegBytes)
                } catch (ignored: Exception) {
                }
            }
            val replyText = if (fieldSnap && res.findingCount > 0) {
                res.reply.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.take(3).joinToString(" ").take(260)
            } else res.reply
            mainHandler.post {
                if (isDestroying) return@post
                val behavior = MaplePersonaStore.getActiveModeBehavior()
                if (behavior.muteVoice) {
                    setHudMode(HudMode.LISTENING, "EHS RESULT")
                } else {
                    setHudMode(HudMode.RESPONDING, "EHS FINDING")
                }
                if (res.findingCount > 0) {
                    val alertLines = res.reply.lines().map { it.trim() }.filter { it.isNotBlank() }.take(4)
                    if (alertLines.isNotEmpty()) {
                        GuideOverlay.showSafetyAlert(
                            this@FloatingAssistantService,
                            "Safety & Env Alert",
                            alertLines
                        )
                    }
                }
                if (replyText.isNotBlank()) {
                    if (!fieldSnap && !behavior.hideMessagePreviews) showLiveCard(replyText, status = false)
                    OfflineCommandEngine.speak(this@FloatingAssistantService, replyText)
                }
                if (res.findingCount > 1 && res.batchId.isNotBlank()) {
                    SafetyFindingsStore.openPopup(res.batchId)
                }
                mainHandler.postDelayed({
                    if (isDestroying) return@postDelayed
                    setHudMode(HudMode.HIDDEN)
                    listenForWakeWord()
                }, estimateSpeakDelayMs(replyText))
            }
        }
    }

    // Voice question about a pending photo: analyze it directly instead of using cloud tokens.
    private fun tryPendingPhotoTurn(prompt: String): Boolean {
        val clean = VoiceGlossary.apply(this, prompt).trim()
        if (!PhotoAnalyzer.isPhotoQuestion(clean) || !PhotoAnalyzer.hasPendingPhoto(this)) return false
        val safety = PhotoAnalyzer.isSafetyQuestion(clean)
        setHudMode(HudMode.THINKING, if (safety) "SAFETY CHECK" else "PHOTO AI")
        serviceScope.launch(Dispatchers.IO) {
            val bytes = PhotoAnalyzer.loadPendingPhotoBytes(this@FloatingAssistantService)
            mainHandler.post {
                if (isDestroying) return@post
                if (bytes != null && bytes.isNotEmpty()) {
                    runPhotoAnalysis(bytes, clean)
                } else {
                    setHudMode(HudMode.HIDDEN)
                    OfflineCommandEngine.speak(
                        this@FloatingAssistantService,
                        "I could not read the pending photo. Take or pick the photo again."
                    )
                    listenForWakeWord()
                }
            }
        }
        return true
    }

    private fun isVoiceLockBypassed(): Boolean =
        getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
            .getBoolean(KEY_VOICE_LOCK_BYPASSED, false)

    private fun setVoiceLockBypassed(bypassed: Boolean) {
        getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_VOICE_LOCK_BYPASSED, bypassed)
            .apply()
    }

    private fun estimateSpeakDelayMs(reply: String): Long =
        (reply.length * 58L).coerceIn(1800L, 12000L)

    // Local AI turn: zero-setup hybrid brain (local reflex + Web AI bridge + offline cache).
    private fun runLocalAiTurn(prompt: String) {
        if (MaplePower.isStopped(this) || isDestroying || liveSessionActive) return
        val clean = VoiceGlossary.apply(this, prompt).trim()
        if (clean.isEmpty()) {
            mainHandler.postDelayed({ listenForWakeWord() }, 250L)
            return
        }
        if (tryPendingPhotoTurn(clean)) return
        releaseSpeechRecognizer()
        // Local AI must answer like Standard mode: leave standby/sleep so the HUD and voice are not muted.
        if (!liveSessionActive && btScoRouted) {
            routeBluetoothMic(false)
        }
        isStandby = false
        isSleeping = false
        saveStandbyState(false)
        setHudMode(HudMode.THINKING, "LOCAL AI")
        serviceScope.launch(Dispatchers.IO) {
            val result = LocalAiBridge.ask(
                context = this@FloatingAssistantService,
                userPrompt = clean,
                onlineAvailable = LlmClient.isOnline(this@FloatingAssistantService),
                jpegBytes = null,
                screenContext = "",
                onStatusUpdate = { status ->
                    mainHandler.post {
                        if (!isDestroying) {
                            setHudMode(HudMode.THINKING, status.uppercase(Locale.US).take(32))
                            if (!MaplePersonaStore.getActiveModeBehavior().hideMessagePreviews) {
                                showLiveCard(status, status = true)
                            }
                        }
                    }
                }
            )
            mainHandler.post {
                if (isDestroying) return@post
                val behavior = MaplePersonaStore.getActiveModeBehavior()
                if (behavior.muteVoice) {
                    setHudMode(HudMode.LISTENING, "LOCAL AI")
                } else {
                    val label = if (result.source == "web_ai_bridge" || result.source == "web" || result.source == "shop") "LOCAL + WEB" else "LOCAL AI"
                    setHudMode(HudMode.RESPONDING, label)
                }
                if (result.reply.isNotBlank()) {
                    // Nearby places use the floating pop-up card instead of the live card.
                    val nearbyPopup = result.source == "food" && !WebAiBridge.isPopupHidden() &&
                        !ConversationManager.isStealthModeOn(this@FloatingAssistantService)
                    if (!behavior.hideMessagePreviews && !nearbyPopup) showLiveCard(result.reply, status = false)
                    OfflineCommandEngine.speak(this@FloatingAssistantService, result.reply)
                }
                mainHandler.postDelayed({
                    if (isDestroying) return@postDelayed
                    setHudMode(HudMode.HIDDEN)
                    if (!liveSessionActive && !isStandby && !isSleeping) listenForWakeWord()
                }, estimateSpeakDelayMs(result.reply))
            }
        }
    }

    // --- Field-ready hooks: safety report, scam scan, screen-eye, autopilot field snap ---

    // Exports the daily safety PDF + CSV. Honors SILENT mute and STEALTH preview hiding.
    private fun handleSafetyReportCommand(dateKey: String = SafetyReportManager.todayKey()) {
        if (MaplePower.isStopped(this) || isDestroying) return
        setHudMode(HudMode.THINKING, "SAFETY REPORT")
        serviceScope.launch(Dispatchers.IO) {
            val pdf = SafetyReportManager.exportDailyPdf(this@FloatingAssistantService, dateKey)
            SafetyReportManager.exportCsv(this@FloatingAssistantService, dateKey)
            val summary = SafetyReportManager.buildSummary(this@FloatingAssistantService, dateKey)
            mainHandler.post {
                if (isDestroying) return@post
                val behavior = MaplePersonaStore.getActiveModeBehavior()
                if (behavior.muteVoice) {
                    setHudMode(HudMode.LISTENING, "REPORT READY")
                    Toast.makeText(this@FloatingAssistantService, "Report ready", Toast.LENGTH_SHORT).show()
                } else if (behavior.hideMessagePreviews) {
                    setHudMode(HudMode.RESPONDING, "REPORT READY")
                    Toast.makeText(this@FloatingAssistantService, "Report ready", Toast.LENGTH_SHORT).show()
                } else {
                    setHudMode(HudMode.RESPONDING, "SAFETY REPORT")
                    val card = if (pdf != null) "$summary PDF: ${pdf.name}" else "I could not save the safety report."
                    showLiveCard(card, status = false)
                    OfflineCommandEngine.speak(this@FloatingAssistantService, summary)
                    if (pdf != null) {
                        try {
                            startActivity(SafetyReportManager.shareIntent(this@FloatingAssistantService, pdf))
                        } catch (ignored: Exception) {
                        }
                    }
                }
                mainHandler.postDelayed({
                    if (isDestroying) return@postDelayed
                    setHudMode(HudMode.HIDDEN)
                    if (!liveSessionActive && !isStandby && !isSleeping) listenForWakeWord()
                }, 2200L)
            }
        }
    }

    // Scans text (or the live screen when empty) with the offline PH Scam Shield.
    // It never opens any link. Honors SILENT mute and STEALTH preview hiding.
    private fun handleScamScanCommand(rawText: String) {
        if (MaplePower.isStopped(this) || isDestroying) return
        val behavior = MaplePersonaStore.getActiveModeBehavior()
        setHudMode(HudMode.THINKING, "SCAM CHECK")
        serviceScope.launch(Dispatchers.IO) {
            var text = rawText.trim()
            if (text.isBlank()) text = ScreenEyeHelper.currentScreenContext(ScreenEyeHelper.Action.SCAM_CHECK).trim()
            if (text.isBlank()) {
                text = try {
                    AssistantAccessibilityService.instance?.readChatThread(20).orEmpty().trim()
                } catch (ignored: Exception) {
                    ""
                }
            }
            if (text.equals("Chat screen unavailable.", ignoreCase = true)) text = ""
            val assessment = if (text.isBlank()) null else ScamShield.scanText(text)
            val reply = if (assessment == null) {
                "I cannot see a message to check. Turn on the accessibility service, or send the text with the scan."
            } else {
                ScamShield.format(assessment)
            }
            mainHandler.post {
                if (isDestroying) return@post
                val alert = assessment != null && assessment.level != ScamShield.LEVEL_SAFE
                if (behavior.muteVoice) {
                    setHudMode(HudMode.LISTENING, if (alert) "SCAM ALERT" else "SCAM CHECK")
                    Toast.makeText(this@FloatingAssistantService, "Scan ready", Toast.LENGTH_SHORT).show()
                } else {
                    setHudMode(HudMode.RESPONDING, if (alert) "SCAM ALERT" else "SCAM CHECK")
                    if (!behavior.hideMessagePreviews) showLiveCard(reply, status = false)
                    OfflineCommandEngine.speak(this@FloatingAssistantService, reply)
                }
                mainHandler.postDelayed({
                    if (isDestroying) return@postDelayed
                    setHudMode(HudMode.HIDDEN)
                    if (!liveSessionActive && !isStandby && !isSleeping) listenForWakeWord()
                }, 2000L)
            }
        }
    }

    // Screen-Eye context reader for thread summary, reply draft, scam check, and totals.
    // Uses screen text when available, or an accessibility screenshot bitmap when not.
    private fun handleScreenEyeCommand(command: String) {
        if (MaplePower.isStopped(this) || isDestroying) return
        val behavior = MaplePersonaStore.getActiveModeBehavior()
        releaseSpeechRecognizer()
        isSleeping = false
        setHudMode(HudMode.THINKING, "READING SCREEN")
        serviceScope.launch(Dispatchers.IO) {
            val action = ScreenEyeHelper.detectAction(command)
            val screenText = if (action != null) ScreenEyeHelper.currentScreenContext(action) else ""
            var shot: Bitmap? = null
            if (screenText.isBlank() && action != null) {
                shot = captureScreenBitmap()
            }
            val result = try {
                ScreenEyeHelper.handle(
                    context = this@FloatingAssistantService,
                    command = command,
                    screenContext = screenText,
                    screenshot = shot,
                    onlineAvailable = LlmClient.isOnline(this@FloatingAssistantService),
                    onStatusUpdate = { status ->
                        mainHandler.post {
                            if (!isDestroying) {
                                setHudMode(HudMode.THINKING, status.uppercase(Locale.US).take(32))
                                if (!MaplePersonaStore.getActiveModeBehavior().hideMessagePreviews) {
                                    showLiveCard(status, status = true)
                                }
                            }
                        }
                    }
                )
            } finally {
                try { shot?.recycle() } catch (ignored: Exception) {}
            }
            mainHandler.post {
                if (isDestroying) return@post
                if (result.reply.isNotBlank()) {
                    val label = if (result.action == ScreenEyeHelper.Action.SCAM_CHECK) "SCAM CHECK" else "SCREEN EYE"
                    if (behavior.muteVoice) {
                        setHudMode(HudMode.LISTENING, label)
                    } else {
                        setHudMode(HudMode.RESPONDING, label)
                    }
                    if (!behavior.hideMessagePreviews && !behavior.muteVoice) {
                        showLiveCard(result.reply, status = false)
                    }
                    // Mode-aware delivery: spoken summary, discreet toast, or preview-safe status.
                    ScreenEyeHelper.deliver(this@FloatingAssistantService, result)
                }
                mainHandler.postDelayed({
                    if (isDestroying) return@postDelayed
                    setHudMode(HudMode.HIDDEN)
                    if (!liveSessionActive && !isStandby && !isSleeping) listenForWakeWord()
                }, 1800L)
            }
        }
    }

    // Grabs one accessibility screenshot as a small Bitmap for PhotoAnalyzer.analyzeBitmap.
    private suspend fun captureScreenBitmap(): Bitmap? {
        val svc = AssistantAccessibilityService.instance ?: return null
        val encoded = withTimeoutOrNull(3000L) {
            suspendCancellableCoroutine<String?> { cont ->
                try {
                    svc.captureScreenJpegBase64 { b64 ->
                        try {
                            if (cont.isActive) cont.resume(b64)
                        } catch (ignored: Exception) {
                        }
                    }
                } catch (ignored: Exception) {
                    try {
                        if (cont.isActive) cont.resume(null)
                    } catch (ignored2: Exception) {
                    }
                }
            }
        }
        if (encoded.isNullOrBlank()) return null
        return try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (ignored: Exception) {
            null
        }
    }

    // AUTOPILOT field snap trigger (hardware button, volume double-tap, Bluetooth earbud).
    // Throttled for thermal and RAM safety on Dimensity 6080 devices.
    private fun handleFieldSnapAnalyze(intent: Intent) {
        if (MaplePower.isStopped(this) || isDestroying) return
        if (isSleeping || isStandby) return
        if (MapleHudModeStore.active(this) != MapleHudMode.AUTOPILOT) return
        val now = System.currentTimeMillis()
        if (lastFieldSnapAt > 0L && now - lastFieldSnapAt < fieldSnapMinIntervalMs) return
        lastFieldSnapAt = now
        val uriText = intent.getStringExtra(EXTRA_PHOTO_URI).orEmpty().trim()
        val pathText = intent.getStringExtra(EXTRA_PHOTO_PATH).orEmpty().trim()
        val rawQuestion = intent.getStringExtra(EXTRA_PHOTO_QUESTION).orEmpty().trim()
        val question = VoiceGlossary.apply(this, rawQuestion.ifBlank { "What is the safety finding in this photo?" })
        releaseSpeechRecognizer()
        setHudMode(HudMode.THINKING, "FIELD SNAP")
        serviceScope.launch(Dispatchers.IO) {
            val bytes: ByteArray? = when {
                uriText.isNotBlank() -> PhotoAnalyzer.prepareJpegFromUri(
                    this@FloatingAssistantService,
                    Uri.parse(uriText)
                )
                pathText.isNotBlank() -> PhotoAnalyzer.prepareJpegFromUri(
                    this@FloatingAssistantService,
                    Uri.fromFile(File(pathText))
                )
                else -> PhotoAnalyzer.loadPendingPhotoBytes(this@FloatingAssistantService)
            }
            if (bytes == null || bytes.isEmpty()) {
                lastFieldSnapAt = 0L
                mainHandler.post {
                    if (isDestroying) return@post
                    setHudMode(HudMode.HIDDEN)
                    OfflineCommandEngine.speak(
                        this@FloatingAssistantService,
                        "No photo yet. Take a photo first, then press again."
                    )
                    listenForWakeWord()
                }
                return@launch
            }
            mainHandler.post {
                if (isDestroying) return@post
                // Field snap uses the concise Severity + Finding + Corrective Action reply.
                runPhotoAnalysis(bytes, question, fieldSnap = true)
            }
        }
    }

    private fun startLiveSession(initialPrompt: String, stealth: Boolean = false) {
        if (MaplePower.isStopped(this)) return
        if (isDestroying || liveSessionActive) return
        val initialClean = VoiceGlossary.apply(this, initialPrompt).trim()
        if (initialClean.isNotBlank() && !isInternalTaskPrompt(initialClean)) {
            val route = FastDecisionRouter.classifyRoute(
                context = this,
                rawPrompt = initialClean,
                hasPendingPhoto = PhotoAnalyzer.hasPendingPhoto(this),
                isOnline = LlmClient.isOnline(this)
            )
            when (route) {
                FastDecisionRouter.Route.EMERGENCY_STOP -> {
                    ActionSafetyGate.triggerEmergencyStop()
                    return
                }
                FastDecisionRouter.Route.CONFIRM_YES -> {
                    if (ActionSafetyGate.confirmPending()) return
                }
                FastDecisionRouter.Route.CONFIRM_NO -> {
                    if (ActionSafetyGate.cancelPending()) {
                        OfflineCommandEngine.speak(this, "Cancelled.")
                        return
                    }
                }
                else -> {
                    val decision = ActionSafetyGate.assessAction(this, initialClean)
                    if (decision.requiresPrompt) {
                        ActionSafetyGate.requestConfirmation(
                            decision = decision,
                            onConfirmed = { dispatchApprovedSession(initialClean, stealth) },
                            onDenied = {
                                mainHandler.postDelayed({
                                    if (!liveSessionActive) listenForWakeWord()
                                }, 250L)
                            }
                        )
                        GuideOverlay.showSafetyAlert(
                            this,
                            if (decision.level == ActionSafetyGate.RiskLevel.HARD_CONFIRM) {
                                "High-Risk Action"
                            } else {
                                "Confirm Action"
                            },
                            listOf(
                                decision.summary,
                                decision.reason,
                                "Say yes to continue. Say no to cancel."
                            )
                        )
                        OfflineCommandEngine.speak(this, ActionSafetyGate.getPendingPromptText())
                        mainHandler.postDelayed({ listenForWakeWord() }, 300L)
                        return
                    }
                }
            }
        }
        dispatchApprovedSession(initialClean, stealth)
    }

    // Longer silence window while dictating notes or messages, so a pause
    // does not cut the user off mid-sentence.
    private fun chooseLiveSilenceMs(prompt: String): Int {
        val p = prompt.lowercase()
        val dictating = listOf(
            "dictate", "take a note", "take note", "write a note", "make a note",
            "draft a message", "write a message", "compose a message", "type this", "type out"
        ).any { p.contains(it) }
        val userMs = GeminiLiveClient.userVadSilenceMs(this)
        return if (dictating) {
            maxOf(userMs, GeminiLiveClient.DICTATION_VAD_SILENCE_DURATION_MS)
        } else {
            userMs
        }
    }

    // Internal prompts from the service (incoming message flows and mode switches)
    // are not user actions, so the safety gate does not block them.
    private fun isInternalTaskPrompt(prompt: String): Boolean {
        val p = prompt.trim()
        val prefixes = listOf(
            "New ", "Incoming ", "PROACTIVE SECOND BRAIN FLOW", "Maple mode is now",
            "Maple is now", "Auto-reply is ON", "Reply with one short sentence",
            "The user ", "Stealth command.", "Autopilot"
        )
        return prefixes.any { p.startsWith(it, ignoreCase = true) }
    }

    private fun dispatchApprovedSession(initialPrompt: String, stealth: Boolean = false) {
        if (MaplePower.isStopped(this)) return
        if (isDestroying || liveSessionActive) return
        // Apply the custom glossary before any command match.
        val initialClean = VoiceGlossary.apply(this, initialPrompt).trim()
        // A voice question about an attached photo goes straight to the photo analyzer.
        if (tryPendingPhotoTurn(initialClean)) return
        // Optional Local AI mode: use the zero-setup hybrid brain.
        if (LocalAiBridge.isEnabled(this)) {
            runLocalAiTurn(initialPrompt)
            return
        }
        val stealthNow = stealth || ConversationManager.isStealthModeOn(this)
        isSleeping = false
        isStandby = false
        continuousConversation = true
        val apiKey = resolveGeminiApiKey()
        if (!LlmClient.isOnline(this) || apiKey.isBlank()) {
            setHudMode(HudMode.HIDDEN)
            mainHandler.postDelayed({ listenForWakeWord() }, 2500L)
            return
        }
        wakeScreenIfOff()
        CommandCancel.reset()
        liveSessionActive = true
        liveConnected = false
        modelSpeaking = false
        lastUserSpeechAt = System.currentTimeMillis()
        synchronized(turnPcmLock) { turnPcm.reset() }
        refreshNotification()
        syncMediaSessionWithPlayback()
        releaseSpeechRecognizer()
        AIAvatar.setState("thinking")
        if (stealthNow) {
            setHudMode(HudMode.STEALTH)
        } else {
            setHudMode(HudMode.THINKING, "CONNECTING")
        }
        requestDuckFocus()
        routeBluetoothMic(true)
        initAudioTrack()
        applyModeAudioVolume()
        startPlaybackLoop()
        val client = GeminiLiveClient(
            context = this,
            apiKey = apiKey,
            modelId = GeminiLiveClient.DEFAULT_LIVE_MODEL,
            silenceDurationMs = chooseLiveSilenceMs(initialPrompt),
            onAudioPcm24k = { pcm ->
                if (CommandCancel.isCancelled()) {
                    // User stopped the command: stay silent.
                } else if (AIAvatar.hudMode == MapleHudMode.SILENT) {
                    // Silent (No-Mouth) mode: drop all model audio.
                } else if (liveClient?.isStealthTurn() == true) {
                    // Stealth mode: never play model voice.
                } else {
                    modelSpeaking = true
                    liveClient?.setAudioPriority(true)
                    val now = System.currentTimeMillis()
                    lastAudioChunkAt = now
                    // Debug: time from end of user speech to first audio chunk played.
                    val ended = lastSpeechEndedAt
                    if (ended > 0L) {
                        lastSpeechEndedAt = 0L
                        android.util.Log.d("MapleLatency", "speech-to-first-audio-ms=${now - ended}")
                    }
                    // Hand audio to the playback thread so the socket read loop never stalls.
                    if (!playbackQueue.offer(pcm)) {
                        playbackQueue.clear()
                        playbackQueue.offer(pcm)
                    }
                }
            },
            onTurnComplete = {
                serviceScope.launch {
                    delay(250L)
                    if (System.currentTimeMillis() - lastAudioChunkAt >= 200L) {
                        modelSpeaking = false
                        hudOverlayView?.setAudioLevel(0f)
                        AIAvatar.setAudioLevel(0f)
                        liveClient?.setAudioPriority(false)
                        if (returnToStandbyAfterTurn) {
                            returnToStandbyAfterTurn = false
                            enterStandbyMode()
                        } else if (liveSessionActive) {
                            AIAvatar.setState("listening")
                            if (liveClient?.isStealthTurn() == true) {
                                setHudMode(HudMode.STEALTH)
                            } else {
                                setHudMode(HudMode.LISTENING, "READY FOR NEXT COMMAND")
                            }
                            // Warm Follow-Up Window: stay connected for 20 s, then close cleanly.
                            scheduleWarmTimeout()
                        } else {
                            AIAvatar.setState("idle")
                            setHudMode(HudMode.HIDDEN)
                        }
                    }
                }
            },
            onTranscript = { text ->
                if (isOpenInterfaceVoiceCommand(text)) {
                    mainHandler.post { openMapleInterface() }
                } else if (isStandbyCommand(text)) {
                    mainHandler.post { enterStandbyMode() }
                } else if (isSleepCommand(text)) {
                    mainHandler.post { enterSleepMode() }
                } else if (ConversationManager.isStopPhrase(text)) {
                    mainHandler.post { stopEverything() }
                } else if (liveSessionActive) {
                    if (liveClient?.isStealthTurn() == true) {
                        setHudMode(HudMode.STEALTH)
                    } else {
                        setHudMode(
                            if (modelSpeaking) HudMode.RESPONDING else HudMode.LISTENING,
                            text
                        )
                    }
                }
            },
            onStatus = { status ->
                mainHandler.post {
                    if (isDestroying) return@post
                    if (status == "connected") {
                        liveConnected = true
                        consecutiveCloseCount = 0
                        AIAvatar.setState("listening")
                        if (liveClient?.isStealthTurn() == true) {
                            setHudMode(HudMode.STEALTH)
                        } else {
                            setHudMode(HudMode.LISTENING, "SPEAK COMMAND")
                        }
                        liveClient?.let { active ->
                            if (micJob == null) startMicStreamLoop(active)
                        }
                    } else {
                        val wasUnexpected = !liveConnected && liveSessionActive && !isSleeping && !isStandby
                        if (wasUnexpected) {
                            consecutiveCloseCount = (consecutiveCloseCount + 1).coerceAtMost(4)
                        }
                        val now = System.currentTimeMillis()
                        if (!isStandby && (now - lastLiveErrorToastAt) >= 8000L) {
                            lastLiveErrorToastAt = now
                            Toast.makeText(
                                this@FloatingAssistantService,
                                "Live: $status",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        stopLiveSession(unexpectedClose = wasUnexpected)
                    }
                }
            },
            takeTurnPcm = {
                synchronized(turnPcmLock) {
                    val bytes = turnPcm.toByteArray()
                    turnPcm.reset()
                    bytes
                }
            },
            onUserCancel = {
                mainHandler.post { stopEverything() }
            },
            onInterrupted = {
                mainHandler.post { interruptPlayback() }
            },
            onUserTranscript = { text ->
                mainHandler.post {
                    EmotionalResonance.analyzeText(text)
                    if (CopilotDebate.isDebateCommand(text)) {
                        stopLiveSession()
                        serviceScope.launch { runDebate(text) }
                        return@post
                    }
                    val undoPhrase = text.lowercase().trim().trim('.', '!', '?', ',')
                    if (undoPhrase == "undo" || undoPhrase == "undo that" || undoPhrase == "undo last" ||
                        undoPhrase == "revert" || undoPhrase == "wait revert" || undoPhrase == "wait, revert"
                    ) {
                        val msg = UndoStack.undoLast(this@FloatingAssistantService) ?: "Nothing to undo."
                        if (!ConversationManager.isStealthModeOn(this@FloatingAssistantService)) {
                            showLiveCard(msg)
                            if (!AIAvatar.silentMode) AIAvatar.speak(msg, this@FloatingAssistantService)
                        }
                        return@post
                    }
                    // Pending chat draft: send it only on the same screen, after the
                    // speaker check, when the user confirms. Drop it on cancel.
                    val pendingDraft = ToolExecutor.pendingChatDraft
                    if (pendingDraft != null) {
                        when (FastDecisionRouter.parseConfirmation(text)) {
                            FastDecisionRouter.YesNo.YES -> {
                                val draft = ToolExecutor.pendingChatDraft
                                    ?: return@post
                                val svc = AssistantAccessibilityService.instance
                                val quiet = ConversationManager.isStealthModeOn(this@FloatingAssistantService)
                                if (svc == null || !ToolExecutor.pendingDraftMatchesForeground(svc)) {
                                    ToolExecutor.clearPendingChatDraft()
                                    if (!quiet) showLiveCard("The draft was for another screen. I did not send it.")
                                    maybeNudgeEmotion()
                                    return@post
                                }
                                val pcm = synchronized(turnPcmLock) {
                                    val bytes = turnPcm.toByteArray()
                                    turnPcm.reset()
                                    bytes
                                }
                                serviceScope.launch {
                                    val voiceOk = if (VoiceProfileManager.isVoiceLockEnabled(this@FloatingAssistantService) && pcm.isNotEmpty()) {
                                        VoiceProfileManager.verifyPcmSync(this@FloatingAssistantService, pcm, text).verified
                                    } else true
                                    if (!voiceOk) {
                                        if (!quiet) mainHandler.post { showLiveCard("Voice check failed. The draft was not sent.") }
                                        return@launch
                                    }
                                    ToolExecutor.clearPendingChatDraft()
                                    val sent = withContext(Dispatchers.Main) { svc.tapSendButtonSmart(draft) }
                                    if (sent) {
                                        ActionSafetyGate.markMessageSent()
                                        if (!quiet) mainHandler.post { showLiveCard("Sent reply.") }
                                    } else if (!quiet) {
                                        mainHandler.post { showLiveCard("The message did not go out. Tap Send manually.") }
                                    }
                                }
                                maybeNudgeEmotion()
                                return@post
                            }
                            FastDecisionRouter.YesNo.NO -> {
                                ToolExecutor.clearPendingChatDraft()
                                maybeNudgeEmotion()
                                return@post
                            }
                            else -> { }
                        }
                    }
                    if (detectVoiceModeCommand(text) != null) {
                        handleLiveModeCommand(text)
                    } else {
                        applyWaveVoiceCommand(text, speak = false)
                    }
                    maybeNudgeEmotion()
                }
            }
        )
        liveClient = client
        ChatUiBridge.liveAssistantListener = { text, _ ->
            if (liveClient?.isStealthTurn() != true) {
                mainHandler.post { showLiveCard(text, status = false) }
            }
        }
        ChatUiBridge.liveStatusListener = { status ->
            if (liveClient?.isStealthTurn() != true) {
                mainHandler.post { showLiveCard(status, status = true) }
            }
        }
        client.connect(initialClean, stealthNow)
    }

    private fun showLiveCard(text: String, status: Boolean = false) {
        if (isDestroying || isStandby || isSleeping) return
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (liveClient?.isStealthTurn() == true) return
        if (MaplePersonaStore.isCommandPromptHidden(this)) {
            hideLiveCard()
            return
        }
        val card = ensureLiveCardView() ?: return
        if (!status && clean == lastLiveCardText) return
        lastLiveCardText = if (status) lastLiveCardText else clean
        liveCardTitle?.text = when {
            liveCardExpanded -> "MAPLE · tap to open chat"
            status -> "● MAPLE"
            else -> "MAPLE"
        }
        liveCardBody?.text = clean
        mainHandler.removeCallbacks(hideLiveCardRunnable)
        card.animate().cancel()
        if (card.visibility != View.VISIBLE) {
            card.alpha = 0f
            card.visibility = View.VISIBLE
        }
        card.animate().alpha(1f).setDuration(200L).start()
        if (!liveCardExpanded) {
            mainHandler.postDelayed(hideLiveCardRunnable, if (status) 8000L else 12000L)
        }
    }

    private fun hideLiveCard() {
        mainHandler.removeCallbacks(hideLiveCardRunnable)
        lastLiveCardText = ""
        liveCardExpanded = false
        liveCardBody?.maxLines = 14
        liveCardBody?.ellipsize = TextUtils.TruncateAt.END
        val card = liveCardView ?: return
        if (card.visibility != View.VISIBLE) return
        card.animate().cancel()
        card.animate().alpha(0f).setDuration(200L).withEndAction {
            card.visibility = View.GONE
        }.start()
    }

    private fun ensureLiveCardView(): View? {
        liveCardView?.let { return it }
        val outer = FrameLayout(this).apply {
            setPadding(dpToPx(14f), 0, dpToPx(14f), 0)
            visibility = View.GONE
            alpha = 0f
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(18f), dpToPx(14f), dpToPx(18f), dpToPx(16f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(26f).toFloat()
                setColor(Color.parseColor("#E61C1C1E"))
                setStroke(dpToPx(1f), Color.parseColor("#33FFFFFF"))
            }
            elevation = dpToPx(10f).toFloat()
        }
        val title = TextView(this).apply {
            text = "MAPLE"
            setTextColor(Color.parseColor("#98989F"))
            textSize = 11f
            letterSpacing = 0.12f
            setTypeface(typeface, Typeface.BOLD)
        }
        val body = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setLineSpacing(0f, 1.15f)
            maxLines = 14
            ellipsize = TextUtils.TruncateAt.END
        }
        container.addView(title)
        container.addView(
            body,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpToPx(6f) }
        )
        container.setOnClickListener {
            val bodyView = liveCardBody
            val overflows = (bodyView?.text?.length ?: 0) > 420
            if (!liveCardExpanded && overflows) {
                // First tap shows the full text instead of cutting it at 14 lines.
                liveCardExpanded = true
                bodyView?.maxLines = Int.MAX_VALUE
                bodyView?.ellipsize = null
                liveCardTitle?.text = "MAPLE · tap to open chat"
                mainHandler.removeCallbacks(hideLiveCardRunnable)
            } else {
                hideLiveCard()
                try {
                    startActivity(
                        Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                    )
                } catch (ignored: Exception) {
                }
            }
        }
        outer.addView(
            container,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dpToPx(52f)
        }
        try {
            windowManager.addView(outer, params)
        } catch (ignored: Exception) {
            return null
        }
        liveCardView = outer
        liveCardParams = params
        liveCardTitle = title
        liveCardBody = body
        return outer
    }

    // --- Draft preview card: show the message and quick tone chips before sending ---

    private fun showDraftPreviewCard(draft: String) {
        if (draft.isBlank() || isDestroying) return
        val card = ensureDraftCardView() ?: return
        val appLabel = ToolExecutor.pendingChatDraftPackage
            .takeIf { it.isNotBlank() }
            ?.substringAfterLast('.')
            ?.replaceFirstChar { it.uppercase() }
            .orEmpty()
        draftCardLabel?.text =
            "SEND THIS MESSAGE?" + (if (appLabel.isNotBlank()) " · $appLabel" else "") + " · HARD CONFIRM"
        draftCardBody?.text = draft
        card.animate().cancel()
        if (card.visibility != View.VISIBLE) {
            card.alpha = 0f
            card.visibility = View.VISIBLE
        }
        card.animate().alpha(1f).setDuration(180L).start()
    }

    private fun hideDraftPreviewCard() {
        val card = draftCardView ?: return
        card.animate().cancel()
        card.visibility = View.GONE
    }

    private fun sendDraftFromCard() {
        val draft = ToolExecutor.pendingChatDraft ?: return
        hideDraftPreviewCard()
        val svc = AssistantAccessibilityService.instance
        if (svc == null || !ToolExecutor.pendingDraftMatchesForeground(svc)) {
            ToolExecutor.clearPendingChatDraft()
            showLiveCard("The draft was for another screen. I did not send it.")
            return
        }
        serviceScope.launch {
            ToolExecutor.clearPendingChatDraft()
            val sent = withContext(Dispatchers.Main) { svc.tapSendButtonSmart(draft) }
            if (sent) {
                ActionSafetyGate.markMessageSent()
                mainHandler.post { showLiveCard("Sent reply.") }
            } else {
                mainHandler.post { showLiveCard("The message did not go out. Tap Send manually.") }
            }
        }
    }

    private fun applyDraftTone(mode: String) {
        val current = ToolExecutor.pendingChatDraft ?: return
        val changed = when (mode) {
            "shorter" -> DraftPreviewHelper.shorter(current)
            "polite" -> DraftPreviewHelper.morePolite(current)
            "taglish" -> DraftPreviewHelper.taglish(current)
            else -> current
        }
        if (changed.isBlank() || changed == current) return
        ToolExecutor.updatePendingDraftText(changed)
        val svc = AssistantAccessibilityService.instance ?: return
        serviceScope.launch {
            withContext(Dispatchers.Main) {
                try {
                    svc.focusChatInputBox()
                    svc.typeTextFluidly(changed)
                } catch (ignored: Exception) {
                }
            }
        }
    }

    private fun ensureDraftCardView(): View? {
        draftCardView?.let { return it }
        val svc = this@FloatingAssistantService
        val outer = FrameLayout(svc).apply {
            setPadding(dpToPx(14f), 0, dpToPx(14f), 0)
            visibility = View.GONE
            alpha = 0f
        }
        val container = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(18f), dpToPx(14f), dpToPx(18f), dpToPx(14f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(26f).toFloat()
                setColor(Color.parseColor("#F21C1C1E"))
                setStroke(dpToPx(1f), Color.parseColor("#44FFFFFF"))
            }
            elevation = dpToPx(12f).toFloat()
        }
        val label = TextView(svc).apply {
            text = "SEND THIS MESSAGE?"
            setTextColor(Color.parseColor("#98989F"))
            textSize = 11f
            letterSpacing = 0.12f
            setTypeface(typeface, Typeface.BOLD)
        }
        val body = TextView(svc).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setLineSpacing(0f, 1.15f)
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
        }
        fun chip(text: String, onClick: () -> Unit): TextView = TextView(svc).apply {
            this.text = text
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dpToPx(12f), dpToPx(7f), dpToPx(12f), dpToPx(7f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(16f).toFloat()
                setColor(Color.parseColor("#2C2C2E"))
                setStroke(dpToPx(1f), Color.parseColor("#55FFFFFF"))
            }
            setOnClickListener { onClick() }
        }
        val chipRow = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dpToPx(10f), 0, 0)
        }
        chipRow.addView(chip("Send") { sendDraftFromCard() })
        chipRow.addView(chip("Shorter") { applyDraftTone("shorter") })
        chipRow.addView(chip("Polite") { applyDraftTone("polite") })
        chipRow.addView(chip("Taglish") { applyDraftTone("taglish") })
        chipRow.addView(chip("Cancel") {
            ToolExecutor.clearPendingChatDraft()
            hideDraftPreviewCard()
        })
        val chipScroll = android.widget.HorizontalScrollView(svc).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
        }
        container.addView(label)
        container.addView(
            body,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpToPx(6f) }
        )
        container.addView(
            chipScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        outer.addView(
            container,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dpToPx(118f)
        }
        try {
            windowManager.addView(outer, params)
        } catch (ignored: Exception) {
            return null
        }
        draftCardView = outer
        draftCardLabel = label
        draftCardBody = body
        return outer
    }

    private fun stopLiveSession(unexpectedClose: Boolean = false) {
        ChatUiBridge.liveAssistantListener = null
        ChatUiBridge.liveStatusListener = null
        hideLiveCard()
        val goBackToStandby = returnToStandbyAfterTurn
        returnToStandbyAfterTurn = false
        liveSessionActive = false
        liveConnected = false
        modelSpeaking = false
        synchronized(turnPcmLock) { turnPcm.reset() }
        hudOverlayView?.setAudioLevel(0f)
        AIAvatar.setAudioLevel(0f)
        AIAvatar.setState("idle")
        if (goBackToStandby) {
            isStandby = true
            continuousConversation = false
            saveStandbyState(true)
            refreshNotification()
        }
        setHudMode(HudMode.HIDDEN)
        micJob?.cancel()
        micJob = null
        liveClient?.disconnect()
        liveClient = null
        warmTimeoutTask?.let { mainHandler.removeCallbacks(it) }
        warmTimeoutTask = null
        playbackGeneration++
        playbackQueue.clear()
        val outThread = playbackThread
        playbackThread = null
        if (outThread != null && outThread !== Thread.currentThread()) {
            outThread.interrupt()
            try {
                outThread.join(250L)
            } catch (_: InterruptedException) {
            }
        }
        AIAvatar.stopSpeaking()
        releaseAudioTrack()
        if (btScoRouted) routeBluetoothMic(false)
        releaseDuckFocus()
        syncMediaSessionWithPlayback()
        if (!isSleeping && !isDestroying && isRunning) {
            // Exponential backoff on unexpected closes: 500 ms, 1 s, 2 s, 4 s, 8 s (capped).
            val restartDelayMs = if (unexpectedClose) {
                (500L shl (consecutiveCloseCount.coerceIn(1, 5) - 1)).coerceAtMost(8000L)
            } else {
                300L
            }
            scheduleWakeRetry(restartDelayMs)
        }
    }

    // Retries the wake listener with backoff and waits while the phone is offline.
    private fun scheduleWakeRetry(delayMs: Long) {
        mainHandler.postDelayed({
            if (isSleeping || isDestroying || !isRunning || liveSessionActive) return@postDelayed
            if (LlmClient.isOnline(this@FloatingAssistantService)) {
                listenForWakeWord()
            } else {
                scheduleWakeRetry(8000L)
            }
        }, delayMs)
    }

    private fun initAudioTrack() {
        val oldThread = playbackThread
        if (oldThread != null && oldThread !== Thread.currentThread()) {
            oldThread.interrupt()
            try {
                oldThread.join(250L)
            } catch (_: InterruptedException) {
            }
        }
        playbackThread = null
        releaseAudioTrack()
        val minBuf = AudioTrack.getMinBufferSize(
            SPK_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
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
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
        try {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        } catch (ignored: Exception) {
        }
        audioTrack = builder.build()
            .apply {
                MaplePersonaStore.applyVoiceToAudioTrack(this, MaplePersonaStore.getVoice(this@FloatingAssistantService))
                play()
            }
        applyModeAudioVolume()
    }

    private fun startPlaybackLoop() {
        playbackQueue.clear()
        val gen = ++playbackGeneration
        playbackThread = Thread {
            while (playbackGeneration == gen && liveSessionActive) {
                val pcm = try {
                    playbackQueue.poll(100L, TimeUnit.MILLISECONDS)
                } catch (ignored: InterruptedException) {
                    break
                } ?: continue
                try {
                    val voiceMode = AIAvatar.hudMode
                    if (voiceMode == MapleHudMode.SILENT) {
                        // Silent (No-Mouth): muted voice, no lip-sync.
                        audioTrack?.setVolume(0f)
                        continue
                    }
                    // Low latency: play each chunk as soon as it arrives.
                    val voice = MaplePersonaStore.getVoice(this@FloatingAssistantService)
                    val processed = MaplePersonaStore.processPcm16kOr24k(pcm, SPK_RATE, voice)
                    hudOverlayView?.setAudioLevel(computePcmRmsLevel(processed))
                    AIAvatar.driveFromPcm16(processed)
                    AIAvatar.setState("responding")
                    if (currentHudMode != HudMode.RESPONDING) {
                        setHudMode(HudMode.RESPONDING, "VOICE SYNTHESIS")
                    }
                    // Per-mode voice cap: STANDARD/AUTOPILOT 100%, STEALTH 30%, SILENT 0%.
                    audioTrack?.setVolume(voiceMode.voiceVolume)
                    audioTrack?.write(processed, 0, processed.size)
                    lastAudioWriteAt = System.currentTimeMillis()
                } catch (ignored: Exception) {
                }
            }
        }.apply {
            name = "MapleAudioOut"
            isDaemon = true
            start()
        }
    }

    private fun interruptPlayback() {
        // Barge-in: stop queued audio, the playback thread, and offline TTS at once.
        playbackGeneration++
        playbackQueue.clear()
        val oldThread = playbackThread
        playbackThread = null
        if (oldThread != null && oldThread !== Thread.currentThread()) {
            oldThread.interrupt()
            try {
                oldThread.join(250L)
            } catch (_: InterruptedException) {
            }
        }
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.play()
        } catch (ignored: Exception) {
        }
        AIAvatar.stopSpeaking()
        modelSpeaking = false
        hudOverlayView?.setAudioLevel(0f)
        AIAvatar.setAudioLevel(0f)
        liveClient?.setAudioPriority(false)
        if (liveSessionActive) startPlaybackLoop()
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
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    MIC_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            } catch (ignored: Exception) {
                return@launch
            }
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                android.util.Log.w("MapleVoice", "live mic: AudioRecord not initialized")
                recorder.release()
                return@launch
            }
            android.util.Log.d(
                "MapleVoice",
                "live mic: source=VOICE_COMMUNICATION, sampleRate=${recorder.sampleRate}, channels=${recorder.channelCount}, " +
                    "format=${recorder.audioFormat}, audioMode=${(getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.mode}, " +
                    "inputDevice=${(getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.firstOrNull()?.productName ?: "unknown"}, " +
                    "scoOn=${(getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.isBluetoothScoOn}"
            )
            var echoCanceler: AcousticEchoCanceler? = null
            var noiseSuppressor: NoiseSuppressor? = null
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                }
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                }
            } catch (ignored: Exception) {
            }
            // Fixed reusable capture buffer: one small chunk (20-40 ms) per read.
            val buf = ByteArray(MIC_CHUNK_BYTES)
            try {
                VoiceProfileManager.clearLivePcm()
                recorder.startRecording()
                VoiceProfileManager.setLiveCaptureActive(true)
                while (isActive && liveSessionActive && !isDestroying) {
                    if (!LlmClient.isOnline(this@FloatingAssistantService)) {
                        mainHandler.post { stopLiveSession() }
                        break
                    }
                    val read = recorder.read(buf, 0, buf.size)
                    if (read <= 0) continue
                    val now = System.currentTimeMillis()
                    val rms = computeCaptureRms(buf, read)
                    val speech = rms > 0.045f
                    if (speech) {
                        lastUserSpeechAt = now
                        wasSpeakingForLatency = true
                        // Full-duplex barge-in: about 150 ms of speech while Maple speaks.
                        if (modelSpeaking) {
                            if (bargeSpeechStart == 0L) bargeSpeechStart = now
                            if (now - bargeSpeechStart >= 150L) {
                                bargeSpeechStart = 0L
                                bargeIn(client)
                            }
                        } else {
                            bargeSpeechStart = 0L
                        }
                    } else {
                        bargeSpeechStart = 0L
                        if (wasSpeakingForLatency) {
                            wasSpeakingForLatency = false
                            lastSpeechEndedAt = now
                            // Tiny local tick the moment the user stops speaking.
                            mainHandler.post { playWakeChime() }
                        }
                    }
                    // Share this mic chunk so Voice Lock needs no second AudioRecord.
                    VoiceProfileManager.pushLivePcm(buf, read)
                    // Emotional Resonance: local acoustic cues (loudness + pitch proxy).
                    EmotionalResonance.analyzeAudio(buf, read)
                    val canSend = !modelSpeaking && !client.isToolRunning() && client.isConnected() && isActive
                    if (canSend) {
                        client.sendPcm16kChunk(buf, read)
                        synchronized(turnPcmLock) {
                            turnPcm.write(buf, 0, read)
                            if (turnPcm.size() > 192000) {
                                val all = turnPcm.toByteArray()
                                turnPcm.reset()
                                turnPcm.write(all, all.size - 192000, 192000)
                            }
                        }
                    }
                }
            } catch (ignored: Exception) {
            } finally {
                VoiceProfileManager.setLiveCaptureActive(false)
                try {
                    echoCanceler?.release()
                } catch (ignored: Exception) {
                }
                try {
                    noiseSuppressor?.release()
                } catch (ignored: Exception) {
                }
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

    private fun computePcmRmsLevel(pcm: ByteArray): Float {
        if (pcm.size < 2) return 0f
        var sumSq = 0.0
        var count = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort() / 32768.0
            sumSq += sample * sample
            count++
            i += 4
        }
        if (count == 0) return 0f
        val rms = sqrt(sumSq / count).toFloat()
        return (rms * 4.2f).coerceIn(0f, 1f)
    }

    private fun requestDuckFocus() {
        // Intentionally do not request audio focus so music plays uninterrupted at full volume.
    }

    private fun releaseDuckFocus() {
        // Nothing to abandon because no audio focus was requested.
    }

    private fun routeBluetoothMic(enable: Boolean) {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (enable) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                btScoRouted = true
            } else {
                am.mode = AudioManager.MODE_NORMAL
                btScoRouted = false
            }
        } catch (ignored: Exception) {
            btScoRouted = false
        }
    }

    // --- Headset MediaSession ---

    private fun syncMediaSessionWithPlayback() {
        try {
            mediaSession?.isActive = liveSessionActive
        } catch (ignored: Exception) {
        }
    }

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
                    if (!liveSessionActive) {
                        return false
                    }
                    return handleHeadsetKeyIntent(mediaButtonIntent)
                }
                override fun onPlay() {
                    if (liveSessionActive) {
                        registerHeadsetPress(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    }
                }
                override fun onPause() {
                    if (liveSessionActive) {
                        registerHeadsetPress(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    }
                }
            })
            session.isActive = false
            mediaSession = session
        } catch (ignored: Exception) {
        }
    }

    private fun handleHeadsetKeyIntent(intent: Intent): Boolean {
        if (!liveSessionActive) {
            return false
        }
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
            isSleeping -> {
                continuousConversation = true
                exitSleepMode(startLiveNow = true)
            }
            isStandby -> {
                AutoModeChoreographer.noteManualMode(this)
                returnToStandbyAfterTurn = false
                exitStandbyMode(startLiveNow = true)
            }
            liveSessionActive -> enterStandbyMode()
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
}
