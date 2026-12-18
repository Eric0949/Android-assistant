package com.example.myassistant

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent

object MediaControllerHelper {

    fun controlMedia(context: Context, action: String): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (action.lowercase().trim()) {
            "play" -> {
                dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY)
                "Sent play command."
            }
            "pause", "stop" -> {
                dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PAUSE)
                "Paused playback."
            }
            "toggle", "play_pause" -> {
                dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                "Toggled play/pause."
            }
            "next", "skip" -> {
                dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_NEXT)
                "Skipped to next track or video."
            }
            "previous", "back" -> {
                dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                "Went to previous track or video."
            }
            "volume_up", "louder" -> {
                audio.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_RAISE,
                    AudioManager.FLAG_SHOW_UI
                )
                "Increased media volume."
            }
            "volume_down", "quieter" -> {
                audio.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI
                )
                "Decreased media volume."
            }
            "mute" -> {
                audio.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_TOGGLE_MUTE,
                    AudioManager.FLAG_SHOW_UI
                )
                "Toggled mute."
            }
            else -> "Unknown media action: $action"
        }
    }

    private fun dispatchMediaKey(audio: AudioManager, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }
}
