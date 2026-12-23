package com.example.myassistant

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Message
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

    @Volatile
    private var sharedWebView: WebView? = null
    @Volatile
    private var lastLoadedConfigUrl: String = ""
    @Volatile
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    @Volatile
    var lastLoadError: String = ""

    // --- Config & URL Helpers ---

    fun normalizeUrl(rawInput: String): String {
        val cleaned = rawInput.trim().replace(Regex("\\s+"), "").trimEnd('/')
        val lower = cleaned.lowercase()
        if (
            lower.isEmpty() ||
            lower == "google.com" ||
            lower == "www.google.com" ||
            lower == "http://google.com" ||
            lower == "https://google.com" ||
            lower == "http://google.com" ||
            lower == "https://www.google.com"
        ) {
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
            sharedWebView?.post {
                lastLoadError = ""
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
            settings.setSupportMultipleWindows(true)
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

                override fun onPageFinished(view: WebView?, url: String?) {
                    CookieManager.getInstance().flush()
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
                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean {
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    transport.webView = view
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    callback: ValueCallback<Array<Uri>>?,
                    params: FileChooserParams?
                ): Boolean {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = callback
                    return true
                }
            }
        }
        lastLoadedConfigUrl = target
        wv.loadUrl(target)
        sharedWebView = wv
        return wv
    }

    fun reloadConfiguredUrl(context: Context) {
        lastLoadError = ""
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
            if (!current.startsWith("http://", ignoreCase = true) &&
                !current.startsWith("https://", ignoreCase = true)
            ) {
                lastLoadedConfigUrl = cfg.siteUrl
                view.loadUrl(cfg.siteUrl)
            }
            view.onResume()
            view.resumeTimers()
            view
        }

        delay(450L)
        if (lastLoadError.isNotBlank()) {
            return false to "Page load failed: $lastLoadError"
        }

        val (beforeCount, beforeText) = parseSnapshot(evalJs(wv, snapshotAssistantJs()))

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
            evalJs(wv, attachJs)
            delay(1100L)
        }

        val escapedPrompt = JSONObject.quote(prompt)
        val submitJs = """
            (function() {
                var candidates = document.querySelectorAll(
                    'textarea:not([disabled]), [contenteditable="true"][role="textbox"], .ql-editor[contenteditable="true"], .ProseMirror[contenteditable="true"], [contenteditable="true"]'
                );
                var box = null;
                for (var i = candidates.length - 1; i >= 0; i--) {
                    var el = candidates[i];
                    var rect = el.getBoundingClientRect();
                    if (rect.width >= 0 && rect.height >= 0) {
                        box = el;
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
                    box.dispatchEvent(new InputEvent('input', { bubbles: true, data: $escapedPrompt, inputType: 'insertText' }));
                }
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
                            if (!found[k].disabled && found[k].getAttribute('aria-disabled') !== 'true') {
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
        val status = evalJs(wv, submitJs)
        if (status != "SENT") {
            return false to "Could not find the active chat input on ${cfg.siteUrl}. Open Settings > Web AI URL Bridge and sign in first."
        }

        val cleanPrompt = prompt.trim()
        var lastSeen = ""
        var stableTicks = 0
        repeat(65) {
            delay(650L)
            val (curCount, curText) = parseSnapshot(evalJs(wv, snapshotAssistantJs()))
            val isNewTurn = (curCount > beforeCount) || (curText.isNotEmpty() && curText != beforeText)
            val isEchoOfUserPrompt = curText.equals(cleanPrompt, ignoreCase = true)
            if (isNewTurn && curText.isNotEmpty() && !isEchoOfUserPrompt) {
                if (curText == lastSeen) {
                    stableTicks++
                    if (stableTicks >= 3) {
                        val finalAnswer = if (cfg.summarizeReply) compileLocally(curText) else curText
                        return true to finalAnswer
                    }
                } else {
                    lastSeen = curText
                    stableTicks = 0
                }
            }
        }
        if (lastSeen.isNotEmpty()) {
            val finalAnswer = if (cfg.summarizeReply) compileLocally(lastSeen) else lastSeen
            return true to finalAnswer
        }
        return false to "Sent to ${cfg.siteUrl}, but timed out waiting for a new assistant message. Open Web AI URL Bridge to inspect the thread."
    }

    // --- JS Evaluation & Parsing ---

    private suspend fun evalJs(webView: WebView, script: String): String =
        withContext(Dispatchers.Main) {
            val deferred = CompletableDeferred<String>()
            webView.evaluateJavascript(script) { raw ->
                deferred.complete(decodeJsString(raw))
            }
            withTimeoutOrNull(8000L) { deferred.await() }.orEmpty()
        }

    private fun decodeJsString(raw: String?): String {
        if (raw == null || raw == "null") return ""
        return try {
            JSONObject("{\"v\":$raw}").optString("v", "")
        } catch (ignored: Exception) {
            raw.trim('"')
        }
    }

    private fun parseSnapshot(rawJson: String): Pair<Int, String> {
        if (rawJson.isBlank()) return 0 to ""
        return try {
            val obj = JSONObject(rawJson)
            obj.optInt("count", 0) to obj.optString("text", "").trim()
        } catch (ignored: Exception) {
            0 to rawJson.trim()
        }
    }

    private fun snapshotAssistantJs(): String = """
        (function() {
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
                        var t = (nodes[i].innerText || nodes[i].textContent || '').trim();
                        if (t.length > 0) valid.push(t);
                    }
                    if (valid.length > 0) {
                        return JSON.stringify({
                            count: valid.length,
                            text: valid[valid.length - 1]
                        });
                    }
                }
            }
            return JSON.stringify({ count: 0, text: '' });
        })();
    """.trimIndent()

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
}
