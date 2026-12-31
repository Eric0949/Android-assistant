package com.example.myassistant

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class WebAiConfig(
    val enabled: Boolean = true,
    val siteUrl: String = WebAiBridge.DEFAULT_URL,
    val summarizeReply: Boolean = true
)

data class WebAiResult(
    val ok: Boolean,
    val reply: String,
    val images: List<Bitmap> = emptyList(),
    val videos: List<String> = emptyList(),
    val fromCache: Boolean = false
)

object WebAiBridge {
    private const val PREFS = "maple_web_ai_prefs"
    private const val KEY_ENABLED = "web_ai_enabled"
    private const val KEY_URL = "web_ai_url"
    private const val KEY_SUMMARIZE = "web_ai_summarize"
    private const val KEY_REPLY_CACHE = "reply_cache_json"
    private const val MAX_CACHED_REPLIES = 25

    const val DEFAULT_URL = "https://gemini.google.com/app"
    private const val MOBILE_CHROME_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private data class JsEvalResult(val ok: Boolean, val value: String)
    private data class AssistantSnapshot(
        val count: Int,
        val text: String,
        val busy: Boolean,
        val body: String = "",
        val parts: List<String> = emptyList()
    )

    private val cookieExecutor = Executors.newSingleThreadExecutor()
    private const val ASK_TIMEOUT_MS = 90_000L
    // Only one prompt may use the Web AI page at a time.
    private val askMutex = Mutex()
    // Number of prompts sent in the current web chat. A long thread is reset.
    private var loadedTurns = 0
    private const val MAX_TURNS_PER_CHAT = 10

    @Volatile
    private var hostActivityRef: java.lang.ref.WeakReference<Activity>? = null
    @Volatile
    private var attachedWindow: String? = null
    @Volatile
    private var sharedWebView: WebView? = null
    @Volatile
    private var sharedShopWebView: WebView? = null
    @Volatile
    private var shopPageReady: Boolean = false
    private val shopMutex = Mutex()
    @Volatile
    private var lastLoadedConfigUrl: String = ""
    @Volatile
    private var pageReady: Boolean = false
    @Volatile
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    @Volatile
    private var externalFilePicker: ((String) -> Boolean)? = null
    @Volatile
    var lastLoadError: String = ""

    // --- File Chooser & Config ---

    fun registerHostActivity(activity: Activity?) {
        hostActivityRef = activity?.let { java.lang.ref.WeakReference(it) }
    }

    fun registerFilePicker(launcher: ((mimeType: String) -> Boolean)?) {
        externalFilePicker = launcher
    }

    fun deliverFileChooserResult(uris: Array<Uri>?) {
        val cb = filePathCallback
        filePathCallback = null
        cb?.onReceiveValue(uris)
    }

    fun normalizeUrl(rawInput: String): String {
        val cleaned = rawInput.trim().replace(Regex("\\s+"), "").trimEnd('/')
        val lower = cleaned.lowercase()
        val legacyGoogleHosts = setOf(
            "",
            "google.com",
            "www.google.com",
            "http://google.com",
            "https://google.com",
            "http://www.google.com",
            "https://www.google.com"
        )
        if (lower in legacyGoogleHosts) {
            return DEFAULT_URL
        }
        return when {
            cleaned.startsWith("http://", ignoreCase = true) ||
                cleaned.startsWith("https://", ignoreCase = true) -> cleaned
            else -> "https://$cleaned"
        }
    }

    fun loadConfig(context: Context): WebAiConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_URL, DEFAULT_URL).orEmpty()
        val normalized = normalizeUrl(stored)
        if (stored != normalized || !prefs.contains(KEY_ENABLED)) {
            prefs.edit()
                .putString(KEY_URL, normalized)
                .putBoolean(KEY_ENABLED, prefs.getBoolean(KEY_ENABLED, true))
                .apply()
        }
        return WebAiConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            siteUrl = normalized,
            summarizeReply = prefs.getBoolean(KEY_SUMMARIZE, true)
        )
    }

    fun saveConfig(context: Context, config: WebAiConfig) {
        val normalized = normalizeUrl(config.siteUrl)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_URL, normalized)
            .putBoolean(KEY_SUMMARIZE, config.summarizeReply)
            .apply()
        if (normalized != lastLoadedConfigUrl) {
            lastLoadedConfigUrl = normalized
            pageReady = false
            lastLoadError = ""
            sharedWebView?.post {
                sharedWebView?.loadUrl(normalized)
            }
        }
    }

    // --- Offline Reply Cache (25 entries) & Popup Visibility ---

    // Popups stay hidden in STEALTH and SILENT modes.
    fun isPopupHidden(): Boolean {
        if (GeminiLiveClient.isStealthActive()) return true
        val behavior = MaplePersonaStore.getActiveModeBehavior()
        return behavior.hideMessagePreviews || behavior.muteVoice
    }

    @Synchronized
    fun cacheReply(context: Context, query: String, reply: String) {
        val q = query.trim().take(200)
        val r = reply.trim().take(1500)
        if (q.length < 2 || r.isEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = try {
            JSONArray(prefs.getString(KEY_REPLY_CACHE, "[]").orEmpty())
        } catch (ignored: Exception) {
            JSONArray()
        }
        val out = JSONArray()
        out.put(JSONObject().put("q", q).put("r", r).put("t", System.currentTimeMillis()))
        var kept = 1
        for (i in 0 until old.length()) {
            if (kept >= MAX_CACHED_REPLIES) break
            val obj = old.optJSONObject(i) ?: continue
            if (obj.optString("q").trim().equals(q, ignoreCase = true)) continue
            out.put(obj)
            kept++
        }
        prefs.edit().putString(KEY_REPLY_CACHE, out.toString()).apply()
    }

    // Keyword-overlap match for words >= 3 chars. Newest entries win ties.
    @Synchronized
    fun lookupCachedReply(context: Context, query: String): String {
        val clean = query.trim()
        if (clean.length < 3) return ""
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(prefs.getString(KEY_REPLY_CACHE, "[]").orEmpty())
        } catch (ignored: Exception) {
            return ""
        }
        val tokens = Regex("[a-zA-Z0-9]+").findAll(clean.lowercase())
            .map { it.value }.filter { it.length >= 3 }.toSet()
        if (tokens.isEmpty()) return ""
        var best = ""
        var bestScore = Int.MIN_VALUE
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val cq = obj.optString("q").lowercase()
            val cr = obj.optString("r")
            if (cq.isBlank() || cr.isBlank()) continue
            val ct = Regex("[a-zA-Z0-9]+").findAll(cq)
                .map { it.value }.filter { it.length >= 3 }.toSet()
            if (ct.isEmpty()) continue
            val overlap = tokens.count { it in ct }
            val needed = if (tokens.size == 1 || ct.size == 1) 1 else minOf(2, ct.size)
            if (overlap >= needed) {
                val score = overlap * 10 - kotlin.math.abs(ct.size - tokens.size)
                if (score > bestScore) {
                    bestScore = score
                    best = cr
                }
            }
        }
        return best
    }

    // Exact-match cache lookup: only returns a reply when a cached query is identical
    // (case-insensitive) to the new query. This keeps answers accurate while
    // making repeated questions instant.
    @Synchronized
    fun lookupCachedReplyExact(context: Context, query: String): String {
        val clean = query.trim()
        if (clean.length < 2) return ""
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(prefs.getString(KEY_REPLY_CACHE, "[]").orEmpty())
        } catch (ignored: Exception) {
            return ""
        }
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val cq = obj.optString("q").trim()
            val cr = obj.optString("r")
            if (cq.equals(clean, ignoreCase = true) && cr.isNotBlank()) {
                return cr
            }
        }
        return ""
    }

    @Synchronized
    fun clearReplyCache(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_REPLY_CACHE)
            .apply()
    }

    // --- WebView Lifecycle ---

    // Only the configured site and Gemini may use the avatar JS bridge.
    private fun isAvatarAllowedHost(host: String, allowedHost: String): Boolean {
        if (host.isBlank()) return false
        if (host == "gemini.google.com") return true
        return allowedHost.isNotBlank() && (host == allowedHost || host.endsWith(".$allowedHost"))
    }

    private fun hostOf(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            Uri.parse(url).host?.lowercase().orEmpty()
        } catch (ignored: Exception) {
            ""
        }
    }

    // Destroy the hidden WebViews and free native memory.
    fun destroyWebViews() {
        val wv = sharedWebView
        val shop = sharedShopWebView
        sharedWebView = null
        sharedShopWebView = null
        shopPageReady = false
        pageReady = false
        lastLoadedConfigUrl = ""
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                wv?.removeJavascriptInterface("MapleAvatarNative")
                (wv?.parent as? ViewGroup)?.removeView(wv)
                wv?.destroy()
            } catch (ignored: Exception) {
            }
            try {
                (shop?.parent as? ViewGroup)?.removeView(shop)
                shop?.destroy()
            } catch (ignored: Exception) {
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreateWebView(context: Context): WebView {
        val appCtx = context.applicationContext
        val target = loadConfig(appCtx).siteUrl
        sharedWebView?.let { existing ->
            if (target != lastLoadedConfigUrl) {
                lastLoadedConfigUrl = target
                pageReady = false
                lastLoadError = ""
                existing.post { existing.loadUrl(target) }
            }
            return existing
        }

        val allowedHost = hostOf(target)
        var avatarBridgeAttached = false
        val wv = WebView(appCtx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.loadsImagesAutomatically = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.userAgentString = MOBILE_CHROME_UA

            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                    if (scheme != "http" && scheme != "https") {
                        return true
                    }
                    lastLoadError = ""
                    return false
                }

                override fun onPageStarted(
                    view: WebView?,
                    url: String?,
                    favicon: Bitmap?
                ) {
                    pageReady = false
                    lastLoadError = ""
                    if (!isAvatarAllowedHost(hostOf(url), allowedHost) && avatarBridgeAttached) {
                        try {
                            view?.removeJavascriptInterface("MapleAvatarNative")
                        } catch (ignored: Exception) {
                        }
                        avatarBridgeAttached = false
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    pageReady = true
                    cookieExecutor.execute {
                        try {
                            CookieManager.getInstance().flush()
                        } catch (ignored: Exception) {
                        }
                    }
                    if (view != null && isAvatarAllowedHost(hostOf(url), allowedHost)) {
                        if (!avatarBridgeAttached) {
                            AIAvatar.attachToWebView(view)
                            avatarBridgeAttached = true
                        }
                        AIAvatar.injectJsWrapper(view)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        val desc = error?.description?.toString().orEmpty()
                        val failing = request.url?.toString().orEmpty()
                        lastLoadError = "$desc ($failing)"
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    callback: ValueCallback<Array<Uri>>?,
                    params: FileChooserParams?
                ): Boolean {
                    filePathCallback?.onReceiveValue(null)
                    if (callback == null) return false
                    val mime = params?.acceptTypes
                        ?.firstOrNull { it.isNotBlank() }
                        ?: "*/*"
                    val launched = externalFilePicker?.invoke(mime) == true
                    if (launched) {
                        filePathCallback = callback
                        return true
                    }
                    callback.onReceiveValue(null)
                    filePathCallback = null
                    return false
                }
            }
        }
        lastLoadedConfigUrl = target
        pageReady = false
        wv.loadUrl(target)
        sharedWebView = wv
        return wv
    }

    // Attach the WebView to the real activity window so layout, innerText and
    // input events work even when the Web AI settings dialog is closed.
    private fun attachToActivityWindow(context: Context, wv: WebView): Boolean {
        if (wv.isAttachedToWindow) return true
        return try {
            var ctx: Context? = context
            while (ctx is ContextWrapper && ctx !is Activity) {
                ctx = ctx.baseContext
            }
            val host = hostActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
            val activity = (ctx as? Activity) ?: host ?: return false
            val decor = activity.window?.decorView as? ViewGroup ?: return false
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.alpha = 0f
            wv.isClickable = false
            wv.isFocusable = false
            wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            decor.addView(wv, 0, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
            attachedWindow = "activity"
            true
        } catch (ignored: Exception) {
            false
        }
    }

    // Attach the WebView to an invisible overlay window so the bridge also works
    // when the Maple chat activity is closed (for example during live voice).
    private fun attachToOverlayWindow(context: Context, wv: WebView): Boolean {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(appCtx)) return false
        return try {
            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.alpha = 0f
            wv.isClickable = false
            wv.isFocusable = false
            wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val dm = appCtx.resources.displayMetrics
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val lp = WindowManager.LayoutParams(
                dm.widthPixels.coerceAtLeast(1),
                dm.heightPixels.coerceAtLeast(1),
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            wm.addView(wv, lp)
            attachedWindow = "overlay"
            true
        } catch (e: Exception) {
            false
        }
    }

    fun restoreWebViewForDialog(wv: WebView) {
        wv.alpha = 1f
        wv.isClickable = true
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true
        wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        wv.requestFocus()
    }

    // Remove the WebView from any window before the settings dialog shows it.
    fun prepareForDialog(context: Context, wv: WebView) {
        detachFromWindow(context, wv)
    }

    private fun detachFromWindow(context: Context, wv: WebView) {
        val where = attachedWindow
        attachedWindow = null
        if (where == "overlay") {
            try {
                val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                wm.removeView(wv)
            } catch (ignored: Exception) {
            }
            return
        }
        try {
            (wv.parent as? ViewGroup)?.removeView(wv)
        } catch (ignored: Exception) {
        }
    }

    fun reloadConfiguredUrl(context: Context) {
        lastLoadError = ""
        pageReady = false
        val target = loadConfig(context).siteUrl
        lastLoadedConfigUrl = target
        val view = getOrCreateWebView(context)
        view.post { view.loadUrl(target) }
    }

    // --- Agent Prompting & Polling ---

    // Show the Maple chat screen so the user can see the search result.
    private fun bringChatToFront(context: Context) {
        if (isPopupHidden()) return
        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    suspend fun askWebsiteAgent(
        context: Context,
        prompt: String,
        jpegBytes: ByteArray? = null,
        onProgress: (String) -> Unit = {},
        showPopup: Boolean = true,
        popupTitle: String = "Searching the web",
        onPartial: (String) -> Unit = {}
    ): WebAiResult = coroutineScope {
        val popup = showPopup && !isPopupHidden()
        val progress: (String) -> Unit = { msg ->
            onProgress(msg)
            if (popup) SearchPopup.status(msg)
        }
        if (popup) SearchPopup.start(context, popupTitle, prompt.take(140))
        // Tell the user when an earlier Web AI task is still holding the page.
        val lockHeld = AtomicBoolean(false)
        val waitNotice = launch {
            delay(1000L)
            if (!lockHeld.get()) progress("Waiting for previous Web AI task...")
        }
        val result = try {
            askMutex.withLock {
                lockHeld.set(true)
                waitNotice.cancel()
                withTimeoutOrNull(ASK_TIMEOUT_MS) {
                    askWebsiteAgentLocked(context, prompt, jpegBytes, progress, onPartial)
                } ?: WebAiResult(false, "Web AI took too long. Try the search again.")
            }
        } catch (e: Exception) {
            WebAiResult(false, "Web AI bridge error: ${e.message ?: "unknown error"}")
        } finally {
            waitNotice.cancel()
        }
        if (result.ok && result.reply.isNotBlank()) {
            cacheReply(context, prompt, result.reply)
        }
        if (popup) finishSearchPopup(context, prompt, result, popupTitle)
        result
    }

    // Fill the floating popup with the search reply and the first web link.
    private fun finishSearchPopup(context: Context, query: String, res: WebAiResult, label: String) {
        if (res.ok && res.reply.isNotBlank()) {
            val rawLink = RichMediaHelper.extractLinksFromReply(query, res.reply).firstOrNull()?.url
            // ScamShield check before the popup fetches a preview or offers OPEN LINK.
            var reply = res.reply
            var link: String? = rawLink
            if (!rawLink.isNullOrBlank()) {
                val check = ScamShield.scanText(rawLink)
                if (check.level == ScamShield.LEVEL_HIGH_RISK) {
                    link = null
                    reply = reply.trimEnd() + "\n\n" + ScamShield.format(check)
                }
            }
            SearchPopup.finish(context, "$label - result", reply, link)
        } else {
            SearchPopup.finish(
                context,
                "$label - failed",
                res.reply.ifBlank { "Could not get a reply. Try again." },
                null
            )
        }
    }

    private suspend fun askWebsiteAgentLocked(
        context: Context,
        prompt: String,
        jpegBytes: ByteArray?,
        onProgress: (String) -> Unit,
        onPartial: (String) -> Unit = {}
    ): WebAiResult {
        val cfg = loadConfig(context)
        var attachedByBridge = false
        var attachedOk = false
        val wv = withContext(Dispatchers.Main) {
            val view = getOrCreateWebView(context)
            if (!view.isAttachedToWindow) {
                // Use the hidden overlay when Maple chat is not in front.
                // This keeps the user's current app open.
                val host = hostActivityRef?.get()
                val hostFocused = host != null && !host.isFinishing && !host.isDestroyed && host.hasWindowFocus()
                attachedByBridge = if (hostFocused) {
                    attachToActivityWindow(context, view)
                } else {
                    attachToOverlayWindow(context, view)
                }
                if (!attachedByBridge || !view.isAttachedToWindow) {
                    attachedByBridge = attachToActivityWindow(context, view)
                }
            }
            attachedOk = view.isAttachedToWindow || attachedByBridge
            val current = view.url.orEmpty()
            if (isUnexpectedUrl(current, cfg.siteUrl) || lastLoadError.isNotBlank()) {
                lastLoadedConfigUrl = cfg.siteUrl
                pageReady = false
                lastLoadError = ""
                loadedTurns = 0
                view.loadUrl(cfg.siteUrl)
            } else if (loadedTurns >= MAX_TURNS_PER_CHAT) {
                // Fresh chat: a short thread stays fast and replies are easier to match.
                // Clear the thread in the page first. A full reload costs up to 25 seconds.
                loadedTurns = 0
                val cleared = evalJs(view, clearThreadJs())
                if (!cleared.ok || cleared.value != "CLICKED") {
                    pageReady = false
                    lastLoadError = ""
                    loadedTurns = 0
                    view.loadUrl(cfg.siteUrl)
                }
            }
            view.onResume()
            view.resumeTimers()
            view
        }
        suspend fun release() {
            if (attachedByBridge) {
                withContext(NonCancellable + Dispatchers.Main) { detachFromWindow(context, wv) }
            }
        }
        if (!attachedOk) {
            release()
            return WebAiResult(false, "Web AI window is not available. Allow Display over other apps, or open Maple chat, then try again.")
        }
        if (attachedByBridge) delay(300L)
        try {
            return askWebsiteAgentInner(context, prompt, jpegBytes, cfg, wv, onProgress, onPartial)
        } finally {
            release()
        }
    }

    // Search helper: send the query to the Web AI page and return null when it fails.
    suspend fun trySearch(
        context: Context,
        query: String,
        onProgress: (String) -> Unit = {},
        popupTitle: String = "Searching the web"
    ): WebAiResult? {
        val res = askWebsiteAgent(context, query, null, onProgress, popupTitle = popupTitle)
        return if (res.ok && res.reply.isNotBlank()) res else null
    }

    // Ask Web AI with a compact local context header (time, battery, weather, mode, notes, unread, screen).
    suspend fun askWithContext(
        context: Context,
        userPrompt: String,
        jpegBytes: ByteArray? = null,
        screenContext: String = "",
        onProgress: (String) -> Unit = {},
        showPopup: Boolean = true,
        popupTitle: String = "Searching the web"
    ): WebAiResult {
        val header = buildString {
            append("[Maple context]\n")
            append("Time: ")
                .append(java.text.SimpleDateFormat("EEE, MMM d, h:mm a", java.util.Locale.US).format(java.util.Date()))
                .append("\n")
            append("Battery: ").append(OfflineCommandEngine.getBatteryStatus(context)).append("\n")
            val weather = ContextBriefingManager.getCachedWeatherSummary(context)
            if (weather.isNotBlank()) {
                append("Weather (").append(ContextBriefingManager.DEFAULT_CITY).append("): ")
                    .append(weather).append("\n")
            }
            val behavior = MaplePersonaStore.getActiveModeBehavior()
            append("HUD mode: ").append(AIAvatar.hudMode.label)
            if (behavior.muteVoice) append(" (muted: reply in short text only)")
            if (behavior.hideMessagePreviews) append(" (stealth: ultra-brief and discreet, no previews)")
            append(". Voice: ").append(MaplePersonaStore.buildVoiceStylePrompt(context)).append("\n")
            val notes = LongTermMemoryStore.getAll(context)
                .sortedByDescending { it.updatedAt }
                .map { it.text }
                .take(4)
            if (notes.isNotEmpty()) {
                append("Saved notes: ").append(notes.joinToString(" | ").take(600)).append("\n")
            }
            // Only the top 2-3 relevant vault memories go into the prompt.
            val vault = MemoryVault.buildPromptBlock(context, userPrompt, 3)
            if (vault.isNotBlank()) append(vault).append("\n")
            val unread = ContextBriefingManager.recentMessages(context, 4)
            if (unread.isNotEmpty()) {
                append("Unread messages: ")
                    .append(unread.joinToString(" | ") {
                        "${it.appName} from ${it.sender}: ${it.message.take(80)}"
                    })
                    .append("\n")
            }
            val screen = screenContext.trim().take(900)
            if (screen.isNotBlank()) append("Screen: ").append(screen).append("\n")
            append("[End context]\n\n")
        }
        val result = askWebsiteAgent(
            context = context,
            prompt = header + userPrompt,
            jpegBytes = jpegBytes,
            onProgress = onProgress,
            showPopup = showPopup,
            popupTitle = popupTitle
        )
        if (result.ok && result.reply.isNotBlank()) {
            cacheReply(context, userPrompt, result.reply)
        }
        return result
    }

    // --- Shop Browsing (Shopee, Lazada, TikTok Shop) ---

    private data class ShopHit(val title: String, val price: String, val url: String)

    // Browse the shopping sites in a hidden WebView and return the price and product link.
    suspend fun checkShopPrice(
        context: Context,
        product: String,
        store: String = "",
        onProgress: (String) -> Unit = {}
    ): WebAiResult = shopMutex.withLock {
        val query = product.trim()
        if (query.isEmpty()) return@withLock WebAiResult(false, "No product name provided.")
        val popup = !isPopupHidden()
        val progress: (String) -> Unit = { msg ->
            onProgress(msg)
            if (popup) SearchPopup.status(msg)
        }
        if (popup) {
            SearchPopup.start(
                context,
                "Checking prices",
                "Looking for \"$query\" on Shopee, Lazada, TikTok Shop..."
            )
        }
        fun done(res: WebAiResult): WebAiResult {
            if (res.ok && res.reply.isNotBlank()) {
                cacheReply(context, query, res.reply)
            }
            if (popup) finishSearchPopup(context, query, res, "Price check")
            return res
        }
        val storeChoice = store.trim().lowercase()
        val stores = when {
            storeChoice.contains("shopee") -> listOf("Shopee")
            storeChoice.contains("lazada") -> listOf("Lazada")
            storeChoice.contains("tiktok") -> listOf("TikTok Shop")
            else -> listOf("Shopee", "Lazada", "TikTok Shop")
        }
        val fromStores = try {
            withTimeoutOrNull(60_000L) { tryShopStores(context, query, stores, progress) }
        } catch (e: Exception) {
            WebAiResult(false, "Shop browser error: ${e.message ?: "unknown error"}")
        }
        if (fromStores != null && fromStores.ok && fromStores.reply.isNotBlank()) {
            return@withLock done(fromStores)
        }
        // Fallback: ask Web AI for the price and link when the shop pages block the browser.
        if (loadConfig(context).enabled) {
            val prompt = "What is the current price in PHP of \"$query\" on Shopee or Lazada Philippines? " +
                "Reply with the price and the product link."
            val web = try {
                withTimeoutOrNull(ASK_TIMEOUT_MS) {
                    askWebsiteAgent(context, prompt, null, progress, showPopup = false)
                }
            } catch (e: Exception) {
                null
            }
            if (web != null && web.ok && web.reply.isNotBlank()) return@withLock done(web)
        }
        return@withLock done(
            fromStores
                ?: WebAiResult(false, "Could not read prices from Shopee, Lazada, or TikTok Shop. Try again.")
        )
    }

    private suspend fun tryShopStores(
        context: Context,
        query: String,
        stores: List<String>,
        onProgress: (String) -> Unit
    ): WebAiResult {
        var attachedWhere: String? = null
        val wv = withContext(Dispatchers.Main) {
            val view = getOrCreateShopWebView(context)
            if (!view.isAttachedToWindow) {
                val host = hostActivityRef?.get()
                val hostFocused = host != null && !host.isFinishing && !host.isDestroyed && host.hasWindowFocus()
                attachedWhere = if (hostFocused) {
                    attachShopToActivity(context, view)
                } else {
                    attachShopToOverlay(context, view)
                }
                if (attachedWhere == null && !view.isAttachedToWindow) {
                    attachedWhere = attachShopToActivity(context, view)
                }
            }
            view
        }
        if (!wv.isAttachedToWindow && attachedWhere == null) {
            return WebAiResult(false, "Shop browser window is not available. Allow Display over other apps, or open Maple chat, then try again.")
        }
        if (attachedWhere != null) delay(300L)
        try {
            for (storeName in stores) {
                if (CommandCancel.isCancelled()) break
                onProgress("Checking $storeName...")
                val hits = readStoreHits(wv, storeName, query)
                if (hits.isNotEmpty()) {
                    val lines = hits.take(3).joinToString("\n") { hit ->
                        "• ${hit.title} — ${hit.price}\n  ${hit.url}"
                    }
                    val reply = "Price for $query on $storeName:\n$lines\nPrices can change. Tap the link to open the product page."
                    return WebAiResult(true, reply)
                }
            }
            return WebAiResult(false, "No product price found on ${stores.joinToString(", ")}.")
        } finally {
            val where = attachedWhere
            if (where != null) {
                withContext(NonCancellable + Dispatchers.Main) { detachShopView(context, wv, where) }
            }
        }
    }

    private suspend fun readStoreHits(wv: WebView, storeName: String, query: String): List<ShopHit> {
        val url = when (storeName) {
            "Shopee" -> "https://shopee.ph/search?keyword=${Uri.encode(query)}"
            "Lazada" -> "https://www.lazada.com.ph/catalog/?q=${Uri.encode(query)}"
            else -> "https://www.tiktok.com/shop/search?q=${Uri.encode(query)}"
        }
        withContext(Dispatchers.Main) {
            shopPageReady = false
            wv.loadUrl(url)
        }
        var waited = 0
        while (!shopPageReady && waited < 16) {
            if (CommandCancel.isCancelled()) return emptyList()
            delay(500L)
            waited++
        }
        // Product cards render after the page load event, so poll for a while.
        repeat(12) {
            if (CommandCancel.isCancelled()) return emptyList()
            val res = evalJs(wv, shopExtractJs())
            if (res.ok && res.value.isNotBlank() && res.value != "[]") {
                val hits = parseShopHits(res.value, query, storeName)
                if (hits.isNotEmpty()) return hits
            }
            delay(600L)
        }
        return emptyList()
    }

    private fun parseShopHits(raw: String, query: String, storeName: String): List<ShopHit> {
        val hits = ArrayList<ShopHit>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                var title = obj.optString("title").trim()
                val price = obj.optString("price").trim()
                val url = obj.optString("url").trim()
                if (price.isEmpty() || url.isEmpty()) continue
                if (title.isEmpty()) title = "$query ($storeName)"
                hits.add(ShopHit(title.replace(Regex("\\s+"), " ").take(100), price, url))
                if (hits.size >= 3) break
            }
        } catch (ignored: Exception) {
        }
        return hits
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun getOrCreateShopWebView(context: Context): WebView {
        sharedShopWebView?.let { return it }
        val appCtx = context.applicationContext
        val wv = WebView(appCtx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.userAgentString = MOBILE_CHROME_UA
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                    return scheme != "http" && scheme != "https"
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    shopPageReady = false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    shopPageReady = true
                    cookieExecutor.execute {
                        try {
                            CookieManager.getInstance().flush()
                        } catch (ignored: Exception) {
                        }
                    }
                }
            }
        }
        sharedShopWebView = wv
        return wv
    }

    private fun attachShopToActivity(context: Context, wv: WebView): String? {
        if (wv.isAttachedToWindow) return null
        return try {
            var ctx: Context? = context
            while (ctx is ContextWrapper && ctx !is Activity) {
                ctx = ctx.baseContext
            }
            val host = hostActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
            val activity = (ctx as? Activity) ?: host ?: return null
            val decor = activity.window?.decorView as? ViewGroup ?: return null
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.alpha = 0f
            wv.isClickable = false
            wv.isFocusable = false
            wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            decor.addView(wv, 0, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
            "activity"
        } catch (ignored: Exception) {
            null
        }
    }

    private fun attachShopToOverlay(context: Context, wv: WebView): String? {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(appCtx)) return null
        return try {
            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.alpha = 0f
            wv.isClickable = false
            wv.isFocusable = false
            wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val dm = appCtx.resources.displayMetrics
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val lp = WindowManager.LayoutParams(
                dm.widthPixels.coerceAtLeast(1),
                dm.heightPixels.coerceAtLeast(1),
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            wm.addView(wv, lp)
            "overlay"
        } catch (ignored: Exception) {
            null
        }
    }

    private fun detachShopView(context: Context, wv: WebView, where: String) {
        if (where == "overlay") {
            try {
                val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                wm.removeView(wv)
            } catch (ignored: Exception) {
            }
            return
        }
        try {
            (wv.parent as? ViewGroup)?.removeView(wv)
        } catch (ignored: Exception) {
        }
    }

    private fun shopExtractJs(): String = """
        (function() {
            try {
                var priceRe = /(?:₱|PHP|Php|php)\s?[\d][\d,.]*/;
                var anchors = document.querySelectorAll('a[href]');
                var out = [];
                var seen = {};
                for (var i = 0; i < anchors.length && out.length < 12; i++) {
                    var a = anchors[i];
                    var href = a.href || '';
                    if (!/^https?:/i.test(href)) continue;
                    var isProduct = /-i\.\d+\.\d+/.test(href) || /-i\d{4,}/.test(href) ||
                        /\/products?\//.test(href) || /\/shop\/p\//.test(href) || /\/view\/product\//.test(href);
                    if (!isProduct) continue;
                    if (seen[href]) continue;
                    var text = '';
                    var card = a;
                    for (var up = 0; up < 5 && card; up++) {
                        var t = (card.innerText || card.textContent || '').trim();
                        if (t.length > 400) break;
                        text = t;
                        if (priceRe.test(t)) break;
                        card = card.parentElement;
                    }
                    if (!priceRe.test(text)) continue;
                    var pm = text.match(priceRe);
                    var price = pm ? pm[0] : '';
                    var title = '';
                    var box = card || a;
                    var img = box.querySelector ? box.querySelector('img') : null;
                    if (img && img.alt) title = String(img.alt).trim();
                    if (!title) {
                        var lines = text.split(/\n+/);
                        for (var li = 0; li < lines.length; li++) {
                            var line = lines[li].trim();
                            if (line && !priceRe.test(line) && line.length > 2) { title = line; break; }
                        }
                    }
                    title = title.replace(/\s+/g, ' ').slice(0, 100);
                    if (!title) {
                        try {
                            var slug = href.split('?')[0].split('/').filter(Boolean).pop() || '';
                            title = decodeURIComponent(slug).replace(/[-_]+/g, ' ').slice(0, 100);
                        } catch (e) { title = ''; }
                    }
                    seen[href] = true;
                    out.push({ title: title, price: price, url: href.split('?')[0] });
                }
                return JSON.stringify(out);
            } catch (e) {
                return '[]';
            }
        })();
    """.trimIndent()

    private suspend fun askWebsiteAgentInner(
        context: Context,
        prompt: String,
        jpegBytes: ByteArray?,
        cfg: WebAiConfig,
        wv: WebView,
        onProgress: (String) -> Unit,
        onPartial: (String) -> Unit = {}
    ): WebAiResult {
        onProgress("Opening Web AI...")

        // Wait for the page load to finish (up to 25 seconds)
        var loadWaited = 0
        while (!pageReady && loadWaited < 50) {
            if (lastLoadError.isNotBlank()) {
                return WebAiResult(false, "Page load failed: $lastLoadError")
            }
            delay(250L)
            loadWaited++
        }
        if (lastLoadError.isNotBlank()) {
            return WebAiResult(false, "Page load failed: $lastLoadError")
        }
        if (!pageReady) {
            return WebAiResult(false, "Timed out loading ${cfg.siteUrl}. Open Settings > Web AI URL Bridge and check the connection.")
        }
        val currentAfterLoad = withContext(Dispatchers.Main) { wv.url.orEmpty() }
        if (isSignInUrl(currentAfterLoad)) {
            // Reset the turn counter when a sign-in redirect sends us to a fresh page.
            loadedTurns = 0
            return WebAiResult(false, "Sign in required at $currentAfterLoad. Open Settings > Web AI URL Bridge to finish logging in.")
        }

        val before = parseSnapshot(evalJs(wv, snapshotAssistantJs()))

        if (jpegBytes != null && jpegBytes.isNotEmpty()) {
            val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            val attachJs = """
                (function() {
                    try {
                        var inputs = document.querySelectorAll('input[type="file"]');
                        if (!inputs || inputs.length === 0) return 'NO_FILE_INPUT';
                        var input = inputs[inputs.length - 1];
                        var bin = atob('$b64');
                        var bytes = new Uint8Array(bin.length);
                        for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                        var file = new File([bytes], 'maple_upload.jpg', { type: 'image/jpeg' });
                        var dt = new DataTransfer();
                        dt.items.add(file);
                        input.files = dt.files;
                        input.dispatchEvent(new Event('change', { bubbles: true }));
                        return 'ATTACHED';
                    } catch (e) {
                        return 'ERR:' + e.message;
                    }
                })();
            """.trimIndent()
            // Retry the image attach while the page is still building its input area (up to 10 seconds)
            var attached = false
            val attachDeadline = System.currentTimeMillis() + 10_000L
            while (!attached && System.currentTimeMillis() < attachDeadline) {
                val attachRes = evalJs(wv, attachJs)
                if (attachRes.ok && attachRes.value == "ATTACHED") {
                    attached = true
                    delay(900L)
                    break
                }
                delay(500L)
            }
        }

        // Retry locating and filling the visible chat input box (up to 10 seconds)
        val escapedPrompt = JSONObject.quote(prompt)
        val submitScript = buildSubmitScript(escapedPrompt)
        var submitted = false
        for (attempt in 0 until 20) {
            if (lastLoadError.isNotBlank()) {
                return WebAiResult(false, "Page load failed: $lastLoadError")
            }
            val submitRes = evalJs(wv, submitScript)
            if (submitRes.ok && submitRes.value == "SENT") {
                submitted = true
                break
            }
            delay(250L)
        }
        if (!submitted) {
            return WebAiResult(false, "Could not find a visible chat input on ${cfg.siteUrl}. Open Settings > Web AI URL Bridge and sign in first.")
        }
        loadedTurns += 1
        onProgress("Waiting for Web AI reply...")

        val normalizedPrompt = normalizeCompare(prompt)
        val beforeNorm = normalizeCompare(before.text)
        val beforeBodyNorm = normalizeCompare(before.body)
        val expectsMedia = Regex(
            "\\b(generate|create|draw|make|render|image|picture|photo|video|poster|logo|wallpaper|illustration|art)\\b",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(prompt)
        var lastSeen = ""
        var lastSeenNorm = ""
        var stableTicks = 0
        var sendRetried = false
        var ticksSinceSend = 0
        var lastLen = -1
        var lastCount = -1
        var quickOk = false
        suspend fun finish(): WebAiResult {
            onProgress("Reading reply...")
            // Re-read the full last response container so the tail is not lost.
            val finalSnap = parseSnapshot(evalJs(wv, snapshotAssistantJs()))
            val freshParts = if (finalSnap.parts.isNotEmpty()) {
                finalSnap.parts.drop(before.count.coerceAtMost(finalSnap.parts.size))
            } else {
                emptyList()
            }
            val fresh = freshParts.joinToString("\n\n").trim().ifEmpty { finalSnap.text.trim() }
            val freshNorm = normalizeCompare(fresh)
            val bestText = when {
                fresh.isEmpty() -> lastSeen
                freshNorm == beforeNorm || freshNorm == normalizedPrompt -> lastSeen
                fresh.length < lastSeen.length && lastSeen.contains(fresh) -> lastSeen
                else -> fresh
            }
            if (bestText.isNotEmpty() && bestText != lastSeen) {
                try {
                    onPartial(bestText)
                } catch (ignored: Exception) {
                }
            }
            val finalAnswer = if (cfg.summarizeReply) compileLocally(bestText) else bestText
            val (images, videos) = collectMedia(context, wv, waitForMedia = expectsMedia)
            return WebAiResult(true, finalAnswer, images, videos)
        }
        repeat(160) {
            delay(200L)
            ticksSinceSend++
            if (lastLoadError.isNotBlank()) {
                return WebAiResult(false, "Page load failed: $lastLoadError")
            }
            // After text is on screen, poll a small length check.
            // Read the full reply only when the length changes.
            if (quickOk && lastSeen.isNotEmpty()) {
                val q = evalJs(wv, quickAssistantJs())
                var same = false
                var busyNow = false
                if (q.ok && q.value.isNotBlank()) {
                    try {
                        val qo = JSONObject(q.value)
                        same = qo.optInt("count", -1) == lastCount && qo.optInt("len", -1) == lastLen
                        busyNow = qo.optBoolean("busy", false)
                    } catch (ignored: Exception) {
                        same = false
                    }
                }
                if (same) {
                    stableTicks++
                    // Finish after 2 quiet ticks when idle. If the page is still
                    // composing, wait up to 6 quiet ticks before finishing.
                    val stableEnough = (!busyNow && stableTicks >= 2) || stableTicks >= 6
                    if (stableEnough) {
                        return finish()
                    }
                    return@repeat
                }
            }
            val snap = parseSnapshot(evalJs(wv, snapshotAssistantJs()))
            // If no known chat selector matched, fall back to the visible page text.
            val effectiveText = when {
                snap.text.isNotEmpty() -> snap.text
                snap.body.isNotBlank() -> extractPageDifference(snap.body, beforeBodyNorm, prompt)
                else -> ""
            }
            val curNorm = normalizeCompare(effectiveText)
            val isNewTurn = (snap.count > before.count) ||
                (effectiveText.isNotEmpty() && curNorm != beforeNorm)
            val isEchoOfUserPrompt = curNorm.isNotEmpty() && curNorm == normalizedPrompt
            if (!sendRetried && ticksSinceSend >= 25 && lastSeen.isEmpty() && !snap.busy && !isNewTurn) {
                // The page did not react to the first send: press send once more.
                sendRetried = true
                evalJs(wv, pressSendJs())
                onProgress("Sending again...")
            }
            if (isNewTurn && effectiveText.isNotEmpty() && !isEchoOfUserPrompt) {
                val newText = effectiveText
                if (snap.text.isNotEmpty()) {
                    lastLen = snap.text.length
                    lastCount = snap.count
                    quickOk = true
                } else {
                    quickOk = false
                }
                if (curNorm == lastSeenNorm) {
                    stableTicks++
                } else {
                    lastSeen = newText
                    lastSeenNorm = curNorm
                    stableTicks = 0
                    // Send the growing text to the UI now. Do not wait for the end.
                    try {
                        onPartial(newText)
                    } catch (ignored: Exception) {
                    }
                    onProgress("Web AI is responding...")
                }
                // Finish when the text is quiet and the page is not busy.
                // If the page is still composing, wait up to 6 quiet ticks.
                val stableEnough = (!snap.busy && stableTicks >= 2) || stableTicks >= 6
                if (stableEnough) {
                    return finish()
                }
            }
        }
        if (lastSeen.isNotEmpty()) {
            return finish()
        }
        return WebAiResult(false, "Sent to ${cfg.siteUrl}, but timed out waiting for a new assistant reply. Open Web AI URL Bridge to inspect the thread.")
    }

    // --- Media Capture ---

    private suspend fun collectMedia(
        context: Context,
        wv: WebView,
        waitForMedia: Boolean = false
    ): Pair<List<Bitmap>, List<String>> {
        val images = ArrayList<Bitmap>()
        val videos = ArrayList<String>()
        try {
            evalJs(wv, startMediaCollectJs())
            var raw = ""
            val maxTicks = if (waitForMedia) 100 else 25
            for (i in 0 until maxTicks) {
                delay(250L)
                val res = evalJs(wv, "window.__mapleMediaResult || ''")
                if (res.ok && res.value.isNotBlank() && res.value != "null") {
                    raw = res.value
                    if (!waitForMedia) break
                    val parsed = try {
                        JSONArray(raw)
                    } catch (ignored: Exception) {
                        null
                    }
                    if (parsed != null && parsed.length() > 0) break
                    // A generated image can render after the text. Ask the page again.
                    if (i == 5 || i == 12 || i == 19 || i == 30 || i == 45 || i == 60 || i == 80) {
                        evalJs(wv, startMediaCollectJs())
                    }
                }
            }
            if (raw.isBlank()) return images to videos
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val type = obj.optString("type")
                val data = obj.optString("data")
                val url = obj.optString("url")
                val bytes = withContext(Dispatchers.IO) {
                    if (data.isNotBlank()) dataUrlBytes(data)
                    else if (url.startsWith("http", ignoreCase = true)) downloadMediaBytes(context, url)
                    else null
                } ?: continue
                if (type == "image") {
                    if (images.size >= 4) continue
                    decodeScaledBitmap(bytes)?.let { images.add(it) }
                } else if (type == "video") {
                    if (videos.size >= 2) continue
                    if (data.isNotBlank()) {
                        val file = File(context.cacheDir, "maple_web_clip_${System.currentTimeMillis()}_$i.mp4")
                        val saved = withContext(Dispatchers.IO) {
                            try {
                                file.outputStream().use { it.write(bytes) }
                                true
                            } catch (ignored: Exception) {
                                false
                            }
                        }
                        if (saved) videos.add("file://${file.absolutePath}")
                    } else if (url.startsWith("http", ignoreCase = true)) {
                        videos.add(url)
                    }
                }
            }
        } catch (ignored: Exception) {
        }
        return images to videos
    }

    private fun dataUrlBytes(dataUrl: String): ByteArray? {
        val comma = dataUrl.indexOf(',')
        if (comma < 0) return null
        val meta = dataUrl.substring(0, comma)
        val payload = dataUrl.substring(comma + 1)
        return try {
            if (meta.contains(";base64", ignoreCase = true)) {
                Base64.decode(payload, Base64.DEFAULT)
            } else {
                java.net.URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
            }
        } catch (ignored: Exception) {
            null
        }
    }

    private fun downloadMediaBytes(context: Context, url: String): ByteArray? {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 10000
                readTimeout = 20000
                setRequestProperty("User-Agent", MOBILE_CHROME_UA)
                try {
                    val cookie = CookieManager.getInstance().getCookie(url)
                    if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", cookie)
                } catch (ignored: Exception) {
                }
            }
            val bytes = conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                val limit = 12 * 1024 * 1024
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > limit) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            conn.disconnect()
            bytes
        } catch (ignored: Exception) {
            null
        }
    }

    private fun decodeScaledBitmap(bytes: ByteArray): Bitmap? {
        return try {
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val longest = maxOf(bmp.width, bmp.height)
            if (longest <= 1280) {
                bmp
            } else {
                val scale = 1280f / longest.toFloat()
                val scaled = Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                if (scaled !== bmp) bmp.recycle()
                scaled
            }
        } catch (ignored: Exception) {
            null
        }
    }

    private fun startMediaCollectJs(): String = """
        (function() {
            window.__mapleMediaResult = '';
            try {
                function isUserNode(el) {
                    if (!el || !el.closest) return false;
                    return !!el.closest('user-query, user-query-content, [data-message-author-role="user"], .user-query, .query-text, .query-text-line');
                }
                var selectors = [
                    'model-response',
                    'message-content',
                    'response-container',
                    '[data-message-author-role="assistant"]',
                    '.model-response-text'
                ];
                var container = null;
                for (var s = 0; s < selectors.length && !container; s++) {
                    var nodes = document.querySelectorAll(selectors[s]);
                    for (var i = nodes.length - 1; i >= 0; i--) {
                        if (!isUserNode(nodes[i]) && nodes[i].querySelector) {
                            container = nodes[i];
                            break;
                        }
                    }
                }
                if (!container) {
                    window.__mapleMediaResult = '[]';
                    return;
                }
                var out = [];
                var imgs = container.querySelectorAll('img');
                for (var a = 0; a < imgs.length; a++) {
                    var img = imgs[a];
                    var rect = img.getBoundingClientRect();
                    var w = img.naturalWidth || Math.round(rect.width) || 0;
                    var h = img.naturalHeight || Math.round(rect.height) || 0;
                    if (Math.max(w, h) < 120) continue;
                    var src = img.currentSrc || img.src || '';
                    if (!src) continue;
                    out.push({ type: 'image', src: src });
                }
                var vids = container.querySelectorAll('video');
                for (var v = 0; v < vids.length; v++) {
                    var vid = vids[v];
                    var vsrc = vid.currentSrc || vid.src || '';
                    if (!vsrc) {
                        var so = vid.querySelector('source');
                        if (so) vsrc = so.src || '';
                    }
                    if (!vsrc) continue;
                    out.push({ type: 'video', src: vsrc });
                }
                out = out.slice(0, 8);
                function dataUrlFromBlob(blob) {
                    return new Promise(function(resolve) {
                        try {
                            var fr = new FileReader();
                            fr.onload = function() { resolve(String(fr.result || '')); };
                            fr.onerror = function() { resolve(''); };
                            fr.readAsDataURL(blob);
                        } catch (e) {
                            resolve('');
                        }
                    });
                }
                function resolveItem(item) {
                    var src = item.src || '';
                    if (item.type === 'image') {
                        if (src.indexOf('data:image') === 0) return Promise.resolve({ type: 'image', data: src });
                        if (src.indexOf('blob:') === 0) {
                            return fetch(src)
                                .then(function(r) { return r.blob(); })
                                .then(function(b) { return dataUrlFromBlob(b); })
                                .then(function(d) { return d ? { type: 'image', data: d } : { type: 'image', url: src }; })
                                .catch(function() { return { type: 'image', url: src }; });
                        }
                        if (src.indexOf('http') === 0) return Promise.resolve({ type: 'image', url: src });
                        return Promise.resolve(null);
                    }
                    if (src.indexOf('data:video') === 0) return Promise.resolve({ type: 'video', data: src });
                    if (src.indexOf('blob:') === 0) {
                        return fetch(src)
                            .then(function(r) { return r.blob(); })
                            .then(function(b) {
                                if (b.size > 6 * 1024 * 1024) return { type: 'video', url: src };
                                return dataUrlFromBlob(b).then(function(d) {
                                    return d ? { type: 'video', data: d } : { type: 'video', url: src };
                                });
                            })
                            .catch(function() { return { type: 'video', url: src }; });
                    }
                    if (src.indexOf('http') === 0) return Promise.resolve({ type: 'video', url: src });
                    return Promise.resolve(null);
                }
                var results = [];
                var chain = Promise.resolve();
                out.forEach(function(item) {
                    chain = chain.then(function() {
                        return resolveItem(item).then(function(r) {
                            if (r) results.push(r);
                        });
                    });
                });
                chain
                    .then(function() { window.__mapleMediaResult = JSON.stringify(results); })
                    .catch(function() { window.__mapleMediaResult = '[]'; });
            } catch (e) {
                window.__mapleMediaResult = '[]';
            }
        })();
    """.trimIndent()

    // --- URL & Text Helpers ---

    private fun normalizeCompare(text: String): String =
        text.trim().replace(Regex("\\s+"), " ").lowercase()

    // Fallback reply reader for pages without known chat selectors.
    private fun extractPageDifference(body: String, beforeNorm: String, prompt: String): String {
        val normBody = body.trim().replace(Regex("\\s+"), " ")
        if (normBody.isEmpty()) return ""
        val normPrompt = prompt.trim().replace(Regex("\\s+"), " ")
        if (normPrompt.isNotEmpty()) {
            val idx = normBody.lowercase().lastIndexOf(normPrompt.lowercase())
            if (idx >= 0) {
                val after = normBody.substring(idx + normPrompt.length).trim()
                if (after.length >= 2) return after
            }
        }
        // Whole page changed (for example a search results page). Use the new suffix.
        val lowerBody = normBody.lowercase()
        var common = 0
        val limit = minOf(beforeNorm.length, lowerBody.length)
        while (common < limit && beforeNorm[common] == lowerBody[common]) common++
        val suffix = normBody.substring(common).trim()
        return if (suffix.length >= 2) suffix else ""
    }

    private fun isSignInUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("accounts.google.") ||
            lower.contains("/signin") ||
            lower.contains("/login") ||
            lower.contains("oauth")
    }

    private fun isUnexpectedUrl(currentUrl: String, targetUrl: String): Boolean {
        if (!currentUrl.startsWith("http://", ignoreCase = true) &&
            !currentUrl.startsWith("https://", ignoreCase = true)
        ) {
            return true
        }
        if (isSignInUrl(currentUrl)) return false
        val curHost = Uri.parse(currentUrl).host?.lowercase().orEmpty()
        val tgtHost = Uri.parse(targetUrl).host?.lowercase().orEmpty()
        if (curHost.isEmpty()) return true
        return tgtHost.isNotEmpty() && curHost != tgtHost && !curHost.endsWith(".$tgtHost")
    }

    private fun compileLocally(raw: String): String {
        val cleaned = raw.replace(Regex("\n{3,}"), "\n\n").trim()
        if (cleaned.length <= 650) return cleaned
        val sentences = cleaned
            .split(Regex("(?<=[.!?])\\s+|\\n+"))
            .map { it.trim() }
            .filter { it.length >= 20 }
        if (sentences.size <= 5) return cleaned
        val digest = sentences.take(5).joinToString("\n• ", prefix = "• ")
        return "Summary:\n$digest\n\nFull reply:\n$cleaned"
    }

    // --- JS Evaluation & Scripts ---

    private suspend fun evalJs(webView: WebView, script: String): JsEvalResult =
        withContext(Dispatchers.Main) {
            val deferred = CompletableDeferred<JsEvalResult>()
            try {
                webView.evaluateJavascript(script) { raw ->
                    deferred.complete(decodeJsResult(raw))
                }
            } catch (e: Exception) {
                deferred.complete(JsEvalResult(ok = false, value = e.message.orEmpty()))
            }
            withTimeoutOrNull(8000L) { deferred.await() }
                ?: JsEvalResult(ok = false, value = "JS_TIMEOUT")
        }

    private fun decodeJsResult(raw: String?): JsEvalResult {
        if (raw == null || raw == "null" || raw == "undefined") {
            return JsEvalResult(ok = false, value = "")
        }
        return try {
            JsEvalResult(ok = true, value = JSONObject("{\"v\":$raw}").optString("v", ""))
        } catch (ignored: Exception) {
            JsEvalResult(ok = true, value = raw.trim('"'))
        }
    }

    private fun parseSnapshot(eval: JsEvalResult): AssistantSnapshot {
        if (!eval.ok || eval.value.isBlank()) {
            return AssistantSnapshot(count = 0, text = "", busy = false)
        }
        return try {
            val obj = JSONObject(eval.value)
            val parts = ArrayList<String>()
            val arr = obj.optJSONArray("parts")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val p = arr.optString(i, "").trim()
                    if (p.isNotEmpty()) parts.add(p)
                }
            }
            AssistantSnapshot(
                count = obj.optInt("count", 0),
                text = obj.optString("text", "").trim(),
                busy = obj.optBoolean("busy", false),
                body = obj.optString("body", "").trim(),
                parts = parts
            )
        } catch (ignored: Exception) {
            AssistantSnapshot(count = 0, text = eval.value.trim(), busy = false)
        }
    }

    private fun buildSubmitScript(escapedPrompt: String): String = """
        (function() {
            function isVisible(el) {
                if (!el || el.hidden || el.getAttribute('aria-hidden') === 'true') return false;
                var cs = window.getComputedStyle(el);
                if (!cs || cs.display === 'none' || cs.visibility === 'hidden' || Number(cs.opacity) === 0) return false;
                var rect = el.getBoundingClientRect();
                return rect.width > 0 && rect.height > 0;
            }
            var candidates = document.querySelectorAll(
                'textarea:not([disabled]), [contenteditable="true"][role="textbox"], .ql-editor[contenteditable="true"], .ProseMirror[contenteditable="true"], [contenteditable="true"]'
            );
            var box = null;
            for (var i = candidates.length - 1; i >= 0; i--) {
                if (isVisible(candidates[i])) {
                    box = candidates[i];
                    break;
                }
            }
            if (!box && candidates.length > 0) {
                box = candidates[candidates.length - 1];
            }
            if (!box) return 'NO_INPUT';
            box.click();
            box.focus();
            if (box.tagName === 'TEXTAREA' || box.tagName === 'INPUT') {
                var proto = box.tagName === 'TEXTAREA'
                    ? window.HTMLTextAreaElement.prototype
                    : window.HTMLInputElement.prototype;
                var setter = Object.getOwnPropertyDescriptor(proto, 'value');
                if (setter && setter.set) {
                    setter.set.call(box, $escapedPrompt);
                } else {
                    box.value = $escapedPrompt;
                }
                box.dispatchEvent(new Event('input', { bubbles: true }));
                box.dispatchEvent(new Event('change', { bubbles: true }));
            } else {
                try {
                    var range = document.createRange();
                    range.selectNodeContents(box);
                    var sel = window.getSelection();
                    sel.removeAllRanges();
                    sel.addRange(range);
                    document.execCommand('delete', false, null);
                    document.execCommand('insertText', false, $escapedPrompt);
                } catch (e) {
                    box.textContent = $escapedPrompt;
                }
                if ((box.innerText || '').trim().length === 0) {
                    box.textContent = $escapedPrompt;
                }
                try {
                    box.dispatchEvent(new InputEvent('input', { bubbles: true, data: $escapedPrompt, inputType: 'insertText' }));
                } catch (e) {
                    box.dispatchEvent(new Event('input', { bubbles: true }));
                }
            }
            var current = (box.value !== undefined && box.value !== null)
                ? String(box.value)
                : String(box.innerText || box.textContent || '');
            if (current.trim().length === 0) return 'EMPTY';
            setTimeout(function() {
                var btnSelectors = [
                    'button[aria-label*="Send" i]',
                    'button[aria-label*="Submit" i]',
                    'button[data-testid*="send" i]',
                    'button[type="submit"]',
                    'button.send-button'
                ];
                var sendBtn = null;
                for (var s = 0; s < btnSelectors.length; s++) {
                    var found = document.querySelectorAll(btnSelectors[s]);
                    for (var k = found.length - 1; k >= 0; k--) {
                        if (isVisible(found[k]) && !found[k].disabled && found[k].getAttribute('aria-disabled') !== 'true') {
                            sendBtn = found[k];
                            break;
                        }
                    }
                    if (sendBtn) break;
                }
                if (sendBtn) {
                    sendBtn.click();
                } else {
                    box.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                    box.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                }
            }, 320);
            return 'SENT';
        })();
    """.trimIndent()

    // Press the send button (or Enter) again when the first send did nothing.
    private fun pressSendJs(): String = """
        (function() {
            function isVisible(el) {
                if (!el || el.hidden || el.getAttribute('aria-hidden') === 'true') return false;
                var cs = window.getComputedStyle(el);
                if (!cs || cs.display === 'none' || cs.visibility === 'hidden' || Number(cs.opacity) === 0) return false;
                var rect = el.getBoundingClientRect();
                return rect.width > 0 && rect.height > 0;
            }
            var btnSelectors = [
                'button[aria-label*="Send" i]',
                'button[aria-label*="Submit" i]',
                'button[data-testid*="send" i]',
                'button[type="submit"]',
                'button.send-button'
            ];
            for (var s = 0; s < btnSelectors.length; s++) {
                var found = document.querySelectorAll(btnSelectors[s]);
                for (var k = found.length - 1; k >= 0; k--) {
                    if (isVisible(found[k]) && !found[k].disabled && found[k].getAttribute('aria-disabled') !== 'true') {
                        found[k].click();
                        return 'CLICKED';
                    }
                }
            }
            var boxes = document.querySelectorAll('textarea, [contenteditable="true"]');
            for (var i = boxes.length - 1; i >= 0; i--) {
                if (isVisible(boxes[i])) {
                    boxes[i].focus();
                    boxes[i].dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                    boxes[i].dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                    return 'ENTER';
                }
            }
            return 'NO_BUTTON';
        })();
    """.trimIndent()

    // Click the page's own "New chat" control. This is much faster than a page reload.
    private fun clearThreadJs(): String = """
        (function() {
            try {
                function isVisible(el) {
                    if (!el || el.hidden || el.getAttribute('aria-hidden') === 'true') return false;
                    var cs = window.getComputedStyle(el);
                    if (!cs || cs.display === 'none' || cs.visibility === 'hidden' || Number(cs.opacity) === 0) return false;
                    var rect = el.getBoundingClientRect();
                    return rect.width > 0 && rect.height > 0;
                }
                var selectors = [
                    '[data-test-id="new-chat-button"]',
                    'button[aria-label*="New chat" i]',
                    'a[aria-label*="New chat" i]',
                    'a[href="/app"]',
                    'a[href*="gemini.google.com/app"]'
                ];
                for (var s = 0; s < selectors.length; s++) {
                    var found = document.querySelectorAll(selectors[s]);
                    for (var i = 0; i < found.length; i++) {
                        if (isVisible(found[i])) {
                            found[i].click();
                            return 'CLICKED';
                        }
                    }
                }
                return 'NO_BUTTON';
            } catch (e) {
                return 'ERR';
            }
        })();
    """.trimIndent()

    // Small poll: only the count, text length and busy flag. No full reply text.
    private fun quickAssistantJs(): String = """
        (function() {
            function isUserNode(el) {
                if (!el || !el.closest) return false;
                return !!el.closest('user-query, user-query-content, [data-message-author-role="user"], .user-query, .query-text, .query-text-line');
            }
            function readText(el) {
                if (!el) return '';
                return String(el.innerText || el.textContent || '').trim();
            }
            var busy = !!document.querySelector(
                'button[aria-label*="Stop" i], button[data-test-id*="stop" i], button[data-test-id="stop-button"], button.stop-button, [data-test-id="thinking-overlay-content"], [aria-busy="true"], mat-progress-spinner'
            );
            var selectors = [
                'model-response',
                'message-content',
                'response-container',
                '[data-message-author-role="assistant"]',
                '.model-response-text',
                '.markdown',
                '.prose'
            ];
            for (var s = 0; s < selectors.length; s++) {
                var nodes = document.querySelectorAll(selectors[s]);
                if (nodes && nodes.length > 0) {
                    var valid = [];
                    for (var i = 0; i < nodes.length; i++) {
                        if (isUserNode(nodes[i])) continue;
                        var t = readText(nodes[i]);
                        if (t.length > 0) valid.push(t);
                    }
                    if (valid.length > 0) {
                        return JSON.stringify({
                            count: valid.length,
                            len: valid[valid.length - 1].length,
                            busy: busy
                        });
                    }
                }
            }
            var all = document.querySelectorAll('model-response, message-content, [class*="markdown"], [class*="response-content"], [class*="message-content"]');
            var lastLen = -1;
            var lastCount = 0;
            for (var j = 0; j < all.length; j++) {
                if (isUserNode(all[j])) continue;
                var tx = readText(all[j]);
                if (tx.length > 0) {
                    lastLen = tx.length;
                    lastCount = 1;
                }
            }
            if (lastLen >= 0) {
                return JSON.stringify({ count: lastCount, len: lastLen, busy: busy });
            }
            return JSON.stringify({ count: 0, len: -1, busy: busy });
        })();
    """.trimIndent()

    private fun snapshotAssistantJs(): String = """
        (function() {
            function isUserNode(el) {
                if (!el || !el.closest) return false;
                return !!el.closest('user-query, user-query-content, [data-message-author-role="user"], .user-query, .query-text, .query-text-line');
            }
            function readText(el) {
                if (!el) return '';
                return String(el.innerText || el.textContent || '').trim();
            }
            var busy = !!document.querySelector(
                'button[aria-label*="Stop" i], button[data-test-id*="stop" i], button[data-test-id="stop-button"], button.stop-button, [data-test-id="thinking-overlay-content"], [aria-busy="true"], mat-progress-spinner'
            );
            var selectors = [
                'model-response',
                'message-content',
                'response-container',
                '[data-message-author-role="assistant"]',
                '.model-response-text',
                '.markdown',
                '.prose'
            ];
            for (var s = 0; s < selectors.length; s++) {
                var nodes = document.querySelectorAll(selectors[s]);
                if (nodes && nodes.length > 0) {
                    var valid = [];
                    for (var i = 0; i < nodes.length; i++) {
                        if (isUserNode(nodes[i])) continue;
                        var t = readText(nodes[i]);
                        if (t.length > 0) valid.push(t);
                    }
                    if (valid.length > 0) {
                        return JSON.stringify({
                            count: valid.length,
                            text: valid[valid.length - 1],
                            parts: valid,
                            busy: busy
                        });
                    }
                }
            }
            // Generic fallback for other AI sites and changed page layouts.
            var all = document.querySelectorAll('model-response, message-content, [class*="markdown"], [class*="response-content"], [class*="message-content"]');
            var lastText = '';
            for (var j = 0; j < all.length; j++) {
                if (isUserNode(all[j])) continue;
                var tx = readText(all[j]);
                if (tx.length > 0) lastText = tx;
            }
            if (lastText.length > 0) {
                return JSON.stringify({ count: 1, text: lastText, parts: [lastText], busy: busy });
            }
            var bodyText = '';
            try {
                bodyText = String((document.body && (document.body.innerText || document.body.textContent)) || '');
            } catch (e) {}
            return JSON.stringify({ count: 0, text: '', busy: busy, body: bodyText });
        })();
    """.trimIndent()
}
