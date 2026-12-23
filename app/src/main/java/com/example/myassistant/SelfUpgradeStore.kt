package com.example.myassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Maple self-upgrade store.
// Maple can save its own behavior rules, and change its own voice, avatar,
// live HUD style, and live screen observe setting at runtime.
object SelfUpgradeStore {
    private const val PREFS = "maple_self_upgrade_prefs"
    private const val KEY_UPGRADES = "self_upgrades_json"
    private const val MAX_UPGRADES = 40
    private const val BACKUP_FILE = "maple_self_upgrades_backup.json"

    data class Upgrade(val title: String, val instruction: String, val updatedAt: Long)

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Backup file in app storage. It survives an APK update.
    private fun backupFile(context: Context): File? {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        if (!dir.exists()) dir.mkdirs()
        return File(dir, BACKUP_FILE)
    }

    // Restores self-upgrades when app data was reset but the backup file is still there.
    private fun ensureRestored(context: Context) {
        val p = prefs(context)
        if (p.contains(KEY_UPGRADES)) return
        val file = backupFile(context) ?: return
        if (!file.exists()) return
        try {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) return
            JSONArray(raw)
            p.edit().putString(KEY_UPGRADES, raw).apply()
        } catch (ignored: Exception) {
        }
    }

    fun list(context: Context): List<Upgrade> {
        ensureRestored(context)
        val raw = prefs(context).getString(KEY_UPGRADES, "[]").orEmpty()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<Upgrade>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val title = o.optString("title").trim()
                val instruction = o.optString("instruction").trim()
                if (title.isNotEmpty() && instruction.isNotEmpty()) {
                    out.add(Upgrade(title, instruction, o.optLong("updated_at", 0L)))
                }
            }
            out
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    private fun save(context: Context, items: List<Upgrade>) {
        val arr = JSONArray()
        for (u in items) {
            arr.put(
                JSONObject()
                    .put("title", u.title)
                    .put("instruction", u.instruction)
                    .put("updated_at", u.updatedAt)
            )
        }
        val raw = arr.toString()
        prefs(context).edit().putString(KEY_UPGRADES, raw).apply()
        try {
            backupFile(context)?.writeText(raw, Charsets.UTF_8)
        } catch (ignored: Exception) {
        }
    }

    fun upsert(context: Context, title: String, instruction: String): Upgrade? {
        val cleanTitle = title.trim().take(60)
        val cleanInstruction = instruction.trim().take(600)
        if (cleanTitle.isEmpty() || cleanInstruction.isEmpty()) return null
        val current = list(context).toMutableList()
        val upgrade = Upgrade(cleanTitle, cleanInstruction, System.currentTimeMillis())
        val idx = current.indexOfFirst { it.title.equals(cleanTitle, ignoreCase = true) }
        if (idx >= 0) {
            current[idx] = upgrade
        } else {
            current.add(upgrade)
        }
        while (current.size > MAX_UPGRADES) current.removeAt(0)
        save(context, current)
        return upgrade
    }

    fun remove(context: Context, title: String): Boolean {
        val key = title.trim()
        if (key.isEmpty()) return false
        val current = list(context)
        val updated = current.filterNot {
            it.title.equals(key, ignoreCase = true) || it.title.contains(key, ignoreCase = true)
        }
        if (updated.size == current.size) return false
        save(context, updated)
        return true
    }

    fun clear(context: Context) {
        save(context, emptyList())
    }

    // Injected into the live session and text chat system prompts.
    fun buildPromptBlock(context: Context): String {
        val items = list(context)
        if (items.isEmpty()) return ""
        val sb = StringBuilder("Self-upgrades (rules Maple wrote for itself; always follow them): ")
        for (u in items) {
            sb.append("[").append(u.title).append("] ").append(u.instruction).append(" ")
        }
        return sb.toString()
    }

    fun applyPersonaSetting(context: Context, setting: String, value: String): String {
        val v = value.trim()
        if (v.isEmpty()) return "No value given."
        return when (setting.lowercase().trim()) {
            "voice" -> {
                val style = MapleVoiceStyle.entries.firstOrNull {
                    it.id.equals(v, true) ||
                        it.label.contains(v, true) ||
                        it.geminiVoiceName.equals(v, true)
                } ?: return "Unknown voice: $v. Options: ${
                    MapleVoiceStyle.entries.joinToString(", ") { it.label }
                }"
                MaplePersonaStore.setVoice(context, style)
                "Voice upgraded to ${style.label}."
            }
            "avatar" -> {
                val style = MapleAvatarStyle.entries.firstOrNull {
                    it.id.equals(v, true) || it.label.contains(v, true)
                } ?: return "Unknown avatar: $v. Options: ${
                    MapleAvatarStyle.entries.joinToString(", ") { it.label }
                }"
                MaplePersonaStore.setAvatar(context, style)
                "Avatar upgraded to ${style.label}."
            }
            "hud", "live_hud", "hud_style" -> {
                val style = MapleLiveHudStyle.entries.firstOrNull {
                    it.id.equals(v, true) || it.label.contains(v, true)
                } ?: return "Unknown HUD style: $v. Options: ${
                    MapleLiveHudStyle.entries.joinToString(", ") { it.label }
                }"
                MaplePersonaStore.setLiveHud(context, style)
                "Live HUD upgraded to ${style.label}."
            }
            else -> "Unknown setting: $setting. Use voice, avatar, or hud."
        }
    }
}
