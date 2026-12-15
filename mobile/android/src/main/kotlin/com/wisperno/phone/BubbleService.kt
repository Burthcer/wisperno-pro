package com.wisperno.phone

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.abs

/**
 * The floating bubble, the phone version of the PC app's pill. Tap it in any app to start, tap again to
 * stop (the x cancels); the text is typed into the box you're in (needs "Wisperno typing" turned on in
 * Accessibility), or copied for you to paste. Drag it anywhere; it tucks against the nearest edge.
 * Hold it and let go for the panel: on/off, clean-up, snooze, history. The dot says whether the laptop answers.
 *
 * Snoozing hides the bubble but keeps the service (and its notification): Android wouldn't let a
 * microphone service start again by itself.
 */
class BubbleService : Service(), Dictation.Listener {
    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private var bubble: PillView? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var label: TextView? = null
    private var labelLp: WindowManager.LayoutParams? = null
    private var menu: View? = null
    private var foreground = false
    private val handler = Handler(Looper.getMainLooper())
    private var onRight = true

    private val showStatus: () -> Unit = { bubble?.dot = Laptop.dotColour() }
    private val poll = object : Runnable {
        override fun run() {
            if (getSystemService(PowerManager::class.java)?.isInteractive != false) Laptop.check(this@BubbleService)
            val every = Prefs(this@BubbleService).checkEveryMs
            if (every > 0) handler.postDelayed(this, every)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Handler delays don't run while the phone sleeps, so a finished snooze is also noticed when the screen wakes. */
    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { if (foreground) refresh() }
    }
    private val wake = Runnable { refresh() }
    private val frontChanged: () -> Unit = { stepAside() }

    /** The app has its own mic and the bubble would sit on its buttons: hide while it's on screen. */
    private fun stepAside() {
        val b = bubble ?: return
        val hide = appInFront && !Dictation.busy
        if (hide == (b.visibility != View.VISIBLE)) return
        if (hide) {
            closeMenu(animate = false)
            label?.visibility = View.GONE
            b.visibility = View.GONE
        } else {
            b.visibility = View.VISIBLE
            b.scaleX = 0.4f; b.scaleY = 0.4f
            b.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(1.6f)).start()
        }
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = Prefs(this)
        frontListeners.add(frontChanged)
        ContextCompat.registerReceiver(this, screenOn, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            turnOff()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_WAKE) prefs.snoozeUntil = 0
        if (!foreground) {
            try {
                startInForeground()
                foreground = true
            } catch (e: Exception) {
                // Android only lets a microphone service start while you're in the app with the mic allowed.
                stopSelf(); return START_NOT_STICKY
            }
        }
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        running = true; Widgets.refresh(this)
        Laptop.listen(showStatus)
        Laptop.watch(this)
        refresh()
        // Not sticky: after a reboot or if Android kills it, the bubble comes back next time you open the app.
        return START_NOT_STICKY
    }

    /** Shows the bubble, or keeps it hidden while snoozed. */
    private fun refresh() {
        handler.removeCallbacks(wake)
        val left = prefs.snoozeUntil - System.currentTimeMillis()
        if (left > 0) {
            removeViews()
            handler.postDelayed(wake, left)
        } else {
            prefs.snoozeUntil = 0
            if (bubble == null) {
                addViews()
                handler.removeCallbacks(poll)
                handler.post(poll)
            } else applyLook()
            stepAside()
        }
        getSystemService(NotificationManager::class.java)!!.notify(NOTIF_ID, notification())
        changed()
    }

    private fun turnOff() {
        prefs.bubbleOn = false
        prefs.snoozeUntil = 0
        stopSelf()
        changed()
    }

    private fun removeViews() {
        handler.removeCallbacks(poll)
        if (Dictation.busy && bubble != null) Dictation.cancel()
        closeMenu(animate = false)
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        label?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null; label = null
    }

    override fun onDestroy() {
        running = false
        Widgets.refresh(this)
        removeViews()
        handler.removeCallbacksAndMessages(null)
        Laptop.forget(showStatus)
        unregisterReceiver(screenOn)
        frontListeners.remove(frontChanged)
        changed()
        super.onDestroy()
    }

    private fun changed() { Handler(Looper.getMainLooper()).post { listeners.forEach { it() } } }

    /** The screen turned: keep the pill on it. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        closeMenu()
        applyLook()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Floating mic", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while Wisperno is on"
            setShowBadge(false)
        })
        if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(NOTIF_ID, notification())
    }

    private fun notification(): Notification {
        fun action(label: String, what: String, code: Int) = Notification.Action.Builder(null, label,
            PendingIntent.getService(this, code, Intent(this, BubbleService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)).build()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val snoozed = prefs.snoozeUntil > System.currentTimeMillis()
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(if (snoozed) "Bubble snoozed until ${Snooze.clock(this, prefs.snoozeUntil)}" else "Wisperno is on")
            .setContentText(if (snoozed) "It comes back by itself." else "Tap the bubble to dictate. Hold it for options.")
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (snoozed) b.addAction(action("Show now", ACTION_WAKE, 2))
        b.addAction(action("Turn off", ACTION_HIDE, 1))
        return b.build()
    }

    /** Android would otherwise animate every move of these windows itself: dragging trails behind the finger
     *  and the pill slides about while it changes shape. */
    private fun WindowManager.LayoutParams.still() {
        if (Build.VERSION.SDK_INT >= 34) setCanPlayMoveAnimation(false)
    }

    private fun screenWidth() = resources.displayMetrics.widthPixels
    private fun screenHeight() = resources.displayMetrics.heightPixels

    private fun addViews() {
        val b = PillView(this).apply { contentDescription = "Wisperno dictate" }
        b.capsule = Ui.dp(this, prefs.bubbleSize * 0.72f)
        b.onShape = { applyLook() }
        val lp = WindowManager.LayoutParams(b.desiredWidth(), b.desiredHeight(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            still()
            gravity = Gravity.TOP or Gravity.START
            onRight = prefs.bubbleX != 0
            x = if (onRight) screenWidth() - b.desiredWidth() - Ui.dp(this@BubbleService, 4) else Ui.dp(this@BubbleService, 4)
            y = if (prefs.bubbleY >= 0) prefs.bubbleY else screenHeight() / 3
        }
        attachTouch(b, lp)
        b.scaleX = 0.4f; b.scaleY = 0.4f; b.alpha = 0f
        wm.addView(b, lp)
        bubble = b; bubbleLp = lp
        b.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(1.6f)).start()

        val t = Ui.text(this, "", 13f, Ui.PAPER, bold = true).apply {
            val r = Ui.dp(this@BubbleService, 14).toFloat()
            background = Ui.shadowed(this@BubbleService, Ui.rounded(Ui.INK, r, Ui.dp(this@BubbleService, 1), Ui.PILL_BORDER), r)
            setPadding(Ui.dp(this@BubbleService, 12), Ui.dp(this@BubbleService, 8), Ui.dp(this@BubbleService, 14), Ui.dp(this@BubbleService, 11))
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END
            maxWidth = (screenWidth() * 0.72).toInt()
            visibility = View.GONE
        }
        val tlp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT).apply { still(); gravity = Gravity.TOP or Gravity.START }
        wm.addView(t, tlp)
        label = t; labelLp = tlp
        applyLook()
    }

    /** Settings changed or the pill changed shape: size the window, keeping the edge it sits on. */
    private fun applyLook() {
        val b = bubble ?: return
        val lp = bubbleLp ?: return
        b.accent = prefs.bubbleColor
        b.dot = Laptop.dotColour()
        b.capsule = Ui.dp(this, prefs.bubbleSize * 0.72f)
        b.animate().alpha(if (b.mode == PillView.Mode.IDLE) prefs.bubbleOpacity / 100f else 1f).setDuration(200).start()
        val w = b.desiredWidth()
        b.anchorRight = onRight
        if (onRight) lp.x += lp.width - w
        lp.width = w; lp.height = b.desiredHeight()
        lp.x = lp.x.coerceIn(0, maxOf(0, screenWidth() - w))
        lp.y = lp.y.coerceIn(Ui.dp(this, 24), maxOf(Ui.dp(this, 24), screenHeight() - lp.height - Ui.dp(this, 24)))
        try { wm.updateViewLayout(b, lp) } catch (_: Exception) {}
        placeLabel()
    }

    private fun show(mode: PillView.Mode) {
        val b = bubble ?: return
        b.mode = mode
        applyLook()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTouch(v: PillView, lp: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false; var held = false
        // Held still long enough: it lifts (and buzzes). Let go for the panel, or move to carry it.
        val longPress = Runnable {
            if (!dragging && !Dictation.busy) {
                held = true
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                v.animate().scaleX(1.12f).scaleY(1.12f).setDuration(140).start()
            }
        }
        fun settle() = v.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; dragging = false; held = false
                    closeMenu()
                    v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80).start()
                    handler.postDelayed(longPress, 350)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) { dragging = true; handler.removeCallbacks(longPress) }
                    if (dragging) {
                        lp.x = (startX + dx).toInt(); lp.y = (startY + dy).toInt()
                        wm.updateViewLayout(v, lp); placeLabel()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    settle()
                    when {
                        dragging -> snapToEdge(v, lp)
                        held -> openMenu()
                        else -> tap(e.x)
                    }
                }
                MotionEvent.ACTION_CANCEL -> { handler.removeCallbacks(longPress); settle() }
            }
            true
        }
        // TalkBack users get the same tap and hold.
        v.setOnClickListener { tap(Float.MAX_VALUE) }
        v.setOnLongClickListener { openMenu(); true }
    }

    private fun tap(x: Float) {
        val b = bubble ?: return
        when {
            Dictation.busy && b.isCancel(x) -> Dictation.cancel()
            Dictation.busy -> Dictation.stop()
            else -> Dictation.start(this, WisperA11yService.frontApp, this)
        }
    }

    private fun snapToEdge(v: View, lp: WindowManager.LayoutParams) {
        val margin = Ui.dp(this, 4)
        onRight = lp.x + lp.width / 2 >= screenWidth() / 2
        (v as PillView).anchorRight = onRight
        val target = if (onRight) screenWidth() - lp.width - margin else margin
        lp.y = lp.y.coerceIn(Ui.dp(this, 24), screenHeight() - lp.height - Ui.dp(this, 24))
        ValueAnimator.ofInt(lp.x, target).apply {
            duration = 220; interpolator = DecelerateInterpolator()
            addUpdateListener {
                lp.x = it.animatedValue as Int
                try { wm.updateViewLayout(v, lp); placeLabel() } catch (_: Exception) {}
            }
            start()
        }
        prefs.bubbleX = if (onRight) 1 else 0; prefs.bubbleY = lp.y
    }

    // --- the panel -------------------------------------------------------------------------------------------

    private val panelActions = object : BubblePanel.Actions {
        override fun turnOff() = this@BubbleService.turnOff()
        override fun snooze(until: Long) {
            prefs.snoozeUntil = until
            refresh()
            Toast.makeText(this@BubbleService, "Bubble hidden until ${Snooze.clock(this@BubbleService, until)}", Toast.LENGTH_SHORT).show()
        }
        override fun retry() { closeMenu(); Dictation.retry(this@BubbleService, this@BubbleService) }
        override fun rewrite(transform: Transform) {
            closeMenu()
            // a moment for the app underneath to be the one in front again
            handler.postDelayed({ rewriteBox(transform) }, 250)
        }
        override fun copy(text: String) {
            closeMenu()
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Wisperno", text))
            handler.postDelayed({ say("Copied.", 2000) }, 250) // after the panel has gone, which clears the label
        }
        override fun undo() {
            closeMenu()
            handler.postDelayed({ undoRewrite() }, 250)
        }
        override fun open(tab: Int) {
            closeMenu()
            startActivity(Intent(this@BubbleService, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }
    }

    /** Takes the last rewrite back. If the box can't be reached, the old text is copied instead. */
    private fun undoRewrite() {
        val last = RewriteUndo.available() ?: return say("Nothing to undo.", 3000)
        val a11y = WisperA11yService.instance
        if (a11y != null && a11y.swap(last.result, last.original)) {
            RewriteUndo.clear()
            say("Put your old text back.", 3000)
        } else {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Wisperno", last.original))
            say("Couldn't reach the box, so your old text is copied. Paste it.", 5000)
        }
    }

    /** The laptop app's wand: the selected text (or everything in the box) comes back rewritten. */
    private fun rewriteBox(transform: Transform) {
        if (Dictation.busy) return
        val a11y = WisperA11yService.instance ?: return say("Turn on Wisperno typing in the app first.", 5000)
        val target = a11y.target() ?: return say("Tap a box with some text in it first.", 4000)
        show(PillView.Mode.WORKING)
        say("${transform.name}…")
        Transforms.rewrite(this, target.text, transform.id) { out, error ->
            handler.removeCallbacks(backToIdle)
            if (out == null) {
                show(PillView.Mode.ERROR)
                say(error ?: "That didn't work.", 6000)
                handler.postDelayed(backToIdle, 6000)
                return@rewrite
            }
            show(PillView.Mode.SUCCESS)
            handler.postDelayed(backToIdle, 900)
            if (a11y.replace(target, out)) {
                RewriteUndo.remember(target.text, out)
                say("Rewritten. Hold the bubble to undo.", 4000)
            } else {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Wisperno", out))
                say("The box changed, so the new text is copied instead.", 5000)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun openMenu() {
        closeMenu(animate = false)
        label?.visibility = View.GONE
        val blp = bubbleLp ?: return
        val panel = BubblePanel(this, panelActions)
        val box = panel.view
        box.measure(View.MeasureSpec.makeMeasureSpec(panel.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val below = blp.y + blp.height + Ui.dp(this, 6)
        val fitsBelow = below + box.measuredHeight < screenHeight() - Ui.dp(this, 24)
        val mlp = WindowManager.LayoutParams(panel.width, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT).apply {
            still()
            gravity = Gravity.TOP or Gravity.START
            x = (if (onRight) blp.x + blp.width - panel.width else blp.x).coerceIn(0, maxOf(0, screenWidth() - panel.width))
            y = if (fitsBelow) below else maxOf(Ui.dp(this@BubbleService, 24), blp.y - box.measuredHeight - Ui.dp(this@BubbleService, 6))
        }
        box.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) closeMenu(); false }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        panel.handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = mlp.x; startY = mlp.y }
                MotionEvent.ACTION_MOVE -> {
                    mlp.x = (startX + e.rawX - downX).toInt(); mlp.y = (startY + e.rawY - downY).toInt()
                    try { wm.updateViewLayout(box, mlp) } catch (_: Exception) {}
                }
            }
            true
        }
        // Grows out of the corner nearest the bubble.
        box.pivotX = if (onRight) panel.width.toFloat() else 0f
        box.pivotY = if (fitsBelow) 0f else box.measuredHeight.toFloat()
        box.scaleX = 0.85f; box.scaleY = 0.85f; box.alpha = 0f
        wm.addView(box, mlp)
        box.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(200).setInterpolator(DecelerateInterpolator(1.7f)).start()
        menu = box
        Laptop.check(this)
    }

    private fun closeMenu(animate: Boolean = true) {
        val box = menu ?: return
        menu = null
        fun remove() { try { wm.removeView(box) } catch (_: Exception) {} }
        if (animate) box.animate().scaleX(0.9f).scaleY(0.9f).alpha(0f).setDuration(120).withEndAction { remove() }.start()
        else remove()
    }

    // --- the message beside the pill ---------------------------------------------------------------------

    private fun placeLabel() {
        val t = label ?: return; val tlp = labelLp ?: return; val blp = bubbleLp ?: return
        if (t.visibility != View.VISIBLE) return
        t.measure(View.MeasureSpec.makeMeasureSpec(screenWidth(), View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        // Above the pill (below it near the top), lined up with the screen edge the pill sits on.
        tlp.x = (if (onRight) blp.x + blp.width - t.measuredWidth else blp.x).coerceAtLeast(0)
        val above = blp.y - t.measuredHeight - Ui.dp(this, 4)
        tlp.y = if (above > Ui.dp(this, 30)) above else blp.y + blp.height + Ui.dp(this, 4)
        try { wm.updateViewLayout(t, tlp) } catch (_: Exception) {}
    }

    private fun say(message: String, hideAfterMs: Long = 0) {
        val t = label ?: return
        handler.removeCallbacks(hideLabel)
        t.animate().cancel()
        t.text = message
        if (message.isEmpty()) t.visibility = View.GONE
        else {
            if (t.visibility != View.VISIBLE) { t.alpha = 0f; t.translationY = Ui.dp(this, 6).toFloat() }
            t.visibility = View.VISIBLE
            t.animate().alpha(1f).translationY(0f).setDuration(160).withEndAction(null).start()
        }
        placeLabel()
        if (hideAfterMs > 0) handler.postDelayed(hideLabel, hideAfterMs)
    }

    private val hideLabel = Runnable {
        label?.let { t -> t.animate().alpha(0f).setDuration(180).withEndAction { t.visibility = View.GONE }.start() }
    }
    private val backToIdle = Runnable { show(PillView.Mode.IDLE) }

    // --- Dictation.Listener ---------------------------------------------------------------------------------

    override fun onState(state: MicButton.State, message: String) {
        handler.removeCallbacks(backToIdle)
        when (state) {
            MicButton.State.LISTENING -> {
                show(PillView.Mode.LISTENING)
                // The pill says "listening" by itself; words only when something is worth saying.
                say(if (message.contains("dropped") || message.contains("offline") || message.contains("looking")) message else "")
            }
            MicButton.State.CONNECTING, MicButton.State.WORKING -> {
                show(PillView.Mode.WORKING)
                say(if (message.startsWith("Writing it up…")) "" else message)
            }
            MicButton.State.ERROR -> {
                show(PillView.Mode.ERROR)
                say(message, 6000)
                handler.postDelayed(backToIdle, 6000)
            }
            MicButton.State.IDLE -> {
                if (message.startsWith("Done")) {
                    show(PillView.Mode.SUCCESS)
                    if (message.contains(" · ")) say(message, 4000) else say("")
                    handler.postDelayed(backToIdle, 900)
                } else {
                    show(PillView.Mode.IDLE)
                    say(message, 2500)
                }
            }
        }
    }

    override fun onLevel(level: Float) { bubble?.push(level) }

    override fun onText(text: String) {
        val a11y = WisperA11yService.instance
        if (a11y != null && a11y.insert(text, prefs.smartSpacing)) return
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Wisperno", text))
        handler.post {
            say(if (a11y == null) "Copied. Long-press the box and paste. (Turn on Wisperno typing to skip this.)"
                else "Copied. Tap a text box first, then paste.", 5000)
        }
    }

    companion object {
        private const val CHANNEL = "bubble"
        private const val NOTIF_ID = 7
        const val ACTION_HIDE = "com.wisperno.phone.HIDE_BUBBLE"
        const val ACTION_WAKE = "com.wisperno.phone.WAKE_BUBBLE"
        private val frontListeners = CopyOnWriteArraySet<() -> Unit>()
        /** Set by the app's screen. */
        var appInFront = false
            set(value) { field = value; frontListeners.forEach { it() } }
        /** Told (on the main thread) when it starts, stops, snoozes or wakes. */
        val listeners = CopyOnWriteArraySet<() -> Unit>()
        @Volatile var running = false

        fun start(c: Context) {
            try { c.startForegroundService(Intent(c, BubbleService::class.java)) } catch (_: Exception) {}
        }
        fun stop(c: Context) { c.stopService(Intent(c, BubbleService::class.java)) }
    }
}
