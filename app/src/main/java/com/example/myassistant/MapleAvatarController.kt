package com.example.myassistant

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

enum class AvatarState(val id: String) {
    IDLE("idle"),
    LISTENING("listening"),
    THINKING("thinking"),
    RESPONDING("responding");

    companion object {
        fun from(raw: String): AvatarState =
            entries.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) } ?: IDLE
    }
}

enum class AvatarEmotion(
    val id: String,
    val browLift: Float,
    val browSlant: Float,
    val eyeScaleY: Float,
    val smileCurve: Float,
    val headRollRad: Float
) {
    NEUTRAL("neutral", 0.00f, 0.00f, 1.00f, 0.00f, 0.00f),
    HAPPY("happy", 0.025f, -0.02f, 0.92f, 0.055f, 0.04f),
    FOCUSED("focused", -0.025f, 0.045f, 0.80f, -0.01f, -0.02f),
    CURIOUS("curious", 0.030f, 0.035f, 1.08f, 0.015f, 0.14f),
    SURPRISED("surprised", 0.055f, -0.03f, 1.32f, 0.00f, 0.00f),
    EMPATHETIC("empathetic", 0.015f, -0.045f, 0.95f, 0.025f, 0.10f);

    companion object {
        fun from(raw: String): AvatarEmotion =
            entries.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) } ?: NEUTRAL
    }
}

data class AvatarVisemes(
    val open: Float = 0f,
    val wide: Float = 0f,
    val round: Float = 0f
)

object AIAvatar {
    @Volatile
    var state: AvatarState = AvatarState.IDLE
        private set

    @Volatile
    var emotion: AvatarEmotion = AvatarEmotion.NEUTRAL
        private set

    @Volatile
    var audioLevel: Float = 0f
        private set

    @Volatile
    var visemes: AvatarVisemes = AvatarVisemes()
        private set

    @Volatile
    var stealthMode: Boolean = false
        private set

    @Volatile
    var silentMode: Boolean = false
        private set

    @Volatile
    var autopilotMode: Boolean = false
        private set

    @Volatile
    var hudMode: MapleHudMode = MapleHudMode.STANDARD
        private set

    @Volatile
    private var lastAudioAtMs: Long = 0L

    @Volatile
    private var lastVisemeAtMs: Long = 0L

    @Volatile
    private var ttsSpeaking = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: String? = null
    private var appContext: Context? = null
    private var lipSyncRunnable: Runnable? = null
    private val pendingUtterances = java.util.Collections.synchronizedSet(HashSet<String>())
    private var utteranceSeq = 0L

    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        tts = TextToSpeech(ctx) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.US
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        ttsSpeaking = true
                        setState("responding")
                    }

                    override fun onDone(utteranceId: String?) {
                        finishUtterance(utteranceId)
                    }

                    @Deprecated("Deprecated")
                    override fun onError(utteranceId: String?) {
                        finishUtterance(utteranceId)
                    }
                })
                val queued = pendingSpeech
                pendingSpeech = null
                if (queued != null) speak(queued)
            }
        }
    }

    fun shutdown() {
        stopLipSyncLoop()
        ttsSpeaking = false
        tts?.stop()
        tts?.shutdown()
        tts = null
        ttsReady = false
        appContext = null
    }

    fun setState(nextState: String) {
        state = AvatarState.from(nextState)
        if (state == AvatarState.THINKING && emotion == AvatarEmotion.NEUTRAL) {
            emotion = AvatarEmotion.FOCUSED
        } else if (state == AvatarState.IDLE) {
            audioLevel = 0f
        }
    }

    fun setEmotion(nextEmotion: String) {
        emotion = AvatarEmotion.from(nextEmotion)
    }

    fun setHudMode(mode: MapleHudMode) {
        hudMode = mode
        stealthMode = mode == MapleHudMode.STEALTH
        silentMode = mode == MapleHudMode.SILENT
        autopilotMode = mode == MapleHudMode.AUTOPILOT
    }

    fun setStealthMode(enabled: Boolean) {
        stealthMode = enabled
    }

    fun setSilentMode(enabled: Boolean) {
        silentMode = enabled
    }

    fun setAutopilotMode(enabled: Boolean) {
        autopilotMode = enabled
    }

    fun setAudioLevel(level: Float) {
        audioLevel = level.coerceIn(0f, 1f)
        lastAudioAtMs = System.currentTimeMillis()
    }

    fun setVisemes(open: Float, wide: Float, round: Float) {
        visemes = AvatarVisemes(
            open = open.coerceIn(0f, 1f),
            wide = wide.coerceIn(0f, 1f),
            round = round.coerceIn(0f, 1f)
        )
        lastVisemeAtMs = System.currentTimeMillis()
    }

    fun driveFromPcm16(pcm: ByteArray) {
        if (pcm.size < 2) return
        var sumSq = 0.0
        var count = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort() / 32768.0
            sumSq += sample * sample
            count++
            i += 2
        }
        if (count == 0) return
        val rms = sqrt(sumSq / count).toFloat()
        val normalized = (rms * 4.2f).coerceIn(0f, 1f)
        setAudioLevel(normalized)
        setVisemes(
            open = normalized,
            wide = (normalized * 0.45f).coerceIn(0f, 1f),
            round = ((1f - normalized) * 0.25f).coerceIn(0f, 1f)
        )
    }

    fun speak(
        text: String,
        context: Context? = appContext,
        styleOverride: MapleVoiceStyle? = null,
        enqueue: Boolean = false
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        // SILENT (No-Mouth) mode: mute offline TTS and lip-sync completely.
        if (silentMode || hudMode == MapleHudMode.SILENT) return
        if (context != null) init(context)

        val lower = clean.lowercase()
        when {
            lower.contains("?") -> setEmotion("curious")
            lower.contains("sorry") || lower.contains("unfortunately") -> setEmotion("empathetic")
            lower.contains("clear") || lower.contains("done") || lower.contains("ready") -> setEmotion("happy")
            else -> setEmotion("focused")
        }
        setState("responding")
        startTextLipSyncLoop(clean)

        val voice = styleOverride ?: appContext?.let { MaplePersonaStore.getVoice(it) }
        if (ttsReady && tts != null) {
            if (voice != null) {
                tts?.setPitch(voice.playbackPitch)
                tts?.setSpeechRate(voice.playbackSpeed)
            }
            val params = Bundle()
            ttsSpeaking = true
            val queueMode = if (enqueue) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH
            if (!enqueue) pendingUtterances.clear()
            // Unique ID for every queued segment, so lip-sync ends cleanly after multi-line replies.
            val utteranceId = "maple_tts_${UUID.randomUUID()}"
            pendingUtterances.add(utteranceId)
            val speakResult = tts?.speak(clean, queueMode, params, utteranceId)
            if (speakResult == TextToSpeech.ERROR) {
                pendingUtterances.remove(utteranceId)
            }
        } else {
            // TTS is not ready yet: speak this line as soon as it is ready.
            pendingSpeech = clean
        }
    }

    // Stop TTS and lip-sync at once, for example on a user barge-in.
    fun stopSpeaking() {
        pendingUtterances.clear()
        pendingSpeech = null
        ttsSpeaking = false
        try { tts?.stop() } catch (ignored: Exception) {}
        stopLipSyncLoop()
        setVisemes(0f, 0f, 0f)
        setAudioLevel(0f)
        if (state == AvatarState.RESPONDING) setState("idle")
    }

    private fun finishUtterance(utteranceId: String?) {
        if (utteranceId != null) pendingUtterances.remove(utteranceId)
        // Keep lip-sync and voice state while more queued lines are waiting.
        if (!pendingUtterances.isEmpty()) return
        ttsSpeaking = false
        stopLipSyncLoop()
        setVisemes(0f, 0f, 0f)
        setAudioLevel(0f)
        setState("idle")
    }

    fun resolvedVisemes(phase: Float, respondingFallback: Boolean): AvatarVisemes {
        val now = System.currentTimeMillis()
        if (now - lastVisemeAtMs < 450L) {
            return visemes
        }
        if (now - lastAudioAtMs < 350L) {
            val lvl = audioLevel
            return AvatarVisemes(
                open = lvl,
                wide = (lvl * 0.35f).coerceIn(0f, 1f),
                round = (abs(sin(phase.toDouble())).toFloat() * lvl * 0.30f).coerceIn(0f, 1f)
            )
        }
        if (respondingFallback || state == AvatarState.RESPONDING) {
            val wave = abs(sin((phase * 1.15f).toDouble())).toFloat()
            return AvatarVisemes(open = 0.15f + wave * 0.65f, wide = 0.25f, round = 0.15f)
        }
        return AvatarVisemes()
    }

    private fun startTextLipSyncLoop(text: String) {
        stopLipSyncLoop()
        val durationMs = (text.length * 62L).coerceIn(900L, 12000L)
        val startedAt = System.currentTimeMillis()
        val runnable = object : Runnable {
            override fun run() {
                val elapsed = System.currentTimeMillis() - startedAt
                if (elapsed >= durationMs) {
                    if (!ttsSpeaking) {
                        setVisemes(0f, 0f, 0f)
                        setAudioLevel(0f)
                        if (state == AvatarState.RESPONDING) setState("idle")
                    }
                    return
                }
                val idx = ((elapsed.toFloat() / durationMs.toFloat()) * text.length)
                    .toInt()
                    .coerceIn(0, text.lastIndex)
                val ch = text[idx].lowercaseChar()
                val v = when (ch) {
                    'a' -> AvatarVisemes(open = 0.82f, wide = 0.30f, round = 0.08f)
                    'e', 'i' -> AvatarVisemes(open = 0.38f, wide = 0.78f, round = 0.05f)
                    'o', 'u', 'w' -> AvatarVisemes(open = 0.55f, wide = 0.08f, round = 0.85f)
                    'm', 'b', 'p' -> AvatarVisemes(open = 0.02f, wide = 0.15f, round = 0.10f)
                    ' ', '.', ',' -> AvatarVisemes(open = 0.05f, wide = 0.10f, round = 0.05f)
                    else -> AvatarVisemes(open = 0.32f, wide = 0.28f, round = 0.20f)
                }
                setAudioLevel(v.open)
                setVisemes(v.open, v.wide, v.round)
                mainHandler.postDelayed(this, 65L)
            }
        }
        lipSyncRunnable = runnable
        mainHandler.post(runnable)
    }

    private fun stopLipSyncLoop() {
        lipSyncRunnable?.let { mainHandler.removeCallbacks(it) }
        lipSyncRunnable = null
    }

    fun attachToWebView(webView: WebView) {
        init(webView.context)
        mainHandler.post {
            webView.addJavascriptInterface(
                JsBridge(webView.context.applicationContext),
                "MapleAvatarNative"
            )
        }
    }

    fun injectJsWrapper(webView: WebView) {
        val script = """
            (function() {
                if (window.AIAvatar) return;
                window.AIAvatar = {
                    setState: function(s) {
                        window.MapleAvatarNative.setState(String(s || 'idle'));
                    },
                    setEmotion: function(e) {
                        window.MapleAvatarNative.setEmotion(String(e || 'neutral'));
                    },
                    speak: function(text) {
                        window.MapleAvatarNative.speak(String(text || ''));
                    },
                    setAudioLevel: function(level) {
                        window.MapleAvatarNative.setAudioLevel(Number(level) || 0);
                    },
                    setVisemes: function(v) {
                        window.MapleAvatarNative.setVisemesJson(JSON.stringify(v || {}));
                    }
                };
            })();
        """.trimIndent()
        mainHandler.post {
            webView.evaluateJavascript(script, null)
        }
    }

    private class JsBridge(private val context: Context) {
        @JavascriptInterface
        fun setState(state: String) {
            AIAvatar.setState(state)
        }

        @JavascriptInterface
        fun setEmotion(emotion: String) {
            AIAvatar.setEmotion(emotion)
        }

        @JavascriptInterface
        fun speak(text: String) {
            AIAvatar.speak(text, context)
        }

        @JavascriptInterface
        fun setAudioLevel(level: Double) {
            AIAvatar.setAudioLevel(level.toFloat())
        }

        @JavascriptInterface
        fun setVisemesJson(json: String) {
            try {
                val obj = JSONObject(json)
                AIAvatar.setVisemes(
                    open = obj.optDouble("open", 0.0).toFloat(),
                    wide = obj.optDouble("wide", 0.0).toFloat(),
                    round = obj.optDouble("round", 0.0).toFloat()
                )
            } catch (ignored: Exception) {
            }
        }
    }
}
