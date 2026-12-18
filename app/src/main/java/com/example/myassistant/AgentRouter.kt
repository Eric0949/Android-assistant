package com.example.myassistant

import android.content.Context

enum class AgentRole(val title: String, val focusPrompt: String, val allowedTools: Set<String>) {
    NAVIGATION(
        "Navigation Agent",
        "You are the Navigation Specialist. Handle Google Maps routing, changing destinations mid-trip, and panning the map pin.",
        setOf("navigate_google_maps", "drag_map_pin", "click_by_text", "tap_xy", "go_back", "wait_and_read_screen", "remember_fact")
    ),
    MESSAGING(
        "Messaging Agent",
        "You are the Messaging Specialist. Open Messenger or chat apps, find contacts, type replies fluidly, and confirm before tapping Send.",
        setOf("open_app", "click_by_text", "tap_xy", "type_text", "submit_search", "go_back", "wait_and_read_screen", "remember_fact")
    ),
    MEDIA_SHOP(
        "Media & Shopping Agent",
        "You are the Media & Shopping Specialist. Search movies/videos/items in Netflix, YouTube, TikTok, Facebook, Lazada, or Shopee, and control playback.",
        setOf("search_in_app", "open_app", "media_control", "click_by_text", "tap_xy", "type_text", "submit_search", "swipe_up", "go_back", "wait_and_read_screen")
    ),
    SYSTEM(
        "System & Evolution Agent",
        "You are the System & Self-Evolution Specialist. Open/close apps, set alarms, save learned facts/routines, update wake words, or propose GitHub code upgrades.",
        setOf("open_app", "close_app", "set_alarm", "set_wake_word", "remember_fact", "save_custom_routine", "propose_code_upgrade", "click_by_text", "go_back")
    ),
    GENERAL(
        "Coordinator",
        "You are Maple, a warm, fast Siri-style personal assistant. Answer questions directly in 1-2 short sentences or use any tool if needed.",
        emptySet() // Empty means all tools available as fallback
    );
}

object AgentRouter {

    fun selectAgentForQuery(query: String): AgentRole {
        val q = query.lowercase()
        return when {
            listOf("navigate", "route", "maps", "direction", "destination", "pin", "papunta", "daan", "saan")
                .any { q.contains(it) } -> AgentRole.NAVIGATION

            listOf("message", "reply", "chat", "messenger", "send", "pm", "text", "sabihin kay", "mag-reply")
                .any { q.contains(it) } -> AgentRole.MESSAGING

            listOf("netflix", "youtube", "tiktok", "facebook", "lazada", "shopee", "movie", "video", "play", "pause", "next", "volume", "mute", "shop", "buy", "panood")
                .any { q.contains(it) } -> AgentRole.MEDIA_SHOP

            listOf("alarm", "close", "exit", "remember", "routine", "wake word", "github", "code", "upgrade", "isara")
                .any { q.contains(it) } -> AgentRole.SYSTEM

            else -> AgentRole.GENERAL
        }
    }
}
