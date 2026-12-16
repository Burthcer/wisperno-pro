package com.wisperno.phone

import android.content.Intent
import android.annotation.SuppressLint
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The Wisperno voice keyboard. Switch to it in any app, tap the mic, talk, tap again: the text
 * lands where your cursor is. Globe switches back to your normal keyboard (long-press for the list).
 */
class DictationIme : InputMethodService(), Dictation.Listener {
    private lateinit var prefs: Prefs
    private var mic: MicButton? = null
    private var status: TextView? = null
    private var modeChip: TextView? = null
    private var picker: FrameLayout? = null
    private var retryChip: TextView? = null
    private val showStatus: () -> Unit = { if (!Dictation.busy) showIdle() }
    private var lastInserted: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private val main = Handler(Looper.getMainLooper()) // separate: [handler] is cleared after each dictation
    private val recheck = object : Runnable { // while the keyboard is up, notice the laptop coming back
        override fun run() {
            if (Laptop.status == Laptop.Status.OFFLINE) Laptop.check(this@DictationIme)
            main.postDelayed(this, 10_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Laptop.listen(showStatus)
    }

    override fun onDestroy() {
        main.removeCallbacks(recheck)
        Laptop.forget(showStatus)
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        val v = KeyboardView.build(this, this)
        mic = v.mic; status = v.status; modeChip = v.mode; retryChip = v.retry; picker = v.picker
        return v.root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        refreshIdle()
        Laptop.check(this)
        main.removeCallbacks(recheck)
        main.postDelayed(recheck, 10_000)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        main.removeCallbacks(recheck)
        if (Dictation.busy) Dictation.stop() // keyboard closed mid-sentence: still deliver what you said
    }

    private fun refreshIdle() {
        if (Dictation.busy) return
        mic?.state = MicButton.State.IDLE
        showIdle()
    }

    private fun showIdle() {
        val p = prefs.pairing
        val offline = Laptop.status == Laptop.Status.OFFLINE
        status?.text = when {
            p == null -> "Open Wisperno to pair with your laptop"
            offline -> Laptop.detail.ifEmpty { "Can't reach ${p.laptopName} right now" }
            prefs.holdToTalk -> "Hold the mic and talk · ${p.laptopName}"
            else -> "Tap the mic and talk · ${p.laptopName}"
        }
        status?.setTextColor(if (offline) Ui.AMBER else Ui.PILL_TEXT)
        modeChip?.text = Transforms.modeName(this)
        retryChip?.visibility = if (Dictation.canRetry) View.VISIBLE else View.GONE
    }

    fun retry() { Dictation.retry(this, this) }

    // --- actions from the keyboard view ----------------------------------------------------------------------

    fun micDown() { if (prefs.holdToTalk && !Dictation.busy) startDictation() }
    fun micUp() { if (prefs.holdToTalk && Dictation.busy) Dictation.stop() }
    fun micTap() {
        if (prefs.holdToTalk) return
        if (Dictation.busy) Dictation.stop() else startDictation()
    }

    private fun startDictation() {
        val pkg = currentInputEditorInfo?.packageName ?: ""
        Dictation.start(this, pkg, this)
    }

    /** The mode chip shows or hides the picker. */
    fun pickStyle() {
        val holder = picker ?: return
        if (holder.visibility == View.VISIBLE) { holder.visibility = View.GONE; return }
        holder.removeAllViews()
        holder.addView(StylePicker.build(holder.context) {
            modeChip?.text = Transforms.modeName(this)
            holder.visibility = View.GONE
        })
        holder.visibility = View.VISIBLE
    }

    fun undoLast() {
        val ic = currentInputConnection ?: return
        val last = lastInserted ?: return
        val before = ic.getTextBeforeCursor(last.length, 0)?.toString()
        if (before == last) {
            ic.deleteSurroundingText(last.length, 0)
            lastInserted = null
            status?.text = "Removed the last dictation"
        }
    }

    fun backspace() {
        val ic = currentInputConnection ?: return
        val sel = ic.getSelectedText(0)
        if (!TextUtils.isEmpty(sel)) ic.commitText("", 1)
        else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }
    }

    fun space() { currentInputConnection?.commitText(" ", 1) }

    fun enter() {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val multiLine = ((info?.inputType ?: 0) and EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        if (!multiLine && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED &&
            (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0) {
            ic.performEditorAction(action)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    fun nextKeyboard() {
        if (Dictation.busy) Dictation.cancel()
        if (Build.VERSION.SDK_INT >= 28) {
            if (!switchToPreviousInputMethod()) switchToNextInputMethod(false)
        } else {
            pickKeyboard()
        }
    }

    fun pickKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
    }

    fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // --- Dictation.Listener ---------------------------------------------------------------------------------

    override fun onState(state: MicButton.State, message: String) {
        mic?.state = state
        status?.text = message
        status?.setTextColor(if (state == MicButton.State.ERROR) Ui.AMBER else Ui.PILL_TEXT)
        retryChip?.visibility = if (Dictation.canRetry) View.VISIBLE else View.GONE
        if (state == MicButton.State.IDLE || state == MicButton.State.ERROR) {
            handler.removeCallbacksAndMessages(null)
            handler.postDelayed({ refreshIdle() }, if (state == MicButton.State.ERROR) 5000 else 3000)
        }
    }

    override fun onLevel(level: Float) { mic?.level = level }

    override fun onText(text: String) {
        val ic = currentInputConnection ?: return
        val out = if (prefs.smartSpacing) Spacing.join(ic.getTextBeforeCursor(2, 0)?.toString() ?: "", text) else text
        ic.commitText(out, 1)
        lastInserted = out
    }

}

/** Adds a space between what's already there and the new text when it's needed. */
object Spacing {
    fun join(before: String, text: String): String {
        if (before.isEmpty() || text.isEmpty()) return text
        val last = before.last()
        val first = text.first()
        if (last.isWhitespace() || last in "([{\"'“‘/-@#") return text
        if (first in ".,;:!?)]}”’") return text
        return " $text"
    }
}

/** The keyboard's views, built in code. */
class KeyboardView private constructor(val root: View, val mic: MicButton, val status: TextView, val mode: TextView, val retry: TextView,
                                        val picker: FrameLayout) {
    companion object {
        @SuppressLint("ClickableViewAccessibility") // the touch listener only watches; clicks still go through
        fun build(ime: DictationIme, ctx: android.content.Context): KeyboardView {
            val c = ctx
            val d = { v: Int -> Ui.dp(c, v) }
            val root = Ui.vertical(c).apply {
                setBackgroundColor(Ui.INK)
                setPadding(d(12), d(10), d(12), d(10))
            }
            // status line + mode chip
            val top = Ui.horizontal(c)
            val status = Ui.text(c, "", 13f, Ui.PILL_TEXT).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
            top.addView(status, Ui.lp(0, weight = 1f))
            val mode = Ui.pill(c, "Clean") { ime.pickStyle() }.apply {
                textSize = 12f
                setPadding(d(12), d(6), d(14), d(9))
                minHeight = 0
            }
            val retry = Ui.pill(c, "↻ Retry", primary = true) { ime.retry() }.apply {
                textSize = 12f
                setPadding(d(12), d(6), d(14), d(9))
                minHeight = 0
                visibility = View.GONE
            }
            top.addView(retry, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = d(8) })
            top.addView(mode)
            root.addView(top)
            val picker = FrameLayout(c).apply { visibility = View.GONE }
            root.addView(picker, Ui.lp(top = d(8)))

            // mic row
            val mid = FrameLayout(c)
            val mic = MicButton(c).apply {
                setOnClickListener { ime.micTap() }
                setOnTouchListener { v, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> ime.micDown()
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> ime.micUp()
                    }
                    false
                }
                contentDescription = "Dictate"
            }
            mid.addView(mic, FrameLayout.LayoutParams(d(104), d(104), Gravity.CENTER))
            val undo = Ui.pill(c, "↶ Undo") { ime.undoLast() }.apply { textSize = 13f }
            mid.addView(undo, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
            val app = Ui.pill(c, "⚙") { ime.openApp() }.apply { textSize = 15f }
            mid.addView(app, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
            root.addView(mid, Ui.lp(h = d(124), top = d(6)))

            // bottom row: globe · space · backspace · enter
            val bottom = Ui.horizontal(c)
            fun key(label: String, weight: Float, click: () -> Unit): TextView =
                Ui.text(c, label, 17f, Ui.PAPER, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = Ui.ripple(Ui.rounded(Ui.PILL, d(12).toFloat()))
                    setOnClickListener { click() }
                }.also { bottom.addView(it, LinearLayout.LayoutParams(0, d(46), weight).apply { marginStart = d(3); marginEnd = d(3) }) }
            key("🌐", 1f) { ime.nextKeyboard() }.setOnLongClickListener { ime.pickKeyboard(); true }
            key("space", 3.2f) { ime.space() }
            val del = key("⌫", 1.2f) { ime.backspace() }
            Repeater.attach(del) { ime.backspace() }
            key("⏎", 1.2f) { ime.enter() }
            root.addView(bottom, Ui.lp(top = d(8)))
            return KeyboardView(root, mic, status, mode, retry, picker)
        }
    }
}

/** Hold-to-repeat for backspace. */
object Repeater {
    @SuppressLint("ClickableViewAccessibility") // long-press repeat; a normal click still works
    fun attach(v: View, action: () -> Unit) {
        val h = Handler(Looper.getMainLooper())
        val tick = object : Runnable {
            override fun run() { action(); h.postDelayed(this, 60) }
        }
        v.setOnLongClickListener { h.post(tick); true }
        v.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) h.removeCallbacks(tick)
            false
        }
    }
}
