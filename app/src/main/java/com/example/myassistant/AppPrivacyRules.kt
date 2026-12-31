package com.example.myassistant

import android.content.Context
import org.json.JSONObject

// Per-app privacy rules. Each app can be set to:
// ALLOW = normal Maple rules, ASK = confirm every action, NEVER = no screenshots or actions.
object AppPrivacyRules {
    const val RULE_ALLOW = "ALLOW"
    const val RULE_ASK = "ASK"
    const val RULE_NEVER = "NEVER"

    private const val PREFS = "maple_app_privacy_rules"
    private const val KEY_RULES = "rules_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun getAll(context: Context): Map<String, String> {
        val raw = prefs(context).getString(KEY_RULES, null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = obj.optString(k, RULE_ALLOW)
            }
            out
        } catch (ignored: Exception) {
            emptyMap()
        }
    }

    @Synchronized
    fun setRule(context: Context, packageName: String, rule: String) {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty()) return
        val map = LinkedHashMap(getAll(context))
        if (rule == RULE_ALLOW) map.remove(pkg) else map[pkg] = rule
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        prefs(context).edit().putString(KEY_RULES, obj.toString()).apply()
    }

    fun getRule(context: Context, packageName: String?): String {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty()) return RULE_ALLOW
        return getAll(context)[pkg] ?: RULE_ALLOW
    }

    fun isScreenshotBlocked(context: Context, packageName: String?): Boolean =
        getRule(context, packageName) == RULE_NEVER
}
