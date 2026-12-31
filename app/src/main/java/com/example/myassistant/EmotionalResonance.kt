package com.example.myassistant

import java.util.Calendar
import kotlin.math.sqrt

// Emotional Resonance: local acoustic cues + chat sentiment drive the HUD and reply tone.
object EmotionalResonance {
    enum class Mood { CALM, RUSHED, TIRED, TENSE }

    @Volatile
    var mood: Mood = Mood.CALM
        private set

    @Volatile
    private var textTired = false

    @Volatile
    private var textTiredUntil = 0L

    private const val TIRED_RESET_MS = 30 * 60 * 1000L

    @Volatile
    private var amberPulseUntil = 0L

    private val lock = Any()
    private val rmsWindow = ArrayDeque<Float>()
    private val zcrWindow = ArrayDeque<Float>()
    private var lastAutoMoodAt = 0L

    private val rushedWords = Regex(
        "(?i)\\b(asap|hurry|urgent|right now|now na|bilis|mabilis|fast|quick|quickly|agad|dali|emergency)\\b"
    )
    private val tiredWords = Regex(
        "(?i)\\b(tired|sleepy|antok|puyat|exhausted|good ?night|can't sleep|so late|ang late)\\b"
    )
    private val tenseWords = Regex(
        "(?i)\\b(whatever|never mind|i hate|hate you|so angry|angry|disappointed|seriously\\?|again\\?|" +
            "kainis|galit|bad ?trip|yeah right|sure sure|stop texting|leave me|fed up)\\b|!{2,}"
    )

    private fun isLateNight(): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour >= 22 || hour < 6
    }

    // Simple local acoustic cues: loudness (RMS) and pitch proxy (zero-crossing rate and variance).
    fun analyzeAudio(pcm: ByteArray, length: Int = pcm.size) {
        val size = length.coerceIn(0, pcm.size)
        if (size < 4) return
        var sumSq = 0.0
        var count = 0
        var zeroCrossings = 0
        var prev = 0.0
        var i = 0
        while (i + 1 < size) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort() / 32768.0
            sumSq += sample * sample
            if (count > 0 && ((sample >= 0.0) != (prev >= 0.0))) zeroCrossings++
            prev = sample
            count++
            i += 2
        }
        if (count == 0) return
        val rms = sqrt(sumSq / count).toFloat()
        val zcr = zeroCrossings.toFloat() / count.toFloat()
        synchronized(lock) {
            rmsWindow.addLast(rms)
            zcrWindow.addLast(zcr)
            while (rmsWindow.size > 16) rmsWindow.removeFirst()
            while (zcrWindow.size > 16) zcrWindow.removeFirst()
            if (rmsWindow.size < 5) return
            val now = System.currentTimeMillis()
            if (now - lastAutoMoodAt < 900L) return
            lastAutoMoodAt = now
            val avgRms = rmsWindow.average().toFloat()
            val avgZcr = zcrWindow.average().toFloat()
            var variance = 0.0
            for (z in zcrWindow) variance += (z - avgZcr) * (z - avgZcr)
            variance /= zcrWindow.size
            val stressed = avgRms > 0.10f && (avgZcr > 0.13f || variance > 0.0035)
            if (stressed) {
                mood = Mood.RUSHED
            } else if (mood == Mood.RUSHED && avgRms < 0.035f && variance < 0.002f) {
                mood = if (textTired) Mood.TIRED else Mood.CALM
            }
        }
    }

    // Chat sentiment for the user's own words.
    fun analyzeText(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val now = System.currentTimeMillis()
        if (rushedWords.containsMatchIn(t)) {
            textTired = false
            textTiredUntil = 0L
            mood = Mood.RUSHED
        } else if (tiredWords.containsMatchIn(t) || isLateNight()) {
            textTired = true
            textTiredUntil = now + TIRED_RESET_MS
            mood = Mood.TIRED
        } else {
            textTired = false
            textTiredUntil = 0L
            mood = Mood.CALM
        }
    }

    // Incoming chat looks tense or sarcastic: amber pulse on the bubble.
    fun analyzeIncomingChat(text: String): Boolean {
        if (text.isBlank()) return false
        if (!tenseWords.containsMatchIn(text)) return false
        amberPulseUntil = System.currentTimeMillis() + 9000L
        return true
    }

    fun isAmberPulsing(): Boolean = System.currentTimeMillis() < amberPulseUntil

    fun isTired(): Boolean {
        if (System.currentTimeMillis() >= textTiredUntil) textTired = false
        return textTired || mood == Mood.TIRED
    }

    // Auto-dim the HUD when the user sounds late-night tired.
    fun isDimmed(): Boolean = isTired()

    // Cool slate-cyan tint for the STANDARD bubble when the user sounds rushed.
    fun standardTint(): Int? =
        if (mood == Mood.RUSHED) 0xFF7FB4C9.toInt() else null

    // Appended to Gemini live system prompt.
    fun promptDirective(): String {
        val sb = StringBuilder()
        when (mood) {
            Mood.RUSHED -> sb.append(
                "The user sounds rushed or stressed. Tighten replies: give the fastest fix first in one short sentence, " +
                    "use a calm, slower pacing, and offer no extra detail unless asked. "
            )
            Mood.TIRED ->
                if (isTired()) sb.append(
                    "The user sounds tired (late night). Keep replies very short, soft, and calm. " +
                        "If they want quiet, nudge them to Stealth or Silent mode. "
                )
            else -> Unit
        }
        if (isAmberPulsing()) {
            sb.append("The incoming chat sounds tense or frustrated. Be careful and offer a calmer reply. ")
        }
        return sb.toString()
    }

    // User-facing nudge, spoken/displayed only once per mood change.
    fun tiredNudgeText(): String = "It is late. Say silent mode if you want quiet."
}
