package com.example.myassistant

import android.content.Context
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import org.json.JSONArray
import org.json.JSONObject

// Instant Undo / Rewind: a tiny 5-step local undo stack.
object UndoStack {
    enum class Kind { MODE, VOLUME, TIMER, TORCH, NOTE }

    private const val PREFS = "maple_undo_prefs"
    private const val KEY_STACK = "undo_stack_json"
    private const val MAX_STEPS = 5

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load(context: Context): MutableList<JSONObject> {
        val out = ArrayList<JSONObject>()
        try {
            val arr = JSONArray(prefs(context).getString(KEY_STACK, "[]").orEmpty())
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out.add(it) }
        } catch (ignored: Exception) {
        }
        return out
    }

    private fun save(context: Context, list: List<JSONObject>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY_STACK, arr.toString()).apply()
    }

    @Synchronized
    fun push(context: Context, kind: Kind, data: String, label: String) {
        val list = load(context)
        list.add(JSONObject().put("k", kind.name).put("d", data).put("l", label))
        while (list.size > MAX_STEPS) list.removeAt(0)
        save(context, list)
    }

    @Synchronized
    fun undoLast(context: Context): String? {
        val list = load(context)
        while (list.isNotEmpty()) {
            val entry = list.removeAt(list.size - 1)
            save(context, list)
            val kind = entry.optString("k")
            val data = entry.optString("d")
            val label = entry.optString("l")
            val restored = restore(context, kind, data)
            if (restored) return "Undid: $label."
        }
        return null
    }

    private fun restore(context: Context, kind: String, data: String): Boolean {
        return try {
            when (kind) {
                Kind.MODE.name -> {
                    val parts = data.split("|")
                    val mode = MapleHudMode.from(parts.getOrNull(0))
                    val auto = parts.getOrNull(1) == "true"
                    val stealth = parts.getOrNull(2) == "true"
                    if (Autopilot.isEnabled(context) != auto) {
                        Autopilot.setEnabled(context, auto)
                    }
                    if (auto) {
                        MapleHudModeStore.setActive(context, MapleHudMode.AUTOPILOT)
                    } else {
                        ConversationManager.setStealthMode(context, stealth)
                        MapleHudModeStore.setActive(context, if (stealth) MapleHudMode.STEALTH else mode)
                    }
                    true
                }
                Kind.VOLUME.name -> {
                    val pct = data.toIntOrNull() ?: return false
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val target = (max * pct.coerceIn(0, 100) + 50) / 100
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target.coerceIn(0, max), 0)
                    true
                }
                Kind.TIMER.name -> ReflexTimer.cancel(data)
                Kind.TORCH.name -> {
                    val on = data == "on"
                    val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
                    val id = cm.cameraIdList.firstOrNull { camId ->
                        try {
                            cm.getCameraCharacteristics(camId)
                                .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                        } catch (ignored: Exception) {
                            false
                        }
                    } ?: return false
                    cm.setTorchMode(id, on)
                    true
                }
                Kind.NOTE.name -> {
                    val removedLong = LongTermMemoryStore.removeById(context, data)
                    val parts = data.split("|")
                    if (parts.size >= 2) {
                        MemoryStore.removeFact(context, parts[1])
                    }
                    removedLong
                }
                else -> false
            }
        } catch (ignored: Exception) {
            false
        }
    }
}
