package com.example.myassistant

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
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
    val enabled: Boolean,
    val siteUrl: String,
    val summarizeReply: Boolean
)

object WebAiBridge {
    private const val PREFS = "maple_web_ai_prefs"
    private const val KEY_ENABLED = "web_ai_enabled"
    private const val KEY_URL = "web_ai_url"
    private const val KEY_SUMMARIZE = "web_ai_summarize"

    const val DEFAULT_URL = "https://google.com"
    private const val MOBILE_CHROME_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    @Volatile
    private var sharedWebView: WebView? = null
    @Volatile
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    fun loadConfig(context: Context): WebAiConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return WebAiConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            siteUrl = prefs.getString(KEY_URL, DEFAULT_URL).orEmpty().ifBlank { DEFAULT_URL },
            summarizeReply = prefs.getBoolean(KEY_SUMMARIZE, true)
        )
    }

    fun saveConfig(context: Context, config: WebAiConfig) {
        val cleanUrl = config.siteUrl.trim().let { raw ->
            if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_URL, cleanUrl.ifBlank { DEFAULT_URL })
            .putBoolean(KEY_SUMMARIZE, config.summarizeReply)
            .apply()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreateWebView(context: Context): WebView {
        sharedWebView?.let { return it }
        val appCtx = context.applicationContext
        val wv = WebView(appCtx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.userAgentString = MOBILE_CHROME_UA

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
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
        val target = loadConfig(appCtx).siteUrl
        wv.loadUrl(target)
        sharedWebView = wv
        return wv
    }

    fun reloadConfiguredUrl(context: Context) {
        val cfg = loadConfig(context)
        getOrCreateWebView(context).loadUrl(cfg.siteUrl)
    }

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

    suspend fun askWebsiteAgent(
        context: Context,
        prompt: String,
        jpegBytes: ByteArray? = null
    ): Pair<Boolean, String> {
        val cfg = loadConfig(context)
        val wv = withContext(Dispatchers.Main) {
            val view = getOrCreateWebView(context)
            val current = view.url.orEmpty()
            if (current.isBlank() || current == "about:blank") {
                view.loadUrl(cfg.siteUrl)
            }
            view
        }

        // Wait briefly if the page is still initializing
        delay(900L)

        // Snapshot existing reply text before sending so we detect only the new answer
        val beforeText = evalJs(wv, scrapeLatestResponseJs())

        // Attach optional photo bytes into the page's first <input type="file">
        if (jpegBytes != null && jpegBytes.isNotEmpty()) {
            val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            val attachJs = """
                (function() {
                    try {
                        var input = document.querySelector('input[type="file"]');
                        if (!input) return 'NO_FILE_INPUT';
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
                var box = document.querySelector('textarea:not([disabled])')
                    || document.querySelector('[contenteditable="true"][role="textbox"]')
                    || document.querySelector('[contenteditable="true"]');
                if (!box) return 'NO_INPUT';
                box.focus();
                if (box.tagName === 'TEXTAREA' || box.tagName === 'INPUT') {
                    var setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value');
                    if (setter && setter.set) {
                        setter.set.call(box, $escapedPrompt);
                    } else {
                        box.value = $escapedPrompt;
                    }
                    box.dispatchEvent(new Event('input', { bubbles: true }));
                } else {
                    document.execCommand('selectAll', false, null);
                    document.execCommand('insertText', false, $escapedPrompt);
                    box.dispatchEvent(new InputEvent('input', { bubbles: true, data: $escapedPrompt }));
                }
                setTimeout(function() {
                    var sendBtn = document.querySelector('button[type="submit"]')
                        || document.querySelector('button[aria-label*="Send" i]')
                        || document.querySelector('button[data-testid*="send" i]');
                    if (sendBtn && !sendBtn.disabled) {
                        sendBtn.click();
                    } else {
                        box.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                    }
                }, 250);
                return 'SENT';
            })();
        """.trimIndent()

        val status = evalJs(wv, submitJs)
        if (status != "SENT") {
            return false to "Could not find the prompt box on ${cfg.siteUrl}. Open Web AI Browser in Settings and sign in first."
        }

        // Poll until the website outputs new text and stays unchanged for 3 consecutive checks (~1.8s)
        var lastSeen = ""
        var stableTicks = 0
        repeat(55) {
            delay(600L)
            val current = evalJs(wv, scrapeLatestResponseJs()).trim()
            if (current.isNotEmpty() && current != beforeText) {
                if (current == lastSeen) {
                    stableTicks++
                    if (stableTicks >= 3) {
                        val finalAnswer = if (cfg.summarizeReply) compileLocally(current) else current
                        return true to finalAnswer
                    }
                } else {
                    lastSeen = current
                    stableTicks = 0
                }
            }
        }

        if (lastSeen.isNotEmpty()) {
            val finalAnswer = if (cfg.summarizeReply) compileLocally(lastSeen) else lastSeen
            return true to finalAnswer
        }
        return false to "Timed out waiting for a reply from ${cfg.siteUrl}. Check Web AI Browser for login or CAPTCHA."
    }

    private fun scrapeLatestResponseJs(): String = """
        (function() {
            var selectors = [
                'message-content',
                '[data-message-author-role="assistant"]',
                '.markdown',
                'article',
                '[role="region"] p'
            ];
            for (var s = 0; s < selectors.length; s++) {
                var nodes = document.querySelectorAll(selectors[s]);
                if (nodes && nodes.length > 0) {
                    var last = nodes[nodes.length - 1];
                    var txt = (last.innerText || last.textContent || '').trim();
                    if (txt.length > 0) return txt;
                }
            }
            return '';
        })();
    """.trimIndent()

    private fun compileLocally(raw: String): String {
        val cleaned = raw.replace(Regex("\\n{3,}"), "\n\n").trim()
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
