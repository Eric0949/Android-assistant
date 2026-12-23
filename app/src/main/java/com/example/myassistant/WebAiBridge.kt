package com.example.myassistant

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.Executors

data class WebAiConfig(
    val enabled: Boolean = true,
    val siteUrl: String = WebAiBridge.DEFAULT_URL,
    val summarizeReply: Boolean = true
)

object WebAiBridge {
    private const val PREFS = "maple_web_ai_prefs"
    private const val KEY_ENABLED = "web_ai_enabled"
    private const val KEY_URL = "web_ai_url"
    private const val KEY_SUMMARIZE = "web_ai_summarize"

    const val DEFAULT_URL = "https://gemini.google.com/app"
    private const val MOBILE_CHROME_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private data class JsEvalResult(val ok: Boolean, val value: String)
    private data class AssistantSnapshot(val count: Int, val text: String, val busy: Boolean)

    private val cookieExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var sharedWebView: WebView? = null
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

    // --- WebView Lifecycle ---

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

        val wv = WebView(appCtx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.loadsImagesAutomatically = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.userAgentString = MOBILE_CHROME_UA

            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)

            AIAvatar.attachToWebView(this)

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
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    pageReady = true
                    cookieExecutor.execute {
                        try {
                            CookieManager.getInstance().flush()
                        } catch (ignored: Exception) {
                        }
                    }
                    if (view != null) {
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

    fun reloadConfiguredUrl(context: Context) {
        lastLoadError = ""
        pageReady = false
        val target = loadConfig(context).siteUrl
        lastLoadedConfigUrl = target
        val view = getOrCreateWebView(context)
        view.post { view.loadUrl(target) }
    }

    // --- Agent Prompting & Polling ---

    suspend fun askWebsiteAgent(
        context: Context,
        prompt: String,
        jpegBytes: ByteArray? = null
    ): Pair<Boolean, String> {
        val cfg = loadConfig(context)
        val wv = withContext(Dispatchers.Main) {
            val view = getOrCreateWebView(context)
            val current = view.url.orEmpty()
            if (isUnexpectedUrl(current, cfg.siteUrl) || lastLoadError.isNotBlank()) {
                lastLoadedConfigUrl = cfg.siteUrl
                pageReady = false
                lastLoadError = ""
                view.loadUrl(cfg.siteUrl)
            }
            view.onResume()
            view.resumeTimers()
            view
        }

        // Wait for the page load to finish (up to 25 seconds)
        var loadWaited = 0
        while (!pageReady && loadWaited < 50) {
            if (lastLoadError.isNotBlank()) {
                return false to "Page load failed: $lastLoadError"
            }
            delay(500L)
            loadWaited++
        }
        if (lastLoadError.isNotBlank()) {
            return false to "Page load failed: $lastLoadError"
        }
        if (!pageReady) {
            return false to "Timed out loading ${cfg.siteUrl}. Open Settings > Web AI URL Bridge and check the connection."
        }
        val currentAfterLoad = withContext(Dispatchers.Main) { wv.url.orEmpty() }
        if (isSignInUrl(currentAfterLoad)) {
            return false to "Sign in required at $currentAfterLoad. Open Settings > Web AI URL Bridge to finish logging in."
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
                return false to "Page load failed: $lastLoadError"
            }
            val submitRes = evalJs(wv, submitScript)
            if (submitRes.ok && submitRes.value == "SENT") {
                submitted = true
                break
            }
            delay(500L)
        }
        if (!submitted) {
            return false to "Could not find a visible chat input on ${cfg.siteUrl}. Open Settings > Web AI URL Bridge and sign in first."
        }

        val normalizedPrompt = normalizeCompare(prompt)
        var lastSeen = ""
        var lastSeenNorm = ""
        var stableTicks = 0
        repeat(80) {
            delay(700L)
            if (lastLoadError.isNotBlank()) {
                return false to "Page load failed: $lastLoadError"
            }
            val snap = parseSnapshot(evalJs(wv, snapshotAssistantJs()))
            val curNorm = normalizeCompare(snap.text)
            val isNewTurn = (snap.count > before.count) ||
                (snap.text.isNotEmpty() && curNorm != normalizeCompare(before.text))
            val isEchoOfUserPrompt = curNorm.isNotEmpty() && curNorm == normalizedPrompt
            if (isNewTurn && snap.text.isNotEmpty() && !isEchoOfUserPrompt) {
                if (curNorm == lastSeenNorm && !snap.busy) {
                    stableTicks++
                    if (stableTicks >= 6) {
                        val finalAnswer = if (cfg.summarizeReply) compileLocally(snap.text) else snap.text
                        return true to finalAnswer
                    }
                } else {
                    lastSeen = snap.text
                    lastSeenNorm = curNorm
                    stableTicks = 0
                }
            }
        }
        if (lastSeen.isNotEmpty()) {
            val finalAnswer = if (cfg.summarizeReply) compileLocally(lastSeen) else lastSeen
            return true to finalAnswer
        }
        return false to "Sent to ${cfg.siteUrl}, but timed out waiting for a new assistant reply. Open Web AI URL Bridge to inspect the thread."
    }

    // --- URL & Text Helpers ---

    private fun normalizeCompare(text: String): String =
        text.trim().replace(Regex("\\s+"), " ").lowercase()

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
            AssistantSnapshot(
                count = obj.optInt("count", 0),
                text = obj.optString("text", "").trim(),
                busy = obj.optBoolean("busy", false)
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

    private fun snapshotAssistantJs(): String = """
        (function() {
            function isUserNode(el) {
                if (!el) return false;
                if (el.closest('user-query, [data-message-author-role="user"], .user-query, .query-text')) {
                    return true;
                }
                return false;
            }
            var busy = !!document.querySelector('button[aria-label*="Stop" i], [aria-busy="true"], .loading-indicator');
            var selectors = [
                'message-content .markdown',
                'message-content',
                'model-response .markdown',
                'model-response',
                '[data-message-author-role="assistant"] .markdown',
                '[data-message-author-role="assistant"]',
                '.prose',
                '.markdown'
            ];
            for (var s = 0; s < selectors.length; s++) {
                var nodes = document.querySelectorAll(selectors[s]);
                if (nodes && nodes.length > 0) {
                    var valid = [];
                    for (var i = 0; i < nodes.length; i++) {
                        if (isUserNode(nodes[i])) continue;
                        var t = (nodes[i].innerText || nodes[i].textContent || '').trim();
                        if (t.length > 0) valid.push(t);
                    }
                    if (valid.length > 0) {
                        return JSON.stringify({
                            count: valid.length,
                            text: valid[valid.length - 1],
                            busy: busy
                        });
                    }
                }
            }
            return JSON.stringify({ count: 0, text: '', busy: busy });
        })();
    """.trimIndent()
}
