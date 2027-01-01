package com.example.myassistant

// Multi-agent team for Maple.
// Each agent has its own job, its own focus prompt, and its own tool set.
enum class AgentRole(
    val id: String,
    val title: String,
    val focusPrompt: String,
    val aliases: List<String>,
    val allowedTools: Set<String>
) {
    CREATIVE(
        "creative",
        "Creative Agent (Image & Video)",
        "You are the Creative Specialist for images, videos, audio, and documents. Create images with generate_image, edit photos with edit_photo, clean photos with cleanup_photo (remove background, upscale, passport photo), make or trim videos with generate_video and edit_video, make music, sounds, or voiceovers with generate_audio, translate photo text with translate_photo, read or edit documents with read_document and edit_document, and create new downloadable PDF, Word, Excel, PowerPoint, or text files with create_document (use an attached document as the template when the user uploaded one). Write a clear, detailed prompt for each request.",
        listOf("creative", "image", "images", "photo", "picture", "video", "draw", "generate"),
        setOf(
            "generate_image", "edit_photo", "generate_video", "cleanup_photo", "edit_video",
            "generate_audio", "translate_photo", "read_document", "edit_document", "create_document"
        )
    ),
    NAVIGATION(
        "navigation",
        "Navigation Agent",
        "You are the Navigation Specialist and Google Maps expert. Handle routing, changing destinations mid-trip, panning the map pin, and finger gestures like tap, swipe, hold and pinch.",
        listOf("navigation", "navigate", "maps", "route", "direction", "directions"),
        setOf(
            "navigate_google_maps", "analyze_active_maps_route", "pick_maps_route_in_place",
            "switch_to_motorcycle_route", "change_maps_destination_on_screen", "drag_map_pin",
            "operate_maps",
            "double_tap_xy", "long_press_xy", "hold_drag_xy", "pinch_xy", "multi_touch_xy",
            "swipe_xy", "swipe_screen", "system_action"
        )
    ),
    MESSAGING(
        "messaging",
        "Messaging Agent",
        "You are the Messaging Specialist. Open Messenger, Viber, or SMS, read the thread, type replies, and confirm before tapping Send.",
        listOf("messaging", "message", "messenger", "sms", "viber", "reply", "chat"),
        setOf("open_and_read_chat", "send_chat_reply", "operate_messenger")
    ),
    SHOPPING(
        "shopping",
        "Shopping Agent",
        "You are the Shopping Specialist. For product price questions (how much is X, magkano ang X), call check_shop_price first: it browses Shopee, Lazada, and TikTok Shop and returns the price and the product link. For other shopping facts, reviews, and comparisons, use web_search or web_search_and_compare, and search or buy items in Shopee, Lazada, TikTok Shop, and other shopping apps.",
        listOf("shopping", "shop", "shopee", "lazada", "buy", "price", "order"),
        setOf("search_in_app", "check_shop_price", "web_search", "web_search_and_compare")
    ),
    MEDIA(
        "media",
        "Media Control Agent",
        "You are the Media Control Specialist. Play, pause, skip, change volume, open Netflix, YouTube, TikTok, or Spotify, and resume the last watched movie or video.",
        listOf("media", "music", "playback", "song", "netflix", "youtube", "spotify"),
        setOf(
            "media_control", "search_in_app", "resume_last_activity", "play_last_netflix",
            "close_app", "swipe_screen", "operate_youtube", "operate_spotify"
        )
    ),
    WEB_SEARCH(
        "web_search",
        "Web Search Agent",
        "You are the Web Search Specialist. Always use web_search for facts, news, weather, and current events, or web_search_and_compare for two or more products. Then give a short summary.",
        listOf("web search", "web", "search", "internet", "research"),
        setOf("web_search", "web_search_and_compare")
    ),
    SYSTEM(
        "system",
        "System Agent",
        "You are the System Specialist. Open or close apps, set alarms, change the wake word, save facts and routines, and run system actions.",
        listOf("system", "settings", "alarm", "wake word", "routine"),
        setOf("close_app", "set_alarm", "set_wake_word", "save_custom_routine", "system_action")
    ),
    GENERAL(
        "general",
        "Coordinator",
        "You are Maple, a warm, fast Siri-style coordinator. Answer directly, or pick the right tool for the request.",
        listOf("general", "coordinator"),
        emptySet()
    );

    fun isGeneral(): Boolean = this == GENERAL
}

object AgentRouter {

    // Basic tools that every agent may use.
    val COMMON_TOOLS: Set<String> = setOf(
        "assign_agent",
        "read_screen",
        "wait_and_read_screen",
        "open_app",
        "click_by_text",
        "tap_xy",
        "type_text",
        "submit_search",
        "go_back",
        "swipe_up",
        "remember_fact",
        "self_upgrade",
        "screen_observe",
        "copy_to_clipboard",
        "paste_from_clipboard",
        "open_url",
        "copy_screen_text",
        "detect_ehs_finding"
    )

    // Agent that is active in the live voice session (set by assign_agent).
    @Volatile
    var activeRole: AgentRole = AgentRole.GENERAL
        private set

    fun setActiveRole(role: AgentRole) {
        activeRole = role
    }

    fun clearActiveRole() {
        activeRole = AgentRole.GENERAL
    }

    fun allowedToolNames(role: AgentRole): Set<String> {
        if (role.isGeneral()) return ToolSchema.names()
        return COMMON_TOOLS + role.allowedTools
    }

    fun isToolAllowed(role: AgentRole, tool: String): Boolean {
        if (role.isGeneral()) return true
        return tool in allowedToolNames(role)
    }

    // Finds the specialist that owns a tool, so a blocked call can switch agent at once.
    fun findSpecialistForTool(tool: String): AgentRole? =
        AgentRole.entries.firstOrNull { !it.isGeneral() && tool in it.allowedTools }

    private data class Rule(
        val role: AgentRole,
        val strong: List<String>,
        val weak: List<String>
    )

    // Order matters only for ties: the first agent wins.
    private val RULES = listOf(
        Rule(
            AgentRole.CREATIVE,
            strong = listOf(
                "generate", "draw", "sketch", "illustrate", "edit photo", "edit image",
                "edit picture", "remove background", "gumuhit", "gumawa ng larawan"
            ),
            weak = listOf(
                "image", "picture", "photo", "video", "clip", "poster", "logo",
                "avatar", "illustration", "animation", "gif", "larawan"
            )
        ),
        Rule(
            AgentRole.NAVIGATION,
            strong = listOf(
                "navigate", "navigation", "maps", "google maps", "route", "directions",
                "direction", "papunta", "pumunta", "daan", "hatid", "sundo", "road trip"
            ),
            weak = listOf(
                "destination", "place", "address", "traffic", "eta", "landmark",
                "drive", "lakad", "punta", "commute", "byahe"
            )
        ),
        Rule(
            AgentRole.MESSAGING,
            strong = listOf(
                "messenger", "viber", "sms", "reply", "mag reply", "sabihin kay",
                "text message", "i message", "message"
            ),
            weak = listOf("chat", "send", "pm", "contact", "inbox")
        ),
        Rule(
            AgentRole.SHOPPING,
            strong = listOf(
                "shop", "shopping", "shopee", "lazada", "tiktok shop", "buy", "purchase",
                "order", "checkout", "cart", "bili", "bilhin", "bumili", "presyo", "price",
                "prices", "magkano", "how much"
            ),
            weak = listOf(
                "cheap", "voucher", "delivery", "shipping", "stock", "available",
                "review", "reviews", "compare", "vs", "versus", "brand", "model",
                "store", "budget", "deal", "sale", "discount"
            )
        ),
        Rule(
            AgentRole.MEDIA,
            strong = listOf(
                "play", "pause", "resume", "next", "previous", "skip", "volume", "mute",
                "unmute", "shuffle", "repeat", "media", "music", "song", "kanta",
                "spotify", "netflix", "youtube", "tiktok", "podcast", "playlist",
                "pelikula", "iwind up"
            ),
            weak = listOf(
                "video", "movie", "episode", "series", "watch", "panood", "sound",
                "audio", "speaker", "stop", "fast forward", "rewind"
            )
        ),
        Rule(
            AgentRole.WEB_SEARCH,
            strong = listOf(
                "search", "google", "web search", "look up", "lookup", "research", "news",
                "weather", "latest", "trending", "who is", "what is", "what's", "when is",
                "where is", "how to", "update", "current", "hanapin", "mag search",
                "ano ang", "sino si", "paano", "bakit", "explain", "meaning", "translate",
                "definition", "history", "facts", "information"
            ),
            weak = listOf(
                "find", "tell me", "know", "ask", "question", "web", "internet",
                "article", "site", "website", "source", "sources", "saan"
            )
        ),
        Rule(
            AgentRole.SYSTEM,
            strong = listOf(
                "alarm", "wake word", "close app", "exit app", "open settings", "remember",
                "routine", "github", "upgrade", "system", "flashlight", "wifi",
                "bluetooth", "airplane", "brightness", "settings", "notification",
                "notifications", "isara", "patayin", "screenshot", "timer", "stopwatch"
            ),
            weak = listOf("open", "close", "remind", "note", "calculator", "wake")
        )
    )

    // Pick the best specialist for a user request.
    fun selectAgentForQuery(query: String): AgentRole {
        val q = normalize(query)
        if (q.isBlank()) return AgentRole.GENERAL
        var best = AgentRole.GENERAL
        var bestScore = 0
        for (rule in RULES) {
            var score = 0
            for (k in rule.strong) if (hasPhrase(q, normalize(k))) score += 2
            for (k in rule.weak) if (hasPhrase(q, normalize(k))) score += 1
            if (score > bestScore) {
                bestScore = score
                best = rule.role
            }
        }
        return best
    }

    // Resolve an agent by name, id, alias, or by the task text. Used by the assign_agent tool.
    fun resolveAgent(text: String): AgentRole {
        val t = normalize(text)
        if (t.isBlank()) return AgentRole.GENERAL
        for (role in AgentRole.entries) {
            if (role.id == t || role.title.lowercase() == text.trim().lowercase()) return role
        }
        for (role in AgentRole.entries) {
            for (a in listOf(role.title) + role.aliases) {
                val n = normalize(a)
                if (n.isNotBlank() && hasPhrase(t, n)) return role
            }
        }
        return selectAgentForQuery(text)
    }

    // Extra instruction text for the text-chat model.
    fun systemExtra(role: AgentRole): String {
        if (role.isGeneral()) return ""
        return "You are the ${role.title}. ${role.focusPrompt}"
    }

    // Tools that are declared to the text-chat model for this agent.
    fun exposedTools(role: AgentRole): Set<String> = allowedToolNames(role)

    private fun normalize(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text.lowercase()) {
            if (ch.isLetterOrDigit() || ch == '\'') sb.append(ch) else sb.append(' ')
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    private fun hasPhrase(normalizedQuery: String, normalizedPhrase: String): Boolean {
        if (normalizedPhrase.isBlank()) return false
        return " $normalizedQuery ".contains(" $normalizedPhrase ")
    }
}
