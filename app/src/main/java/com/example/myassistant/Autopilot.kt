package com.example.myassistant

import android.content.Context
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Autopilot (pilot mode) for Maple.
 *
 * Pilot mode lets Maple run a whole task step by step. It adds:
 * - one spoken "yes" gate for each risky action (send, pay, delete, risky tap),
 * - a "keep going" checkpoint after every 5 steps and after 5 taps in a row,
 * - a step limit of 10 steps per task,
 * - a speaker check on each spoken yes when voice lock is ON,
 * - a 15 second silence timeout.
 *
 * Pilot mode and stealth mode never run at the same time.
 * When pilot mode is OFF, every function here does nothing.
 */
object Autopilot {

    private const val PREFS = "autopilot_prefs"
    private const val KEY_ENABLED = "autopilot_enabled"

    const val MAX_STEPS = 10
    const val STEPS_PER_CHECKPOINT = 5
    const val TAPS_PER_SCREEN_LIMIT = 5
    const val GATE_TIMEOUT_MS = 15_000L
    const val GATE_OVERALL_TIMEOUT_MS = 30_000L
    private const val SPEECH_CHUNK_SETTLE_MS = 700L
    private const val GATE_MUTE_MS = 8_000L

    private const val GATE_RISKY = 0
    private const val GATE_KEEP_GOING = 1
    private const val GATE_IDLE = 0
    private const val GATE_SPEAKING = 1
    private const val GATE_LISTENING = 2
    private const val GATE_CHECKING = 3

    // Buttons with these words always need the spoken yes gate in pilot mode.
    private val RISKY_WORDS = listOf(
        "pay", "order", "checkout", "check out", "buy", "purchase",
        "delete", "remove", "send", "confirm", "submit", "transfer", "post"
    )
    private val EXEMPT_TOOLS = setOf("assign_agent", "read_screen", "wait_and_read_screen")
    private val TAP_TOOLS = setOf("tap_xy", "double_tap_xy", "long_press_xy", "click_by_text", "multi_touch_xy")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private var stepCount = 0
    private var stepsSinceCheckpoint = 0
    private var consecutiveTaps = 0

    private var gateState = GATE_IDLE
    private var gateKind = GATE_RISKY
    private var gateGeneration = 0L
    private var gateContinuation: CancellableContinuation<Boolean>? = null
    private var gateSilenceJob: Job? = null
    private var gateSettleJob: Job? = null
    private val gateBuffer = StringBuilder()
    private var gateMuteUntilResponse = false
    private var gateMuteAt = 0L

    // Settings

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        val wasEnabled = isEnabled(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        if (enabled) {
            // Stealth mode and pilot mode never run at the same time.
            ConversationManager.setStealthMode(context, false)
            MapleHudModeStore.setActive(context, MapleHudMode.AUTOPILOT)
            // Clear standby and start listening without a wake word.
            FloatingAssistantService.onAutopilotEnabled(context)
        } else {
            resolveGate(gateGeneration, false)
            if (wasEnabled || MapleHudModeStore.active(context) == MapleHudMode.AUTOPILOT) {
                MapleHudModeStore.setActive(context, MapleHudMode.STANDARD)
                FloatingAssistantService.onAutopilotDisabled(context)
            }
        }
    }

    // Called by ConversationManager when stealth mode turns ON. Does not call back.
    fun disableForStealth(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, false)
            .apply()
        if (MapleHudModeStore.active(context) == MapleHudMode.AUTOPILOT) {
            MapleHudModeStore.setActive(context, MapleHudMode.STANDARD)
        }
        resolveGate(gateGeneration, false)
    }

    // Task counters

    fun startTask() {
        synchronized(lock) {
            stepCount = 0
            stepsSinceCheckpoint = 0
            consecutiveTaps = 0
        }
    }

    fun isRiskyButtonText(context: Context, text: String): Boolean {
        val lower = text.trim().lowercase()
        if (lower.isEmpty()) return false
        if (RISKY_WORDS.any { w -> lower == w || lower.contains(w) }) return true
        return SafetyGuard.isSensitiveAction(context, lower)
    }

    // Risky action gate

    /**
     * Runs the spoken yes gate for a risky step. Returns true only when the
     * user gave a clear yes after the prompt and the speaker check passed.
     * When pilot mode is OFF, returns true at once.
     */
    suspend fun confirmRiskyAction(context: Context, actionLabel: String, speechText: String): Boolean {
        if (!isEnabled(context)) return true
        return runGate(context, GATE_RISKY, speechText)
    }

    // Step tracking and keep going checkpoint

    /**
     * Called before every tool call. Counts steps and taps. Returns null when
     * the tool can run. Returns a message when the keep going checkpoint
     * stopped the tool.
     */
    suspend fun beforeTool(context: Context, name: String): String? {
        if (!isEnabled(context)) return null
        if (ConversationManager.isStealthModeOn(context)) return null
        if (name in EXEMPT_TOOLS) return null
        val isTap = name in TAP_TOOLS
        var prompt: String? = null
        synchronized(lock) {
            prompt = when {
                isTap && consecutiveTaps >= TAPS_PER_SCREEN_LIMIT ->
                    "Maple tapped $TAPS_PER_SCREEN_LIMIT times in a row on one screen. Keep going?"
                stepCount >= MAX_STEPS ->
                    "Maple reached $MAX_STEPS steps for this task. Keep going?"
                stepsSinceCheckpoint >= STEPS_PER_CHECKPOINT ->
                    "Maple finished $STEPS_PER_CHECKPOINT steps. Keep going?"
                else -> null
            }
        }
        val checkpoint = prompt
        if (checkpoint != null) {
            val ok = runGate(context, GATE_KEEP_GOING, checkpoint)
            if (!ok) {
                CommandCancel.requestCancel()
                return "Autopilot keep going checkpoint stopped the task. The user did not continue."
            }
            synchronized(lock) {
                stepsSinceCheckpoint = 0
                if (stepCount >= MAX_STEPS) stepCount = 0
                if (isTap || consecutiveTaps >= TAPS_PER_SCREEN_LIMIT) consecutiveTaps = 0
            }
        }
        synchronized(lock) {
            stepCount++
            stepsSinceCheckpoint++
            if (isTap) consecutiveTaps++ else consecutiveTaps = 0
        }
        return null
    }

    // Spoken gate

    private suspend fun runGate(context: Context, kind: Int, speechText: String): Boolean {
        val gen: Long
        synchronized(lock) {
            if (gateState != GATE_IDLE) return false
            gateGeneration++
            gen = gateGeneration
            gateKind = kind
            gateBuffer.setLength(0)
            gateState = GATE_SPEAKING
            gateMuteUntilResponse = false
            gateMuteAt = 0L
        }
        val spoken = try {
            GeminiLiveClient.speakGatePrompt(speechText)
        } catch (ignored: Exception) {
            false
        }
        if (!spoken) {
            // No live voice session is connected. Use the overlay dialog.
            resolveGate(gen, false)
            return SafetyGuard.requestOverlayDialog(
                context,
                "Maple autopilot check",
                speechText,
                "Allow"
            )
        }
        val result = withTimeoutOrNull(GATE_OVERALL_TIMEOUT_MS) {
            suspendCancellableCoroutine<Boolean> { cont ->
                var attached = false
                synchronized(lock) {
                    if (gateGeneration == gen && gateState != GATE_IDLE) {
                        gateContinuation = cont
                        attached = true
                    }
                }
                if (!attached) {
                    if (cont.isActive) cont.resume(false)
                } else {
                    cont.invokeOnCancellation {
                        synchronized(lock) {
                            if (gateContinuation === cont) gateContinuation = null
                        }
                    }
                }
            }
        } ?: false
        if (result) return true
        resolveGate(gen, false)
        return false
    }

    private fun resolveGate(gen: Long, approved: Boolean) {
        var cont: CancellableContinuation<Boolean>? = null
        synchronized(lock) {
            if (gen != gateGeneration) return
            if (gateState == GATE_IDLE) return
            gateState = GATE_IDLE
            gateSilenceJob?.cancel()
            gateSilenceJob = null
            gateSettleJob?.cancel()
            gateSettleJob = null
            gateBuffer.setLength(0)
            if (approved) {
                gateMuteUntilResponse = true
                gateMuteAt = System.currentTimeMillis()
            }
            cont = gateContinuation
            gateContinuation = null
        }
        val waiter = cont
        if (waiter != null && waiter.isActive) waiter.resume(approved)
    }

    /** Called by the live session when the prompt model turn is complete. */
    fun onModelTurnComplete() {
        var gen = 0L
        var start = false
        synchronized(lock) {
            if (gateState != GATE_SPEAKING) return
            gateState = GATE_LISTENING
            gateBuffer.setLength(0)
            gen = gateGeneration
            gateSilenceJob?.cancel()
            gateSilenceJob = scope.launch {
                delay(GATE_TIMEOUT_MS)
                resolveGate(gen, false)
            }
            start = true
        }
        if (!start) return
    }

    /** True while the model voice and text must stay quiet. */
    fun isGateMuted(): Boolean {
        if (gateState == GATE_LISTENING || gateState == GATE_CHECKING) return true
        return gateMuteUntilResponse && System.currentTimeMillis() - gateMuteAt < GATE_MUTE_MS
    }

    /** Called after the tool response is sent. */
    fun clearGateMute() {
        gateMuteUntilResponse = false
        gateMuteAt = 0L
    }

    /**
     * Called for every live input transcription. Returns true when the gate
     * took this speech, so the normal turn logic must not run.
     */
    fun handleGateSpeech(context: Context, transcript: String, pcmProvider: () -> ByteArray): Boolean {
        val state = gateState
        if (state == GATE_IDLE) return false
        // Speech before the prompt ends, or while the speaker check runs, is ignored.
        if (state != GATE_LISTENING) return true
        val gen = gateGeneration
        val chunk = transcript.trim()
        if (chunk.isEmpty()) return true
        synchronized(lock) {
            if (gen != gateGeneration || gateState != GATE_LISTENING) return true
            if (gateBuffer.isNotEmpty()) gateBuffer.append(' ')
            gateBuffer.append(chunk)
            gateSettleJob?.cancel()
            gateSettleJob = scope.launch {
                delay(SPEECH_CHUNK_SETTLE_MS)
                evaluateGateSpeech(context, gen, pcmProvider)
            }
        }
        return true
    }

    private fun evaluateGateSpeech(context: Context, gen: Long, pcmProvider: () -> ByteArray) {
        var text: String
        var kind: Int
        var decided = false
        synchronized(lock) {
            if (gen != gateGeneration || gateState != GATE_LISTENING) return
            text = gateBuffer.toString().trim()
            kind = gateKind
            gateBuffer.setLength(0)
            gateSettleJob = null
            decided = text.isNotEmpty()
        }
        if (!decided) return
        // "stop" cancels the gate and the whole task.
        if (ConversationManager.isCancelCommand(text)) {
            CommandCancel.requestCancel()
            resolveGate(gen, false)
            return
        }
        // "no" cancels the gate only.
        if (ConversationManager.isNoCancelCommand(text)) {
            resolveGate(gen, false)
            return
        }
        val yes = if (kind == GATE_KEEP_GOING) {
            ConversationManager.isKeepGoingCommand(text)
        } else {
            ConversationManager.isYesCommand(text)
        }
        // Any other speech cancels.
        if (!yes) {
            resolveGate(gen, false)
            return
        }
        // Speaker check, only when voice lock is ON.
        if (VoiceProfileManager.isVoiceLockEnabled(context)) {
            synchronized(lock) {
                if (gen != gateGeneration || gateState != GATE_LISTENING) return
                gateState = GATE_CHECKING
                gateSilenceJob?.cancel()
                gateSilenceJob = null
            }
            val pcm = try {
                pcmProvider()
            } catch (ignored: Exception) {
                ByteArray(0)
            }
            scope.launch {
                val result = if (pcm.isNotEmpty()) {
                    VoiceProfileManager.verifyPcmSync(context, pcm, text)
                } else {
                    null
                }
                val ok = result?.verified == true
                if (result != null && VoiceProfileManager.isSpeakerMismatch(result)) {
                    VoiceProfileManager.sayNotRecognized(context)
                }
                resolveGate(gen, ok)
            }
        } else {
            resolveGate(gen, true)
        }
    }
}
