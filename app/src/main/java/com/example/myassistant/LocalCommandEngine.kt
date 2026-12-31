package com.example.myassistant

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.provider.AlarmClock

object LocalCommandEngine {

    suspend fun tryExecuteLocally(context: Context, rawQuery: String): String? {
        val q = rawQuery.trim()
        val lower = q.lowercase().trim('.', '!', '?', ',')

        // Undo / Rewind last action.
        if (lower == "undo" || lower == "undo that" || lower == "undo last" ||
            lower == "undo last action" || lower == "revert" || lower == "wait revert" ||
            lower == "wait, revert"
        ) {
            val msg = UndoStack.undoLast(context) ?: "Nothing to undo."
            ActionHistoryStore.log(context, "Undo", msg)
            return msg
        }

        // Voice-to-inspection checklist commands.
        InspectionChecklist.handleCommand(context, q)?.let { reply ->
            ActionHistoryStore.log(context, "Inspection checklist", reply.take(120))
            return reply
        }

        // Bill due-date tracker commands.
        BillTracker.handleCommand(context, q)?.let { reply ->
            ActionHistoryStore.log(context, "Bills", reply.take(120))
            return reply
        }

        // Offline question queue commands.
        OfflineQuestionQueue.handleCommand(context, q)?.let { reply ->
            return reply
        }

        // Smart battery / temperature quiet mode toggle.
        if (lower == "quiet mode on" || lower == "battery quiet mode on" ||
            lower == "auto quiet mode on" || lower == "smart quiet mode on"
        ) {
            BatteryQuietMode.setEnabled(context, true)
            ActionHistoryStore.log(context, "Quiet mode", "enabled")
            return "Battery quiet mode is on."
        }
        if (lower == "quiet mode off" || lower == "battery quiet mode off" ||
            lower == "auto quiet mode off" || lower == "smart quiet mode off"
        ) {
            BatteryQuietMode.setEnabled(context, false)
            ActionHistoryStore.log(context, "Quiet mode", "disabled")
            return "Battery quiet mode is off."
        }

        // Volume percent command (records old value for Undo).
        Regex("(?i)^(?:set |change |turn )?volume (?:to )?(\\d{1,3})%?$").find(q)?.let { m ->
            val pct = m.groupValues[1].toInt().coerceIn(0, 100)
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val oldPct = am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
                val target = (max * pct + 50) / 100
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target.coerceIn(0, max), 0)
                UndoStack.push(context, UndoStack.Kind.VOLUME, oldPct.toString(), "volume to $oldPct%")
                ActionHistoryStore.log(context, "Volume", "set to $pct%")
                return "Volume set to $pct percent."
            }
        }

        // Flashlight on / off (records previous state for Undo).
        val flashOn = lower == "flashlight on" || lower == "torch on" ||
            lower == "turn on flashlight" || lower == "turn on the flashlight" || lower == "ilaw on"
        val flashOff = lower == "flashlight off" || lower == "torch off" ||
            lower == "turn off flashlight" || lower == "turn off the flashlight" || lower == "ilaw off"
        if (flashOn || flashOff) {
            return try {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                    ?: return "Flashlight is not available."
                val id = cm.cameraIdList.firstOrNull { camId ->
                    try {
                        cm.getCameraCharacteristics(camId)
                            .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    } catch (ignored: Exception) {
                        false
                    }
                } ?: return "No flashlight on this device."
                cm.setTorchMode(id, flashOn)
                UndoStack.push(
                    context,
                    UndoStack.Kind.TORCH,
                    if (flashOn) "off" else "on",
                    if (flashOn) "flashlight on" else "flashlight off"
                )
                ActionHistoryStore.log(context, "Flashlight", if (flashOn) "on" else "off")
                if (flashOn) "Flashlight is on." else "Flashlight is off."
            } catch (e: Exception) {
                "Flashlight needs camera permission. Open Maple once to grant it."
            }
        }

        // Alarm command (opens the system alarm clock with the time filled in).
        Regex("(?i)^(?:set )?(?:an? )?alarm (?:for |at )?(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?$")
            .find(q)?.let { m ->
                var hour = m.groupValues[1].toIntOrNull() ?: -1
                val minute = m.groupValues[2].toIntOrNull() ?: 0
                val amPm = m.groupValues[3].lowercase()
                if (amPm == "pm" && hour in 1..11) hour += 12
                if (amPm == "am" && hour == 12) hour = 0
                if (hour in 0..23 && minute in 0..59) {
                    return try {
                        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                            putExtra(AlarmClock.EXTRA_HOUR, hour)
                            putExtra(AlarmClock.EXTRA_MINUTES, minute)
                            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                        val timeText = "$hour:${if (minute < 10) "0$minute" else minute.toString()}"
                        ActionHistoryStore.log(context, "Alarm", "set for $timeText")
                        "Alarm set for $timeText."
                    } catch (e: Exception) {
                        "Could not set the alarm."
                    }
                }
            }

        // Timer command (local timer with cancel for Undo).
        Regex("(?i)^(?:set )?(?:a )?timer (?:for )?(\\d{1,3})\\s*(second|seconds|sec|secs|minute|minutes|min|mins)$")
            .find(q)?.let { m ->
                val amount = m.groupValues[1].toInt().coerceIn(1, 999)
                val isMin = m.groupValues[2].startsWith("m")
                val unit = if (isMin) "minute" else "second"
                val seconds = if (isMin) amount * 60 else amount
                val id = ReflexTimer.setTimer(context, seconds, "$amount $unit")
                UndoStack.push(context, UndoStack.Kind.TIMER, id, "timer $amount $unit")
                ActionHistoryStore.log(context, "Timer", "set for $amount $unit")
                return "Timer set for $amount ${if (amount == 1) unit else unit + "s"}."
            }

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

        // App operating shortcuts.
        Regex("(?i)^(?:play|search) (.+?) (?:on|in|sa) (?:youtube|yt)$").find(q)?.let { m ->
            val item = m.groupValues[1].trim()
            val ok = AppIntents.searchInApp(context, "YouTube", item)
            return if (ok) "Searching $item on YouTube." else "Couldn't open YouTube."
        }
        Regex("(?i)^(?:play|search) (.+?) (?:on|in|sa) (?:spotify)$").find(q)?.let { m ->
            val item = m.groupValues[1].trim()
            val ok = AppIntents.searchInApp(context, "Spotify", item)
            return if (ok) "Searching $item on Spotify." else "Couldn't open Spotify."
        }
        Regex("(?i)^(?:open (?:messenger )?chat (?:with |kay )?)(.+)$").find(q)?.let { m ->
            val name = m.groupValues[1].trim()
            val svc = AssistantAccessibilityService.instance
            AppIntents.openApp(context, "Messenger")
            kotlinx.coroutines.delay(1600)
            if (name.isNotEmpty()) svc?.clickByTextOrDesc(name)
            return "Opened Messenger chat with $name."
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
                val item = LongTermMemoryStore.upsert(context, "preferences", fact)
                if (item != null) {
                    UndoStack.push(context, UndoStack.Kind.NOTE, "${item.id}|$fact", "saved note")
                }
                ActionHistoryStore.log(context, "Memory", "saved note: ${fact.take(120)}")
                return "Got it, I'll remember that."
            }
        }

        return null
    }
}
