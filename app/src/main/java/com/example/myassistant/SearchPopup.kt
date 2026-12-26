package com.example.myassistant

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast

// Floating popup for web search and price checks.
// It shows on top of any screen while Maple works, then shows the result and the first link.
object SearchPopup {
    private const val AUTO_HIDE_RESULT_MS = 25_000L
    private const val AUTO_HIDE_SEARCH_MS = 150_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var root: View? = null
    private var titleView: TextView? = null
    private var bodyView: TextView? = null
    private var spinner: ProgressBar? = null
    private var linkButton: TextView? = null
    private var currentLink: String? = null
    private val hideTask = Runnable { removeCard() }

    fun start(context: Context, title: String, detail: String = "") {
        val ctx = context.applicationContext
        mainHandler.post {
            appContext = ctx
            if (!canOverlay(ctx)) {
                Toast.makeText(ctx, title, Toast.LENGTH_SHORT).show()
                return@post
            }
            show(ctx, title, detail.ifBlank { "Please wait..." }, searching = true, link = null, autoHideMs = AUTO_HIDE_SEARCH_MS)
        }
    }

    fun status(text: String) {
        if (text.isBlank()) return
        mainHandler.post {
            if (root == null) return@post
            bodyView?.text = text
        }
    }

    fun finish(context: Context, title: String, reply: String, link: String? = null) {
        val ctx = context.applicationContext
        mainHandler.post {
            appContext = ctx
            val body = reply.trim().ifBlank { "No result text." }
            if (!canOverlay(ctx)) {
                removeCard()
                Toast.makeText(ctx, body.take(240), Toast.LENGTH_LONG).show()
                return@post
            }
            show(ctx, title, body, searching = false, link = link, autoHideMs = AUTO_HIDE_RESULT_MS)
        }
    }

    fun dismiss() {
        mainHandler.post { removeCard() }
    }

    private fun canOverlay(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)

    private fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()

    private fun show(
        ctx: Context,
        title: String,
        body: String,
        searching: Boolean,
        link: String?,
        autoHideMs: Long
    ) {
        ensureCard(ctx)
        titleView?.text = title
        bodyView?.text = body
        spinner?.visibility = if (searching) View.VISIBLE else View.GONE
        currentLink = link
        linkButton?.visibility = if (!link.isNullOrBlank()) View.VISIBLE else View.GONE
        mainHandler.removeCallbacks(hideTask)
        mainHandler.postDelayed(hideTask, autoHideMs)
    }

    private fun ensureCard(ctx: Context) {
        if (root != null) return
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F21B1D22"))
                cornerRadius = dp(ctx, 14).toFloat()
            }
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        spinner = ProgressBar(ctx).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18)).apply {
                rightMargin = dp(ctx, 8)
            }
        }
        titleView = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        head.addView(spinner)
        head.addView(titleView)
        bodyView = TextView(ctx).apply {
            setTextColor(Color.parseColor("#D7DAE0"))
            textSize = 13f
            maxLines = 10
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.15f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 6) }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 6) }
        }
        linkButton = actionButton(ctx, "OPEN LINK", Color.parseColor("#8AB4F8")).apply {
            setOnClickListener {
                val url = currentLink
                if (!url.isNullOrBlank()) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        ctx.startActivity(intent)
                    } catch (ignored: Exception) {
                    }
                }
                removeCard()
            }
        }
        val closeButton = actionButton(ctx, "CLOSE", Color.parseColor("#B8BCC4")).apply {
            setOnClickListener { removeCard() }
        }
        row.addView(linkButton)
        row.addView(closeButton)
        card.addView(head)
        card.addView(bodyView)
        card.addView(row)

        val outer = FrameLayout(ctx).apply {
            setPadding(dp(ctx, 12), 0, dp(ctx, 12), 0)
            addView(card)
        }
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(ctx, 56)
        }
        try {
            wm.addView(outer, params)
            root = outer
        } catch (ignored: Exception) {
            root = null
        }
    }

    private fun actionButton(ctx: Context, label: String, color: Int): TextView =
        TextView(ctx).apply {
            text = label
            setTextColor(color)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6))
        }

    private fun removeCard() {
        mainHandler.removeCallbacks(hideTask)
        val view = root ?: return
        root = null
        titleView = null
        bodyView = null
        spinner = null
        linkButton = null
        currentLink = null
        try {
            val wm = appContext?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.removeView(view)
        } catch (ignored: Exception) {
        }
    }
}
