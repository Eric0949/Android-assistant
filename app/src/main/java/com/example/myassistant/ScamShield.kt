package com.example.myassistant

import android.content.Context

// PH-focused offline scam and suspicious link shield.
// Pure heuristics: no network call, no paid API, never opens any link.
object ScamShield {
    const val LEVEL_SAFE = "SAFE"
    const val LEVEL_CAUTION = "CAUTION"
    const val LEVEL_HIGH_RISK = "HIGH_RISK"

    data class ScamAssessment(
        val level: String,
        val reasons: List<String>,
        val extractedUrls: List<String>,
        val warning: String
    )

    private const val SHORTENERS =
        "bit.ly|tinyurl.com|t.co|goo.gl|is.gd|rebrand.ly|cutt.ly|s.id|linktr.ee|rb.gy|" +
            "shorturl.at|ow.ly|buff.ly|tiny.cc|shope.ee|lzd.co|surl.li|clck.ru"

    private val URL_REGEX = Regex(
        "(?i)\\b(?:https?://|www\\.)[^\\s<>\"']+|" +
            "\\b[a-z0-9][a-z0-9-]{0,62}\\.(?:com|net|org|ph|ly|me|link|xyz|top|club|info|" +
            "site|online|shop|app|vip|cc|icu|tk|ml|ga|cf|gq|buzz|click|live|pro|pw|ws|" +
            "work|rest|cam|monster|sbs|cfd|cyou|bond|lol|store|co)(?:\\.[a-z]{2})?(?:/[^\\s<>\"']*)?"
    )

    private val RAW_IP_REGEX = Regex(
        "\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d+)?(?:/\\S*)?"
    )

    // Every octet must be 0..255, so version numbers like 1.2.3.400 do not count.
    private fun isValidIpv4(rawHost: String): Boolean {
        val host = rawHost.substringBefore(':').substringBefore('/')
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { p ->
            p.isNotEmpty() && p.all { it.isDigit() } && (p.toIntOrNull() ?: -1) in 0..255
        }
    }
    private val PUNYCODE_REGEX = Regex("(?i)\\bxn--[a-z0-9-]+")

    private val SUSPICIOUS_TLDS = listOf(
        ".xyz", ".top", ".club", ".icu", ".vip", ".tk", ".ml", ".ga", ".cf", ".gq",
        ".buzz", ".click", ".link", ".work", ".rest", ".cam", ".monster", ".sbs",
        ".cfd", ".cyou", ".bond", ".lol", ".pw", ".ws"
    )

    private val BRANDS = listOf(
        "gcash", "maya", "paymaya", "bpi", "bdo", "metrobank", "landbank", "unionbank",
        "security bank", "chinabank", "rcbc", "pnb", "eastwest", "gotyme", "seabank",
        "cimb", "tonik", "diskartech", "lbc", "j&t", "jnt", "shopee", "lazada",
        "tiktok shop", "spx", "flash express", "ninja van", "2go"
    )

    // Official domains. A link that names a brand but uses another domain is a lookalike.
    private val OFFICIAL_DOMAINS = listOf(
        "gcash.com", "maya.ph", "paymaya.com", "bpi.com.ph", "bdo.com.ph",
        "metrobank.com.ph", "landbank.com", "unionbankph.com", "securitybank.com",
        "chinabank.ph", "rcbc.com", "pnb.com.ph", "eastwestbanker.com",
        "gotyme.com.ph", "seabank.ph", "cimbbank.com.ph", "tonikbank.ph",
        "diskar-tech.com", "lbc.com.ph", "jtexpress.ph", "shopee.ph", "shopee.com",
        "lazada.com.ph", "lazada.com", "tiktok.com", "tiktokshop.com", "spx.ph",
        "flashexpress.ph", "ninjavan.co", "2go.com.ph"
    )

    private val FINANCE_WORDS = listOf(
        "gcash", "maya", "paymaya", "bank", "account", "otp", "pin", "balance",
        "transaction", "transfer", "loan", "cash", "wallet", "card"
    )

    private val OTP_AND_ACCOUNT_THREAT = listOf(
        "otp", "one time password", "one-time password", "verification code",
        "verify your account", "verify your gcash", "verify your maya",
        "account will be suspended", "account suspended", "account will be deactivated",
        "account deactivated", "account blocked", "unusual login", "unauthorized transaction",
        "confirm your identity", "update your account", "re-verify", "reverify",
        "reactivate your account", "link your account", "share the code", "send the code",
        "ma-deactivate", "mawawala ang account", "i-verify ang account", "kumpirmahin ang account"
    )

    private val DELIVERY_FEE_CUES = listOf(
        "delivery fee", "redelivery", "re-delivery", "parcel fee", "customs fee",
        "failed delivery", "on hold", "reschedule delivery", "package fee",
        "shipping fee", "bayad sa parcel", "pabalik ang parcel", "hindi na-deliver",
        "claim your parcel", "unclaimed parcel"
    )

    private val URGENCY_WORDS = listOf(
        "urgent", "act now", "immediately", "right now", "within 24 hours", "expires today",
        "last chance", "final notice", "limited time", "hurry", "asap",
        "agad", "ngayon na", "hanggang ngayon", "huling araw", "huling pagkakataon",
        "bilisan mo", "madaliang", "huwag mong ipagsabi", "senyas"
    )

    private val TOO_GOOD_WORDS = listOf(
        "you won", "winner", "congratulations", "congrats", "free gift", "claim now",
        "giveaway", "loan offer", "cash loan", "instant cash", "double your money",
        "manalo", "nanalo ka", "libreng", "kunin na ang premyo"
    )

    private val CODE_REQUEST_WORDS = listOf(
        "send the otp", "give me the otp", "reply with the code", "type the code",
        "ibigay mo ang code", "ipadala mo ang code", "otp mo"
    )

    private val URL_REGEX_COMPILED_SHORTENER = Regex("(?i)\\b(?:$SHORTENERS)\\b")

    fun scanText(text: String): ScamAssessment {
        val raw = text.trim()
        val lower = raw.lowercase()
        if (raw.isEmpty()) {
            return ScamAssessment(LEVEL_SAFE, emptyList(), emptyList(), "No text to check.")
        }
        val reasons = ArrayList<String>()

        // URL extraction: full URLs, bare domains, raw IPs, punycode.
        val urls = LinkedHashSet<String>()
        URL_REGEX.findAll(raw).forEach { m ->
            val u = m.value.trimEnd('.', ',', ';', ')', ']', '!', '?')
            if (u.isNotBlank()) urls.add(u)
        }
        RAW_IP_REGEX.findAll(raw).forEach { m ->
            if (isValidIpv4(hostOf(m.value))) urls.add(m.value)
        }

        var score = 0

        if (urls.isNotEmpty()) {
            score += 1
            reasons.add("Contains a link")
        }
        for (url in urls) {
            val host = hostOf(url)
            if (isValidIpv4(host)) {
                score += 3
                reasons.add("Raw IP address link")
            }
            if (url.contains("xn--", ignoreCase = true)) {
                score += 3
                reasons.add("Punycode or lookalike link")
            }
            if (host.contains("xn--")) {
                if (!reasons.contains("Punycode or lookalike link")) {
                    score += 3
                    reasons.add("Punycode or lookalike link")
                }
            }
            if (URL_REGEX_COMPILED_SHORTENER.containsMatchIn(host)) {
                score += 1
                reasons.add("Shortened link hides the real site")
            }
            if (SUSPICIOUS_TLDS.any { host.endsWith(it) }) {
                score += 2
                reasons.add("Suspicious domain ending (.${host.substringAfterLast('.')})")
            }
            // Label-token match only: "himalaya.com" must not match "maya".
            val labels = host.lowercase().split('.', '-').filter { it.isNotEmpty() }
            val namedBrand = BRANDS.firstOrNull { brand ->
                val key = brand.replace(" ", "").replace("&", "")
                labels.any { label -> label == key }
            }
            if (namedBrand != null && OFFICIAL_DOMAINS.none { host == it || host.endsWith(".$it") }) {
                score += 4
                reasons.add("Looks like a fake ${namedBrand.uppercase()} site")
            }
        }

        if (OTP_AND_ACCOUNT_THREAT.any { lower.contains(it) }) {
            score += 2
            reasons.add("OTP or account-suspension pressure")
        }
        if (CODE_REQUEST_WORDS.any { lower.contains(it) } ||
            (lower.contains("otp") && (lower.contains("send") || lower.contains("give") ||
                lower.contains("share") || lower.contains("ibigay") || lower.contains("ipadala")))
        ) {
            score += 3
            reasons.add("Asks for your OTP or code")
        }
        if (DELIVERY_FEE_CUES.any { lower.contains(it) }) {
            score += 2
            reasons.add("Delivery or parcel fee cue")
        }
        if (URGENCY_WORDS.any { lower.contains(it) }) {
            score += 1
            reasons.add("Urgency wording")
        }
        if (TOO_GOOD_WORDS.any { lower.contains(it) }) {
            score += 2
            reasons.add("Too-good-to-be-true offer")
        }

        // A finance brand mention plus a link is a common PH phishing pattern.
        if (urls.isNotEmpty() && FINANCE_WORDS.any { lower.contains(it) }) {
            score += 2
            reasons.add("Finance or wallet topic with a link")
        }

        val level = when {
            score >= 5 -> LEVEL_HIGH_RISK
            score >= 2 -> LEVEL_CAUTION
            else -> LEVEL_SAFE
        }
        val warning = when (level) {
            LEVEL_HIGH_RISK ->
                "High risk. Do not tap the link. Do not share your OTP or codes. " +
                    "Check only inside the official app or call the official hotline."
            LEVEL_CAUTION ->
                "Be careful. Check the sender and the link first. Do not share your OTP or codes."
            else ->
                "No clear scam sign found. Still never share your OTP, PIN, or codes."
        }
        return ScamAssessment(level, reasons.distinct(), urls.toList(), warning)
    }

    private fun hostOf(url: String): String {
        return url.lowercase()
            .substringAfter("://", url.lowercase())
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore(':')
            .removePrefix("www.")
            .trim('.')
    }

    // Voice and text trigger for scam checks.
    fun isScamQuestion(text: String): Boolean {
        val t = text.lowercase().trim()
        if (t.isEmpty()) return false
        val phrases = listOf(
            "is this a scam", "is this scam", "is it a scam", "scam ba ito", "scam ba to",
            "scam ba iyon", "scam check", "check if scam", "is this link safe",
            "safe ba ang link", "safe ba ito", "legit ba ito", "is this legit",
            "suspicious link", "check this link", "is this a phishing", "phishing check"
        )
        return phrases.any { t.contains(it) }
    }

    // Extracts the text to scan from a spoken or typed command.
    fun textToScan(query: String): String {
        val q = query.trim()
        val afterColon = q.substringAfter(':', "").trim()
        if (afterColon.isNotEmpty()) return afterColon
        val quoted = Regex("[\"“']([^\"”']{4,})[\"”']").find(q)?.groupValues?.getOrNull(1)
        if (!quoted.isNullOrBlank()) return quoted.trim()
        if (rawUrlRegex().containsMatchIn(q)) return q
        val scanPrefixes = listOf("scan text ", "scan this ", "check text ", "check link ", "i-scan mo ")
        for (p in scanPrefixes) {
            val idx = q.lowercase().indexOf(p)
            if (idx >= 0) {
                val rest = q.substring(idx + p.length).trim()
                if (rest.isNotEmpty() && !isScamQuestion(rest)) return rest
            }
        }
        return ""
    }

    private fun rawUrlRegex(): Regex = URL_REGEX

    fun format(assessment: ScamAssessment): String {
        val header = when (assessment.level) {
            LEVEL_HIGH_RISK -> "HIGH RISK scam sign"
            LEVEL_CAUTION -> "Caution: possible scam sign"
            else -> "Looks safe, but stay careful"
        }
        val reasonText = if (assessment.reasons.isEmpty()) {
            ""
        } else {
            " Signs: " + assessment.reasons.joinToString("; ") + "."
        }
        return "$header.$reasonText ${assessment.warning}"
    }

    // Direct text-scan command for the reflex path. Returns null when it does not apply.
    fun handleCommand(context: Context, query: String): String? {
        val lower = query.lowercase().trim()
        val isScanCommand = lower.startsWith("scan text ") || lower.startsWith("scan this ") ||
            lower.startsWith("check link ") || lower.startsWith("check text ") ||
            lower.startsWith("i-scan mo ") || lower.contains("check this link")
        if (!isScanCommand) {
            if (!isScamQuestion(lower)) return null
            val content = textToScan(query)
            if (content.isBlank() || content.equals(query.trim(), ignoreCase = true)) {
                // Only the question was spoken. The caller must supply screen text.
                return null
            }
            return format(scanText(content))
        }
        val content = textToScan(query)
        if (content.isBlank()) return "Say or paste the message to scan. I never open any link."
        return format(scanText(content))
    }
}
