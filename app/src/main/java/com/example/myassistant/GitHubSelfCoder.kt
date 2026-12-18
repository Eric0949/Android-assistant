package com.example.myassistant

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object GitHubSelfCoder {
    private const val PREFS = "github_coder_prefs"

    fun saveConfig(context: Context, repo: String, token: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("repo", repo.trim().trim('/'))
            .putString("token", token.trim())
            .apply()
    }

    fun getRepo(context: Context): String = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("repo", "") ?: ""
    fun getToken(context: Context): String = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("token", "") ?: ""

    suspend fun proposeCodeUpgrade(context: Context, filePath: String, newContent: String, summary: String): String = withContext(Dispatchers.IO) {
        val repo = getRepo(context)
        val token = getToken(context)
        if (repo.isBlank() || token.isBlank()) return@withContext "Add your GitHub repo and token in GitHub Settings first."

        val apiBase = "https://" + "https://github.com"
        val cleanPath = filePath.trimStart('/')
        try {
            val mainRef = req("$apiBase/git/ref/heads/main", "GET", token, null)
                ?: req("$apiBase/git/ref/heads/master", "GET", token, null)
                ?: return@withContext "Could not access GitHub repo $repo."
            val baseSha = mainRef.getJSONObject("object").getString("sha")

            val branch = "ai-upgrade-${System.currentTimeMillis() / 1000}"
            req("$apiBase/git/refs", "POST", token, JSONObject().put("ref", "refs/heads/$branch").put("sha", baseSha))
                ?: return@withContext "Failed to create branch $branch."

            val existing = req("$apiBase/contents/$cleanPath?ref=$branch", "GET", token, null)
            val oldSha = existing?.optString("sha")?.takeIf { it.isNotEmpty() }

            val body = JSONObject()
                .put("message", summary.ifBlank { "AI self-upgrade: $cleanPath" })
                .put("content", Base64.encodeToString(newContent.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                .put("branch", branch)
            if (oldSha != null) body.put("sha", oldSha)

            req("$apiBase/contents/$cleanPath", "PUT", token, body) ?: return@withContext "Failed to commit $cleanPath."
            "Pushed self-upgrade to branch $branch ($cleanPath). Merge it on GitHub to build the new APK."
        } catch (e: Exception) {
            "GitHub error: ${e.message ?: "Unknown"}"
        }
    }

    private fun req(urlStr: String, method: String, token: String, payload: JSONObject?): JSONObject? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 15000
                readTimeout = 20000
                if (payload != null) doOutput = true
            }
            if (payload != null) conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 200..299 && text.isNotBlank()) JSONObject(text) else null
        } catch (_: Exception) { null }
    }
}
