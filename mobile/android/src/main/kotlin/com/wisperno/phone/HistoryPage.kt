package com.wisperno.phone

import android.animation.ObjectAnimator
import android.app.AlertDialog
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.TextUtils
import android.text.format.DateUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.drawable.toDrawable

/** Everything you've dictated on this phone: search it, copy, re-transcribe, pin, favourite, delete. */
class HistoryPage(private val app: MainActivity) : Page {
    override val view: LinearLayout
    private val search: EditText
    private val chips: LinearLayout
    private val list: ListView
    private val empty: TextView
    private var filter = "all"
    private var items: List<History.Item> = emptyList()
    private val open = HashSet<Long>()
    private val history get() = History(app)
    private val rewritingNow = HashSet<Long>()

    private fun d(v: Int) = Ui.dp(app, v)

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].time
        override fun hasStableIds() = true
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = card(items[position])
    }

    init {
        view = Ui.vertical(app).apply { setPadding(d(16), d(8), d(16), 0) }
        search = EditText(app).apply {
            hint = "Search what you said"
            setHintTextColor(Ui.MUTED)
            setTextColor(Ui.PAPER)
            textSize = 14f
            typeface = Ui.sans(app)
            inputType = InputType.TYPE_CLASS_TEXT
            background = Ui.rounded(Ui.INK_DEEP, d(14).toFloat(), d(1), Ui.BORDER)
            setPadding(d(14), d(12), d(14), d(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh()
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        view.addView(search, Ui.lp())
        chips = Ui.horizontal(app)
        listOf("all" to "All", "pinned" to "Pinned", "favorites" to "Favourites").forEachIndexed { i, (key, label) ->
            chips.addView(Ui.chip(app, label, on = filter == key) { filter = key; refresh() }.apply { tag = key },
                Ui.lp(-2).apply { if (i > 0) marginStart = d(8) })
        }
        view.addView(chips, Ui.lp(top = d(10)))

        val holder = FrameLayout(app)
        list = ListView(app).apply {
            divider = null
            dividerHeight = d(10)
            selector = 0.toDrawable()
            clipToPadding = false
            setPadding(0, d(12), 0, d(20))
            itemsCanFocus = true
        }
        empty = Ui.text(app, "", 14f, Ui.MUTED).apply { gravity = Gravity.CENTER; setPadding(d(24), d(48), d(24), 0) }
        holder.addView(list)
        holder.addView(empty)
        view.addView(holder, Ui.lp(h = 0, weight = 1f))
        list.adapter = adapter
    }

    override fun refresh() {
        for (i in 0 until chips.childCount) (chips.getChildAt(i) as Chip).setOn(chips.getChildAt(i).tag == filter)
        val words = search.text.toString().trim()
        items = history.all().filter {
            (filter != "pinned" || it.pinned) && (filter != "favorites" || it.favorite) &&
                (words.isEmpty() || it.text.contains(words, ignoreCase = true))
        }
        adapter.notifyDataSetChanged()
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        empty.text = when {
            words.isNotEmpty() -> "Nothing matches that."
            filter == "pinned" -> "Pin a dictation to keep it at the top."
            filter == "favorites" -> "Star a dictation to keep it here."
            !app.prefs.saveHistory -> "History is off. Turn it on in Settings."
            else -> "What you dictate on this phone shows up here."
        }
    }

    private fun card(item: History.Item): View {
        val card = Ui.card(app).apply { setPadding(d(16), d(14), d(18), d(9)) }
        val expanded = item.time in open
        val text = Ui.text(app, item.text, 15f, Ui.PAPER).apply {
            maxLines = if (expanded) Int.MAX_VALUE else 4
            ellipsize = TextUtils.TruncateAt.END
        }
        card.addView(text)
        val original = Ui.text(app, "As heard: ${item.raw}", 13f, Ui.MUTED).apply {
            visibility = if (expanded && item.raw.isNotEmpty() && item.raw != item.text) View.VISIBLE else View.GONE
        }
        card.addView(original, Ui.lp(top = d(8)))

        val words = item.text.split(Regex("\\s+")).count { it.isNotEmpty() }
        val meta = listOfNotNull(
            "Pinned".takeIf { item.pinned },
            if (System.currentTimeMillis() - item.time < 60_000) "Just now" else DateUtils.getRelativeTimeSpanString(item.time).toString(),
            app.appLabel(item.app).takeIf { item.app.isNotEmpty() && item.app != app.packageName },
            "%.0fs".format(item.seconds).takeIf { item.seconds > 0 },
            "$words words",
            "on phone".takeIf { item.where == "phone" },
        ).joinToString(" · ")
        card.addView(Ui.text(app, meta, 11f, if (item.pinned) Ui.PERIWINKLE else Ui.MUTED).apply { typeface = Ui.mono(app) }, Ui.lp(top = d(8)))

        val actions = Ui.horizontal(app)
        actions.addView(action(R.drawable.ic_copy, "Copy") { app.copy(item.text) })
        if (history.audio(item.time).exists()) {
            val busy = item.time in Redo.running
            val redo = action(R.drawable.ic_redo, "Re-transcribe", if (busy) Ui.LIME else Ui.PILL_TEXT) { retranscribe(item) }
            if (busy) ObjectAnimator.ofFloat(redo, View.ROTATION, 0f, 360f).apply {
                duration = 900; repeatCount = ObjectAnimator.INFINITE; interpolator = LinearInterpolator(); start()
            }
            actions.addView(redo)
        }
        val rewriting = item.time in rewritingNow
        val wand = action(R.drawable.ic_wand, "Transform", if (rewriting) Ui.LIME else Ui.PILL_TEXT) { pickTransform(item) }
        if (rewriting) ObjectAnimator.ofFloat(wand, View.ALPHA, 1f, 0.3f).apply {
            duration = 450; repeatCount = ObjectAnimator.INFINITE; repeatMode = ObjectAnimator.REVERSE; start()
        }
        actions.addView(wand)
        actions.addView(action(R.drawable.ic_pin, if (item.pinned) "Unpin" else "Pin", if (item.pinned) Ui.PERIWINKLE else Ui.PILL_TEXT) {
            history.update(item.time, app.prefs.keepRecordings) { it.copy(pinned = !it.pinned) }
        })
        actions.addView(action(if (item.favorite) R.drawable.ic_star_filled else R.drawable.ic_star,
            if (item.favorite) "Remove from favourites" else "Add to favourites", if (item.favorite) Ui.LIME else Ui.PILL_TEXT) {
            history.update(item.time, app.prefs.keepRecordings) { it.copy(favorite = !it.favorite) }
        })
        actions.addView(View(app), Ui.lp(0, h = 1, weight = 1f))
        actions.addView(action(R.drawable.ic_delete, "Delete") { confirmDelete(item, card) })
        card.addView(actions, Ui.lp(top = d(4)))

        card.setOnClickListener {
            val now = item.time !in open
            if (now) open.add(item.time) else open.remove(item.time)
            TransitionManager.beginDelayedTransition(list, AutoTransition().setDuration(180))
            text.maxLines = if (now) Int.MAX_VALUE else 4
            original.visibility = if (now && item.raw.isNotEmpty() && item.raw != item.text) View.VISIBLE else View.GONE
        }
        return card
    }

    private fun action(icon: Int, name: String, color: Int = Ui.PILL_TEXT, run: (View) -> Unit): View =
        Ui.icon(app, icon, color).apply {
            contentDescription = name
            background = Ui.ripple(Ui.rounded(0, d(20).toFloat()))
            setPadding(d(10), d(10), d(10), d(10))
            layoutParams = LinearLayout.LayoutParams(d(40), d(40))
            setOnClickListener(run)
        }

    private fun retranscribe(item: History.Item) {
        if (item.time in Redo.running) return
        Redo.start(app, item) { text, error ->
            if (text != null) app.copy(text, "New text copied") else Toast.makeText(app, error, Toast.LENGTH_LONG).show()
            refresh()
        }
        refresh()
    }

    private fun pickTransform(item: History.Item) {
        val choices = Transforms.all(app)
        if (choices.isEmpty()) {
            Toast.makeText(app, "No transforms yet. Open this with your laptop on.", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(app, R.style.DialogTheme)
            .setTitle("Rewrite with")
            .setItems(choices.map { it.name }.toTypedArray()) { _, which ->
                if (!rewritingNow.add(item.time)) return@setItems
                refresh()
                Transforms.rewrite(app, item.text, choices[which].id) { out, error ->
                    rewritingNow.remove(item.time)
                    if (out != null) {
                        // what you actually said stays under "As heard"
                        history.update(item.time, app.prefs.keepRecordings) { it.copy(text = out, raw = it.raw.ifEmpty { it.text }) }
                        app.copy(out, "New text copied")
                    } else Toast.makeText(app, error, Toast.LENGTH_LONG).show()
                    refresh()
                }
            }
            .show()
    }

    private fun confirmDelete(item: History.Item, card: View) {
        AlertDialog.Builder(app, R.style.DialogTheme)
            .setTitle("Delete this dictation?")
            .setMessage(item.text.take(120))
            .setPositiveButton("Delete") { _, _ ->
                card.animate().alpha(0f).translationX(card.width.toFloat()).setDuration(220).withEndAction { history.delete(item.time) }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
