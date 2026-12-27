package com.example.myassistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

// Freefall-style click-through guide overlay.
// Draws boxes, circles, arrows, highlight bars and a text card without taking touch.
// In STEALTH / SILENT mode it drops the card and text, and shows subtle outlines only.
object GuideOverlay {

    enum class Shape { BOX, CIRCLE, ARROW, HIGHLIGHT }

    data class GuideMark(
        val shape: Shape,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val label: String = "",
        val stepNumber: Int? = null,
        val accentColor: Int = 0xFF38E8FF.toInt()
    )

    private const val DEFAULT_DURATION_MS = 12_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayWm: WindowManager? = null
    private var clearRunnable: Runnable? = null

    fun isShowing(): Boolean = synchronized(lock) { overlayView != null }

    private fun canDrawOverlay(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun show(
        context: Context,
        marks: List<GuideMark>,
        cardTitle: String = "",
        cardSteps: List<String> = emptyList(),
        durationMs: Long = DEFAULT_DURATION_MS
    ): Boolean {
        val app = context.applicationContext
        if (!canDrawOverlay(app)) return false
        if (marks.isEmpty() && cardSteps.isEmpty() && cardTitle.isBlank()) return false
        val stealth = MaplePersonaStore.getActiveModeBehavior().hideMessagePreviews
        var result = true
        val work = {
            result = showOnMain(
                app,
                marks,
                cardTitle,
                cardSteps,
                stealth,
                durationMs.coerceAtLeast(800L)
            )
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            work()
            return result
        }
        mainHandler.post { work() }
        return true
    }

    fun pointAt(
        context: Context,
        targetX: Float,
        targetY: Float,
        label: String,
        durationMs: Long = 9_000L
    ): Boolean {
        val x = targetX.coerceIn(0f, 1f)
        val y = targetY.coerceIn(0f, 1f)
        val rx = 0.085f
        val ry = 0.05f
        val circle = GuideMark(
            shape = Shape.CIRCLE,
            left = (x - rx).coerceAtLeast(0f),
            top = (y - ry).coerceAtLeast(0f),
            right = (x + rx).coerceAtMost(1f),
            bottom = (y + ry).coerceAtMost(1f),
            label = label,
            stepNumber = 1
        )
        val arrow = GuideMark(
            shape = Shape.ARROW,
            left = (x - 0.20f).coerceIn(0.02f, 0.98f),
            top = (y - 0.20f).coerceIn(0.02f, 0.98f),
            right = (x - 0.07f).coerceIn(0.03f, 0.97f),
            bottom = (y - 0.11f).coerceIn(0.03f, 0.97f)
        )
        return show(
            context = context,
            marks = listOf(circle, arrow),
            cardTitle = label,
            cardSteps = emptyList(),
            durationMs = durationMs
        )
    }

    fun showSafetyAlert(
        context: Context,
        title: String,
        summaryLines: List<String>,
        durationMs: Long = 10_000L
    ): Boolean {
        val red = Color.parseColor("#FF3B30")
        val bar = GuideMark(
            shape = Shape.HIGHLIGHT,
            left = 0f,
            top = 0f,
            right = 1f,
            bottom = 0.11f,
            label = title,
            accentColor = red
        )
        val lines = summaryLines
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .take(4)
        return show(
            context = context,
            marks = listOf(bar),
            cardTitle = title,
            cardSteps = lines,
            durationMs = durationMs
        )
    }

    fun clear() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            clearOnMain()
        } else {
            mainHandler.post { clearOnMain() }
        }
    }

    private fun clearOnMain() {
        clearRunnable?.let { mainHandler.removeCallbacks(it) }
        clearRunnable = null
        val view: View?
        val wm: WindowManager?
        synchronized(lock) {
            view = overlayView
            wm = overlayWm
            overlayView = null
            overlayParams = null
            overlayWm = null
        }
        if (view != null && wm != null) {
            try {
                wm.removeView(view)
            } catch (_: Exception) {
            }
        }
    }

    private fun showOnMain(
        app: Context,
        marks: List<GuideMark>,
        cardTitle: String,
        cardSteps: List<String>,
        stealth: Boolean,
        durationMs: Long
    ): Boolean {
        clearOnMain()
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        val view = GuideView(app, marks, cardTitle, cardSteps, stealth)
        try {
            wm.addView(view, params)
        } catch (_: Exception) {
            return false
        }
        synchronized(lock) {
            overlayView = view
            overlayParams = params
            overlayWm = wm
        }
        val runnable = Runnable { clearOnMain() }
        clearRunnable = runnable
        mainHandler.postDelayed(runnable, durationMs)
        return true
    }

    private class GuideView(
        context: Context,
        private val marks: List<GuideMark>,
        private val cardTitle: String,
        private val cardSteps: List<String>,
        private val stealth: Boolean
    ) : View(context) {

        private val density = resources.displayMetrics.density
        private val scaledDensity = resources.displayMetrics.scaledDensity
        private val rect = RectF()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            color = Color.WHITE
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = Color.WHITE
        }
        private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            color = Color.parseColor("#E6FFFFFF")
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            for (mark in marks) {
                drawMark(canvas, mark, w, h)
            }
            if (!stealth && (cardTitle.isNotBlank() || cardSteps.isNotEmpty())) {
                drawCard(canvas, w, h)
            }
        }

        private fun drawMark(canvas: Canvas, mark: GuideMark, w: Float, h: Float) {
            val accent = mark.accentColor
            var l = mark.left.coerceIn(0f, 1f) * w
            var t = mark.top.coerceIn(0f, 1f) * h
            var r = mark.right.coerceIn(0f, 1f) * w
            var b = mark.bottom.coerceIn(0f, 1f) * h
            if (r < l) { val tmp = l; l = r; r = tmp }
            if (b < t) { val tmp = t; t = b; b = tmp }
            val strokeAlpha = if (stealth) 130 else 255

            when (mark.shape) {
                Shape.HIGHLIGHT -> {
                    rect.set(l, t, r, b)
                    fillPaint.color = Color.argb(if (stealth) 22 else 78, Color.red(accent), Color.green(accent), Color.blue(accent))
                    canvas.drawRoundRect(rect, 14f * density, 14f * density, fillPaint)
                    strokePaint.pathEffect = null
                    strokePaint.strokeWidth = 3f * density
                    strokePaint.color = Color.argb(strokeAlpha, Color.red(accent), Color.green(accent), Color.blue(accent))
                    canvas.drawRoundRect(rect, 14f * density, 14f * density, strokePaint)
                }
                Shape.BOX -> {
                    rect.set(l, t, r, b)
                    fillPaint.color = Color.argb(if (stealth) 14 else 36, Color.red(accent), Color.green(accent), Color.blue(accent))
                    canvas.drawRoundRect(rect, 12f * density, 12f * density, fillPaint)
                    strokePaint.pathEffect = null
                    strokePaint.strokeWidth = (if (stealth) 2f else 3.5f) * density
                    strokePaint.color = Color.argb(strokeAlpha, Color.red(accent), Color.green(accent), Color.blue(accent))
                    canvas.drawRoundRect(rect, 12f * density, 12f * density, strokePaint)
                }
                Shape.CIRCLE -> {
                    rect.set(l, t, r, b)
                    fillPaint.color = Color.argb(if (stealth) 12 else 24, Color.red(accent), Color.green(accent), Color.blue(accent))
                    canvas.drawOval(rect, fillPaint)
                    strokePaint.strokeWidth = (if (stealth) 2f else 3.5f) * density
                    strokePaint.color = Color.argb(strokeAlpha, Color.red(accent), Color.green(accent), Color.blue(accent))
                    strokePaint.pathEffect = if (stealth) null else DashPathEffect(floatArrayOf(16f * density, 10f * density), 0f)
                    canvas.drawOval(rect, strokePaint)
                    strokePaint.pathEffect = null
                }
                Shape.ARROW -> {
                    strokePaint.pathEffect = null
                    strokePaint.strokeWidth = (if (stealth) 2.5f else 4.5f) * density
                    strokePaint.color = Color.argb(strokeAlpha, Color.red(accent), Color.green(accent), Color.blue(accent))
                    canvas.drawLine(l, t, r, b, strokePaint)
                    val angle = atan2((b - t).toDouble(), (r - l).toDouble())
                    val head = 18f * density
                    for (spread in doubleArrayOf(0.55, -0.55)) {
                        val a = angle + spread + Math.PI
                        val hx = r + (cos(a) * head).toFloat()
                        val hy = b + (sin(a) * head).toFloat()
                        canvas.drawLine(r, b, hx, hy, strokePaint)
                    }
                }
            }

            if (stealth) return

            mark.stepNumber?.let { number ->
                val badgeRadius = 12f * density
                val cx = l.coerceAtLeast(badgeRadius + 4f * density)
                val cy = t.coerceAtLeast(badgeRadius + 4f * density)
                fillPaint.color = accent
                canvas.drawCircle(cx, cy, badgeRadius, fillPaint)
                textPaint.textSize = 13f * scaledDensity
                textPaint.typeface = Typeface.DEFAULT_BOLD
                textPaint.color = Color.parseColor("#FF101014")
                textPaint.textAlign = Paint.Align.CENTER
                val fm = textPaint.fontMetrics
                val baseline = cy - (fm.ascent + fm.descent) / 2f
                canvas.drawText(number.toString(), cx, baseline, textPaint)
                textPaint.textAlign = Paint.Align.LEFT
            }

            if (mark.label.isNotBlank() && (mark.shape == Shape.BOX || mark.shape == Shape.CIRCLE)) {
                drawLabelPill(canvas, mark.label, l, t, b, w, accent)
            }
        }

        private fun drawLabelPill(
            canvas: Canvas,
            label: String,
            l: Float,
            t: Float,
            b: Float,
            screenW: Float,
            accent: Int
        ) {
            textPaint.textSize = 13f * scaledDensity
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.color = Color.WHITE
            val padH = 10f * density
            val padV = 6f * density
            val maxW = (screenW - 24f * density).coerceAtLeast(40f * density)
            val text = ellipsize(textPaint, label, maxW - padH * 2f)
            val tw = textPaint.measureText(text)
            val fm = textPaint.fontMetrics
            val lineH = fm.descent - fm.ascent
            val pillW = tw + padH * 2f
            val pillH = lineH + padV * 2f
            var px = (l + 8f * density).coerceIn(12f * density, (screenW - pillW - 12f * density).coerceAtLeast(12f * density))
            var py = t - pillH - 8f * density
            if (py < 12f * density) py = b + 8f * density
            rect.set(px, py, px + pillW, py + pillH)
            fillPaint.color = Color.parseColor("#E61C1C1E")
            canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, fillPaint)
            strokePaint.pathEffect = null
            strokePaint.strokeWidth = 1.5f * density
            strokePaint.color = accent
            canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, strokePaint)
            canvas.drawText(text, px + padH, py + padV - fm.ascent, textPaint)
        }

        private fun drawCard(canvas: Canvas, w: Float, h: Float) {
            val accent = marks.firstOrNull()?.accentColor ?: 0xFF38E8FF.toInt()
            val pad = 16f * density
            val maxW = (w - 32f * density).coerceAtLeast(120f * density)
            val cardW = maxW.coerceAtMost(600f * density)
            val innerW = cardW - pad * 2f

            titlePaint.textSize = 16f * scaledDensity
            val title = if (cardTitle.isBlank()) "Maple Guide" else ellipsize(titlePaint, cardTitle, innerW)
            val titleFm = titlePaint.fontMetrics
            val titleH = titleFm.descent - titleFm.ascent

            stepPaint.textSize = 14f * scaledDensity
            val stepFm = stepPaint.fontMetrics
            val stepLineH = (stepFm.descent - stepFm.ascent) + 6f * density
            val steps = cardSteps.take(6).map { ellipsize(stepPaint, it, innerW) }
            val cardH = pad * 2f + titleH + (steps.size * stepLineH)

            val left = (w - cardW) / 2f
            val bottom = (h - 110f * density).coerceAtLeast(pad + cardH)
            val top = bottom - cardH
            rect.set(left, top, left + cardW, bottom)
            cardPaint.color = Color.parseColor("#EE141416")
            canvas.drawRoundRect(rect, 18f * density, 18f * density, cardPaint)
            strokePaint.pathEffect = null
            strokePaint.strokeWidth = 2f * density
            strokePaint.color = accent
            canvas.drawRoundRect(rect, 18f * density, 18f * density, strokePaint)

            // Accent bar on the left edge of the card.
            rect.set(left, top, left + 5f * density, bottom)
            fillPaint.color = accent
            canvas.drawRoundRect(rect, 3f * density, 3f * density, fillPaint)

            var y = top + pad
            canvas.drawText(title, left + pad, y - titleFm.ascent, titlePaint)
            y += titleH
            for (line in steps) {
                y += 4f * density
                canvas.drawText(line, left + pad, y - stepFm.ascent, stepPaint)
                y += stepLineH
            }
        }

        private fun ellipsize(paint: Paint, text: String, maxWidth: Float): String {
            val clean = text.trim()
            if (clean.isEmpty() || maxWidth <= 0f) return ""
            if (paint.measureText(clean) <= maxWidth) return clean
            val dots = "..."
            var end = clean.length
            while (end > 1 && paint.measureText(clean.substring(0, end) + dots) > maxWidth) {
                end--
            }
            return clean.substring(0, end).trimEnd() + dots
        }
    }
}
