package com.example.myassistant

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// Silent context cache, auto-briefings (morning / Bluetooth / low battery),
// OTP-promo spam filter, and VIP sender list used by the HUD modes.
object ContextBriefingManager {
    private const val PREFS = "maple_briefing_prefs"
    private const val KEY_MESSAGES = "cached_messages_json"
    private const val KEY_VIPS = "vip_senders_json"
    private const val KEY_LAST_MORNING = "last_morning_day"
    private const val KEY_WEATHER_SUMMARY = "weather_summary"
    private const val KEY_WEATHER_AT = "weather_summary_at"
    private const val WEATHER_MAX_AGE_MS = 15 * 60 * 1000L
    private const val MAX_MESSAGES = 20

    // Real default location: San Rafael, Bulacan, Philippines (Asia/Manila).
    const val DEFAULT_CITY = "San Rafael"
    const val DEFAULT_LAT = 14.9547
    const val DEFAULT_LON = 120.9647

    data class CachedMessage(
        val appName: String,
        val sender: String,
        val message: String,
        val at: Long
    )

    private val spamRegex = Regex(
        "(?i)\\b(" +
            "otp|one[- ]time (password|pin|code)|verification code|verify code|security code|" +
            "login code|confirmation code|magic code|" +
            "promo code|voucher code|coupon code|flash sale|" +
            "limited offer|special offer|cashback|unsubscribe|you won|congrats you|" +
            "claim your|free gift|load promo|sale ends" +
            ")\\b"
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // --- Spam filter ---

    fun isOtpOrPromo(sender: String, message: String): Boolean {
        val text = "$sender $message".trim()
        if (text.isEmpty()) return true
        if (spamRegex.containsMatchIn(text)) return true
        // Numeric shortcodes with code-like content are OTPs.
        val cleanSender = sender.trim()
        if (cleanSender.length in 3..8 && cleanSender.all { it.isDigit() } &&
            text.lowercase().contains("code")
        ) return true
        return false
    }

    // --- VIP sender list (stored VIPs + known people from long-term memory) ---

    fun getVipSenders(context: Context): List<String> {
        return try {
            val arr = JSONArray(prefs(context).getString(KEY_VIPS, "[]").orEmpty())
            val out = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val v = arr.optString(i).trim()
                if (v.isNotEmpty()) out.add(v)
            }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    fun addVip(context: Context, name: String) {
        val clean = name.trim()
        if (clean.length < 2) return
        val current = getVipSenders(context).toMutableList()
        if (current.none { it.equals(clean, ignoreCase = true) }) {
            current.add(clean)
            saveVips(context, current)
        }
    }

    fun removeVip(context: Context, name: String) {
        val updated = getVipSenders(context).filterNot { it.equals(name.trim(), ignoreCase = true) }
        saveVips(context, updated)
    }

    private fun saveVips(context: Context, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY_VIPS, arr.toString()).apply()
    }

    fun isVip(context: Context, sender: String): Boolean {
        val clean = sender.trim()
        if (clean.length < 2) return false
        val vips = getVipSenders(context)
        if (vips.any { it.equals(clean, ignoreCase = true) || clean.lowercase().contains(it.lowercase()) }) {
            return true
        }
        return LongTermMemoryStore.matchPerson(context, clean).isNotEmpty()
    }

    fun hasAnyVip(context: Context): Boolean {
        return getVipSenders(context).isNotEmpty() ||
            LongTermMemoryStore.getAll(context).any { it.category == LongTermMemoryStore.CATEGORY_PEOPLE }
    }

    // AUTOPILOT speaks for VIP senders (or all non-spam senders when no VIP list exists yet).
    fun shouldAnnounceInAutopilot(context: Context, sender: String): Boolean {
        if (!hasAnyVip(context)) return true
        return isVip(context, sender)
    }

    // --- Silent message cache ---

    fun cacheMessage(context: Context, appName: String, sender: String, message: String) {
        val cleanMsg = message.trim().take(300)
        if (cleanMsg.isEmpty()) return
        val list = loadMessages(context).toMutableList()
        list.add(
            CachedMessage(
                appName = appName.trim(),
                sender = sender.trim(),
                message = cleanMsg,
                at = System.currentTimeMillis()
            )
        )
        val trimmed = list.takeLast(MAX_MESSAGES)
        saveMessages(context, trimmed)
    }

    fun recentMessages(context: Context, limit: Int = 3): List<CachedMessage> =
        loadMessages(context).takeLast(limit)

    fun clearMessages(context: Context) {
        prefs(context).edit().remove(KEY_MESSAGES).apply()
    }

    private fun loadMessages(context: Context): List<CachedMessage> {
        return try {
            val arr = JSONArray(prefs(context).getString(KEY_MESSAGES, "[]").orEmpty())
            val out = ArrayList<CachedMessage>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val msg = obj.optString("m").trim()
                if (msg.isEmpty()) continue
                out.add(
                    CachedMessage(
                        appName = obj.optString("a"),
                        sender = obj.optString("s"),
                        message = msg,
                        at = obj.optLong("t", 0L)
                    )
                )
            }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    private fun saveMessages(context: Context, list: List<CachedMessage>) {
        try {
            val arr = JSONArray()
            for (m in list) {
                arr.put(
                    JSONObject()
                        .put("a", m.appName)
                        .put("s", m.sender)
                        .put("m", m.message)
                        .put("t", m.at)
                )
            }
            prefs(context).edit().putString(KEY_MESSAGES, arr.toString()).apply()
        } catch (ignored: Exception) {
        }
    }

    // --- Auto-briefings ---

    fun onLowBattery(context: Context, mode: MapleHudMode) {
        val app = context.applicationContext
        when (mode) {
            MapleHudMode.SILENT -> {
                cacheMessage(app, "Maple", "Battery", "Low battery")
                toast(app, "Battery low")
            }
            MapleHudMode.STEALTH -> {
                // Stealth keeps only the silent low-battery toast.
                toast(app, "Battery low")
            }
            else -> {
                val pending = recentMessages(app, 3).size
                val text = buildString {
                    append("Battery is low. ")
                    if (pending > 0) append("You have $pending saved message").append(if (pending == 1) "" else "s").append(" waiting. ")
                    append("Charge soon or save your work.")
                }
                deliver(app, text, mode, "Low battery")
            }
        }
    }

    fun onBluetoothConnected(context: Context, mode: MapleHudMode) {
        val app = context.applicationContext
        val text = buildBriefing(app, "Bluetooth connected.")
        when (mode) {
            MapleHudMode.SILENT -> {
                cacheMessage(app, "Maple", "Briefing", text)
                toast(app, "Briefing saved (Silent mode)")
            }
            MapleHudMode.STEALTH -> {
                // Skip automatic spoken briefings in Stealth.
                cacheMessage(app, "Maple", "Briefing", text)
            }
            else -> deliver(app, text, mode, "Bluetooth briefing")
        }
    }

    fun maybeMorningBriefing(context: Context, mode: MapleHudMode) {
        val app = context.applicationContext
        val now = Calendar.getInstance()
        val hour = now.get(Calendar.HOUR_OF_DAY)
        if (hour !in 5..11) return
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (prefs(app).getString(KEY_LAST_MORNING, "").orEmpty() == today) return
        prefs(app).edit().putString(KEY_LAST_MORNING, today).apply()
        val text = buildBriefing(app, "Good morning.")
        when (mode) {
            MapleHudMode.SILENT, MapleHudMode.STEALTH -> cacheMessage(app, "Maple", "Morning briefing", text)
            else -> deliver(app, text, mode, "Morning briefing")
        }
    }

    private fun buildBriefing(context: Context, opener: String): String {
        val parts = ArrayList<String>()
        parts.add(opener)
        val messages = recentMessages(context, 3)
        if (messages.isNotEmpty()) {
            val preview = messages.joinToString("; ") { m ->
                if (m.sender == "Battery" || m.sender == "Briefing" || m.sender == "Morning briefing") {
                    m.message
                } else {
                    "${m.appName} from ${m.sender}"
                }
            }
            parts.add("Saved messages: $preview.")
        }
        val memories = LongTermMemoryStore.getAll(context)
        val loops = memories.filter { it.category == LongTermMemoryStore.CATEGORY_OPEN_LOOPS }.take(2)
        if (loops.isNotEmpty()) {
            parts.add("Open loops: " + loops.joinToString("; ") { it.text } + ".")
        }
        val goals = memories.filter { it.category == LongTermMemoryStore.CATEGORY_GOALS }.take(1)
        if (goals.isNotEmpty()) {
            parts.add("Goal: ${goals.first().text}.")
        }
        EchoMemoryGraph.suggestions(context).firstOrNull()?.let { parts.add(it) }
        return parts.joinToString(" ")
    }

    private fun deliver(context: Context, text: String, mode: MapleHudMode, label: String) {
        if (text.isBlank()) return
        if (mode == MapleHudMode.SILENT) {
            cacheMessage(context, "Maple", label, text)
            toast(context, "Briefing saved (Silent mode)")
            return
        }
        if (mode == MapleHudMode.STEALTH) {
            cacheMessage(context, "Maple", label, text)
            return
        }
        if (GeminiLiveClient.sendProactiveText(
                "Auto-briefing (${mode.label}). Read this to the user in 1-2 short spoken sentences: $text"
            )
        ) return
        // No live voice session: use Maple offline TTS.
        AIAvatar.speak(text, context)
    }

    // --- Weather (Open-Meteo, no API key) ---

    fun hasWeatherQuery(text: String): Boolean = Regex(
        "(?i)\\b(weather|rain|umbrella|forecast|ulan|temperature|temp|init|lalamig|mainit)\\b"
    ).containsMatchIn(text)

    fun getCachedWeatherSummary(context: Context): String =
        prefs(context).getString(KEY_WEATHER_SUMMARY, "").orEmpty()

    // Fetches a 1-line weather summary for San Rafael and caches it for 15 minutes.
    suspend fun refreshWeather(context: Context, force: Boolean = false): String {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val cached = getCachedWeatherSummary(app)
        if (!force && cached.isNotBlank() &&
            now - prefs(app).getLong(KEY_WEATHER_AT, 0L) < WEATHER_MAX_AGE_MS
        ) return cached
        return withContext(Dispatchers.IO) {
            try {
                val url = "https://api.open-meteo.com/v1/forecast?latitude=$DEFAULT_LAT&longitude=$DEFAULT_LON" +
                    "&current=temperature_2m,relative_humidity_2m,precipitation,weather_code" +
                    "&daily=precipitation_probability_max,temperature_2m_max,temperature_2m_min" +
                    "&timezone=auto&forecast_days=1"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 10000
                    setRequestProperty("User-Agent", "Maple/1.0")
                }
                val body = try {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    conn.disconnect()
                }
                val root = JSONObject(body)
                val cur = root.optJSONObject("current") ?: JSONObject()
                val daily = root.optJSONObject("daily") ?: JSONObject()
                val temp = cur.optDouble("temperature_2m", Double.NaN)
                if (temp.isNaN()) return@withContext cached
                val code = cur.optInt("weather_code", -1)
                val rain = daily.optJSONArray("precipitation_probability_max")?.optDouble(0, Double.NaN) ?: Double.NaN
                val hi = daily.optJSONArray("temperature_2m_max")?.optDouble(0, Double.NaN) ?: Double.NaN
                val lo = daily.optJSONArray("temperature_2m_min")?.optDouble(0, Double.NaN) ?: Double.NaN
                val summary = buildString {
                    append("$DEFAULT_CITY: ${temp.roundToInt()}\u00B0C ${weatherCodeText(code)}")
                    if (!rain.isNaN()) append(", rain ${rain.roundToInt()}%")
                    if (!hi.isNaN() && !lo.isNaN()) {
                        append(" (${lo.roundToInt()}-${hi.roundToInt()}\u00B0C)")
                    }
                    append(".")
                }
                prefs(app).edit()
                    .putString(KEY_WEATHER_SUMMARY, summary)
                    .putLong(KEY_WEATHER_AT, now)
                    .apply()
                summary
            } catch (ignored: Exception) {
                cached
            }
        }
    }

    private fun weatherCodeText(code: Int): String = when (code) {
        0 -> "clear"
        1, 2 -> "partly cloudy"
        3 -> "cloudy"
        45, 48 -> "fog"
        in 51..57 -> "drizzle"
        in 61..67 -> "rain"
        in 71..77 -> "snow"
        in 80..82 -> "rain showers"
        in 95..99 -> "thunderstorm"
        else -> "cloudy"
    }

    private fun toast(context: Context, text: String) {
        try {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        } catch (ignored: Exception) {
        }
    }
}
