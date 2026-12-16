package com.wisperno.phone

import android.animation.LayoutTransition
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Home: is the laptop there, what's still to set up, a mic to talk into, clean-up and snooze. */
class HomePage(private val app: MainActivity) : Page, Dictation.Listener {
    override val view: View
    private val top: LinearLayout
    private val bottom: LinearLayout
    private val mic = MicButton(app)
    private val hint: TextView
    private val retry: View
    private val result: TextView
    private var status: TextView? = null
    private var tryAgain: View? = null

    private fun d(v: Int) = Ui.dp(app, v)

    init {
        val (scroll, column) = app.scrollPage()
        view = scroll
        column.layoutTransition = LayoutTransition().apply { enableTransitionType(LayoutTransition.CHANGING) }
        top = Ui.vertical(app).apply { layoutTransition = LayoutTransition(); clipChildren = false }
        column.addView(top)

        val talk = Ui.card(app).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            layoutTransition = LayoutTransition().apply { enableTransitionType(LayoutTransition.CHANGING) }
        }
        mic.setOnClickListener { Dictation.toggle(app, app.packageName, this) }
        mic.contentDescription = "Try dictation"
        talk.addView(mic, LinearLayout.LayoutParams(d(128), d(128)))
        hint = Ui.text(app, "Tap and talk. Tap again when you're done.", 13f, Ui.PILL_TEXT).apply { gravity = Gravity.CENTER }
        talk.addView(hint, Ui.lp(top = d(8)))
        retry = Ui.pill(app, "Retry last recording", primary = true) { Dictation.retry(app, this) }.apply { visibility = View.GONE }
        talk.addView(retry, Ui.lp(-2, top = d(10)))
        result = Ui.text(app, "", 16f, Ui.PAPER).apply {
            background = Ui.ripple(Ui.rounded(Ui.INK_DEEP, d(14).toFloat()))
            setPadding(d(14), d(14), d(14), d(14))
            visibility = View.GONE
            setOnClickListener { app.copy(text.toString()) }
        }
        talk.addView(result, Ui.lp(top = d(12)))
        column.addView(talk, Ui.lp(top = d(12)))

        bottom = Ui.vertical(app).apply { clipChildren = false }
        column.addView(bottom)
    }

    override fun refresh() {
        top.removeAllViews()
        top.addView(laptopCard())
        val until = app.snoozedUntil()
        if (until > 0) top.addView(snoozedCard(until), Ui.lp(top = d(12)))
        val missing = app.steps().filter { it.essential && !it.ok }
        if (missing.isNotEmpty()) {
            val card = Ui.card(app)
            card.addView(Ui.sectionTitle(app, "Finish setting up"))
            missing.forEach { card.addView(app.stepRow(it)) }
            top.addView(card, Ui.lp(top = d(12)))
        }
        retry.visibility = if (Dictation.canRetry) View.VISIBLE else View.GONE

        paintStyles()
    }

    /** The style picker and snooze: rebuilt on their own when "where it runs" changes, so the switch still slides. */
    private fun paintStyles() {
        bottom.removeAllViews()
        bottom.addView(cleanupCard(), Ui.lp(top = d(12)))
        if (app.isOn() && app.snoozedUntil() == 0L) bottom.addView(snoozeCard(), Ui.lp(top = d(12)))
    }

    private fun laptopCard(): View {
        val card = Ui.card(app)
        val p = app.prefs.pairing
        if (p == null) {
            status = null; tryAgain = null
            card.addView(Ui.text(app, "Pair with your laptop", 19f, Ui.PAPER, bold = true))
            card.addView(Ui.text(app, "On your laptop, open Wisperno Pro and click Phone, then Add a phone. Scan the code it shows.",
                13.5f, Ui.PILL_TEXT), Ui.lp(top = d(4)))
            card.addView(Ui.pill(app, "Pair with laptop", primary = true) { app.startActivity(Intent(app, PairActivity::class.java)) },
                Ui.lp(top = d(12)))
            return card
        }
        card.setPadding(d(18), d(14), d(20), d(17))
        card.addView(Ui.text(app, p.laptopName, 17f, Ui.PAPER, bold = true))
        status = Ui.text(app, "", 13f, Ui.PILL_TEXT)
        card.addView(status, Ui.lp(top = d(2)))
        val where = Ui.text(app, WherePicker.explain(app.prefs.runOn), 12.5f, Ui.MUTED)
        card.addView(WherePicker.build(app) { where.text = WherePicker.explain(app.prefs.runOn); paintStatus(); paintStyles() }, Ui.lp(top = d(10)))
        card.addView(where, Ui.lp(top = d(6)))
        card.setOnClickListener { Laptop.set(Laptop.Status.CHECKING); Laptop.check(app) }
        tryAgain = Ui.pill(app, "Try again", primary = true) { Laptop.set(Laptop.Status.CHECKING); Laptop.check(app) }
        card.addView(tryAgain, Ui.lp(-2, top = d(10)))
        paintStatus()
        return card
    }

    fun paintStatus() {
        tryAgain?.visibility = if (Laptop.status == Laptop.Status.OFFLINE) View.VISIBLE else View.GONE
        status?.text = "● ${Laptop.describe()}"
        status?.setTextColor(when (Laptop.status) {
            Laptop.Status.OFFLINE, Laptop.Status.REFUSED, Laptop.Status.LOADING -> Ui.AMBER
            Laptop.Status.READY, Laptop.Status.ASLEEP -> Ui.GREEN
            else -> Ui.PILL_TEXT
        })
    }

    private fun snoozedCard(until: Long): View {
        val card = Ui.card(app)
        val row = Ui.horizontal(app)
        row.addView(Ui.text(app, "Bubble snoozed until ${Snooze.clock(app, until)}", 14f, Ui.PAPER, bold = true), Ui.lp(0, weight = 1f))
        row.addView(Ui.pill(app, "Wake now", primary = true) { app.wake() }, Ui.lp(-2).apply { marginStart = d(8) })
        card.addView(row)
        return card
    }

    private fun cleanupCard(): View {
        val card = Ui.card(app)
        card.addView(Ui.sectionTitle(app, "Write it as"))
        val explain = Ui.text(app, explain(), 13f, Ui.MUTED)
        card.addView(StylePicker.build(app) {
            explain.text = explain()
            explain.alpha = 0.2f
            explain.animate().alpha(1f).setDuration(240).start()
        }, Ui.lp(top = d(10)))
        card.addView(explain, Ui.lp(top = d(8)))
        card.addView(Ui.divider(app), Ui.lp(h = 1, top = d(12), bottom = d(10)))
        card.addView(Ui.text(app, "What's the difference?", 12f, Ui.MUTED))
        card.addView(legend("Clean", "Instant. Rules only: removes ums and repeats, handles “scratch that”, fixes punctuation and capitals. Your wording stays as you said it."), Ui.lp(top = d(6)))
        card.addView(legend("AI polish", "The laptop's AI also smooths the wording and grammar, so it reads like writing. A little slower, and needs graphics memory to spare."), Ui.lp(top = d(6)))
        card.addView(legend("Raw", "Exactly what was heard, nothing changed."), Ui.lp(top = d(6)))
        return card
    }

    private fun legend(name: String, text: String): TextView = Ui.text(app, "$name  ·  $text", 12.5f, Ui.MUTED).apply {
        val s = android.text.SpannableString(this.text)
        s.setSpan(android.text.style.ForegroundColorSpan(Ui.PAPER), 0, name.length, 0)
        s.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, name.length, 0)
        this.text = s
    }

    private fun explain() = Transforms.selected(app)?.let { "${it.about} Uses the laptop's AI." }
        ?: PhoneRules.byMode(app.prefs.mode)?.about ?: when (app.prefs.mode) {
        "polish" -> "The laptop's AI smooths wording and grammar when it has graphics memory to spare."
        "raw" -> "Exactly what was heard, no changes."
        else -> "Removes ums and repeats, handles “scratch that”, fixes punctuation and capitals."
    }

    private fun snoozeCard(): View {
        val card = Ui.card(app)
        card.addView(Ui.sectionTitle(app, "Snooze the bubble"))
        val row = Ui.horizontal(app)
        Snooze.choices().forEachIndexed { i, (label, until) ->
            row.addView(Ui.chip(app, label) { app.snooze(until()) }, Ui.lp(0, weight = 1f).apply { if (i > 0) marginStart = d(8) })
        }
        card.addView(row, Ui.lp(top = d(10)))
        return card
    }

    // --- Dictation.Listener ---------------------------------------------------------------------------------

    override fun onState(state: MicButton.State, message: String) {
        mic.state = state
        hint.text = message
        hint.setTextColor(if (state == MicButton.State.ERROR) Ui.AMBER else Ui.PILL_TEXT)
        retry.visibility = if (Dictation.canRetry) View.VISIBLE else View.GONE
    }

    override fun onLevel(level: Float) { mic.level = level }

    override fun onText(text: String) {
        result.text = text
        result.alpha = 0f
        result.visibility = View.VISIBLE
        result.animate().alpha(1f).setDuration(220).start()
    }
}
