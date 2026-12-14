package com.wisperno.phone

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import kotlin.math.abs

/**
 * The floating bubble, the phone version of the PC app's pill. Tap it in any app to start, tap again to
 * stop (the x cancels); the text is typed into the box you're in (needs "Wisperno typing" turned on in
 * Accessibility), or copied for you to paste. Drag it anywhere; it tucks against the nearest edge.
 * Long-press for Clean / AI polish / Raw, retry and the app. The dot says whether the laptop answers.
 */
class BubbleService : Service(), Dictation.Listener {
    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private var bubble: PillView? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var label: TextView? = null
    private var labelLp: WindowManager.LayoutParams? = null
    private var menu: View? = null
    private val handler = Handler(Looper.getMainLooper())
    private var onRight = true

    private val showStatus: () -> Unit = { bubble?.dot = Laptop.dotColour() }
    private val poll = object : Runnable {
        override fun run() {
            if (getSystemService(PowerManager::class.java)?.isInteractive != false) Laptop.check(this@BubbleService)
            handler.postDelayed(this, 60_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = Prefs(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            prefs.bubbleOn = false
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startInForeground()
        } catch (e: Exception) {
            // Android only lets a microphone service start while you're in the app with the mic allowed.
            stopSelf(); return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        if (bubble == null) {
            addViews()
            Laptop.listen(showStatus)
            Laptop.watch(this)
            handler.post(poll)
        } else applyLook()
        running = true
        // Not sticky: after a reboot or if Android kills it, the bubble comes back next time you open the app.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        Laptop.forget(showStatus)
        if (Dictation.busy) Dictation.cancel()
        closeMenu()
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        label?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null; label = null
        super.onDestroy()
    }

    /** The screen turned: keep the pill on it. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        closeMenu()
        applyLook()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Floating mic", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while the Wisperno bubble is on screen"
            setShowBadge(false)
        })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val hide = PendingIntent.getService(this, 1, Intent(this, BubbleService::class.java).setAction(ACTION_HIDE), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle("Wisperno bubble is on")
            .setContentText("Tap to dictate. Long-press for clean-up options.")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Hide bubble", hide).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(NOTIF_ID, n)
    }

    private fun screenWidth() = resources.displayMetrics.widthPixels
    private fun screenHeight() = resources.displayMetrics.heightPixels

    private fun addViews() {
        val b = PillView(this).apply { contentDescription = "Wisperno dictate" }
        b.capsule = Ui.dp(this, prefs.bubbleSize * 0.72f)
        val lp = WindowManager.LayoutParams(b.desiredWidth(), b.desiredHeight(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            onRight = prefs.bubbleX != 0
            x = if (onRight) screenWidth() - b.desiredWidth() - Ui.dp(this@BubbleService, 4) else Ui.dp(this@BubbleService, 4)
            y = if (prefs.bubbleY >= 0) prefs.bubbleY else screenHeight() / 3
        }
        attachTouch(b, lp)
        wm.addView(b, lp)
        bubble = b; bubbleLp = lp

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
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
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
        b.alpha = if (b.mode == PillView.Mode.IDLE) prefs.bubbleOpacity / 100f else 1f
        val w = b.desiredWidth()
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
        val longPress = Runnable { if (!dragging && !Dictation.busy) { held = true; openMenu() } }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; dragging = false; held = false
                    closeMenu()
                    handler.postDelayed(longPress, 500)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!held && !dragging && (abs(dx) > slop || abs(dy) > slop)) { dragging = true; handler.removeCallbacks(longPress) }
                    if (dragging) {
                        lp.x = (startX + dx).toInt(); lp.y = (startY + dy).toInt()
                        wm.updateViewLayout(v, lp); placeLabel()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if (dragging) snapToEdge(v, lp) else if (!held) tap(e.x)
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            true
        }
        // TalkBack users get the same tap.
        v.setOnClickListener { tap(Float.MAX_VALUE) }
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

    // --- long-press menu ----------------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun openMenu() {
        closeMenu()
        label?.visibility = View.GONE
        val blp = bubbleLp ?: return
        val box = Ui.vertical(this).apply {
            val r = Ui.dp(this@BubbleService, 18).toFloat()
            background = Ui.shadowed(this@BubbleService, Ui.rounded(Ui.INK, r, Ui.dp(this@BubbleService, 1), Ui.PILL_BORDER), r)
            val p = Ui.dp(this@BubbleService, 8)
            setPadding(p, p, p + Ui.dp(this@BubbleService, 3), p + Ui.dp(this@BubbleService, 4))
        }
        fun row(text: String, on: Boolean = false, click: () -> Unit) {
            box.addView(Ui.text(this, text, 14f, if (on) Ui.NAVY else Ui.PAPER, bold = true).apply {
                setPadding(Ui.dp(this@BubbleService, 16), Ui.dp(this@BubbleService, 11), Ui.dp(this@BubbleService, 16), Ui.dp(this@BubbleService, 11))
                if (on) background = Ui.rounded(Ui.PERIWINKLE, Ui.dp(this@BubbleService, 12).toFloat())
                setOnClickListener { closeMenu(); click() }
            }, Ui.lp(Ui.dp(this, 190)))
        }
        listOf("clean", "polish", "raw").forEach { m ->
            row(DictationIme.modeLabel(m), on = prefs.mode == m) { prefs.mode = m; say(DictationIme.modeLabel(m), 1500) }
        }
        box.addView(Ui.divider(this), Ui.lp(h = 1, top = Ui.dp(this, 4), bottom = Ui.dp(this, 4)))
        if (Dictation.canRetry) row("↻ Retry last recording") { Dictation.retry(this, this) }
        row("Open Wisperno") { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        row("Hide bubble") { prefs.bubbleOn = false; stopSelf() }

        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val mlp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (if (onRight) blp.x + blp.width - box.measuredWidth else blp.x).coerceAtLeast(0)
            val below = blp.y + blp.height + Ui.dp(this@BubbleService, 6)
            y = if (below + box.measuredHeight < screenHeight()) below else blp.y - box.measuredHeight - Ui.dp(this@BubbleService, 6)
        }
        box.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) closeMenu(); false }
        wm.addView(box, mlp)
        menu = box
        Laptop.check(this)
        handler.postDelayed(closeMenuLater, 8000)
    }

    private val closeMenuLater = Runnable { closeMenu() }

    private fun closeMenu() {
        handler.removeCallbacks(closeMenuLater)
        menu?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        menu = null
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
        t.text = message
        t.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        placeLabel()
        if (hideAfterMs > 0) handler.postDelayed(hideLabel, hideAfterMs)
    }

    private val hideLabel = Runnable { label?.visibility = View.GONE }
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
                    if (message.contains("AI polish")) say(message, 4000) else say("")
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
        @Volatile var running = false

        fun start(c: Context) {
            try { c.startForegroundService(Intent(c, BubbleService::class.java)) } catch (_: Exception) {}
        }
        fun stop(c: Context) { c.stopService(Intent(c, BubbleService::class.java)) }
    }
}
