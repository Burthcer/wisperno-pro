package com.wisperno.phone

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

/** What opens when you hold the bubble and let go. Drag it by its title to move it out of the way. */
class BubblePanel(c: Context, actions: Actions) {
    interface Actions {
        fun turnOff()
        fun snooze(until: Long)
        fun retry()
        fun rewrite(transform: Transform)
        fun undo()
        fun open(tab: Int)
    }

    val view: LinearLayout
    /** The grab area: the service drags the window when this is dragged. */
    val handle: View
    val width = Ui.dp(c, 280)

    init {
        val d = { v: Int -> Ui.dp(c, v) }
        val prefs = Prefs(c)
        view = Ui.vertical(c).apply {
            val r = d(22).toFloat()
            background = Ui.shadowed(c, Ui.rounded(Ui.CARD, r, d(1), Ui.BORDER_STRONG), r)
            setPadding(d(14), d(8), d(17), d(17))
        }

        val top = Ui.vertical(c)
        top.addView(View(c).apply { background = Ui.rounded(Ui.BORDER_STRONG, d(2).toFloat()) },
            LinearLayout.LayoutParams(d(36), d(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = d(8) })
        val head = Ui.horizontal(c)
        val titles = Ui.vertical(c)
        titles.addView(Ui.text(c, "Wisperno", 20f, Ui.PAPER).apply { typeface = Ui.serif(c) })
        val trouble = Laptop.status == Laptop.Status.OFFLINE || Laptop.status == Laptop.Status.REFUSED
        titles.addView(Ui.text(c, if (prefs.pairing == null) "Not paired" else "● ${Laptop.short()}", 12f,
            if (trouble) Ui.AMBER else Ui.GREEN))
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

        view.addView(Ui.text(c, "Write my speech as", 12f, Ui.MUTED), Ui.lp(top = d(12)))
        view.addView(StylePicker.build(c), Ui.lp(top = d(6)))

        val transforms = Transforms.all(c)
        if (transforms.isNotEmpty()) {
            view.addView(Ui.text(c, "Rewrite what's in the box", 12f, Ui.MUTED), Ui.lp(top = d(12)))
            view.addView(StylePicker.chipRow(c, transforms) { actions.rewrite(it) }
                .apply { contentDescription = "Rewrite what's in the box" }, Ui.lp(top = d(6)))
        }

        view.addView(Ui.text(c, "Snooze the bubble", 12f, Ui.MUTED), Ui.lp(top = d(12)))
        val chips = Ui.horizontal(c)
        Snooze.choices().forEachIndexed { i, (label, until) ->
            chips.addView(Ui.chip(c, label) { actions.snooze(until()) },
                Ui.lp(0, weight = 1f).apply { if (i > 0) marginStart = d(6) })
        }
        view.addView(chips, Ui.lp(top = d(6)))

        view.addView(Ui.divider(c), Ui.lp(h = 1, top = d(12), bottom = d(4)))
        fun row(icon: Int, label: String, run: () -> Unit) {
            val line = Ui.horizontal(c).apply {
                background = Ui.ripple(Ui.rounded(0, d(12).toFloat()))
                setPadding(d(8), d(11), d(8), d(11))
                setOnClickListener { run() }
            }
            line.addView(Ui.icon(c, icon, Ui.PERIWINKLE), LinearLayout.LayoutParams(d(20), d(20)))
            line.addView(Ui.text(c, label, 14f, Ui.PAPER, bold = true), Ui.lp(-2).apply { marginStart = d(12) })
            view.addView(line)
        }
        if (Dictation.canRetry) row(R.drawable.ic_redo, "Retry last recording") { actions.retry() }
        if (RewriteUndo.available() != null) row(R.drawable.ic_redo, "Undo last rewrite") { actions.undo() }
        row(R.drawable.ic_history, "History") { actions.open(MainActivity.TAB_HISTORY) }
        row(R.drawable.ic_settings, "Settings") { actions.open(MainActivity.TAB_SETTINGS) }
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
