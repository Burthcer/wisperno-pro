package com.wisperno.phone

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.robolectric.RuntimeEnvironment
import com.wisperno.phone.link.PairingInfo
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Draws the real app screens (the same view code the APK runs) into PNGs, with made-up demo data.
 * Phone-sized: 412 x 915 dp at 2.625x, like a large Android phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class ScreenShots {
    private val out = File(System.getProperty("shotsOut") ?: "build/shots").apply { mkdirs() }
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        Prefs.screenshotMode = true
        val p = Prefs(app)
        p.pairing = PairingInfo("ROG-Zephyrus-G16", listOf("100.101.102.103", "rog-zephyrus.tail1234.ts.net"), 47130,
            "a1b2c3d4e5f60718", ByteArray(32) { it.toByte() })
        p.pairingConfirmed = true
        p.lastLatencyMs = 1340
        p.bubbleOn = false
        val h = History(app)
        h.clear()
        val now = System.currentTimeMillis()
        h.add(History.Item(now - 26 * 60_000, "Running ten minutes late, start without me and I'll catch up on the notes.", "com.whatsapp", 1180, "laptop"))
        h.add(History.Item(now - 9 * 60_000, "Remind me to email the BCA exam timetable to Rohan before Friday.", "com.google.android.keep", 1420, "laptop"))
        h.add(History.Item(now - 2 * 60_000, "Pick up milk, eggs and the printer cable on the way home.", "com.samsung.android.app.notes", 1340, "laptop"))
    }

    private fun save(bmp: Bitmap, name: String) {
        FileOutputStream(File(out, name)).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("wrote ${File(out, name).absolutePath} ${bmp.width}x${bmp.height}")
    }

    private val screenW get() = app.resources.displayMetrics.widthPixels
    private val screenH get() = app.resources.displayMetrics.heightPixels

    /** Lays [v] out at phone width and draws it; height = its natural height (or [height]). */
    private fun render(v: View, height: Int? = null, bg: Int = Ui.INK): Bitmap {
        val wSpec = View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.EXACTLY)
        val hSpec = if (height != null) View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        else View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        v.measure(wSpec, hSpec)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val bmp = Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bg)
        v.draw(c)
        return bmp
    }

    private fun crop(b: Bitmap, top: Int, h: Int): Bitmap = Bitmap.createBitmap(b, 0, top, b.width, minOf(h, b.height - top))

    @Test
    fun homeAndSettings() {
        val ctl = Robolectric.buildActivity(MainActivity::class.java).create()
        val act = ctl.get()
        act.demo = MainActivity.Demo(connected = true, resultText = "Pick up milk, eggs and the printer cable on the way home.", listening = false)
        ctl.start().resume().visible()
        val scroll = act.window.decorView.findViewById<ViewGroup>(android.R.id.content)!!.getChildAt(0) as ScrollView
        val content = scroll.getChildAt(0) as LinearLayout
        (scroll as ViewGroup).removeView(content)
        val full = render(content)
        save(full, "full-home-page.png")
        // 1) top of the app as you open it
        save(crop(full, 0, screenH), "01-home.png")
        // 2) text clean-up + bubble look (settings)
        val cleanup = content.getChildAt(4); val bubble = content.getChildAt(5)
        val top = maxOf(0, cleanup.top - Ui.dp(app, 12))
        save(crop(full, top, bubble.bottom + Ui.dp(app, 12) - top), "03-settings.png")
        // 3) ways to dictate + history
        val setup = content.getChildAt(3); val history = content.getChildAt(6)
        save(crop(full, maxOf(0, setup.top - Ui.dp(app, 12)), setup.height + Ui.dp(app, 24)), "02-ways-to-dictate.png")
        save(crop(full, maxOf(0, history.top - Ui.dp(app, 12)), history.height + Ui.dp(app, 24)), "06-history.png")
    }

    @Test
    fun listening() {
        val ctl = Robolectric.buildActivity(MainActivity::class.java).create()
        val act = ctl.get()
        act.demo = MainActivity.Demo(connected = true, resultText = null, listening = true)
        ctl.start().resume().visible()
        val scroll = act.window.decorView.findViewById<ViewGroup>(android.R.id.content)!!.getChildAt(0) as ScrollView
        val content = scroll.getChildAt(0) as LinearLayout
        scroll.removeView(content)
        val full = render(content)
        val tryCard = content.getChildAt(2)
        save(crop(full, maxOf(0, tryCard.top - Ui.dp(app, 12)), tryCard.height + Ui.dp(app, 24)), "01b-listening.png")
    }

    @Test
    fun pairing() {
        val ctl = Robolectric.buildActivity(PairActivity::class.java).create().start().resume().visible()
        val root = ctl.get().window.decorView.findViewById<ViewGroup>(android.R.id.content)!!.getChildAt(0)
        (root.parent as ViewGroup).removeView(root)
        save(render(root, screenH, bg = 0xFF2A2D33.toInt()), "04-pairing.png")
    }

    /** A pretend chat app with the Wisperno keyboard open under it. */
    @Test
    fun keyboard() {
        val ime = Robolectric.setupService(DictationIme::class.java)
        for ((state, file) in listOf(MicButton.State.IDLE to "05-keyboard.png", MicButton.State.LISTENING to "05b-keyboard-listening.png")) {
            val kb = ime.onCreateInputView()
            if (state == MicButton.State.IDLE) ime.onState(MicButton.State.IDLE, "Tap the mic and talk · ROG-Zephyrus-G16")
            else { ime.onState(MicButton.State.LISTENING, "Listening… → ROG-Zephyrus-G16"); ime.onLevel(0.8f); ime.onLevel(0.8f) }
            val screen = Ui.vertical(app)
            screen.addView(fakeChat(), LinearLayout.LayoutParams(-1, 0, 1f))
            screen.addView(kb, LinearLayout.LayoutParams(-1, -2))
            save(render(screen, screenH), file)
        }
    }

    @Test
    fun bubble() {
        val frame = FrameLayout(app)
        frame.addView(fakeChat(), FrameLayout.LayoutParams(-1, -1))
        val size = Ui.dp(app, 60)
        val mic = MicButton(app).apply { state = MicButton.State.LISTENING; level = 0.8f; level = 0.8f }
        frame.addView(mic, FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.TOP).apply {
            topMargin = (screenH * 0.42).toInt(); marginEnd = Ui.dp(app, 6)
        })
        val label = Ui.text(app, "Listening… → ROG-Zephyrus-G16", 13f, Ui.PAPER).apply {
            background = Ui.rounded(0xEE20242A.toInt(), Ui.dp(app, 14).toFloat(), 1, Ui.BORDER)
            setPadding(Ui.dp(app, 12), Ui.dp(app, 8), Ui.dp(app, 12), Ui.dp(app, 8))
        }
        frame.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP).apply {
            topMargin = (screenH * 0.42).toInt() + Ui.dp(app, 14); marginEnd = size + Ui.dp(app, 14)
        })
        save(render(frame, screenH), "07-bubble.png")
    }

    private fun fakeChat(): View {
        val c = app
        val d = { v: Int -> Ui.dp(c, v) }
        val col = Ui.vertical(c).apply { setBackgroundColor(0xFF0B141A.toInt()); setPadding(d(14), d(14), d(14), d(10)) }
        col.addView(Ui.text(c, "Rohan", 18f, Ui.PAPER, bold = true).apply { setPadding(d(4), d(18), 0, d(14)) })
        fun msg(t: String, mine: Boolean) {
            val b = Ui.text(c, t, 15f, Ui.PAPER).apply {
                background = Ui.rounded(if (mine) 0xFF144D37.toInt() else 0xFF1F2C34.toInt(), d(14).toFloat())
                setPadding(d(12), d(8), d(12), d(8)); maxWidth = (screenW * 0.72).toInt()
            }
            col.addView(b, LinearLayout.LayoutParams(-2, -2).apply { gravity = if (mine) Gravity.END else Gravity.START; topMargin = d(8) })
        }
        msg("Are you coming to the lab today?", false)
        msg("Running ten minutes late, start without me and I'll catch up on the notes.", true)
        msg("Cool, see you there", false)
        col.addView(View(c), LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(Ui.text(c, "Message", 16f, Ui.MUTED).apply {
            background = Ui.rounded(0xFF1F2C34.toInt(), d(24).toFloat())
            setPadding(d(18), d(12), d(18), d(12))
        }, LinearLayout.LayoutParams(-1, -2))
        return col
    }
}
