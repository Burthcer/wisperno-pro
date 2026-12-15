package com.wisperno.phone

import android.app.AlertDialog
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** The laptop's transforms: pick the one dictation is written with, add your own, change or delete them. */
class TransformsPage(private val app: MainActivity) : Page {
    override val view: View
    private val column: LinearLayout

    private fun d(v: Int) = Ui.dp(app, v)

    init {
        val (scroll, c) = app.scrollPage()
        view = scroll
        column = c
    }

    override fun refresh() {
        column.removeAllViews()
        val items = Transforms.all(app)
        column.addView(Ui.text(app, "Tap one and your dictation is written that way. Star the ones you use most: they come first " +
            "everywhere. To rewrite text that's already typed, select it in any app and choose Wisperno, or hold the bubble.", 13f, Ui.MUTED))
        if (items.isEmpty()) {
            val why = when {
                app.prefs.pairing == null -> "Pair with your laptop to get its transforms."
                Transforms.laptopTooOld(app) -> "Update Wisperno Pro on your laptop to use transforms."
                else -> "Waiting for your laptop to send its transforms."
            }
            column.addView(Ui.text(app, why, 15f, Ui.PILL_TEXT).apply { gravity = Gravity.CENTER }, Ui.lp(top = d(48)))
            return
        }
        column.addView(Ui.pill(app, "+ New transform", primary = true) { edit(null) }, Ui.lp(top = d(12)))
        items.forEach { column.addView(card(it), Ui.lp(top = d(12))) }
    }

    private fun card(t: Transform): View {
        // "Polish" for speech is the AI polish clean-up.
        val mode = if (t.id == "polish") "polish" else Transforms.PREFIX + t.id
        val on = app.prefs.mode == mode
        val card = Ui.card(app)
        val head = Ui.horizontal(app)
        head.addView(Ui.text(app, t.name, 16f, Ui.PAPER, bold = true), Ui.lp(0, weight = 1f))
        if (on) head.addView(Ui.text(app, "IN USE", 11f, Ui.LIME).apply { typeface = Ui.mono(app, 600) })
        val fav = Transforms.isFavourite(app, t.id)
        head.addView(Ui.chip(app, if (fav) "★" else "☆", on = fav) { Transforms.toggleFavourite(app, t.id); refresh() }
            .apply { contentDescription = if (fav) "Remove ${t.name} from favourites" else "Make ${t.name} a favourite" },
            Ui.lp(-2).apply { marginStart = d(10) })
        if (!t.locked) head.addView(Ui.chip(app, "Edit") { edit(t) }.apply { contentDescription = "Edit ${t.name}" },
            Ui.lp(-2).apply { marginStart = d(10) })
        card.addView(head)
        if (t.about.isNotEmpty()) card.addView(Ui.text(app, t.about, 13f, Ui.MUTED).apply { maxLines = 3 }, Ui.lp(top = d(6)))
        card.contentDescription = "Use ${t.name}"
        card.setOnClickListener {
            app.prefs.mode = if (on) "clean" else mode
            refresh()
        }
        return card
    }

    /** New (null) or existing. The dialog stays open until the laptop has it, so nothing typed gets lost. */
    private fun edit(t: Transform?) {
        fun box(hint: String, text: String, lines: Int) = EditText(app).apply {
            this.hint = hint
            setHintTextColor(Ui.MUTED)
            setTextColor(Ui.PAPER)
            textSize = 14f
            typeface = Ui.sans(app)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                (if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
            if (lines > 1) { minLines = lines; maxLines = 10; gravity = Gravity.TOP }
            background = Ui.rounded(Ui.INK_DEEP, d(12).toFloat(), d(1), Ui.BORDER)
            setPadding(d(12), d(10), d(12), d(10))
            setText(text)
        }
        val name = box("Name, e.g. Email", t?.name ?: "", 1).apply { contentDescription = "Transform name" }
        val prompt = box("What should it do? e.g. Rewrite this as a short, friendly email.", t?.prompt ?: "", 5)
            .apply { contentDescription = "Transform instruction" }
        val form = Ui.vertical(app).apply { setPadding(d(20), d(8), d(20), 0) }
        form.addView(name, Ui.lp())
        form.addView(prompt, Ui.lp(top = d(10)))
        val problem: TextView = Ui.text(app, "", 13f, Ui.AMBER)
        form.addView(problem, Ui.lp(top = d(6)))

        val builder = AlertDialog.Builder(app, R.style.DialogTheme)
            .setTitle(if (t == null) "New transform" else "Edit transform")
            .setView(ScrollView(app).apply { addView(form) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
        if (t != null && !t.builtin) builder.setNeutralButton("Delete", null)
        val dialog = builder.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = name.text.toString().trim()
            val p = prompt.text.toString().trim()
            if (n.isEmpty() || p.isEmpty()) { problem.text = "It needs a name and an instruction."; return@setOnClickListener }
            problem.text = "Saving on your laptop…"
            Transforms.save(app, t?.id ?: "", n, p) { error ->
                if (error != null) problem.text = error else { dialog.dismiss(); refresh() }
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            AlertDialog.Builder(app, R.style.DialogTheme)
                .setTitle("Delete “${t!!.name}”?")
                .setMessage("It's removed from your laptop too.")
                .setPositiveButton("Delete") { _, _ ->
                    Transforms.delete(app, t.id) { error ->
                        if (error != null) Toast.makeText(app, error, Toast.LENGTH_LONG).show() else { dialog.dismiss(); refresh() }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }
}
