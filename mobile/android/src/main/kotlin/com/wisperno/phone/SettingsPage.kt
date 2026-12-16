package com.wisperno.phone

import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Everything you set once: the laptop, dictation, history and recordings, the bubble, permissions. */
class SettingsPage(private val app: MainActivity) : Page {
    override val view: View
    private val column: LinearLayout
    private var status: TextView? = null
    private val prefs get() = app.prefs

    private fun d(v: Int) = Ui.dp(app, v)

    init {
        val (scroll, col) = app.scrollPage()
        view = scroll
        column = col
    }

    override fun refresh() {
        column.removeAllViews()
        listOf(laptop(), dictation(), speed(), records(), bubble(), permissions()).forEachIndexed { i, card ->
            column.addView(card, Ui.lp(top = if (i == 0) 0 else d(12)))
        }
        column.addView(Ui.text(app, "Your voice goes only to your own laptop, over Tailscale, encrypted with a key only this phone and your " +
            "laptop have. Nothing goes to any cloud.\nWisperno ${BuildConfig.VERSION_NAME}", 12f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            Ui.lp(top = d(18)))
    }

    private fun card(title: String) = Ui.card(app).apply { addView(Ui.sectionTitle(app, title)) }

    private fun laptop(): View {
        val card = card("Laptop")
        val p = prefs.pairing
        if (p == null) {
            status = null
            card.addView(Ui.pill(app, "Pair with laptop", primary = true) { app.startActivity(Intent(app, PairActivity::class.java)) }, Ui.lp(top = d(10)))
            return card
        }
        card.addView(Ui.text(app, p.laptopName, 17f, Ui.PAPER, bold = true), Ui.lp(top = d(8)))
        status = Ui.text(app, "", 13f, Ui.PILL_TEXT)
        card.addView(status, Ui.lp(top = d(2)))
        paintStatus()
        val row = Ui.horizontal(app)
        row.addView(Ui.pill(app, "Test") { Laptop.set(Laptop.Status.CHECKING); Laptop.check(app) })
        row.addView(Ui.pill(app, "Pair again") { app.startActivity(Intent(app, PairActivity::class.java)) }, Ui.lp(-2).apply { marginStart = d(8) })
        row.addView(Ui.pill(app, "Unpair") { confirmUnpair() }, Ui.lp(-2).apply { marginStart = d(8) })
        card.addView(row, Ui.lp(top = d(12)))
        return card
    }

    fun paintStatus() {
        status?.text = "● ${Laptop.describe()}"
        status?.setTextColor(when (Laptop.status) {
            Laptop.Status.OFFLINE, Laptop.Status.REFUSED, Laptop.Status.LOADING -> Ui.AMBER
            Laptop.Status.READY, Laptop.Status.ASLEEP -> Ui.GREEN
            else -> Ui.PILL_TEXT
        })
    }

    private fun dictation(): View {
        val card = card("Dictation")
        val fallback = PhoneFallback.available(app)
        card.addView(Ui.switchRow(app, "Use this phone when the laptop is off",
            if (fallback) "Uses the phone's offline speech recogniser. The audio stays on this phone."
            else "This phone has no offline speech recogniser. Your recording is kept so you can retry.",
            prefs.phoneFallback && fallback) { prefs.phoneFallback = it })
        card.addView(Ui.switchRow(app, "Also copy dictation to the clipboard",
            "Off: the text goes straight into the box and your clipboard is left alone. On: it's copied as well.",
            prefs.copyDictation) { prefs.copyDictation = it })
        card.addView(Ui.text(app, "Swearing", 15f, Ui.PAPER), Ui.lp(top = d(10)))
        card.addView(Ui.segmented(app, listOf("keep" to "Keep", "soften" to "Soften", "mask" to "f***"),
            prefs.swearing) { prefs.swearing = it; refresh() }, Ui.lp(top = d(8)))
        card.addView(Ui.text(app, when (prefs.swearing) {
            "soften" -> "Angry wording is toned down and the sentence stays whole: “what the actual fuck do you not get” becomes “what on earth do you not get”."
            "mask" -> "Swear words keep their first letter and the rest become stars."
            else -> "Exactly as you said it."
        }, 12.5f, Ui.MUTED), Ui.lp(top = d(6)))
        card.addView(Ui.switchRow(app, "Smart spacing", "Adds a space before your text when needed", prefs.smartSpacing) { prefs.smartSpacing = it })
        card.addView(Ui.switchRow(app, "Hold to talk on the keyboard", "Hold the mic while you speak, let go to send", prefs.holdToTalk) { prefs.holdToTalk = it })
        card.addView(Ui.switchRow(app, "Vibrate on start and stop", null, prefs.haptics) { prefs.haptics = it })
        return card
    }

    private fun speed(): View {
        val card = card("Speed and battery")
        card.addView(Ui.text(app, "How often the bubble checks the laptop", 15f, Ui.PAPER), Ui.lp(top = d(8)))
        card.addView(Ui.segmented(app, listOf("quick" to "Quick", "balanced" to "Balanced", "saver" to "Saver"), prefs.checkMode) {
            prefs.checkMode = it
            app.refreshBubble()
            refresh()
        }, Ui.lp(top = d(8)))
        card.addView(Ui.text(app, when (prefs.checkMode) {
            "balanced" -> "Checks every 5 minutes. Gentler on the battery; the green dot can be a few minutes out of date."
            "saver" -> "Only checks when you open the app, hold the bubble or dictate. Best for the battery. Dictating is just as fast: it connects as you start talking."
            else -> "Checks every minute, so the green dot is always up to date. Uses a little battery."
        }, 12.5f, Ui.MUTED), Ui.lp(top = d(6)))
        val ms = prefs.lastLatencyMs
        if (ms > 0) card.addView(Ui.text(app, "Last dictation: text back ${"%.1f".format(ms / 1000.0)} s after you stopped", 11.5f, Ui.MUTED)
            .apply { typeface = Ui.mono(app) }, Ui.lp(top = d(8)))
        return card
    }

    private fun records(): View {
        val card = card("History and recordings")
        card.addView(Ui.switchRow(app, "Keep history on this phone", "Your last 200 dictations, plus everything pinned or favourited",
            prefs.saveHistory) { prefs.saveHistory = it })
        card.addView(Ui.text(app, "Keep the voice recording of your latest", 15f, Ui.PAPER), Ui.lp(top = d(8)))
        card.addView(Ui.segmented(app, listOf("0" to "None", "3" to "3", "5" to "5", "10" to "10"), prefs.keepRecordings.toString()) {
            prefs.keepRecordings = it.toInt()
            History(app).let { h -> h.prune(h.all(), it.toInt()) }
        }, Ui.lp(top = d(8)))
        card.addView(Ui.text(app, "Needed to re-transcribe. Pinned and favourite ones keep theirs too. “None” deletes them all.",
            12.5f, Ui.MUTED), Ui.lp(top = d(6)))
        card.addView(Ui.switchRow(app, "Save a copy on the laptop", "Listed under Phone in Wisperno Pro, never mixed into its History",
            prefs.keepOnLaptop) { prefs.keepOnLaptop = it }, Ui.lp(top = d(6)))
        card.addView(Ui.pill(app, "Clear history") { confirmClear() }, Ui.lp(-2, top = d(8)))
        return card
    }

    private fun bubble(): View {
        val card = card("Bubble")
        val holder = FrameLayout(app)
        val preview = PillView(app).apply {
            accent = prefs.bubbleColor; alpha = prefs.bubbleOpacity / 100f
            capsule = Ui.dp(app, prefs.bubbleSize * 0.72f); dot = Ui.GREEN
        }
        holder.addView(preview, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        holder.background = Ui.rounded(Ui.INK_DEEP, d(14).toFloat())
        card.addView(holder, Ui.lp(h = d(100), top = d(10)))
        card.addView(Ui.slider(app, "Size", 40, 84, prefs.bubbleSize, { "$it dp" }) { v ->
            prefs.bubbleSize = v
            preview.capsule = Ui.dp(app, v * 0.72f)
            app.refreshBubble()
        }, Ui.lp(top = d(8)))
        card.addView(Ui.slider(app, "See-through when idle", 30, 100, prefs.bubbleOpacity, { "$it%" }) { v ->
            prefs.bubbleOpacity = v; preview.alpha = v / 100f; app.refreshBubble()
        })
        card.addView(Ui.text(app, "Accent", 15f, Ui.PAPER), Ui.lp(top = d(6)))
        val swatches = Ui.horizontal(app)
        val dots = ArrayList<View>()
        fun paint() {
            Ui.SWATCHES.forEachIndexed { i, colour ->
                dots[i].background = Ui.rounded(colour, d(16).toFloat(), if (colour == prefs.bubbleColor) d(3) else 0, Ui.PAPER)
            }
        }
        Ui.SWATCHES.forEach { colour ->
            val dot = View(app).apply {
                contentDescription = "Accent colour"
                setOnClickListener { prefs.bubbleColor = colour; preview.accent = colour; paint(); app.refreshBubble() }
            }
            dots.add(dot)
            swatches.addView(dot, LinearLayout.LayoutParams(0, d(30), 1f).apply { marginEnd = d(7) })
        }
        paint()
        card.addView(swatches, Ui.lp(top = d(8)))
        if (Build.VERSION.SDK_INT >= 33) card.addView(Ui.pill(app, "Add on/off tile to Quick Settings") { ToggleTile.offer(app) }, Ui.lp(-2, top = d(14)))
        return card
    }

    private fun permissions(): View {
        val card = card("Setup checklist")
        app.checklistHeader()?.let { card.addView(it, Ui.lp(top = d(8), bottom = d(4))) }
        app.steps().forEachIndexed { i, step ->
            if (i > 0) card.addView(Ui.divider(app), Ui.lp(h = 1))
            card.addView(app.stepRow(step))
        }
        card.addView(Ui.divider(app), Ui.lp(h = 1))
        val tile = Ui.horizontal(app).apply { setPadding(0, d(10), 0, d(10)) }
        val col = Ui.vertical(app)
        col.addView(Ui.text(app, "Quick panel tile", 15f, Ui.PAPER))
        col.addView(Ui.text(app, "Optional: Wisperno on/off from the panel you swipe down. ${ToggleTile.HOW_TO}", 12.5f, Ui.MUTED), Ui.lp(top = d(2)))
        tile.addView(col, Ui.lp(0, weight = 1f))
        tile.addView(Ui.pill(app, "Add") { ToggleTile.offer(app) }, Ui.lp(-2).apply { marginStart = d(8) })
        card.addView(tile)
        return card
    }

    private fun confirmUnpair() {
        AlertDialog.Builder(app, R.style.DialogTheme)
            .setTitle("Unpair from ${prefs.pairing?.laptopName}?")
            .setMessage("This phone forgets the laptop's key. To stop the laptop accepting this phone too, remove it under Phone in Wisperno Pro.")
            .setPositiveButton("Unpair") { _, _ -> prefs.pairing = null; app.refreshAll() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(app, R.style.DialogTheme)
            .setTitle("Clear history?")
            .setMessage("Pinned and favourite dictations stay. Everything else, and its recording, is deleted from this phone.")
            .setPositiveButton("Clear") { _, _ -> History(app).clear() }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
