package com.wisperno.phone

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import kotlin.math.max
import kotlin.math.sin

/**
 * The floating bubble's face: the phone version of the PC app's floating pill (src/ui/floating_pill.py).
 * A dark capsule on a hard ink shadow. At rest five little bars and a connection dot; while you talk
 * [x] live lime waveform [check]; then three dots; then a lime tick.
 */
class PillView(context: Context) : View(context) {
    enum class Mode { IDLE, LISTENING, WORKING, SUCCESS, ERROR }

    var mode = Mode.IDLE
        set(v) {
            if (field == v) return
            if (v == Mode.LISTENING) { levels.fill(0f); smooth = 0f; input = 0f; lastShift = 0 }
            val from = drawnWidth()
            field = v
            morph(from)
        }
    /** Called when the window needs a new size: at the start and the end of a shape change. */
    var onShape: (() -> Unit)? = null
    /** Which side of its window the capsule hugs while changing shape: the screen edge it sits on. */
    var anchorRight = false
    var accent = Ui.PERIWINKLE
        set(v) { field = v; invalidate() }
    var dot = Ui.MUTED
        set(v) { field = v; invalidate() }

    /** Capsule height while it is doing something, in pixels. The rest of the shape follows from it. */
    var capsule = Ui.dp(context, 40)
        set(v) { field = v; requestLayout(); invalidate() }

    private val levels = FloatArray(BARS + 1) // one extra, so bars can slide in from the right
    private var input = 0f
    private var smooth = 0f
    private var lastShift = 0L
    private var shown = 0f // the capsule's drawn width while it is changing
    private var fade = 1f
    private var animator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val rect = RectF()
    private val margin = Ui.dp(context, 5).toFloat()

    /** The mic level, 0..1, as often as the recorder likes; the drawing paces itself. */
    fun push(level: Float) {
        input = level.coerceIn(0f, 1f)
    }

    private fun morph(from: Float) {
        val old = animator
        animator = null // so its end handler knows it was replaced
        old?.cancel()
        val to = capsuleWidth().toFloat()
        if (!isAttachedToWindow) { fade = 1f; requestLayout(); invalidate(); return }
        shown = from
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            interpolator = DecelerateInterpolator(1.7f)
            addUpdateListener {
                val t = it.animatedValue as Float
                shown = from + (to - from) * t
                fade = t
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return
                    animator = null; fade = 1f
                    requestLayout(); invalidate(); onShape?.invoke()
                }
            })
        }
        animator!!.start()
        requestLayout()
        onShape?.invoke()
    }

    private fun capsuleWidth(): Int = when (mode) {
        Mode.IDLE, Mode.ERROR -> (capsule * 1.6f).toInt()
        Mode.LISTENING -> (capsule * 4.4f).toInt()
        Mode.WORKING -> capsule * 2
        Mode.SUCCESS -> (capsule * 1.45f).toInt()
    }

    /** The window the service should give this view. */
    fun desiredWidth() = maxOf(if (animator != null) shown.toInt() else 0, capsuleWidth()) + (margin * 2).toInt()
    fun desiredHeight() = capsule + (margin * 2).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(desiredWidth(), desiredHeight())

    /** While listening, the left end is the cancel button; everywhere else finishes. */
    fun isCancel(x: Float) = mode == Mode.LISTENING && x < left() + capsule

    private fun drawnWidth() = if (animator != null) shown else capsuleWidth().toFloat()
    private fun left() = if (anchorRight && width > 0) width - margin - drawnWidth() else margin

    override fun onDraw(canvas: Canvas) {
        val w = drawnWidth(); val h = capsule.toFloat(); val left = left()
        val r = h / 2
        val dx = h * 0.07f; val dy = h * 0.085f

        paint.color = Ui.PILL_SHADOW
        rect.set(left + dx, margin + dy, left + w + dx, margin + h + dy)
        canvas.drawRoundRect(rect, r, r, paint)
        paint.color = if (mode == Mode.ERROR) WARNING_BG else Ui.INK
        rect.set(left, margin, left + w, margin + h)
        canvas.drawRoundRect(rect, r, r, paint)
        line.strokeWidth = max(2f, h * 0.035f)
        line.color = when (mode) {
            Mode.LISTENING, Mode.SUCCESS -> Ui.LIME
            Mode.ERROR -> Ui.AMBER
            else -> Ui.BORDER_STRONG
        }
        canvas.drawRoundRect(rect, r, r, line)

        canvas.withTranslation(left, margin) {
            clipRect(0f, 0f, w, h)
            val layer = if (fade < 1f) saveLayerAlpha(0f, 0f, w, h, (fade * 255).toInt()) else -1
            when (mode) {
                Mode.IDLE, Mode.ERROR -> idle(this, w, h)
                Mode.LISTENING -> listening(this, w, h)
                Mode.WORKING -> dots(this, w, h)
                Mode.SUCCESS -> button(this, w / 2, h / 2, h * 0.34f * (0.6f + 0.4f * fade), Ui.LIME, check = true)
            }
            if (layer >= 0) restoreToCount(layer)
        }
    }

    private fun idle(canvas: Canvas, w: Float, h: Float) {
        val bar = h * 0.085f; val gap = h * 0.095f
        var x = (w - (5 * bar + 4 * gap)) / 2
        paint.color = if (mode == Mode.ERROR) Ui.AMBER else accent
        for (tall in floatArrayOf(0.2f, 0.36f, 0.5f, 0.3f, 0.18f)) {
            rect.set(x, h / 2 - h * tall / 2, x + bar, h / 2 + h * tall / 2)
            canvas.drawRoundRect(rect, bar / 2, bar / 2, paint)
            x += bar + gap
        }
        paint.color = dot
        canvas.drawCircle(w - h * 0.2f, h * 0.2f, h * 0.085f, paint)
    }

    private fun listening(canvas: Canvas, w: Float, h: Float) {
        val br = h * 0.37f
        button(canvas, h / 2, h / 2, br, Ui.PILL, check = false)
        button(canvas, w - h / 2, h / 2, br, Ui.PERIWINKLE, check = true)
        val from = h * 1.02f; val to = w - h * 1.02f
        if (to <= from) { postInvalidateOnAnimation(); return }
        // Like the PC pill: a new sample 20 times a second (fast attack, slow release), and the whole
        // strip glides left in between, at the screen's own frame rate.
        val now = SystemClock.uptimeMillis()
        if (lastShift == 0L || now - lastShift > 500) lastShift = now
        while (now - lastShift >= SAMPLE_MS) {
            smooth += (input - smooth) * if (input > smooth) 0.65f else 0.25f
            System.arraycopy(levels, 1, levels, 0, BARS)
            levels[BARS] = smooth
            lastShift += SAMPLE_MS
        }
        val slide = (now - lastShift).toFloat() / SAMPLE_MS
        val step = (to - from) / BARS
        val bar = max(2f, step * 0.55f)
        val tallest = h * 0.66f
        canvas.withClip(from, 0f, to, h) {
            for (i in 0..BARS) {
                val level = levels[i]
                val tall = h * 0.08f + (tallest - h * 0.08f) * level
                paint.color = if (level > 0.08f) Ui.LIME else (Ui.PILL_TEXT and 0x00FFFFFF) or 0x73000000
                val x = from + (i - slide) * step + (step - bar) / 2
                rect.set(x, h / 2 - tall / 2, x + bar, h / 2 + tall / 2)
                drawRoundRect(rect, bar / 2, bar / 2, paint)
            }
        }
        postInvalidateOnAnimation()
    }

    private fun button(canvas: Canvas, cx: Float, cy: Float, r: Float, bg: Int, check: Boolean) {
        paint.color = bg
        canvas.drawCircle(cx, cy, r, paint)
        line.color = if (bg == Ui.PILL) Ui.PAPER else Ui.NAVY
        line.strokeWidth = r * 0.18f
        val u = r * 0.42f
        if (check) {
            canvas.drawLine(cx - u, cy, cx - u * 0.25f, cy + u * 0.7f, line)
            canvas.drawLine(cx - u * 0.25f, cy + u * 0.7f, cx + u, cy - u * 0.65f, line)
        } else {
            canvas.drawLine(cx - u * 0.75f, cy - u * 0.75f, cx + u * 0.75f, cy + u * 0.75f, line)
            canvas.drawLine(cx - u * 0.75f, cy + u * 0.75f, cx + u * 0.75f, cy - u * 0.75f, line)
        }
    }

    private fun dots(canvas: Canvas, w: Float, h: Float) {
        val t = System.currentTimeMillis() / 160.0
        for (i in 0..2) {
            val swell = (0.5 + 0.5 * sin(t - i * 0.9)).toFloat()
            paint.color = (Ui.PERIWINKLE and 0x00FFFFFF) or (((0.4f + 0.6f * swell) * 255).toInt() shl 24)
            canvas.drawCircle(w / 2 + (i - 1) * h * 0.3f, h / 2, h * (0.07f + 0.04f * swell), paint)
        }
        postInvalidateOnAnimation()
    }

    companion object {
        private const val BARS = 22
        private const val SAMPLE_MS = 50L
        private const val WARNING_BG = 0xFF221F14.toInt()
    }
}
