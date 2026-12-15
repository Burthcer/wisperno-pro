package com.wisperno.phone

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.view.animation.LinearInterpolator

/** Wisperno Pro's design tokens (src/ui/theme.py) and a few view builders, so the phone matches the laptop app. */
object Ui {
    const val INK = 0xFF17191D.toInt()          // ink black, the app background
    const val INK_DEEP = 0xFF101215.toInt()
    const val PAPER = 0xFFF3F0E8.toInt()
    const val COBALT = 0xFF285296.toInt()
    const val PERIWINKLE = 0xFFA9C6FF.toInt()   // primary
    const val NAVY = 0xFF162A48.toInt()         // text on periwinkle / lime
    const val LIME = 0xFFDDEB79.toInt()         // recording
    const val CARD = 0xFF20242A.toInt()
    const val BORDER = 0xFF323840.toInt()
    const val BORDER_STRONG = 0xFF4A515C.toInt()
    const val PILL = 0xFF2A2F37.toInt()
    const val PILL_BORDER = 0xFF3C424B.toInt()
    const val PILL_SHADOW = 0xD9050607.toInt()  // the hard offset "comic panel" shadow
    const val PILL_TEXT = 0xFFB3BAC4.toInt()
    const val MUTED = 0xFF8E96A1.toInt()
    const val AMBER = 0xFFF2C14E.toInt()
    const val GREEN = 0xFF9FE0B5.toInt()

    /** Bubble accent choices. */
    val SWATCHES = intArrayOf(PERIWINKLE, LIME, PAPER, GREEN, AMBER, 0xFFF28B7D.toInt(), 0xFF3464B2.toInt(), 0xFF8E7DBE.toInt())

    // --- the PC app's three typefaces (assets), at any weight ------------------------------------------------

    private val faces = HashMap<String, Typeface>()

    private fun face(c: Context, file: String, weight: Int): Typeface = faces.getOrPut("$file$weight") {
        Typeface.Builder(c.applicationContext.assets, file)
            .setFontVariationSettings("'wght' $weight").setWeight(weight).build() ?: Typeface.DEFAULT
    }

    fun sans(c: Context, weight: Int = 400): Typeface = face(c, "InterTight-Variable.ttf", weight)
    fun mono(c: Context, weight: Int = 400): Typeface = face(c, "JetBrainsMono-Variable.ttf", weight)
    /** The editorial accent: page titles only. */
    fun serif(c: Context, weight: Int = 600): Typeface = face(c, "SourceSerif4-Variable.ttf", weight)

    /** [top] sitting on a hard ink shadow, offset down and right. */
    fun shadowed(c: Context, top: Drawable, radiusPx: Float): LayerDrawable {
        val dx = dp(c, 2.5f); val dy = dp(c, 3f)
        return LayerDrawable(arrayOf(rounded(PILL_SHADOW, radiusPx), top)).apply {
            setLayerInset(0, dx, dy, 0, 0)
            setLayerInset(1, 0, 0, dx, dy)
        }
    }

    fun dp(c: Context, v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.resources.displayMetrics).toInt()

    fun dp(c: Context, v: Int): Int = dp(c, v.toFloat())

    fun rounded(color: Int, radiusPx: Float, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusPx
            if (stroke > 0) setStroke(stroke, strokeColor)
        }

    fun ripple(base: Drawable, rippleColor: Int = 0x33FFFFFF): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(rippleColor), base, null)

    fun text(c: Context, s: CharSequence, sizeSp: Float = 15f, color: Int = PAPER, bold: Boolean = false): TextView =
        TextView(c).apply {
            text = s
            setTextColor(color)
            textSize = sizeSp
            typeface = sans(c, if (bold) 600 else 400)
            setLineSpacing(0f, 1.15f)
        }

    fun vertical(c: Context): LinearLayout = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    fun horizontal(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun card(c: Context): LinearLayout = vertical(c).apply {
        val r = dp(c, 18).toFloat()
        background = shadowed(c, rounded(CARD, r, dp(c, 1), BORDER), r)
        val p = dp(c, 18)
        setPadding(p, p, p + dp(c, 2), p + dp(c, 3))
    }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
           top: Int = 0, bottom: Int = 0, weight: Float = 0f): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = top; bottomMargin = bottom }

    /** A rounded pill button. [primary] = periwinkle fill with navy text, otherwise dark grey. */
    fun pill(c: Context, label: String, primary: Boolean = false, onClick: (View) -> Unit): TextView =
        text(c, label, 14f, if (primary) NAVY else PAPER, bold = true).apply {
            gravity = Gravity.CENTER
            val r = dp(c, 22).toFloat()
            val fill = if (primary) rounded(PERIWINKLE, r) else rounded(PILL, r, dp(c, 1), PILL_BORDER)
            background = ripple(shadowed(c, fill, r))
            val ph = dp(c, 16); val pv = dp(c, 10)
            setPadding(ph, pv, ph + dp(c, 2), pv + dp(c, 3))
            minHeight = dp(c, 44)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick(it) }
        }

    /** A small tappable choice. */
    fun chip(c: Context, label: String, on: Boolean = false, click: () -> Unit): TextView =
        text(c, label, 13f, if (on) NAVY else PAPER, bold = true).apply {
            gravity = Gravity.CENTER
            val r = dp(c, 12).toFloat()
            background = ripple(if (on) rounded(PERIWINKLE, r) else rounded(PILL, r, dp(c, 1), PILL_BORDER))
            setPadding(dp(c, 10), dp(c, 9), dp(c, 10), dp(c, 9))
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
        }

    fun icon(c: Context, res: Int, color: Int): ImageView = ImageView(c).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(color)
    }

    fun sectionTitle(c: Context, s: String): TextView = text(c, s.uppercase(), 11.5f, PERIWINKLE).apply {
        typeface = mono(c, 600)
        letterSpacing = 0.1f
    }

    /** A labelled switch row with an optional explanation underneath. */
    fun switchRow(c: Context, title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = horizontal(c)
        val texts = vertical(c)
        texts.addView(text(c, title, 15f, PAPER))
        if (detail != null) texts.addView(text(c, detail, 13f, MUTED), lp(top = dp(c, 2)))
        row.addView(texts, lp(0, weight = 1f))
        val sw = Switch(c).apply {
            isChecked = checked
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(PERIWINKLE, PILL_TEXT))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(COBALT, BORDER_STRONG))
            setOnCheckedChangeListener { _, b -> onChange(b) }
        }
        row.addView(sw)
        row.setPadding(0, dp(c, 8), 0, dp(c, 8))
        row.setOnClickListener { sw.toggle() }
        return row
    }

    /** A row of equal "segment" choices; returns the container. */
    fun segmented(c: Context, options: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit): LinearLayout {
        val box = horizontal(c).apply {
            background = rounded(INK_DEEP, dp(c, 14).toFloat())
            val p = dp(c, 4)
            setPadding(p, p, p, p)
        }
        val views = ArrayList<TextView>()
        fun paint(sel: String) {
            options.forEachIndexed { i, (key, _) ->
                val on = key == sel
                views[i].background = if (on) rounded(PERIWINKLE, dp(c, 10).toFloat()) else null
                views[i].setTextColor(if (on) NAVY else PILL_TEXT)
            }
        }
        options.forEach { (key, label) ->
            val t = text(c, label, 13.5f, PILL_TEXT, bold = true).apply {
                gravity = Gravity.CENTER
                maxLines = 1 // a label never wraps and never touches the edge of its pill
                setPadding(dp(c, 8), dp(c, 11), dp(c, 8), dp(c, 11))
                setOnClickListener { paint(key); onPick(key) }
            }
            views.add(t)
            box.addView(t, lp(0, weight = 1f))
        }
        paint(selected)
        return box
    }

    fun slider(c: Context, title: String, min: Int, max: Int, value: Int, fmt: (Int) -> String, onChange: (Int) -> Unit): LinearLayout {
        val col = vertical(c)
        val head = horizontal(c)
        val valueText = text(c, fmt(value), 14f, PERIWINKLE, bold = true)
        head.addView(text(c, title, 15f, PAPER), lp(0, weight = 1f))
        head.addView(valueText)
        col.addView(head)
        col.addView(SeekBar(c).apply {
            this.max = max - min
            progress = value - min
            progressTintList = ColorStateList.valueOf(PERIWINKLE)
            thumbTintList = ColorStateList.valueOf(PERIWINKLE)
            progressBackgroundTintList = ColorStateList.valueOf(BORDER)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    valueText.text = fmt(p + min)
                    if (fromUser) onChange(p + min)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }, lp(top = dp(c, 4)))
        col.setPadding(0, dp(c, 8), 0, dp(c, 8))
        return col
    }

    fun divider(c: Context): View = View(c).apply { setBackgroundColor(BORDER) }
}

/**
 * The round mic button used in the app, the keyboard and the bubble. Shows idle / connecting /
 * listening (with a live level ring) / working states.
 */
class MicButton(context: Context) : View(context) {
    enum class State { IDLE, CONNECTING, LISTENING, WORKING, ERROR }

    var state: State = State.IDLE
        set(v) { field = v; updateSpin(); invalidate() }

    /** 0..1 loudness, drives the ring while listening. */
    var level: Float = 0f
        set(v) { val to = v.coerceIn(0f, 1f); field += (to - field) * (if (to > field) 0.5f else 0.15f); invalidate() }

    var fillColor: Int = Ui.PERIWINKLE
        set(v) { field = v; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val oval = RectF()
    private val path = Path()
    private var spin = 0f
    private var spinner: ValueAnimator? = null

    private fun updateSpin() {
        val want = state == State.CONNECTING || state == State.WORKING
        if (want && spinner == null) {
            spinner = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 900; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
                addUpdateListener { spin = it.animatedValue as Float; invalidate() }
                start()
            }
        } else if (!want) {
            spinner?.cancel(); spinner = null
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        spinner?.cancel(); spinner = null
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val drop = minOf(w, h) * 0.035f
        val cx = w / 2 - drop / 2; val cy = h / 2 - drop / 2
        val r = minOf(w, h) / 2 - drop
        val stroke = r * 0.09f
        val inner = r - stroke * 1.6f
        val listening = state == State.LISTENING
        fill.color = when (state) {
            State.LISTENING -> Ui.LIME
            State.ERROR -> Ui.AMBER
            else -> fillColor
        }
        // live level halo
        if (listening) {
            fill.alpha = 70
            canvas.drawCircle(cx, cy, inner + (r - inner) * (0.4f + 0.6f * level), fill)
            fill.alpha = 255
        }
        val colour = fill.color
        fill.color = Ui.PILL_SHADOW
        canvas.drawCircle(cx + drop, cy + drop, inner, fill)
        fill.color = colour
        canvas.drawCircle(cx, cy, inner, fill)
        if (state == State.CONNECTING || state == State.WORKING) {
            ring.color = Ui.PERIWINKLE; ring.strokeWidth = stroke
            oval.set(cx - r + stroke, cy - r + stroke, cx + r - stroke, cy + r - stroke)
            canvas.drawArc(oval, spin, 100f, false, ring)
        }
        // mic glyph (or a stop square while listening)
        val dark = listening || state == State.ERROR || isLight(fillColor)
        val glyph = if (dark) Ui.NAVY else Ui.PAPER
        icon.color = glyph; iconStroke.color = glyph
        val s = inner * 0.55f
        if (listening) {
            val q = s * 0.55f
            oval.set(cx - q, cy - q, cx + q, cy + q)
            canvas.drawRoundRect(oval, q * 0.3f, q * 0.3f, icon)
        } else {
            val bw = s * 0.42f; val bh = s * 0.95f
            oval.set(cx - bw / 2, cy - s * 0.75f, cx + bw / 2, cy - s * 0.75f + bh)
            canvas.drawRoundRect(oval, bw / 2, bw / 2, icon)
            iconStroke.strokeWidth = s * 0.11f
            path.reset()
            oval.set(cx - s * 0.42f, cy - s * 0.55f, cx + s * 0.42f, cy + s * 0.33f)
            path.addArc(oval, 20f, 140f)
            canvas.drawPath(path, iconStroke)
            canvas.drawLine(cx, cy + s * 0.33f, cx, cy + s * 0.62f, iconStroke)
            canvas.drawLine(cx - s * 0.25f, cy + s * 0.62f, cx + s * 0.25f, cy + s * 0.62f, iconStroke)
        }
    }

    override fun performClick(): Boolean = super.performClick()

    @SuppressLint("ClickableViewAccessibility") // super.onTouchEvent does the click
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(120).start()
        }
        return super.onTouchEvent(event)
    }

    companion object {
        fun isLight(c: Int): Boolean =
            (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000 > 150
    }
}
