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
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

// Siri-style floating Maple panel for web search and price checks.
// Searching: compact strip with the glowing orb and a status line.
// Result with a link: card with a real link preview (image, domain, title, description),
// then the reply and OPEN LINK / CLOSE buttons.
// Nearby places: swipeable place cards with a photo header, name, distance, address,
// and a DIRECTIONS / CLOSE row.
object SearchPopup {
    private const val AUTO_HIDE_RESULT_MS = 28_000L
    private const val AUTO_HIDE_SEARCH_MS = 150_000L
    private const val HEADER_HEIGHT_DP = 170
    private const val REPLY_MAX_HEIGHT_DP = 220
    private const val BG_COLOR = "#F2131418"

    // One nearby place. Tap DIRECTIONS to open Google Maps to that place.
    // The first three fields keep the old call shape. The rest are optional.
    data class PlaceChoice(
        val name: String,
        val detail: String,
        val query: String,
        val distanceLabel: String = "",
        val tagLabel: String = "",
        val rating: Double? = null,
        val address: String = "",
        val latitude: Double? = null,
        val longitude: Double? = null,
        val photoUrl: String? = null
    )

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
    private var actionRow: LinearLayout? = null
    private var linkButton: TextView? = null
    private var closeButton: TextView? = null
    private var currentLink: String? = null
    private var previewGeneration = 0
    private var previewJob: Job? = null

    // Nearby places card state.
    private var placesCard: LinearLayout? = null
    private var placesPager: CardPagerView? = null
    private var placesDots: LinearLayout? = null
    private var placesDirectionsButton: TextView? = null
    private var placesTitleLabel: TextView? = null
    private var placesCounter: TextView? = null
    private var currentPlaces: List<PlaceChoice> = emptyList()
    private var placesImageJobs: MutableList<Job> = mutableListOf()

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

    // Show up to 3 places as swipeable cards. DIRECTIONS opens Maps to the chosen place.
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
            placesCard?.visibility = View.GONE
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
            cancelPlaceImageJobs()
            currentLink = null
        } else {
            searchStrip?.visibility = View.GONE
            if (choices != null) {
                showPlaces(ctx, title, choices)
            } else {
                placesCard?.visibility = View.GONE
                cancelPlaceImageJobs()
                resultCard?.visibility = View.VISIBLE
                currentLink = link
                val hasLink = !link.isNullOrBlank()
                if (hasLink) {
                    val url = link ?: ""
                    showPreviewLoading(url, title)
                    sectionLabel?.text = "WHAT MAPLE FOUND"
                    bodyView?.text = body
                    replyScroll?.visibility = View.VISIBLE
                    styleActions(ctx, hasOpen = true)
                    startPreviewFetch(ctx, title, url)
                } else {
                    hidePreview()
                    sectionLabel?.text = title.uppercase()
                    bodyView?.text = body
                    replyScroll?.visibility = View.VISIBLE
                    styleActions(ctx, hasOpen = false)
                }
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
        content.addView(actions)
        card.addView(header)
        card.addView(content)

        // Nearby places card.
        val places = buildPlacesCard(ctx)
        places.visibility = View.GONE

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
            addView(
                places,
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
        actionRow = actions
        linkButton = openButton
        closeButton = closeBtn
        placesCard = places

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

    // --- Places (nearby-search) card ---

    private fun showPlaces(ctx: Context, title: String, places: List<PlaceChoice>) {
        cancelPlaceImageJobs()
        searchStrip?.visibility = View.GONE
        resultCard?.visibility = View.GONE
        placesCard?.visibility = View.VISIBLE
        currentPlaces = places
        placesTitleLabel?.text = title.uppercase()
        placesCounter?.text = "(1/${places.size.coerceAtLeast(1)})"

        val pager = placesPager ?: return
        val cardWidthPx = pager.cardWidthPx
        val cardViews = places.map { place -> buildPlaceCardContent(ctx, place, cardWidthPx) }
        pager.setCards(cardViews.map { it.root })
        buildDots(ctx, places.size, 0)
        placesDirectionsButton?.setOnClickListener {
            val place = currentPlaces.getOrNull(pager.currentIndex) ?: return@setOnClickListener
            openDirections(ctx, place)
        }
        pager.onIndexChanged = { idx ->
            buildDots(ctx, places.size, idx)
            placesCounter?.text = "(${idx + 1}/${places.size})"
        }

        // Load each place photo off the main thread. When a place has no photo,
        // or the photo fails to load, show a map of its location instead.
        cardViews.forEachIndexed { i, holder ->
            val place = places[i]
            val url = place.photoUrl?.takeIf { it.isNotBlank() }
            val lat = place.latitude
            val lon = place.longitude
            if (url == null && (lat == null || lon == null)) return@forEachIndexed
            val job = scope.launch {
                var bmp: Bitmap? = null
                if (url != null) {
                    bmp = try {
                        LinkPreviewFetcher.fetchImage(url)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                if (bmp != null) {
                    if (root != null) {
                        holder.image.setImageBitmap(bmp)
                        holder.image.visibility = View.VISIBLE
                        holder.placeholder.visibility = View.GONE
                        holder.pin.visibility = View.GONE
                    }
                    return@launch
                }
                if (lat == null || lon == null) return@launch
                val map = try {
                    loadPlaceMap(lat, lon, holder.frameWidth, holder.frameHeight)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: return@launch
                if (root == null) return@launch
                holder.image.setImageBitmap(map.first)
                holder.image.visibility = View.VISIBLE
                holder.placeholder.visibility = View.GONE
                holder.pin.visibility = View.VISIBLE
                positionPin(holder, map.second, map.third)
            }
            placesImageJobs.add(job)
        }
    }

    // Build a small map image for a place that has no photo. It reads one
    // OpenStreetMap tile and crops it around the place. No API key is needed.
    private suspend fun loadPlaceMap(
        lat: Double,
        lon: Double,
        frameWidth: Int,
        frameHeight: Int
    ): Triple<Bitmap, Float, Float>? {
        val zoom = 16
        val tiles = (1 shl zoom).toDouble()
        val latRad = Math.toRadians(lat.coerceIn(-85.05, 85.05))
        val xF = (lon + 180.0) / 360.0 * tiles
        val yF = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * tiles
        val tileX = floor(xF).toInt()
        val tileY = floor(yF).toInt()
        val px = ((xF - tileX) * 256.0).toFloat()
        val py = ((yF - tileY) * 256.0).toFloat()
        val tile = LinkPreviewFetcher.fetchImage(
            "https://tile.openstreetmap.org/$zoom/$tileX/$tileY.png"
        ) ?: return null
        val tw = tile.width
        val th = tile.height
        if (tw <= 0 || th <= 0) return null
        val cropW = minOf(tw, 232)
        val ratio = if (frameWidth > 0) frameHeight.toFloat() / frameWidth.toFloat() else 0.4f
        val cropH = (cropW * ratio).roundToInt().coerceIn(32, th)
        val x0 = (px - cropW / 2f).roundToInt().coerceIn(0, tw - cropW)
        val y0 = (py - cropH / 2f).roundToInt().coerceIn(0, th - cropH)
        val crop = try {
            Bitmap.createBitmap(tile, x0, y0, cropW, cropH)
        } catch (_: Exception) {
            null
        } ?: return null
        val fx = ((px - x0) / cropW).coerceIn(0f, 1f)
        val fy = ((py - y0) / cropH).coerceIn(0f, 1f)
        return Triple(crop, fx, fy)
    }

    private fun positionPin(holder: PlaceCardViews, fx: Float, fy: Float) {
        val lp = holder.pin.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.leftMargin = ((holder.frameWidth - holder.pinSize) * fx.coerceIn(0f, 1f)).roundToInt()
        lp.topMargin = ((holder.frameHeight - holder.pinSize) * fy.coerceIn(0f, 1f)).roundToInt()
        lp.gravity = Gravity.TOP or Gravity.START
        holder.pin.layoutParams = lp
    }

    private fun cancelPlaceImageJobs() {
        placesImageJobs.forEach { it.cancel() }
        placesImageJobs.clear()
    }

    private fun openDirections(ctx: Context, place: PlaceChoice) {
        removeCard()
        OfflineCommandEngine.speak(ctx, "Opening Maps to ${place.name}.")
        scope.launch {
            val lat = place.latitude
            val lon = place.longitude
            var ok = false
            if (lat != null && lon != null) {
                try {
                    val geo = Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(place.name)})")
                    val intent = Intent(Intent.ACTION_VIEW, geo).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(intent)
                    ok = true
                } catch (_: Exception) {
                    ok = false
                }
            }
            if (!ok) ok = AppIntents.navigateGoogleMaps(ctx, place.query)
            if (!ok) Toast.makeText(ctx, "Could not open Maps.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildDots(ctx: Context, count: Int, activeIndex: Int) {
        val dots = placesDots ?: return
        dots.removeAllViews()
        for (i in 0 until count) {
            val dot = View(ctx).apply {
                val size = if (i == activeIndex) dp(ctx, 7) else dp(ctx, 6)
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    leftMargin = dp(ctx, 3)
                    rightMargin = dp(ctx, 3)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(
                        if (i == activeIndex) Color.parseColor("#56E2FF")
                        else Color.parseColor("#3A3D46")
                    )
                }
            }
            dots.addView(dot)
        }
    }

    private class PlaceCardViews(
        val root: View,
        val image: ImageView,
        val placeholder: View,
        val pin: TextView,
        val frameWidth: Int,
        val frameHeight: Int,
        val pinSize: Int
    )

    private fun buildPlaceCardContent(ctx: Context, place: PlaceChoice, widthPx: Int): PlaceCardViews {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(widthPx, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        val frameHeight = dp(ctx, 120)
        val pinSize = dp(ctx, 30)
        val imageFrame = TopRoundedFrame(ctx, dp(ctx, 24).toFloat()).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, frameHeight
            )
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.parseColor("#1B1D24"))
            }
        }
        val photoUrl = place.photoUrl
        val placeholder = View(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
            background = if (photoUrl.isNullOrBlank()) {
                // No photo available: a plain pin-on-gradient placeholder.
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.parseColor("#2A2E3A"), Color.parseColor("#1B1D24"))
                )
            } else {
                shimmerGradient()
            }
        }
        val img = ImageView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        val pin = TextView(ctx).apply {
            text = "\uD83D\uDCCD"
            textSize = 18f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(pinSize, pinSize).apply {
                leftMargin = (widthPx - pinSize) / 2
                topMargin = (frameHeight - pinSize) / 2
            }
            visibility = if (photoUrl.isNullOrBlank()) View.VISIBLE else View.GONE
        }
        imageFrame.addView(placeholder)
        imageFrame.addView(img)
        imageFrame.addView(pin)
        card.addView(imageFrame)

        val name = TextView(ctx).apply {
            text = place.name
            setTextColor(Color.WHITE)
            textSize = 15.5f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), 0)
        }
        card.addView(name)

        val metaText = buildString {
            if (place.distanceLabel.isNotBlank()) append(place.distanceLabel)
            if (place.tagLabel.isNotBlank()) {
                if (isNotEmpty()) append("  \u00b7  ")
                append(place.tagLabel)
            }
            val rating = place.rating
            if (rating != null) {
                if (isNotEmpty()) append("  \u00b7  ")
                append("\u2605 ${"%.1f".format(rating)}")
            }
        }
        if (metaText.isNotBlank()) {
            val meta = TextView(ctx).apply {
                text = metaText
                setTextColor(accent)
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(ctx, 16), dp(ctx, 4), dp(ctx, 16), 0)
            }
            card.addView(meta)
        }

        if (place.address.isNotBlank()) {
            val address = TextView(ctx).apply {
                text = place.address
                setTextColor(Color.parseColor("#AEB3C0"))
                textSize = 12.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.15f)
                setPadding(dp(ctx, 16), dp(ctx, 6), dp(ctx, 16), dp(ctx, 4))
            }
            card.addView(address)
        } else {
            card.setPadding(0, 0, 0, dp(ctx, 10))
        }

        return PlaceCardViews(card, img, placeholder, pin, widthPx, frameHeight, pinSize)
    }

    private fun buildPlacesCard(ctx: Context): LinearLayout {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground(ctx, radius = 26)
            elevation = dp(ctx, 14).toFloat()
            clipChildren = false
        }

        val label = TextView(ctx).apply {
            setTextColor(Color.parseColor("#6E7380"))
            textSize = 10.5f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.14f
            setPadding(dp(ctx, 18), dp(ctx, 14), dp(ctx, 18), dp(ctx, 6))
            text = "NEARBY"
        }
        placesTitleLabel = label
        card.addView(label)

        // Screen width minus the outer FrameLayout's 14dp side padding, so the
        // pager shows exactly one full-width card per page.
        val metrics = ctx.resources.displayMetrics
        val cardWidthPx = metrics.widthPixels - dp(ctx, 28)

        val pager = CardPagerView(ctx, cardWidthPx)
        placesPager = pager
        card.addView(
            pager,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val counter = TextView(ctx).apply {
            setTextColor(Color.parseColor("#AEB3C0"))
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 8), 0, 0)
            text = "(1/1)"
        }
        placesCounter = counter
        card.addView(counter)

        val dotsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 10), 0, dp(ctx, 4))
        }
        placesDots = dotsRow
        card.addView(dotsRow)

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 14), dp(ctx, 2), dp(ctx, 14), dp(ctx, 14))
        }
        val directions = actionButton(
            ctx, "DIRECTIONS", Color.WHITE, gradientFill = true
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 62f
            ).apply { rightMargin = dp(ctx, 10) }
        }
        placesDirectionsButton = directions
        val close = actionButton(
            ctx, "CLOSE", Color.parseColor("#C9CDD6"), gradientFill = false
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 38f
            )
            setOnClickListener { removeCard() }
        }
        row.addView(directions)
        row.addView(close)
        card.addView(row)

        return card
    }

    // Lightweight hand-rolled swipeable pager: drag-to-snap between full-width
    // cards, no extra Gradle dependency.
    private class CardPagerView(context: Context, val cardWidthPx: Int) : FrameLayout(context) {
        private val track = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        var currentIndex = 0
            private set
        private var cardCount = 0
        private var startX = 0f
        private var startTranslation = 0f
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var onIndexChanged: ((Int) -> Unit)? = null

        init {
            clipChildren = true
            clipToPadding = true
            addView(track, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }

        fun setCards(views: List<View>) {
            track.removeAllViews()
            cardCount = views.size
            val totalWidth = cardWidthPx * cardCount.coerceAtLeast(1)
            // The track must be wider than the FrameLayout. Force its full
            // width so the parent does not clamp the 2nd and 3rd cards to zero.
            track.layoutParams = LayoutParams(totalWidth, LayoutParams.WRAP_CONTENT)
            views.forEach { v ->
                val lp = v.layoutParams as? LinearLayout.LayoutParams
                    ?: LinearLayout.LayoutParams(cardWidthPx, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.width = cardWidthPx
                lp.height = LinearLayout.LayoutParams.WRAP_CONTENT
                v.layoutParams = lp
                track.addView(v)
            }
            currentIndex = 0
            track.translationX = 0f
            requestLayout()
            invalidate()
            post {
                requestLayout()
                invalidate()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val trackWidth = cardWidthPx * cardCount.coerceAtLeast(1)
            val heightMode = MeasureSpec.getMode(heightMeasureSpec)
            val trackHeightSpec = if (heightMode == MeasureSpec.UNSPECIFIED) {
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            } else {
                MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightMeasureSpec), MeasureSpec.AT_MOST)
            }
            track.measure(
                MeasureSpec.makeMeasureSpec(trackWidth, MeasureSpec.EXACTLY),
                trackHeightSpec
            )
            setMeasuredDimension(
                resolveSize(MeasureSpec.getSize(widthMeasureSpec), widthMeasureSpec),
                resolveSize(track.measuredHeight, heightMeasureSpec)
            )
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            track.layout(0, 0, track.measuredWidth, track.measuredHeight)
        }

        private fun goTo(newIndex: Int) {
            currentIndex = newIndex.coerceIn(0, (cardCount - 1).coerceAtLeast(0))
            val target = -currentIndex * cardWidthPx.toFloat()
            track.animate().translationX(target).setDuration(220L).start()
            onIndexChanged?.invoke(currentIndex)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (cardCount <= 1) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = ev.rawX
                    startTranslation = track.translationX
                }
                MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.abs(ev.rawX - startX) > touchSlop) return true
                }
            }
            return false
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (cardCount <= 1) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = ev.rawX
                    startTranslation = track.translationX
                    track.animate().cancel()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - startX
                    val minTranslation = -((cardCount - 1).coerceAtLeast(0) * cardWidthPx).toFloat()
                    track.translationX = (startTranslation + dx).coerceIn(minTranslation, 0f)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = ev.rawX - startX
                    val threshold = cardWidthPx * 0.22f
                    var target = currentIndex
                    if (dx <= -threshold) target = (currentIndex + 1).coerceAtMost(cardCount - 1)
                    else if (dx >= threshold) target = (currentIndex - 1).coerceAtLeast(0)
                    goTo(target)
                }
            }
            return true
        }
    }

    private fun cardBackground(ctx: Context, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(BG_COLOR))
            cornerRadius = dp(ctx, radius).toFloat()
            setStroke(dp(ctx, 1), Color.parseColor("#2AFFFFFF"))
        }

    private fun shimmerGradient(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(
            Color.parseColor("#1B1D24"),
            Color.parseColor("#23262F"),
            Color.parseColor("#1B1D24")
        )
    )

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
        actionRow = null
        linkButton = null
        closeButton = null
        placesCard = null
        placesPager = null
        placesDots = null
        placesDirectionsButton = null
        placesTitleLabel = null
        placesCounter = null
        currentPlaces = emptyList()
    }

    private fun removeCard() {
        mainHandler.removeCallbacks(hideTask)
        previewJob?.cancel()
        previewJob = null
        previewGeneration++
        cancelPlaceImageJobs()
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

    // Frame that clips its children to the top rounded corners.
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
