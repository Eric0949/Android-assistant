package com.example.myassistant

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.sin

// Siri-style floating Maple panel for web search and price checks.
// Searching: compact strip with the glowing orb and a status line.
// Result with a link: card with a real link preview (image, domain, title, description),
// then the reply and OPEN LINK / CLOSE buttons.
object SearchPopup {
    private const val AUTO_HIDE_RESULT_MS = 28_000L
    private const val AUTO_HIDE_SEARCH_MS = 150_000L
    private const val HEADER_HEIGHT_DP = 170
    private const val REPLY_MAX_HEIGHT_DP = 220
    private const val BG_COLOR = "#F2131418"

    // One tappable place row. Tap opens Google Maps to that place.
    data class PlaceChoice(val name: String, val detail: String, val query: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val accent = Color.parseColor("#8AB4F8")

    private var appContext: Context? = null
    private var root: View? = null
    private var searchStrip: LinearLayout? = null
    private var orb: GlowOrbView? = null
    private var stripTitle: TextView? = null
    private var stripStatus: TextView? = null
    private var resultCard: LinearLayout? = null
    private var headerContainer: TopRoundedFrame? = null
    private var shimmerView: ShimmerView? = null
    private var headerImage: ImageView? = null
    private var headerFade: View? = null
    private var domainRow: LinearLayout? = null
    private var domainView: TextView? = null
    private var previewTitleView: TextView? = null
    private var previewDescView: TextView? = null
    private var dividerView: View? = null
    private var sectionLabel: TextView? = null
    private var replyScroll: MaxHeightScrollView? = null
    private var bodyView: TextView? = null
    private var choicesView: LinearLayout? = null
    private var actionRow: LinearLayout? = null
    private var linkButton: TextView? = null
    private var closeButton: TextView? = null
    private var currentLink: String? = null
    private var previewGeneration = 0
    private var previewJob: Job? = null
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
            if (searchStrip?.visibility == View.VISIBLE) {
                stripStatus?.text = text
            } else {
                bodyView?.text = text
            }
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
            // ScamShield guard: the preview fetch and OPEN LINK never run for a high-risk link.
            val checkedLink = link?.trim().orEmpty().let { raw ->
                if (raw.isBlank()) null
                else if (ScamShield.scanText(raw).level == ScamShield.LEVEL_HIGH_RISK) null
                else raw
            }
            show(
                ctx,
                title,
                null,
                body,
                searching = false,
                link = checkedLink,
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
                null,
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
        if (searching) {
            resultCard?.visibility = View.GONE
            searchStrip?.visibility = View.VISIBLE
            stripTitle?.text = title
            val status = query?.takeIf { it.isNotBlank() }
                ?: body.takeIf { it.isNotBlank() }
                ?: "Please wait..."
            stripStatus?.text = status
            orb?.setSearching(true)
            previewJob?.cancel()
            previewJob = null
            previewGeneration++
            currentLink = null
        } else {
            searchStrip?.visibility = View.GONE
            resultCard?.visibility = View.VISIBLE
            currentLink = link
            val hasLink = !link.isNullOrBlank()
            if (choices != null) {
                hidePreview()
                sectionLabel?.text = title.uppercase()
                bodyView?.text = ""
                replyScroll?.visibility = View.GONE
                populateChoices(ctx, choices)
                styleActions(ctx, hasOpen = false)
            } else if (hasLink) {
                val url = link ?: ""
                showPreviewLoading(url, title)
                sectionLabel?.text = "WHAT MAPLE FOUND"
                bodyView?.text = body
                replyScroll?.visibility = View.VISIBLE
                populateChoices(ctx, null)
                styleActions(ctx, hasOpen = true)
                startPreviewFetch(ctx, title, url)
            } else {
                hidePreview()
                sectionLabel?.text = title.uppercase()
                bodyView?.text = body
                replyScroll?.visibility = View.VISIBLE
                populateChoices(ctx, null)
                styleActions(ctx, hasOpen = false)
            }
        }
        mainHandler.removeCallbacks(hideTask)
        mainHandler.postDelayed(hideTask, autoHideMs)
    }

    private fun showPreviewLoading(url: String, fallbackTitle: String) {
        headerContainer?.visibility = View.VISIBLE
        shimmerView?.visibility = View.VISIBLE
        headerImage?.visibility = View.GONE
        headerImage?.setImageDrawable(null)
        headerFade?.visibility = View.GONE
        domainRow?.visibility = View.VISIBLE
        domainView?.text = hostOf(url)
        previewTitleView?.text = fallbackTitle
        previewTitleView?.visibility = View.VISIBLE
        previewDescView?.text = ""
        previewDescView?.visibility = View.GONE
        dividerView?.visibility = View.VISIBLE
    }

    private fun hidePreview() {
        headerContainer?.visibility = View.GONE
        domainRow?.visibility = View.GONE
        previewTitleView?.visibility = View.GONE
        previewDescView?.visibility = View.GONE
        dividerView?.visibility = View.GONE
    }

    private fun startPreviewFetch(ctx: Context, fallbackTitle: String, link: String) {
        previewJob?.cancel()
        val gen = ++previewGeneration
        previewJob = scope.launch {
            val preview = try {
                LinkPreviewFetcher.fetch(link)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (gen != previewGeneration || root == null) return@launch
            applyPreview(preview, fallbackTitle, link)
        }
    }

    private fun applyPreview(preview: LinkPreview?, fallbackTitle: String, link: String) {
        val domainText = preview?.domain?.takeIf { it.isNotBlank() } ?: hostOf(link)
        domainView?.text = domainText
        val realTitle = preview?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle
        previewTitleView?.text = realTitle
        previewTitleView?.visibility = View.VISIBLE
        val desc = preview?.description.orEmpty().trim()
        if (desc.isBlank()) {
            previewDescView?.visibility = View.GONE
        } else {
            previewDescView?.text = desc
            previewDescView?.visibility = View.VISIBLE
        }
        val thumb: Bitmap? = preview?.thumbnail
        if (thumb != null) {
            shimmerView?.visibility = View.GONE
            headerImage?.setImageBitmap(thumb)
            headerImage?.visibility = View.VISIBLE
            headerImage?.alpha = 0f
            headerImage?.animate()?.alpha(1f)?.setDuration(220L)?.start()
            headerFade?.visibility = View.VISIBLE
        } else {
            // No image came back: drop the header so the card stays compact.
            headerContainer?.visibility = View.GONE
        }
    }

    private fun styleActions(ctx: Context, hasOpen: Boolean) {
        val open = linkButton ?: return
        val close = closeButton ?: return
        open.visibility = if (hasOpen) View.VISIBLE else View.GONE
        if (hasOpen) {
            open.layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                62f
            ).apply { rightMargin = dp(ctx, 10) }
            close.layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                38f
            )
        } else {
            close.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun hostOf(url: String): String {
        val host = try {
            Uri.parse(url).host.orEmpty()
        } catch (_: Exception) {
            ""
        }.ifBlank {
            url.substringAfter("://", url)
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringBefore(':')
        }
        return host.lowercase().removePrefix("www.").trim('.')
    }

    private fun ensureCard(ctx: Context) {
        if (root != null) return
        val cardRadius = dp(ctx, 24)

        // Compact searching strip: small orb + one or two lines of status text.
        val strip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 16), dp(ctx, 10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(BG_COLOR))
                cornerRadius = dp(ctx, 28).toFloat()
                setStroke(dp(ctx, 1), Color.parseColor("#33FFFFFF"))
            }
            elevation = dp(ctx, 12).toFloat()
            visibility = View.GONE
        }
        val glow = GlowOrbView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 40), dp(ctx, 40))
        }
        val stripTexts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { leftMargin = dp(ctx, 10) }
        }
        val titleLine = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val statusLine = TextView(ctx).apply {
            setTextColor(Color.parseColor("#B8BECC"))
            textSize = 12.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.05f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 2) }
        }
        stripTexts.addView(titleLine)
        stripTexts.addView(statusLine)
        strip.addView(glow)
        strip.addView(stripTexts)

        // Result card.
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(BG_COLOR))
                cornerRadius = cardRadius.toFloat()
                setStroke(dp(ctx, 1), Color.parseColor("#33FFFFFF"))
            }
            elevation = dp(ctx, 12).toFloat()
            visibility = View.GONE
        }

        // Image header with rounded top corners only.
        val header = TopRoundedFrame(ctx, cardRadius.toFloat()).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(ctx, HEADER_HEIGHT_DP)
            )
            visibility = View.GONE
        }
        val shimmer = ShimmerView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val image = ImageView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        val fade = View(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(ctx, 64)
            ).apply { gravity = Gravity.BOTTOM }
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, 0x99000000.toInt())
            )
            visibility = View.GONE
        }
        header.addView(shimmer)
        header.addView(image)
        header.addView(fade)

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 14))
        }

        // Domain row: colored dot + bold accent domain label.
        val domainBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val dot = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accent)
            }
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 8), dp(ctx, 8)).apply {
                rightMargin = dp(ctx, 7)
            }
        }
        val domainText = TextView(ctx).apply {
            setTextColor(accent)
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.03f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        domainBox.addView(dot)
        domainBox.addView(domainText)

        val previewTitle = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.08f)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 6) }
        }
        val previewDesc = TextView(ctx).apply {
            setTextColor(Color.parseColor("#B8BECC"))
            textSize = 13f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.12f)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 4) }
        }
        val divider = View(ctx).apply {
            setBackgroundColor(Color.parseColor("#22FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(ctx, 1)
            ).apply { topMargin = dp(ctx, 12) }
            visibility = View.GONE
        }
        val label = TextView(ctx).apply {
            setTextColor(Color.parseColor("#9EA3B0"))
            textSize = 11f
            letterSpacing = 0.18f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 10) }
        }
        val scroll = MaxHeightScrollView(ctx).apply {
            maxHeight = dp(ctx, REPLY_MAX_HEIGHT_DP)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 6) }
        }
        val body = TextView(ctx).apply {
            setTextColor(Color.parseColor("#F1F3F7"))
            textSize = 14f
            setLineSpacing(0f, 1.16f)
        }
        scroll.addView(
            body,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val choicesBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 8) }
        }
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 14) }
        }
        val openButton = actionButton(ctx, "OPEN LINK", Color.WHITE, gradientFill = true).apply {
            setOnClickListener {
                val url = currentLink
                if (!url.isNullOrBlank()) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        ctx.startActivity(intent)
                    } catch (_: Exception) {
                    }
                }
                removeCard()
            }
        }
        val closeBtn = actionButton(ctx, "CLOSE", Color.parseColor("#C9CDD6"), gradientFill = false).apply {
            setOnClickListener { removeCard() }
        }
        actions.addView(openButton)
        actions.addView(closeBtn)

        content.addView(domainBox)
        content.addView(previewTitle)
        content.addView(previewDesc)
        content.addView(divider)
        content.addView(label)
        content.addView(scroll)
        content.addView(choicesBox)
        content.addView(actions)
        card.addView(header)
        card.addView(content)

        val outer = FrameLayout(ctx).apply {
            setPadding(dp(ctx, 14), 0, dp(ctx, 14), 0)
            addView(
                strip,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                card,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        appContext = ctx
        searchStrip = strip
        orb = glow
        stripTitle = titleLine
        stripStatus = statusLine
        resultCard = card
        headerContainer = header
        shimmerView = shimmer
        headerImage = image
        headerFade = fade
        domainRow = domainBox
        domainView = domainText
        previewTitleView = previewTitle
        previewDescView = previewDesc
        dividerView = divider
        sectionLabel = label
        replyScroll = scroll
        bodyView = body
        choicesView = choicesBox
        actionRow = actions
        linkButton = openButton
        closeButton = closeBtn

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
            outer.translationY = dp(ctx, 28).toFloat()
            wm.addView(outer, params)
            root = outer
            outer.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(200L)
                .start()
        } catch (_: Exception) {
            root = null
            clearRefs()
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

    private fun actionButton(
        ctx: Context,
        label: String,
        textColor: Int,
        gradientFill: Boolean
    ): TextView = TextView(ctx).apply {
        text = label
        setTextColor(textColor)
        textSize = 13f
        setTypeface(typeface, Typeface.BOLD)
        letterSpacing = 0.05f
        gravity = Gravity.CENTER
        setPadding(dp(ctx, 16), dp(ctx, 11), dp(ctx, 16), dp(ctx, 11))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        background = if (gradientFill) {
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#3B8BFF"), Color.parseColor("#9B5CFF"))
            ).apply { cornerRadius = dp(ctx, 22).toFloat() }
        } else {
            GradientDrawable().apply {
                setColor(Color.parseColor("#2A2C33"))
                cornerRadius = dp(ctx, 22).toFloat()
            }
        }
    }

    private fun clearRefs() {
        searchStrip = null
        orb = null
        stripTitle = null
        stripStatus = null
        resultCard = null
        headerContainer = null
        shimmerView = null
        headerImage = null
        headerFade = null
        domainRow = null
        domainView = null
        previewTitleView = null
        previewDescView = null
        dividerView = null
        sectionLabel = null
        replyScroll = null
        bodyView = null
        choicesView = null
        actionRow = null
        linkButton = null
        closeButton = null
    }

    private fun removeCard() {
        mainHandler.removeCallbacks(hideTask)
        previewJob?.cancel()
        previewJob = null
        previewGeneration++
        val view = root ?: run {
            clearRefs()
            currentLink = null
            return
        }
        root = null
        currentLink = null
        clearRefs()
        try {
            val wm = appContext?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.removeView(view)
        } catch (_: Exception) {
        }
    }

    // Frame that clips its children to the top rounded corners of the card.
    private class TopRoundedFrame(context: Context, private val radiusPx: Float) : FrameLayout(context) {
        private val clipPath = Path()

        override fun dispatchDraw(canvas: Canvas) {
            val r = radiusPx
            clipPath.reset()
            clipPath.addRoundRect(
                0f, 0f, width.toFloat(), height.toFloat(),
                floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f),
                Path.Direction.CW
            )
            val save = canvas.save()
            canvas.clipPath(clipPath)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(save)
        }
    }

    // Animated shimmer placeholder for the image header.
    private class ShimmerView(context: Context) : View(context) {
        private var phase = -1f
        private val paint = Paint()
        private val matrix = Matrix()
        private val ticker = object : Runnable {
            override fun run() {
                if (!isAttachedToWindow || !isShown) return
                phase += 0.03f
                if (phase > 1.6f) phase = -1f
                invalidate()
                postOnAnimation(this)
            }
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

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            if (visibility == View.VISIBLE && isAttachedToWindow) {
                removeCallbacks(ticker)
                postOnAnimation(ticker)
            } else {
                removeCallbacks(ticker)
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val gradient = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    Color.parseColor("#FF1B1D24"),
                    Color.parseColor("#FF2E3442"),
                    Color.parseColor("#FF1B1D24")
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            matrix.setTranslate(phase * w, 0f)
            gradient.setLocalMatrix(matrix)
            paint.shader = gradient
            canvas.drawRect(0f, 0f, w, h, paint)
        }
    }

    // Scroll view that never grows past its max height (keeps the reply scrollable).
    private class MaxHeightScrollView(context: Context) : ScrollView(context) {
        var maxHeight: Int = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            var spec = heightMeasureSpec
            if (maxHeight > 0) {
                val mode = MeasureSpec.getMode(heightMeasureSpec)
                val size = MeasureSpec.getSize(heightMeasureSpec)
                if (mode == MeasureSpec.UNSPECIFIED || size > maxHeight) {
                    spec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST)
                }
            }
            super.onMeasure(widthMeasureSpec, spec)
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
                if (!isAttachedToWindow || !isShown) return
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

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            if (visibility == View.VISIBLE && isAttachedToWindow) {
                removeCallbacks(ticker)
                postOnAnimation(ticker)
            } else {
                removeCallbacks(ticker)
            }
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
