package com.wisperno.phone

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView

/** What opens when you hold the bubble and let go. Drag it by its title to move it out of the way. */
class BubblePanel(c: Context, actions: Actions) {
    interface Actions {
        fun turnOff()
        fun snooze(until: Long)
        fun retry()
        fun rewrite(transform: Transform)
        fun undo()
        fun copy(text: String)
        fun open(tab: Int)
    }

    val view: LinearLayout
    /** The grab area: the service drags the window when this is dragged. */
    val handle: View
    val width = Ui.dp(c, 300)

    init {
        val d = { v: Int -> Ui.dp(c, v) }
        val prefs = Prefs(c)
        view = Ui.vertical(c).apply {
            val r = d(22).toFloat()
            background = Ui.shadowed(c, Ui.rounded(Ui.CARD, r, d(1), Ui.BORDER_STRONG), r)
            setPadding(d(14), d(8), d(14), d(12))
        }

        val top = Ui.vertical(c)
        top.addView(View(c).apply { background = Ui.rounded(Ui.BORDER_STRONG, d(2).toFloat()) },
            LinearLayout.LayoutParams(d(36), d(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = d(8) })
        val head = Ui.horizontal(c)
        val titles = Ui.vertical(c)
        titles.addView(Ui.text(c, "Wisperno", 20f, Ui.PAPER).apply { typeface = Ui.serif(c) })
        val trouble = Laptop.status == Laptop.Status.OFFLINE || Laptop.status == Laptop.Status.REFUSED
        val state = Ui.text(c, if (prefs.pairing == null) "Not paired" else "● ${Laptop.short()}", 12f,
            if (Laptop.phoneOnly) Ui.PERIWINKLE else if (trouble) Ui.AMBER else Ui.GREEN)
        titles.addView(state)
        if (trouble && prefs.pairing != null) titles.addView(Ui.text(c, Laptop.describe(), 11.5f, Ui.MUTED), Ui.lp(top = d(2)))
        head.addView(titles, Ui.lp(0, weight = 1f))
        head.addView(Toggle(c).apply {
            setChecked(true, animate = false)
            contentDescription = "Turn Wisperno off"
            onChange = { on -> if (!on) postDelayed({ actions.turnOff() }, 220) }
        })
        top.addView(head)
        handle = top
        view.addView(top)
        val body = Ui.vertical(c)

        // One list of styles, used two ways: to write what you say, or to rewrite what's already in the box.
        val styles = Ui.vertical(c)
        var rewriting = false
        fun showStyles(rewrite: Boolean, animate: Boolean = true) {
            rewriting = rewrite
            styles.removeAllViews()
            if (animate) { // the new list fades in and settles up from just below
                styles.alpha = 0f
                styles.translationY = d(8).toFloat()
                styles.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(DecelerateInterpolator(1.6f)).start()
            }
            if (!rewrite) styles.addView(StylePicker.build(c, compact = true))
            else if (Laptop.phoneOnly) styles.addView(Ui.text(c, "Rewriting needs the laptop.", 12.5f, Ui.MUTED))
            else styles.addView(StylePicker.chipFlow(c, Transforms.all(c)) { actions.rewrite(it) }
                .apply { contentDescription = "Rewrite what's in the box" })
        }
        fun row(icon: Int, label: String, run: () -> Unit) {
            val line = Ui.horizontal(c).apply {
                background = Ui.ripple(Ui.rounded(0, d(12).toFloat()))
                setPadding(d(8), d(11), d(8), d(11))
                setOnClickListener { run() }
            }
            line.addView(Ui.icon(c, icon, Ui.PERIWINKLE), LinearLayout.LayoutParams(d(20), d(20)))
            line.addView(Ui.text(c, label, 14f, Ui.PAPER, bold = true), Ui.lp(-2).apply { marginStart = d(12) })
            body.addView(line)
        }
        if (Dictation.canRetry) row(R.drawable.ic_redo, "Retry last recording") { actions.retry() }
        if (RewriteUndo.available() != null) row(R.drawable.ic_redo, "Undo last rewrite") { actions.undo() }

        // Where it runs, above the styles: switching it drops what needs the laptop.
        body.addView(WherePicker.build(c) {
            state.text = "● ${Laptop.short()}"
            state.setTextColor(if (Laptop.phoneOnly) Ui.PERIWINKLE else Ui.MUTED)
            if (!rewriting) showStyles(false, animate = false)
        }, Ui.lp(top = d(12)))

        val hasTransforms = Transforms.all(c).isNotEmpty()
        if (hasTransforms) {
            body.addView(Ui.segmented(c, listOf("say" to "Write my speech as", "box" to "Rewrite the box"), "say") { showStyles(it == "box") },
                Ui.lp(top = d(12)))
        } else {
            body.addView(Ui.text(c, "Write my speech as", 12f, Ui.MUTED), Ui.lp(top = d(12)))
        }
        body.addView(styles, Ui.lp(top = d(10)))
        showStyles(false, animate = false)

        body.addView(Ui.text(c, "Snooze the bubble", 12f, Ui.MUTED), Ui.lp(top = d(14)))
        val chips = FlowLayout(c)
        Snooze.choices().forEach { (label, until) -> chips.addView(Ui.chip(c, label) { actions.snooze(until()) }) }
        body.addView(chips, Ui.lp(top = d(6)))

        val recent = History(c).forPanel()
        if (recent.isNotEmpty()) {
            val head2 = Ui.horizontal(c)
            head2.addView(Ui.text(c, "Recent", 12f, Ui.MUTED), Ui.lp(0, weight = 1f))
            head2.addView(Ui.text(c, "All history ›", 12f, Ui.PERIWINKLE).apply {
                setPadding(d(8), d(4), 0, d(4))
                setOnClickListener { actions.open(MainActivity.TAB_HISTORY) }
            })
            body.addView(head2, Ui.lp(top = d(14)))
            recent.forEach { item ->
                val line = Ui.vertical(c).apply {
                    background = Ui.ripple(Ui.rounded(Ui.INK_DEEP, d(12).toFloat()))
                    setPadding(d(12), d(8), d(12), d(8))
                    contentDescription = "Copy: ${item.text.take(40)}"
                    setOnClickListener { actions.copy(item.text) }
                }
                line.addView(Ui.text(c, (if (item.pinned) "📌 " else "") + item.text, 13f, Ui.PAPER).apply {
                    maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                })
                body.addView(line, Ui.lp(top = d(6)))
            }
            body.addView(Ui.text(c, "Tap one to copy it.", 11f, Ui.MUTED), Ui.lp(top = d(4)))
        }

        // Everything under the header scrolls, so a long list never runs off the bottom of the screen.
        view.addView(object : ScrollView(c) {
            override fun onMeasure(width: Int, height: Int) = super.onMeasure(width,
                MeasureSpec.makeMeasureSpec(resources.displayMetrics.heightPixels * 78 / 100, MeasureSpec.AT_MOST))
        }.apply { isVerticalScrollBarEnabled = false; addView(body) })
    }
}

/** The snooze lengths offered everywhere. */
object Snooze {
    fun choices(): List<Pair<String, () -> Long>> = listOf(
        "15 min" to { System.currentTimeMillis() + 15 * 60_000 },
        "1 hour" to { System.currentTimeMillis() + 60 * 60_000 },
        "Tomorrow" to { tomorrowMorning(System.currentTimeMillis()) },
    )

    /** 7 in the morning, the next day. */
    fun tomorrowMorning(now: Long): Long = java.util.Calendar.getInstance().apply {
        timeInMillis = now
        add(java.util.Calendar.DAY_OF_YEAR, 1)
        set(java.util.Calendar.HOUR_OF_DAY, 7); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0)
    }.timeInMillis

    fun clock(c: Context, until: Long): String = android.text.format.DateFormat.getTimeFormat(c).format(java.util.Date(until))
}
