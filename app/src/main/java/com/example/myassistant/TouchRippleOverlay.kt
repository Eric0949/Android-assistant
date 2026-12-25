package com.example.myassistant

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Draws a natural finger touch dot on screen while Maple taps, holds or swipes.
 * Looks like the phone's own "Show taps" mark, so the action looks user-made.
 */
object TouchRippleOverlay {

    private val mainHandler = Handler(Looper.getMainLooper())

    fun showTapRipple(context: Context, x: Float, y: Float) {
        showTouch(context, x, y)
    }

    fun showTouch(context: Context, x: Float, y: Float) {
        mainHandler.post { addDot(context, x, y, 0L, null, 0L, 0L) }
    }

    fun showHold(context: Context, x: Float, y: Float, holdMs: Long) {
        mainHandler.post { addDot(context, x, y, holdMs.coerceAtLeast(60L), null, 0L, 0L) }
    }

    fun showSwipe(context: Context, path: Path, durationMs: Long, startDelayMs: Long = 0L) {
        mainHandler.post { addDot(context, 0f, 0f, 0L, path, durationMs.coerceAtLeast(80L), startDelayMs) }
    }

    fun showDoubleTap(context: Context, x1: Float, y1: Float, x2: Float, y2: Float, gapMs: Long) {
        showTouch(context, x1, y1)
        mainHandler.postDelayed({ addDot(context, x2, y2, 0L, null, 0L, 0L) }, gapMs.coerceAtLeast(80L))
    }

    private fun addDot(
        context: Context,
        x: Float,
        y: Float,
        holdMs: Long,
        path: Path?,
        pathMs: Long,
        startDelayMs: Long
    ) {
        try {
            val appCtx = context.applicationContext
            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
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
                this.x = 0
                this.y = 0
            }
            val view = TouchDotView(appCtx)
            wm.addView(view, params)
            view.play(x, y, holdMs, path, pathMs, startDelayMs) {
                try {
                    wm.removeView(view)
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    private class TouchDotView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val dotRadius = 10f * density
        private var cx = 0f
        private var cy = 0f
        private var alphaF = 1f
        private var scaleF = 1f

        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.BLACK
            strokeWidth = 1.5f * density
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }

        fun play(
            x: Float,
            y: Float,
            holdMs: Long,
            path: Path?,
            pathMs: Long,
            startDelayMs: Long,
            onFinished: () -> Unit
        ) {
            cx = x
            cy = y
            val measure = path?.let { PathMeasure(it, false) }
            val total = if (measure != null) pathMs else holdMs + 300L
            val anim = ValueAnimator.ofFloat(0f, 1f)
            anim.duration = total.coerceAtLeast(120L)
            anim.startDelay = startDelayMs.coerceAtLeast(0L)
            anim.addUpdateListener { a ->
                val t = (a.animatedValue as Float).coerceIn(0f, 1f)
                if (measure != null) {
                    val pos = FloatArray(2)
                    measure.getPosTan(measure.length * t, pos, null)
                    cx = pos[0]
                    cy = pos[1]
                    val fadeStart = 0.86f
                    alphaF = if (t > fadeStart) ((1f - t) / (1f - fadeStart)).coerceIn(0f, 1f) else 1f
                    scaleF = 0.85f + 0.15f * minOf(1f, t * 10f)
                } else {
                    val appear = 0.14f
                    scaleF = if (t < appear) 0.55f + 0.45f * (t / appear) else 1f
                    val fadeStart = if (holdMs > 0L) holdMs.toFloat() / total.toFloat() else 0.55f
                    alphaF = if (t > fadeStart) ((1f - t) / (1f - fadeStart)).coerceIn(0f, 1f) else 1f
                }
                invalidate()
            }
            anim.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    onFinished()
                }
            })
            anim.start()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val r = dotRadius * scaleF
            haloPaint.alpha = (66 * alphaF).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, r * 1.9f, haloPaint)
            edgePaint.alpha = (80 * alphaF).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, r, edgePaint)
            dotPaint.alpha = (235 * alphaF).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, r, dotPaint)
        }
    }
}
