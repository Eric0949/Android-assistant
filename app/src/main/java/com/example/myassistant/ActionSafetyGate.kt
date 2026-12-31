package com.example.myassistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.UUID

// Hard-coded safety gate. The risk rules live in Kotlin, not in AI prompts.
// It blocks banking, e-wallet and password apps, forces confirmation for
// high-risk actions, keeps a 45-second pending confirmation, and redacts secrets.
object ActionSafetyGate {

    enum class RiskLevel { SAFE, CONFIRM, HARD_CONFIRM }

    data class GateDecision(
        val level: RiskLevel,
        val requiresPrompt: Boolean,
        val reason: String,
        val summary: String
    )

    data class PendingAction(
        val id: String,
        val summary: String,
        val reason: String,
        val level: RiskLevel,
        val createdAtMs: Long,
        val onConfirmed: () -> Unit,
        val onDenied: (() -> Unit)? = null
    )

    private const val PREFS = "maple_safety_gate_prefs"
    private const val KEY_OPTIONAL_CONFIRM = "optional_confirm_enabled"

    const val PENDING_TTL_MS = 45_000L
    const val SECOND_SEND_WINDOW_MS = 10 * 60 * 1000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    @Volatile
    private var pending: PendingAction? = null
    private var ttlRunnable: Runnable? = null

    @Volatile
    private var emergencyStopHook: (() -> Unit)? = null

    @Volatile
    private var lastMessageSentAt = 0L

    // Full package names are matched first. Keyword matching is the fallback.
    private val BLOCKED_PACKAGES = setOf(
        "ph.com.globe.gcash.android", "com.globe.gcash.mini", "com.gcash",
        "com.paymaya", "com.maya.ph", "com.maya",
        "com.bdo.mobile", "com.bdo.oneshop", "com.bpi.digital", "ph.com.bpi.digital",
        "com.unionbankph.mobile", "com.metrobank.mobile", "com.landbank.mobile",
        "ph.seabank.mobile", "com.gotyme.mobile", "com.grab.passenger",
        "com.paypal.android.p2pmobile", "com.coinsph.android",
        "com.x8bit.bitwarden", "com.onepassword.android", "com.keepassdroid",
        "com.lastpass.lpandroid", "com.dashlane", "com.google.android.apps.authenticator2",
        "com.authy.authy", "com.proton.pass", "ch.protonmail.android"
    )

    private val BLOCKED_KEYWORDS = listOf(
        "gcash", "paymaya", "maya", "bdo", "bpi", "unionbank", "metrobank", "landbank",
        "seabank", "gotyme", "grab", "paypal", "coins.ph", "coinsph",
        "bitwarden", "1password", "keepass", "lastpass", "dashlane", "authenticator",
        "authy", "protonpass",
        "password", "passkey", "banking", "wallet", "checkout", "keychain"
    )

    private val HARD_KEYWORDS = listOf(
        // Money, payments, transfers.
        "pay", "payment", "payments", "gcash", "maya", "paymaya", "buy", "purchase",
        "checkout", "place order", "order now", "transfer", "send money",
        "magbayad", "bayaran", "bilhin", "bili",
        // Deletion.
        "delete", "wipe", "uninstall", "burahin", "burahan", "i-delete", "erase",
        "factory reset",
        // Logins, OTPs, passwords, cards, signatures.
        "password", "passkey", "otp", "one time password", "verification code",
        "sign in", "signin", "log in", "login", "card", "cvv", "digital signature",
        "signature"
    )

    private val CONFIRM_KEYWORDS = listOf(
        "send", "text", "message", "email", "mail", "reply", "call", "dial", "ring",
        "post", "publish", "share", "tweet", "upload", "comment",
        "quit", "exit", "close app", "force stop", "isara", "ipadala", "magpadala",
        "mag-post", "tawag", "tawagan"
    )

    private val SEND_KEYWORDS = listOf(
        "send", "text", "message", "email", "mail", "reply", "post", "publish",
        "share", "tweet", "comment", "ipadala", "magpadala", "mag-post"
    )

    private val YES_WORDS = setOf(
        "yes", "confirm", "proceed", "ok", "okay", "oo", "opo", "sige", "tuloy",
        "ituloy", "go ahead", "continue", "allow", "approve", "confirmed"
    )

    private val NO_WORDS = setOf(
        "no", "cancel", "stop", "don't", "dont", "do not", "hindi", "huwag", "wag",
        "ayoko", "deny", "abort", "never mind", "nevermind", "not now"
    )

    // --- Optional confirmation setting ---

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isOptionalConfirmEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_OPTIONAL_CONFIRM, false)

    fun setOptionalConfirmEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_OPTIONAL_CONFIRM, enabled).apply()
    }

    // --- Banking / e-wallet / password manager blackout ---

    fun isBlockedApp(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty()) return false
        if (pkg in BLOCKED_PACKAGES) return true
        return BLOCKED_KEYWORDS.any { pkg.contains(it) }
    }

    // --- Risk classifier ---

    private fun containsWord(lower: String, word: String): Boolean {
        val pattern = Regex("(?i)(?<![a-z0-9])" + Regex.escape(word) + "(?![a-z0-9])")
        return pattern.containsMatchIn(lower)
    }

    private fun firstMatch(lower: String, words: List<String>): String? =
        words.firstOrNull { containsWord(lower, it) }

    fun assessAction(
        context: Context,
        actionText: String,
        targetPackage: String? = null
    ): GateDecision {
        val cleanText = actionText.trim().replace(Regex("\\s+"), " ")
        val summary = cleanText.take(80).ifBlank { "this action" }
        val lower = cleanText.lowercase()

        if (isBlockedApp(targetPackage)) {
            return GateDecision(
                level = RiskLevel.HARD_CONFIRM,
                requiresPrompt = true,
                reason = "Banking, e-wallet, and password apps are blocked.",
                summary = summary
            )
        }

        val appRule = AppPrivacyRules.getRule(context, targetPackage)
        if (appRule == AppPrivacyRules.RULE_NEVER) {
            return GateDecision(
                level = RiskLevel.HARD_CONFIRM,
                requiresPrompt = true,
                reason = "This app is set to Never screenshot in your privacy rules.",
                summary = summary
            )
        }

        firstMatch(lower, HARD_KEYWORDS)?.let { hit ->
            return GateDecision(
                level = RiskLevel.HARD_CONFIRM,
                requiresPrompt = true,
                reason = "High-risk action: money, deletion, login, or signature (\"$hit\").",
                summary = summary
            )
        }

        firstMatch(lower, CONFIRM_KEYWORDS)?.let { hit ->
            if (firstMatch(lower, SEND_KEYWORDS) != null && shouldForceSecondSendConfirm()) {
                return GateDecision(
                    level = RiskLevel.HARD_CONFIRM,
                    requiresPrompt = true,
                    reason = "A second message in the same task needs a hard confirmation (\"$hit\").",
                    summary = summary
                )
            }
            return GateDecision(
                level = RiskLevel.CONFIRM,
                requiresPrompt = isOptionalConfirmEnabled(context) ||
                    appRule == AppPrivacyRules.RULE_ASK,
                reason = "This action affects other people or closes an app (\"$hit\").",
                summary = summary
            )
        }

        return GateDecision(
            level = RiskLevel.SAFE,
            requiresPrompt = appRule == AppPrivacyRules.RULE_ASK,
            reason = if (appRule == AppPrivacyRules.RULE_ASK) {
                "Your privacy rule asks before actions in this app."
            } else {
                "Read-only or device-only action."
            },
            summary = summary
        )
    }

    // --- Second-send guard (10 minutes) ---

    fun markMessageSent() {
        lastMessageSentAt = System.currentTimeMillis()
    }

    fun shouldForceSecondSendConfirm(): Boolean {
        val last = lastMessageSentAt
        if (last <= 0L) return false
        return System.currentTimeMillis() - last < SECOND_SEND_WINDOW_MS
    }

    // --- One-time pending confirmation (45-second TTL) ---

    fun requestConfirmation(
        decision: GateDecision,
        onConfirmed: () -> Unit,
        onDenied: (() -> Unit)? = null
    ): PendingAction {
        val action = PendingAction(
            id = UUID.randomUUID().toString(),
            summary = decision.summary,
            reason = decision.reason,
            level = decision.level,
            createdAtMs = System.currentTimeMillis(),
            onConfirmed = onConfirmed,
            onDenied = onDenied
        )
        val runnable = Runnable { cancelPending() }
        synchronized(lock) {
            ttlRunnable?.let { mainHandler.removeCallbacks(it) }
            pending = action
            ttlRunnable = runnable
            mainHandler.postDelayed(runnable, PENDING_TTL_MS)
        }
        return action
    }

    fun hasPendingConfirmation(): Boolean {
        val p = synchronized(lock) { pending } ?: return false
        if (System.currentTimeMillis() - p.createdAtMs > PENDING_TTL_MS) {
            cancelPending()
            return false
        }
        return true
    }

    fun getPendingPromptText(): String {
        val p = synchronized(lock) { pending } ?: return ""
        return if (p.level == RiskLevel.HARD_CONFIRM) {
            "High-risk action. ${p.summary}. Say yes to continue, or no to cancel."
        } else {
            "Please confirm. ${p.summary}. Say yes to continue, or no to cancel."
        }
    }

    fun confirmPending(): Boolean {
        var expiredDenied: (() -> Unit)? = null
        val action: PendingAction? = synchronized(lock) {
            val p = pending
            pending = null
            ttlRunnable?.let { mainHandler.removeCallbacks(it) }
            ttlRunnable = null
            if (p == null) {
                null
            } else if (System.currentTimeMillis() - p.createdAtMs > PENDING_TTL_MS) {
                expiredDenied = p.onDenied
                null
            } else {
                p
            }
        }
        safeInvoke(expiredDenied)
        val approved = action ?: return false
        safeInvoke(approved.onConfirmed)
        return true
    }

    fun cancelPending(): Boolean {
        val action: PendingAction? = synchronized(lock) {
            val p = pending
            pending = null
            ttlRunnable?.let { mainHandler.removeCallbacks(it) }
            ttlRunnable = null
            p
        }
        val current = action ?: return false
        safeInvoke(current.onDenied)
        return true
    }

    // --- Emergency stop ---

    fun setEmergencyStopHook(hook: (() -> Unit)?) {
        emergencyStopHook = hook
    }

    fun triggerEmergencyStop() {
        val denied = synchronized(lock) {
            val p = pending
            pending = null
            ttlRunnable?.let { mainHandler.removeCallbacks(it) }
            ttlRunnable = null
            p?.onDenied
        }
        safeInvoke(denied)
        safeInvoke(emergencyStopHook)
    }

    private fun safeInvoke(block: (() -> Unit)?) {
        if (block == null) return
        try {
            block()
        } catch (_: Exception) {
        }
    }

    // --- Secret redactor ---

    private val BEARER_REGEX = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]{6,}")
    private val AIZA_REGEX = Regex("\\bAIza[0-9A-Za-z_\\-]{10,}")
    private val SK_REGEX = Regex("\\bsk-[A-Za-z0-9_\\-]{10,}")
    private val URL_CRED_REGEX = Regex("(?i)(https?://)([^/\\s:@]+):([^/\\s@]+)@")
    private val OTP_REGEX = Regex("(?i)\\b(otp|pin|code|cvv)\\b(\\s*(?:is|:|=|-)?\\s*)\\d{3,8}\\b")
    private val CARD_REGEX = Regex("\\b(?:\\d[ -]?){12,18}\\d\\b")

    fun redactSecrets(input: String): String {
        if (input.isEmpty()) return input
        var out = input
        out = BEARER_REGEX.replace(out, "Bearer [redacted]")
        out = AIZA_REGEX.replace(out, "[redacted key]")
        out = SK_REGEX.replace(out, "[redacted key]")
        out = URL_CRED_REGEX.replace(out, "$1[redacted]@")
        out = OTP_REGEX.replace(out, "$1$2[redacted]")
        out = CARD_REGEX.replace(out, "[redacted card]")
        return out
    }
}
