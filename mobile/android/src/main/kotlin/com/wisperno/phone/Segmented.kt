package com.wisperno.phone

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

private const val MOVE_MS = 260L
private val colours = ArgbEvaluator()

/** A row of equal choices with one highlighted tile that slides to whichever you pick. */
class Segmented(
    c: Context,
    private val options: List<Pair<String, String>>,
    selected: String,
    private val onPick: (String) -> Unit,
) : FrameLayout(c) {
    private val indicator = View(c).apply { background = Ui.rounded(Ui.PERIWINKLE, Ui.dp(c, 10).toFloat()) }
    private val labels = ArrayList<TextView>()
    private var index = options.indexOfFirst { it.first == selected }
    private var mover: ValueAnimator? = null

    init {
        background = Ui.rounded(Ui.INK_DEEP, Ui.dp(c, 14).toFloat())
        val p = Ui.dp(c, 4)
        setPadding(p, p, p, p)
        // Zero-sized for measuring, so it never decides how tall the row is; onLayout gives it its real bounds.
        addView(indicator, LayoutParams(0, 0))
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        options.forEach { (key, label) ->
            val t = Ui.text(c, label, 13.5f, Ui.PILL_TEXT, bold = true).apply {
                gravity = Gravity.CENTER
                maxLines = 1 // a label never wraps and never touches the edge of its tile
                setPadding(Ui.dp(c, 8), Ui.dp(c, 11), Ui.dp(c, 8), Ui.dp(c, 11))
                setOnClickListener { select(key); onPick(key) }
            }
            labels.add(t)
            row.addView(t, Ui.lp(0, weight = 1f))
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        settle()
    }

    /** The tile the highlight is on, or null when none of these is the current choice. */
    val selectedKey: String? get() = options.getOrNull(index)?.first

    /** Moves the highlight to [key] (an unknown key hides it). Does not call the pick listener. */
    fun select(key: String, animate: Boolean = true) {
        val to = options.indexOfFirst { it.first == key }
        if (to == index) return
        val from = index
        index = to
        mover?.cancel()
        if (!animate || !isAttachedToWindow || width == 0) { settle(); return }
        val cell = cell()
        // Coming from "nothing selected" the highlight appears in place instead of flying in from the side.
        if (from < 0) indicator.translationX = to * cell
        val fromX = indicator.translationX
        val toX = if (to < 0) fromX else to * cell
        val fromAlpha = indicator.alpha
        val toAlpha = if (to < 0) 0f else 1f
        mover = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MOVE_MS
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                val t = it.animatedFraction
                val e = it.animatedValue as Float
                indicator.translationX = fromX + (toX - fromX) * e
                indicator.alpha = fromAlpha + (toAlpha - fromAlpha) * t
                labels.forEachIndexed { i, v ->
                    if (i == from) v.setTextColor(colours.evaluate(t, Ui.NAVY, Ui.PILL_TEXT) as Int)
                    if (i == to) v.setTextColor(colours.evaluate(t, Ui.PILL_TEXT, Ui.NAVY) as Int)
                }
            }
            start()
        }
    }

    /** Greys one choice out (it can still be tapped, so it can say why it isn't available). */
    fun dim(key: String) { labels.getOrNull(options.indexOfFirst { it.first == key })?.alpha = 0.4f }

    private fun cell(): Float = (width - paddingLeft - paddingRight).toFloat() / options.size

    /** Everything at rest on the current choice, no movement. */
    private fun settle() {
        mover?.cancel()
        labels.forEachIndexed { i, v -> v.setTextColor(if (i == index) Ui.NAVY else Ui.PILL_TEXT) }
        indicator.alpha = if (index < 0) 0f else 1f
        if (width > 0 && index >= 0) indicator.translationX = index * cell()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Each tile is exactly one cell wide; the highlight is slid along by translationX.
        val w = cell().toInt()
        indicator.layout(paddingLeft, paddingTop, paddingLeft + w, (b - t) - paddingBottom)
        if (mover?.isRunning != true) settle()
    }
}

/** A small tappable choice whose fill fades between off and on. */
class Chip(c: Context, label: String, on: Boolean) : TextView(c) {
    private val fill = GradientDrawable().apply { cornerRadius = Ui.dp(c, 12).toFloat() }
    private var shown = if (on) 1f else 0f // 0 = off, 1 = on
    private var fade: ValueAnimator? = null
    var isOn = on
        private set

    init {
        text = label
        textSize = 13f
        typeface = Ui.sans(c, 600)
        setLineSpacing(0f, 1.15f)
        gravity = Gravity.CENTER
        setPadding(Ui.dp(c, 10), Ui.dp(c, 9), Ui.dp(c, 10), Ui.dp(c, 9))
        background = Ui.ripple(fill)
        isClickable = true
        isFocusable = true
        paint(shown)
    }

    private fun paint(t: Float) {
        shown = t
        fill.setColor(colours.evaluate(t, Ui.PILL, Ui.PERIWINKLE) as Int)
        fill.setStroke(Ui.dp(context, 1), colours.evaluate(t, Ui.PILL_BORDER, Ui.PERIWINKLE) as Int)
        setTextColor(colours.evaluate(t, Ui.PAPER, Ui.NAVY) as Int)
    }

    fun setOn(on: Boolean, animate: Boolean = true) {
        if (on == isOn) return
        isOn = on
        fade?.cancel()
        val to = if (on) 1f else 0f
        if (!animate || !isAttachedToWindow) { paint(to); return }
        val from = shown
        fade = ValueAnimator.ofFloat(from, to).apply {
            duration = 200
            addUpdateListener { paint(it.animatedValue as Float) }
            start()
        }
    }
}
