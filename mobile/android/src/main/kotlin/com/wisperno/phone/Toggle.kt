package com.wisperno.phone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator

/** The big on/off switch. */
class Toggle(context: Context) : View(context) {
    var checked = false
        private set
    var onChange: ((Boolean) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.mono(context, 700); textSize = Ui.dp(context, 11).toFloat(); textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private var at = 0f // 0 off .. 1 on
    private var animator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener {
            setChecked(!checked)
            onChange?.invoke(checked)
        }
    }

    fun setChecked(on: Boolean, animate: Boolean = true) {
        val to = if (on) 1f else 0f
        if (on == checked && (animator?.isRunning == true || at == to)) return
        checked = on
        animator?.cancel(); animator = null
        if (!animate || !isAttachedToWindow) { at = to; invalidate(); return }
        animator = ValueAnimator.ofFloat(at, to).apply {
            duration = 240
            interpolator = OvershootInterpolator(1.4f)
            addUpdateListener { at = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(Ui.dp(context, 76), Ui.dp(context, 42))

    override fun onDraw(canvas: Canvas) {
        val drop = Ui.dp(context, 3).toFloat()
        val w = width - drop; val h = height - drop
        val t = at.coerceIn(0f, 1f)
        paint.color = Ui.PILL_SHADOW
        rect.set(drop, drop, w + drop, h + drop)
        canvas.drawRoundRect(rect, h / 2, h / 2, paint)
        paint.color = blend(Ui.PILL, Ui.LIME, t)
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, h / 2, h / 2, paint)
        label.color = if (checked) Ui.NAVY else Ui.PILL_TEXT
        val middle = h / 2 - (label.ascent() + label.descent()) / 2
        val x = if (checked) (w - h) / 2 + Ui.dp(context, 2) else h + (w - h) / 2 - Ui.dp(context, 2)
        canvas.drawText(if (checked) "ON" else "OFF", x, middle, label)
        paint.color = blend(Ui.PAPER, Ui.NAVY, t)
        canvas.drawCircle(h / 2 + (w - h) * at, h / 2, h / 2 - Ui.dp(context, 4), paint)
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        var out = 0
        for (shift in intArrayOf(24, 16, 8, 0)) {
            val from = (a ushr shift) and 0xFF
            val to = (b ushr shift) and 0xFF
            out = out or ((from + ((to - from) * t).toInt()) shl shift)
        }
        return out
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        @Suppress("DEPRECATION")
        info.isChecked = checked
    }
}
