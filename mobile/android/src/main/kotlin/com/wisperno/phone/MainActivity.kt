package com.wisperno.phone

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.wisperno.phone.link.LinkClient
import com.wisperno.phone.link.LinkException
import com.wisperno.phone.link.str

/** Home screen: laptop status, try-it mic, setup checklist, settings, bubble look, history. */
class MainActivity : Activity(), Dictation.Listener {
    private lateinit var prefs: Prefs
    private lateinit var content: LinearLayout
    private var tryMic: MicButton? = null
    private var tryStatus: TextView? = null
    private var tryResult: TextView? = null
    private var laptopStatus: TextView? = null
    private var preview: MicButton? = null
    /** Screenshot/demo mode: draws the screen from [demo] state without touching the network. */
    var demo: Demo? = null
    private var lastResult: String? = null

    data class Demo(val connected: Boolean, val resultText: String?, val listening: Boolean)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        content = Ui.vertical(this).apply {
            val p = Ui.dp(this@MainActivity, 16)
            setPadding(p, Ui.dp(this@MainActivity, 20), p, Ui.dp(this@MainActivity, 32))
        }
        val scroll = ScrollView(this).apply { addView(content); isFillViewport = true; setBackgroundColor(Ui.INK) }
        // Android 15 draws apps edge to edge: keep the content clear of the status and navigation bars.
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        build()
        if (demo == null) checkLaptop()
        if (prefs.bubbleOn && Settings.canDrawOverlays(this) && !BubbleService.running) BubbleService.start(this)
    }

    // --- layout ----------------------------------------------------------------------------------------------

    fun build() {
        content.removeAllViews()
        val d = { v: Int -> Ui.dp(this, v) }
        content.addView(header())
        content.addView(laptopCard(), Ui.lp(top = d(18)))
        content.addView(tryCard(), Ui.lp(top = d(14)))
        content.addView(setupCard(), Ui.lp(top = d(14)))
        content.addView(cleanupCard(), Ui.lp(top = d(14)))
        content.addView(bubbleCard(), Ui.lp(top = d(14)))
        content.addView(historyCard(), Ui.lp(top = d(14)))
        content.addView(Ui.text(this, "Your voice goes only to your own laptop, over Tailscale, encrypted with a key only this phone and your laptop have. Nothing goes to any cloud.",
            12f, Ui.MUTED).apply { gravity = Gravity.CENTER }, Ui.lp(top = d(18)))
    }

    private fun header(): View {
        val row = Ui.horizontal(this)
        val logo = ImageView(this).apply { setImageResource(R.drawable.logo) }
        row.addView(logo, LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)))
        val col = Ui.vertical(this)
        col.addView(Ui.text(this, "Wisperno", 24f, Ui.PAPER, bold = true))
        col.addView(Ui.text(this, "Phone dictation, written by your laptop", 13f, Ui.MUTED))
        row.addView(col, Ui.lp(0, weight = 1f).apply { marginStart = Ui.dp(this@MainActivity, 12) })
        return row
    }

    private fun laptopCard(): View {
        val card = Ui.card(this)
        val p = prefs.pairing
        card.addView(Ui.sectionTitle(this, "Laptop"))
        if (p == null) {
            card.addView(Ui.text(this, "Not paired yet", 20f, Ui.PAPER, bold = true), Ui.lp(top = Ui.dp(this, 8)))
            card.addView(Ui.text(this, "On your laptop, double-click “Pair a New Phone” in the Phone Link folder. A QR code opens in the browser. Then tap below and scan it.",
                14f, Ui.PILL_TEXT), Ui.lp(top = Ui.dp(this, 6)))
            card.addView(Ui.pill(this, "Pair with laptop", primary = true) { startActivity(Intent(this, PairActivity::class.java)) },
                Ui.lp(top = Ui.dp(this, 14)))
            return card
        }
        card.addView(Ui.text(this, p.laptopName, 20f, Ui.PAPER, bold = true), Ui.lp(top = Ui.dp(this, 8)))
        laptopStatus = Ui.text(this, demo?.let { if (it.connected) "● Connected · speech engine ready" else "● Can't reach it" } ?: "● Checking…",
            14f, if (demo?.connected == true) Ui.GREEN else Ui.PILL_TEXT)
        card.addView(laptopStatus, Ui.lp(top = Ui.dp(this, 4)))
        val lat = prefs.lastLatencyMs
        if (lat > 0) card.addView(Ui.text(this, "Last dictation: text back ${"%.1f".format(lat / 1000.0)} s after you stopped", 13f, Ui.MUTED), Ui.lp(top = Ui.dp(this, 4)))
        val row = Ui.horizontal(this)
        row.addView(Ui.pill(this, "Test connection") { checkLaptop(loud = true) })
        row.addView(Ui.pill(this, "Pair again") { startActivity(Intent(this, PairActivity::class.java)) },
            Ui.lp(-2).apply { marginStart = Ui.dp(this@MainActivity, 8) })
        row.addView(Ui.pill(this, "Unpair") { confirmUnpair() }, Ui.lp(-2).apply { marginStart = Ui.dp(this@MainActivity, 8) })
        card.addView(row, Ui.lp(top = Ui.dp(this, 14)))
        return card
    }

    private fun tryCard(): View {
        val card = Ui.card(this)
        card.addView(Ui.sectionTitle(this, "Try it"))
        val row = Ui.horizontal(this)
        val mic = MicButton(this).apply {
            setOnClickListener { Dictation.toggle(this@MainActivity, packageName, this@MainActivity) }
            if (demo?.listening == true) { state = MicButton.State.LISTENING; level = 0.7f; level = 0.7f }
        }
        tryMic = mic
        row.addView(mic, LinearLayout.LayoutParams(Ui.dp(this, 76), Ui.dp(this, 76)))
        tryStatus = Ui.text(this, if (demo?.listening == true) "Listening… → ${prefs.pairing?.laptopName ?: "laptop"}" else "Tap and say something. Tap again when you're done.",
            14f, Ui.PILL_TEXT)
        row.addView(tryStatus, Ui.lp(0, weight = 1f).apply { marginStart = Ui.dp(this@MainActivity, 14) })
        card.addView(row, Ui.lp(top = Ui.dp(this, 10)))
        tryResult = Ui.text(this, demo?.resultText ?: lastResult ?: "", 16f, Ui.PAPER).apply {
            setTextIsSelectable(true)
            background = Ui.rounded(Ui.INK_DEEP, Ui.dp(this@MainActivity, 14).toFloat())
            val pd = Ui.dp(this@MainActivity, 14); setPadding(pd, pd, pd, pd)
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
            setOnClickListener { copy(text.toString()) }
        }
        card.addView(tryResult, Ui.lp(top = Ui.dp(this, 12)))
        return card
    }

    private fun setupCard(): View {
        val card = Ui.card(this)
        card.addView(Ui.sectionTitle(this, "Ways to dictate"))
        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        card.addView(step("Microphone", if (micOk) "Allowed" else "Needed for everything", micOk, if (micOk) null else "Allow") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        })
        card.addView(Ui.divider(this), Ui.lp(h = 1))
        val imeOn = imeEnabled()
        card.addView(step("Voice keyboard", if (imeOn) "On. Use the 🌐 key or the keyboard button to switch to it." else "A keyboard with a big mic. Works in every app.",
            imeOn, if (imeOn) "Switch" else "Turn on") {
            if (imeOn) (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            else startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        })
        card.addView(Ui.divider(this), Ui.lp(h = 1))
        val overlayOk = Settings.canDrawOverlays(this)
        card.addView(step("Floating bubble", if (overlayOk) "Allowed to float over other apps" else "Needs “Display over other apps”",
            overlayOk, if (overlayOk) null else "Allow") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        card.addView(Ui.switchRow(this, "Show the bubble", "A mic that floats over every app", prefs.bubbleOn && overlayOk) { on ->
            if (on && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Allow “Display over other apps” first", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                return@switchRow
            }
            prefs.bubbleOn = on
            if (on) {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
                BubbleService.start(this)
            } else BubbleService.stop(this)
        })
        card.addView(Ui.divider(this), Ui.lp(h = 1))
        val a11yOn = a11yEnabled()
        card.addView(step("Bubble types for you", if (a11yOn) "On. Bubble text goes straight into the box you're in."
            else "Without it, bubble text is copied for you to paste. If Android says it's restricted: App info → ⋮ → Allow restricted settings.",
            a11yOn, if (a11yOn) null else "Turn on") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        return card
    }

    private fun step(title: String, detail: String, ok: Boolean, action: String?, onAction: () -> Unit): View {
        val row = Ui.horizontal(this).apply { setPadding(0, Ui.dp(this@MainActivity, 10), 0, Ui.dp(this@MainActivity, 10)) }
        val dot = Ui.text(this, if (ok) "✓" else "○", 16f, if (ok) Ui.GREEN else Ui.MUTED, bold = true).apply { gravity = Gravity.CENTER }
        row.addView(dot, LinearLayout.LayoutParams(Ui.dp(this, 26), -2))
        val col = Ui.vertical(this)
        col.addView(Ui.text(this, title, 15f, Ui.PAPER))
        col.addView(Ui.text(this, detail, 13f, Ui.MUTED), Ui.lp(top = Ui.dp(this, 2)))
        row.addView(col, Ui.lp(0, weight = 1f))
        if (action != null) row.addView(Ui.pill(this, action, primary = !ok) { onAction() }, Ui.lp(-2).apply { marginStart = Ui.dp(this@MainActivity, 8) })
        return row
    }

    private fun cleanupCard(): View {
        val card = Ui.card(this)
        card.addView(Ui.sectionTitle(this, "Text clean-up"))
        val explain = Ui.text(this, modeExplain(prefs.mode), 13f, Ui.MUTED)
        card.addView(Ui.segmented(this, listOf("clean" to "Clean", "polish" to "AI polish", "raw" to "Raw"), prefs.mode) {
            prefs.mode = it; explain.text = modeExplain(it)
        }, Ui.lp(top = Ui.dp(this, 10)))
        card.addView(explain, Ui.lp(top = Ui.dp(this, 8)))
        card.addView(Ui.switchRow(this, "Keep a copy on the laptop", "Off: phone dictations stay on this phone only. On: also saved on the laptop, in a separate list from your PC dictations.",
            prefs.keepOnLaptop) { prefs.keepOnLaptop = it }, Ui.lp(top = Ui.dp(this, 6)))
        val fbAvail = PhoneFallback.available(this)
        card.addView(Ui.switchRow(this, "Use this phone when the laptop is off",
            if (fbAvail) "Falls back to the phone's own speech recogniser, so you never lose what you said." else "Not available on this phone.",
            prefs.phoneFallback && fbAvail) { prefs.phoneFallback = it })
        card.addView(Ui.switchRow(this, "Smart spacing", "Adds a space before your text when needed", prefs.smartSpacing) { prefs.smartSpacing = it })
        card.addView(Ui.switchRow(this, "Hold to talk on the keyboard", "Hold the mic while you speak, let go to send", prefs.holdToTalk) { prefs.holdToTalk = it })
        card.addView(Ui.switchRow(this, "Vibrate on start and stop", null, prefs.haptics) { prefs.haptics = it })
        card.addView(Ui.switchRow(this, "Keep history on this phone", "Your last 200 dictations, below", prefs.saveHistory) { prefs.saveHistory = it })
        return card
    }

    private fun modeExplain(m: String) = when (m) {
        "polish" -> "The laptop's AI (Qwen) smooths wording and grammar when it has graphics memory to spare; otherwise it does Clean."
        "raw" -> "Exactly what Whisper heard, no changes."
        else -> "Removes ums and repeats, handles “scratch that”, fixes punctuation and capitals. Same rules as on your PC."
    }

    private fun bubbleCard(): View {
        val card = Ui.card(this)
        card.addView(Ui.sectionTitle(this, "Bubble look"))
        val holder = FrameLayout(this)
        val pv = MicButton(this).apply { fillColor = prefs.bubbleColor; alpha = prefs.bubbleOpacity / 100f }
        preview = pv
        holder.addView(pv, FrameLayout.LayoutParams(Ui.dp(this, prefs.bubbleSize), Ui.dp(this, prefs.bubbleSize), Gravity.CENTER))
        holder.background = Ui.rounded(Ui.INK_DEEP, Ui.dp(this, 14).toFloat())
        card.addView(holder, Ui.lp(h = Ui.dp(this, 110), top = Ui.dp(this, 10)))
        card.addView(Ui.slider(this, "Size", 40, 84, prefs.bubbleSize, { "$it dp" }) { v ->
            prefs.bubbleSize = v
            pv.layoutParams = FrameLayout.LayoutParams(Ui.dp(this, v), Ui.dp(this, v), Gravity.CENTER)
            refreshBubble()
        }, Ui.lp(top = Ui.dp(this, 8)))
        card.addView(Ui.slider(this, "See-through when idle", 30, 100, prefs.bubbleOpacity, { "$it%" }) { v ->
            prefs.bubbleOpacity = v; pv.alpha = v / 100f; refreshBubble()
        })
        card.addView(Ui.text(this, "Colour", 15f, Ui.PAPER), Ui.lp(top = Ui.dp(this, 6)))
        val swatches = Ui.horizontal(this)
        val dots = ArrayList<View>()
        fun paint() {
            Ui.SWATCHES.forEachIndexed { i, col ->
                dots[i].background = Ui.rounded(col, Ui.dp(this, 16).toFloat(), if (col == prefs.bubbleColor) Ui.dp(this, 3) else 0, Ui.PAPER)
            }
        }
        Ui.SWATCHES.forEach { col ->
            val dot = View(this).apply {
                setOnClickListener { prefs.bubbleColor = col; pv.fillColor = col; paint(); refreshBubble() }
            }
            dots.add(dot)
            swatches.addView(dot, LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 32)).apply { marginEnd = Ui.dp(this@MainActivity, 10) })
        }
        paint()
        card.addView(swatches, Ui.lp(top = Ui.dp(this, 8)))
        return card
    }

    private fun refreshBubble() { if (BubbleService.running) BubbleService.start(this) }

    private fun historyCard(): View {
        val card = Ui.card(this)
        val head = Ui.horizontal(this)
        head.addView(Ui.sectionTitle(this, "On this phone"), Ui.lp(0, weight = 1f))
        val items = History(this).all()
        if (items.isNotEmpty()) head.addView(Ui.text(this, "Clear", 13f, Ui.PERIWINKLE, bold = true).apply {
            setOnClickListener { History(this@MainActivity).clear(); build() }
        })
        card.addView(head)
        if (items.isEmpty()) {
            card.addView(Ui.text(this, "Your phone dictations will show here. They never appear in the laptop's history unless you turn on “Keep a copy on the laptop”.",
                13f, Ui.MUTED), Ui.lp(top = Ui.dp(this, 8)))
            return card
        }
        items.take(20).forEach { item ->
            val col = Ui.vertical(this).apply {
                setPadding(0, Ui.dp(this@MainActivity, 10), 0, Ui.dp(this@MainActivity, 10))
                setOnClickListener { copy(item.text) }
            }
            col.addView(Ui.text(this, item.text, 15f, Ui.PAPER).apply { maxLines = 4 })
            val meta = DateUtils.getRelativeTimeSpanString(item.time).toString() +
                (if (item.app.isNotEmpty() && item.app != packageName) " · ${appLabel(item.app)}" else "") +
                (if (item.where == "phone") " · on phone" else " · ${"%.1f".format(item.ms / 1000.0)} s")
            col.addView(Ui.text(this, meta, 12f, Ui.MUTED), Ui.lp(top = Ui.dp(this, 3)))
            card.addView(col)
        }
        return card
    }

    // --- helpers ---------------------------------------------------------------------------------------------

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg.substringAfterLast('.') }

    private fun copy(text: String) {
        if (text.isEmpty()) return
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Wisperno", text))
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    private fun imeEnabled(): Boolean =
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).enabledInputMethodList.any { it.packageName == packageName }

    private fun a11yEnabled(): Boolean {
        val list = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return list.split(':').any { it.startsWith("$packageName/") }
    }

    private fun confirmUnpair() {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Unpair from ${prefs.pairing?.laptopName}?")
            .setMessage("This phone forgets the laptop's key. To stop the laptop accepting this phone too, run “Start Phone Link --devices” and forget it there.")
            .setPositiveButton("Unpair") { _, _ -> prefs.pairing = null; build() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun checkLaptop(loud: Boolean = false) {
        val p = prefs.pairing ?: return
        laptopStatus?.text = "● Checking…"
        laptopStatus?.setTextColor(Ui.PILL_TEXT)
        Thread {
            val (text, color) = try {
                val c = LinkClient(p, prefs.deviceName, connectTimeoutMs = 3000)
                val w = c.connect(prefs.lastHost)
                prefs.lastHost = c.connectedHost
                prefs.pairingConfirmed = true
                c.close()
                when (w.str("engine")) {
                    "ready" -> "● Connected · speech engine ready" to Ui.GREEN
                    "loading" -> "● Connected · speech engine loading" to Ui.AMBER
                    else -> "● Connected · engine asleep, wakes on your first dictation" to Ui.GREEN
                }
            } catch (e: LinkException) {
                "● ${e.message}" to Ui.AMBER
            } catch (e: Exception) {
                "● Can't reach it. Laptop on? Tailscale on (both)? Phone Link running?" to Ui.AMBER
            }
            runOnUiThread {
                laptopStatus?.text = text
                laptopStatus?.setTextColor(color)
                if (loud) Toast.makeText(this, text.removePrefix("● "), Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    // --- Dictation.Listener ---------------------------------------------------------------------------------

    override fun onState(state: MicButton.State, message: String) {
        tryMic?.state = state
        tryStatus?.text = message
    }

    override fun onLevel(level: Float) { tryMic?.level = level }

    override fun onText(text: String) {
        lastResult = text
        tryResult?.text = text
        tryResult?.visibility = View.VISIBLE
        tryResult?.postDelayed({ if (!isDestroyed) build() }, 1500)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        build()
    }
}
