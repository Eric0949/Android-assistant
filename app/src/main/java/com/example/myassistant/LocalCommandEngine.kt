package com.example.myassistant

import android.content.Context

object LocalCommandEngine {

    suspend fun tryExecuteLocally(context: Context, rawQuery: String): String? {
        val q = rawQuery.trim()
        val lower = q.lowercase().trim('.', '!', '?')

        val routines = MemoryStore.getRoutines(context)
        if (routines.containsKey(lower)) {
            return null
        }

        when (lower) {
            "pause", "pause video", "pause movie", "pause music", "tigil" ->
                return MediaControllerHelper.controlMedia(context, "pause")
            "play", "resume", "continue", "tuloy" ->
                return MediaControllerHelper.controlMedia(context, "play")
            "next", "next video", "skip", "susunod" ->
                return MediaControllerHelper.controlMedia(context, "next")
            "previous", "previous video", "balik" ->
                return MediaControllerHelper.controlMedia(context, "previous")
            "volume up", "louder", "lakasan" ->
                return MediaControllerHelper.controlMedia(context, "volume_up")
            "volume down", "quieter", "hinaan" ->
                return MediaControllerHelper.controlMedia(context, "volume_down")
            "mute", "unmute" ->
                return MediaControllerHelper.controlMedia(context, "mute")
        }

        if (AppIntents.isOpenInterfaceCommand(lower)) {
            val ok = AppIntents.openMapleInterface(context)
            return if (ok) "Opening Maple." else "Couldn't open Maple."
        }

        val navPrefixes = listOf("navigate to ", "directions to ", "route to ", "go to ", "pumunta sa ", "papunta sa ")
        for (prefix in navPrefixes) {
            if (lower.startsWith(prefix) && lower.length > prefix.length) {
                val dest = q.substring(prefix.length).trim()
                val ok = AppIntents.navigateGoogleMaps(context, dest)
                return if (ok) "Navigating to $dest." else "Couldn't open Google Maps."
            }
        }

        val searchRegex = Regex("^(?:search|find|hanapin)\\s+(.+?)\\s+(?:on|in|sa)\\s+([a-zA-Z0-9 ]+)$", RegexOption.IGNORE_CASE)
        searchRegex.find(q)?.let { match ->
            val item = match.groupValues[1].trim()
            val app = match.groupValues[2].trim()
            val ok = AppIntents.searchInApp(context, app, item)
            return if (ok) "Searching $item on $app." else "Couldn't find $app."
        }

        val openPrefixes = listOf("open ", "launch ", "buksan ", "buksan ang ")
        for (prefix in openPrefixes) {
            if (lower.startsWith(prefix) && !lower.contains(" and ") && !lower.contains(" at ")) {
                val appName = q.substring(prefix.length).trim()
                val ok = AppIntents.openApp(context, appName)
                if (ok) return "Opening $appName."
            }
        }

        if (lower == "close app" || lower == "close this app" || lower == "isara" || lower == "exit app") {
            AssistantAccessibilityService.instance?.closeCurrentApp(true)
            return "Closed the app."
        }

        val remPrefixes = listOf("remember that ", "remember ", "tandaan mo na ", "tandaan ")
        for (prefix in remPrefixes) {
            if (lower.startsWith(prefix) && lower.length > prefix.length) {
                val fact = q.substring(prefix.length).trim()
                MemoryStore.addFact(context, fact)
                LongTermMemoryStore.upsert(context, "preferences", fact)
                return "Got it, I'll remember that."
            }
        }

        return null
    }
}
