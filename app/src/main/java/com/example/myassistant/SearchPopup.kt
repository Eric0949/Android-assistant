package com.example.myassistant

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.sin

// Siri-style floating Maple panel for web search and price checks.
// It shows on top of any app with a glowing orb, the request, the status line, and the reply.
object SearchPopup {
    private const val AUTO_HIDE_RESULT_MS = 25_000L
    private const val AUTO_HIDE_SEARCH_MS = 150_000L

    // One tappable place row. Tap opens Google Maps to that place.
    data class PlaceChoice(val name: String, val detail: String, val query: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var root: View? = null
    private var orb: GlowOrbView? = null
    private var titleView: TextView? = null
    private var queryView: TextView? = null
    private var bodyView: TextView? = null
    private var choicesView: LinearLayout? = null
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
            show(
                ctx,
                title,
                detail.trim(),
                "Please wait...",
                searching = true,
                link = null,
                autoHideMs = AUTO_HIDE_SEARCH_MS
            )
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
            show(
                ctx,
                title,
                null,
                body,
                searching = false,
                link = link,
                autoHideMs = AUTO_HIDE_RESULT_MS
            )
        }
    }

    // Show up to 3 places as tappable rows. Tap opens Maps navigation to that place.
    fun finishPlaces(context: Context, title: String, choices: List<PlaceChoice>) {
        val ctx = context.applicationContext
        mainHandler.post {
            appContext = ctx
            if (choices.isEmpty()) {
                removeCard()
                return@post
            }
            if (!canOverlay(ctx)) {
                Toast.makeText(
                    ctx,
                    title + ": " + choices.joinToString(", ") { it.name },
                    Toast.LENGTH_LONG
                ).show()
                return@post
            }
            show(
                ctx,
                title,
                "Tap a place to open Maps",
                "",
                searching = false,
                link = null,
                autoHideMs = AUTO_HIDE_RESULT_MS,
                choices = choices
            )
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
        query: String?,
        body: String,
        searching: Boolean,
        link: String?,
        autoHideMs: Long,
        choices: List<PlaceChoice>? = null
    ) {
        ensureCard(ctx)
        titleView?.text = title
        if (query != null) queryView?.text = query
        queryView?.visibility = if (queryView?.text.isNullOrBlank()) View.GONE else View.VISIBLE
        bodyView?.text = body
        bodyView?.visibility = if (choices != null) View.GONE else View.VISIBLE
        populateChoices(ctx, choices)
        spinner?.visibility = if (searching) View.VISIBLE else View.GONE
        orb?.setSearching(searching)
        currentLink = link
        linkButton?.visibility = if (!link.isNullOrBlank()) View.VISIBLE else View.GONE
        mainHandler.removeCallbacks(hideTask)
        mainHandler.postDelayed(hideTask, autoHideMs)
    }

    private fun ensureCard(ctx: Context) {
        if (root != null) return
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(ctx, 18), dp(ctx, 16), dp(ctx, 18), dp(ctx, 14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F2131418"))
                cornerRadius = dp(ctx, 28).toFloat()
                setStroke(dp(ctx, 1), Color.parseColor("#33FFFFFF"))
            }
            elevation = dp(ctx, 12).toFloat()
        }
        orb = GlowOrbView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 88), dp(ctx, 88))
        }
        val brand = TextView(ctx).apply {
            text = "MAPLE"
            setTextColor(Color.parseColor("#9EA3B0"))
            textSize = 11f
            letterSpacing = 0.22f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 4) }
        }
        spinner = ProgressBar(ctx).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(Color.parseColor("#8AB4F8"))
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 16), dp(ctx, 16)).apply {
                rightMargin = dp(ctx, 6)
            }
        }
        titleView = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        head.addView(spinner)
        head.addView(titleView)
        queryView = TextView(ctx).apply {
            setTextColor(Color.parseColor("#B8BECC"))
            textSize = 13f
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 4) }
        }
        bodyView = TextView(ctx).apply {
            setTextColor(Color.parseColor("#F1F3F7"))
            textSize = 14f
            maxLines = 20
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.15f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 8) }
        }
        choicesView = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 8) }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 12) }
        }
        linkButton = actionButton(ctx, "OPEN LINK", Color.parseColor("#8AB4F8"), Color.parseColor("#223A5E")).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(ctx, 10) }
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
        val closeButton = actionButton(ctx, "CLOSE", Color.parseColor("#C9CDD6"), Color.parseColor("#2A2C33")).apply {
            setOnClickListener { removeCard() }
        }
        row.addView(linkButton)
        row.addView(closeButton)
        card.addView(orb)
        card.addView(brand)
        card.addView(head)
        card.addView(queryView)
        card.addView(choicesView)
        card.addView(bodyView)
        card.addView(row)

        val outer = FrameLayout(ctx).apply {
            setPadding(dp(ctx, 14), 0, dp(ctx, 14), 0)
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
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(ctx, 96)
        }
        try {
            outer.alpha = 0f
            wm.addView(outer, params)
            root = outer
            outer.animate().alpha(1f).setDuration(180L).start()
        } catch (ignored: Exception) {
            root = null
        }
    }

    private fun populateChoices(ctx: Context, choices: List<PlaceChoice>?) {
        val box = choicesView ?: return
        box.removeAllViews()
        if (choices == null) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        choices.forEachIndexed { i, choice ->
            val item = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#2A2C33"))
                    cornerRadius = dp(ctx, 16).toFloat()
                }
                isClickable = true
                contentDescription = "Choose ${choice.name}"
                setOnClickListener { choosePlace(ctx, choice) }
            }
            val nameView = TextView(ctx).apply {
                text = "${i + 1}. ${choice.name}"
                setTextColor(Color.WHITE)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val detailView = TextView(ctx).apply {
                text = choice.detail
                setTextColor(Color.parseColor("#B8BECC"))
                textSize = 12.5f
                setLineSpacing(0f, 1.1f)
            }
            item.addView(nameView)
            item.addView(detailView)
            box.addView(
                item,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (i > 0) topMargin = dp(ctx, 8) }
            )
        }
    }

    // Maple acts on the chosen place: open Maps navigation and say what it does.
    private fun choosePlace(ctx: Context, choice: PlaceChoice) {
        removeCard()
        OfflineCommandEngine.speak(ctx, "Opening Maps to ${choice.name}.")
        scope.launch {
            val ok = AppIntents.navigateGoogleMaps(ctx, choice.query)
            if (!ok) Toast.makeText(ctx, "Could not open Maps.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun actionButton(ctx: Context, label: String, textColor: Int, fillColor: Int): TextView =
        TextView(ctx).apply {
            text = label
            setTextColor(textColor)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.05f
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 18), dp(ctx, 9), dp(ctx, 18), dp(ctx, 9))
            background = GradientDrawable().apply {
                setColor(fillColor)
                cornerRadius = dp(ctx, 20).toFloat()
            }
        }

    private fun removeCard() {
        mainHandler.removeCallbacks(hideTask)
        val view = root ?: return
        root = null
        orb = null
        titleView = null
        queryView = null
        bodyView = null
        choicesView = null
        spinner = null
        linkButton = null
        currentLink = null
        try {
            val wm = appContext?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.removeView(view)
        } catch (ignored: Exception) {
        }
    }

    // Animated Siri-like glowing orb with soft colors and a rotating arc.
    private class GlowOrbView(context: Context) : View(context) {
        private var phase = 0f
        private var searching = true
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val orbColors = intArrayOf(
            Color.parseColor("#FF3B8BFF"),
            Color.parseColor("#FF9B5CFF"),
            Color.parseColor("#FFFF5CA8"),
            Color.parseColor("#FF35E0FF"),
            Color.parseColor("#FF3B8BFF")
        )
        private val ticker = object : Runnable {
            override fun run() {
                if (!isAttachedToWindow) return
                phase += if (searching) 0.04f else 0.014f
                if (phase > 1000f) phase = 0f
                invalidate()
                postOnAnimation(this)
            }
        }

        fun setSearching(value: Boolean) {
            searching = value
            invalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            removeCallbacks(ticker)
            postOnAnimation(ticker)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(ticker)
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val base = minOf(width, height).toFloat()
            val radius = base * 0.27f
            val pulse = 0.5f + 0.5f * sin(phase * 1.6f)

            val glowRadius = radius * (2.1f + if (searching) pulse * 0.45f else pulse * 0.12f)
            glowPaint.shader = RadialGradient(
                cx, cy, glowRadius,
                intArrayOf(
                    Color.argb(150, 80, 140, 255),
                    Color.argb(90, 160, 90, 255),
                    Color.argb(44, 255, 90, 180),
                    Color.argb(0, 255, 90, 180)
                ),
                floatArrayOf(0f, 0.4f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, glowRadius, glowPaint)

            val matrix = Matrix()
            matrix.setRotate((phase * 52f) % 360f, cx, cy)
            val sweep = SweepGradient(cx, cy, orbColors, null)
            sweep.setLocalMatrix(matrix)
            fillPaint.shader = sweep
            canvas.drawCircle(cx, cy, radius, fillPaint)

            // Soft bright center.
            fillPaint.shader = RadialGradient(
                cx - radius * 0.12f, cy - radius * 0.16f, radius * 1.05f,
                intArrayOf(
                    Color.argb(220, 255, 255, 255),
                    Color.argb(60, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius, fillPaint)

            val arcRadius = radius * 1.45f
            val arcShade = SweepGradient(
                cx, cy,
                intArrayOf(Color.TRANSPARENT, Color.parseColor("#FF56E2FF")),
                floatArrayOf(0f, 1f)
            )
            arcShade.setLocalMatrix(matrix)
            arcPaint.shader = arcShade
            arcPaint.strokeWidth = base * 0.05f
            canvas.drawArc(
                cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius,
                (phase * 70f) % 360f,
                if (searching) 240f else 130f,
                false,
                arcPaint
            )
        }
    }
}
