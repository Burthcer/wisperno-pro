package com.wisperno.phone

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
 * The floating mic bubble. Tap it in any app to start, tap again to stop; the text is typed into
 * the box you're in (needs "Wisperno typing" turned on in Accessibility), or copied for you to paste.
 * Drag it anywhere; it tucks itself against the nearest edge. Long-press opens the app.
 */
class BubbleService : Service(), Dictation.Listener {
    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private var bubble: MicButton? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var label: TextView? = null
    private var labelLp: WindowManager.LayoutParams? = null
    private val handler = Handler(Looper.getMainLooper())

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
        if (bubble == null) addViews() else applyLook()
        running = true
        // Not sticky: after a reboot or if Android kills it, the bubble comes back next time you open the app.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        if (Dictation.busy) Dictation.cancel()
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        label?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null; label = null
        super.onDestroy()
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
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Wisperno bubble is on")
            .setContentText("Tap the bubble in any app to dictate.")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Hide bubble", hide).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(NOTIF_ID, n)
    }

    private fun addViews() {
        val size = Ui.dp(this, prefs.bubbleSize)
        val dm = resources.displayMetrics
        val lp = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (prefs.bubbleX >= 0) prefs.bubbleX else dm.widthPixels - size - Ui.dp(this@BubbleService, 8)
            y = if (prefs.bubbleY >= 0) prefs.bubbleY else dm.heightPixels / 3
        }
        val b = MicButton(this).apply { contentDescription = "Wisperno dictate" }
        attachTouch(b, lp)
        wm.addView(b, lp)
        bubble = b; bubbleLp = lp

        val t = Ui.text(this, "", 13f, Ui.PAPER).apply {
            background = Ui.rounded(0xEE20242A.toInt(), Ui.dp(this@BubbleService, 14).toFloat(), 1, Ui.BORDER)
            setPadding(Ui.dp(this@BubbleService, 12), Ui.dp(this@BubbleService, 8), Ui.dp(this@BubbleService, 12), Ui.dp(this@BubbleService, 8))
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END
            maxWidth = (dm.widthPixels * 0.7).toInt()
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

    private fun applyLook() {
        val b = bubble ?: return
        val lp = bubbleLp ?: return
        b.fillColor = prefs.bubbleColor
        val size = Ui.dp(this, prefs.bubbleSize)
        if (lp.width != size) { lp.width = size; lp.height = size; wm.updateViewLayout(b, lp) }
        b.alpha = if (b.state == MicButton.State.IDLE) prefs.bubbleOpacity / 100f else 1f
    }

    private fun attachTouch(v: View, lp: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        val longPress = Runnable {
            if (!dragging) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            dragging = true // swallow the following up
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; dragging = false
                    handler.postDelayed(longPress, 600)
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
                    if (dragging) snapToEdge(v, lp) else tap()
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            true
        }
    }

    private fun tap() {
        if (Dictation.busy) Dictation.stop()
        else Dictation.start(this, WisperA11yService.frontApp, this)
    }

    private fun snapToEdge(v: View, lp: WindowManager.LayoutParams) {
        val dm = resources.displayMetrics
        val margin = Ui.dp(this, 6)
        val target = if (lp.x + lp.width / 2 < dm.widthPixels / 2) margin else dm.widthPixels - lp.width - margin
        lp.y = lp.y.coerceIn(Ui.dp(this, 24), dm.heightPixels - lp.height - Ui.dp(this, 24))
        ValueAnimator.ofInt(lp.x, target).apply {
            duration = 220; interpolator = DecelerateInterpolator()
            addUpdateListener {
                lp.x = it.animatedValue as Int
                try { wm.updateViewLayout(v, lp); placeLabel() } catch (_: Exception) {}
            }
            start()
        }
        prefs.bubbleX = target; prefs.bubbleY = lp.y
    }

    private fun placeLabel() {
        val t = label ?: return; val tlp = labelLp ?: return; val blp = bubbleLp ?: return
        if (t.visibility != View.VISIBLE) return
        val dm = resources.displayMetrics
        t.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        val onLeft = blp.x + blp.width / 2 < dm.widthPixels / 2
        tlp.x = if (onLeft) blp.x + blp.width + Ui.dp(this, 8) else blp.x - t.measuredWidth - Ui.dp(this, 8)
        tlp.y = blp.y + (blp.height - t.measuredHeight) / 2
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

    // --- Dictation.Listener ---------------------------------------------------------------------------------

    override fun onState(state: MicButton.State, message: String) {
        bubble?.state = state
        applyLook()
        when (state) {
            MicButton.State.IDLE -> say(message, 2500)
            MicButton.State.ERROR -> say(message, 6000)
            else -> say(message)
        }
    }

    override fun onLevel(level: Float) { bubble?.level = level }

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
