package com.wisperno.phone

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.net.toUri

/** One of the three tabs. */
interface Page {
    val view: View
    fun refresh()
}

/** One permission or switch-on the app needs, shown on Home until done and always under Settings. */
class SetupStep(val title: String, val detail: String, val ok: Boolean, val action: String?, val essential: Boolean, val run: () -> Unit)

/** The app: the on/off switch on top, Home / History / Transforms / Settings below. */
class MainActivity : ComponentActivity() {
    lateinit var prefs: Prefs
        private set
    private lateinit var home: HomePage
    private lateinit var history: HistoryPage
    private lateinit var transforms: TransformsPage
    private lateinit var settings: SettingsPage
    private lateinit var pages: List<Page>
    private lateinit var nav: NavBar
    private lateinit var toggle: Toggle
    private lateinit var state: TextView
    private var tab = TAB_HOME
    private var turningOn = false

    private val laptopChanged: () -> Unit = { home.paintStatus(); settings.paintStatus() }
    private val bubbleChanged: () -> Unit = { paintHeader(); home.refresh() }
    private val historyChanged: () -> Unit = { runOnUiThread { history.refresh() } }
    private val transformsChanged: () -> Unit = { home.refresh(); transforms.refresh() }
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = show(TAB_HOME)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val root = Ui.vertical(this).apply { setBackgroundColor(Ui.INK) }
        // Android 15 draws apps edge to edge: keep the content clear of the status and navigation bars.
        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        root.addView(header())
        home = HomePage(this); history = HistoryPage(this); transforms = TransformsPage(this); settings = SettingsPage(this)
        pages = listOf(home, history, transforms, settings)
        val holder = FrameLayout(this)
        pages.forEachIndexed { i, p ->
            p.view.visibility = if (i == 0) View.VISIBLE else View.GONE
            holder.addView(p.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(holder, Ui.lp(h = 0, weight = 1f))
        nav = NavBar(this, listOf(
            R.drawable.ic_home to "Home", R.drawable.ic_history to "History", R.drawable.ic_wand to "Transforms", R.drawable.ic_settings to "Settings",
        )) { show(it) }
        root.addView(nav.view)
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, back)
        show(intent.getIntExtra(EXTRA_TAB, savedInstanceState?.getInt(EXTRA_TAB) ?: TAB_HOME))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra(EXTRA_TAB)) show(intent.getIntExtra(EXTRA_TAB, TAB_HOME))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(EXTRA_TAB, tab)
    }

    override fun onResume() {
        super.onResume()
        BubbleService.listeners.add(bubbleChanged)
        History.listeners.add(historyChanged)
        Transforms.listeners.add(transformsChanged)
        Laptop.listen(laptopChanged)
        Laptop.watch(this)
        Laptop.check(this)
        BubbleService.appInFront = true
        if (prefs.bubbleOn && Settings.canDrawOverlays(this) && !BubbleService.running) BubbleService.start(this)
        refreshAll()
    }

    override fun onPause() {
        BubbleService.listeners.remove(bubbleChanged)
        History.listeners.remove(historyChanged)
        Transforms.listeners.remove(transformsChanged)
        Laptop.forget(laptopChanged)
        BubbleService.appInFront = false
        super.onPause()
    }

    fun refreshAll() {
        paintHeader()
        pages.forEach { it.refresh() }
    }

    fun show(index: Int) {
        val next = index.coerceIn(0, pages.size - 1)
        val from = tab
        tab = next
        nav.select(next)
        back.isEnabled = next != TAB_HOME
        if (next == from) return
        val d = if (next > from) 1 else -1
        val old = pages[from].view
        val new = pages[next].view
        old.animate().alpha(0f).setDuration(110).withEndAction { if (tab != from) old.visibility = View.GONE }.start()
        pages[next].refresh()
        new.animate().cancel()
        new.visibility = View.VISIBLE
        new.alpha = 0f
        new.translationX = d * Ui.dp(this, 36).toFloat()
        new.animate().alpha(1f).translationX(0f).setStartDelay(60).setDuration(240)
            .setInterpolator(DecelerateInterpolator(1.6f)).withEndAction(null).start()
    }

    private fun header(): View {
        val row = Ui.horizontal(this).apply {
            setPadding(Ui.dp(context, 18), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 8))
        }
        val logo = ImageView(this).apply { setImageResource(R.drawable.logo) }
        row.addView(logo, LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)))
        val col = Ui.vertical(this)
        col.addView(Ui.text(this, "Wisperno", 26f, Ui.PAPER).apply { typeface = Ui.serif(this@MainActivity) })
        state = Ui.text(this, "", 12f, Ui.MUTED)
        col.addView(state)
        row.addView(col, Ui.lp(0, weight = 1f).apply { marginStart = Ui.dp(this@MainActivity, 12) })
        toggle = Toggle(this).apply { onChange = { setOn(it) } }
        row.addView(toggle)
        return row
    }

    fun isOn() = prefs.bubbleOn && Settings.canDrawOverlays(this)

    fun snoozedUntil(): Long = prefs.snoozeUntil.takeIf { isOn() && it > System.currentTimeMillis() } ?: 0

    private fun paintHeader() {
        val on = isOn()
        toggle.setChecked(on)
        toggle.contentDescription = if (on) "Wisperno on" else "Wisperno off"
        val until = snoozedUntil()
        state.text = when {
            until > 0 -> "Snoozed until ${Snooze.clock(this, until)}"
            on -> "On · the bubble is over your other apps"
            else -> "Off · nothing running in the background"
        }
        state.setTextColor(if (on) Ui.LIME else Ui.MUTED)
    }

    /** The big switch. Asks for what's missing first. */
    fun setOn(on: Boolean) {
        turningOn = false
        if (!on) {
            prefs.bubbleOn = false
            prefs.snoozeUntil = 0
            BubbleService.stop(this)
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            turningOn = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        } else if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow “Display over other apps”, then switch on", Toast.LENGTH_LONG).show()
            prefs.bubbleOn = true // comes on by itself once allowed
            openOverlaySettings()
        } else {
            prefs.bubbleOn = true
            prefs.snoozeUntil = 0
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
            BubbleService.start(this)
        }
        paintHeader()
        home.refresh()
    }

    fun snooze(until: Long) {
        prefs.snoozeUntil = until
        BubbleService.start(this)
    }

    fun wake() = snooze(0)

    /** The bubble's look changed in Settings. */
    fun refreshBubble() { if (BubbleService.running) BubbleService.start(this) }

    private fun openOverlaySettings() =
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri()))

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC && turningOn && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) setOn(true)
        turningOn = false
        refreshAll()
    }

    fun steps(): List<SetupStep> {
        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val overlayOk = Settings.canDrawOverlays(this)
        val a11yOn = a11yEnabled()
        val imeOn = imeEnabled()
        val batteryOk = getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) != false
        return listOf(
            SetupStep("Microphone", if (micOk) "Allowed" else "Needed for everything", micOk, if (micOk) null else "Allow", true) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            },
            SetupStep("Floating bubble", if (overlayOk) "Allowed to float over other apps" else "Needs “Display over other apps”",
                overlayOk, if (overlayOk) null else "Allow", true) { openOverlaySettings() },
            SetupStep("Bubble types for you", if (a11yOn) "On. Text goes straight into the box you're in."
                else "Without it the text is copied for you to paste. If Android says it's restricted: App info → ⋮ → Allow restricted settings.",
                a11yOn, if (a11yOn) null else "Turn on", true) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            SetupStep("Voice keyboard", if (imeOn) "On. Use the 🌐 key or the keyboard button to switch to it." else "Optional: a keyboard with a big mic.",
                imeOn, if (imeOn) "Switch" else "Turn on", false) {
                if (imeOn) (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
                else startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            },
            SetupStep("Keep the bubble alive", if (batteryOk) "Not put to sleep by battery saving"
                else "Optional: some phones stop the bubble after a while. Pick Wisperno and choose “Don't optimise”.",
                batteryOk, if (batteryOk) null else "Allow", false) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
        )
    }

    /** "3 of 5 ready", and a button that does the next thing still missing. Null when everything is set. */
    fun checklistHeader(): View? {
        val all = steps()
        val next = all.firstOrNull { !it.ok && it.action != null } ?: return null
        val row = Ui.horizontal(this)
        row.addView(Ui.text(this, "${all.count { it.ok }} of ${all.size} ready", 13f, Ui.MUTED), Ui.lp(0, weight = 1f))
        row.addView(Ui.pill(this, "Fix next: ${next.title}", primary = true) { next.run() })
        return row
    }

    fun stepRow(step: SetupStep): View {
        val row = Ui.horizontal(this).apply { setPadding(0, Ui.dp(context, 10), 0, Ui.dp(context, 10)) }
        val dot = Ui.text(this, if (step.ok) "✓" else "○", 16f, if (step.ok) Ui.GREEN else Ui.AMBER, bold = true).apply { gravity = Gravity.CENTER }
        row.addView(dot, LinearLayout.LayoutParams(Ui.dp(this, 26), -2))
        val col = Ui.vertical(this)
        col.addView(Ui.text(this, step.title, 15f, Ui.PAPER))
        col.addView(Ui.text(this, step.detail, 12.5f, Ui.MUTED), Ui.lp(top = Ui.dp(this, 2)))
        row.addView(col, Ui.lp(0, weight = 1f))
        if (step.action != null) row.addView(Ui.pill(this, step.action, primary = !step.ok) { step.run() },
            Ui.lp(-2).apply { marginStart = Ui.dp(this@MainActivity, 8) })
        return row
    }

    /** A scrolling page with a column in it. */
    fun scrollPage(): Pair<ScrollView, LinearLayout> {
        val column = Ui.vertical(this).apply {
            val p = Ui.dp(context, 16)
            setPadding(p, Ui.dp(context, 8), p, Ui.dp(context, 24))
            clipToPadding = false
        }
        val scroll = ScrollView(this).apply { addView(column); isFillViewport = true }
        return scroll to column
    }

    fun copy(text: String, note: String = "Copied") {
        if (text.isEmpty()) return
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Wisperno", text))
        if (Build.VERSION.SDK_INT < 33 || note != "Copied") Toast.makeText(this, note, Toast.LENGTH_SHORT).show()
    }

    fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg.substringAfterLast('.') }

    private fun imeEnabled(): Boolean =
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).enabledInputMethodList.any { it.packageName == packageName }

    private fun a11yEnabled(): Boolean {
        val list = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return list.split(':').any { it.startsWith("$packageName/") }
    }

    companion object {
        const val TAB_HOME = 0
        const val TAB_HISTORY = 1
        const val TAB_TRANSFORMS = 2
        const val TAB_SETTINGS = 3
        const val EXTRA_TAB = "tab"
        private const val REQ_MIC = 2
        private const val REQ_NOTIFY = 3
    }
}

/** The bottom tabs, with a highlight that slides to the chosen one. */
class NavBar(activity: MainActivity, items: List<Pair<Int, String>>, onPick: (Int) -> Unit) {
    val view = FrameLayout(activity).apply { setBackgroundColor(Ui.INK_DEEP) }
    private val indicator = View(activity).apply { background = Ui.rounded(0x33A9C6FF, Ui.dp(activity, 16).toFloat()) }
    private val icons = ArrayList<ImageView>()
    private val labels = ArrayList<TextView>()
    private var selected = 0
    private var placed = false

    init {
        val c = activity
        view.addView(indicator, FrameLayout.LayoutParams(Ui.dp(c, 60), Ui.dp(c, 30)).apply { topMargin = Ui.dp(c, 8) })
        val row = Ui.horizontal(c)
        items.forEachIndexed { i, (res, name) ->
            val item = Ui.vertical(c).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, Ui.dp(c, 12), 0, Ui.dp(c, 8))
                setOnClickListener { onPick(i) }
                isFocusable = true
            }
            val icon = Ui.icon(c, res, Ui.MUTED)
            val label = Ui.text(c, name, 11.5f, Ui.MUTED, bold = true)
            item.addView(icon, LinearLayout.LayoutParams(Ui.dp(c, 22), Ui.dp(c, 22)))
            item.addView(label, Ui.lp(-2, top = Ui.dp(c, 6)))
            icons.add(icon); labels.add(label)
            row.addView(item, Ui.lp(0, weight = 1f))
        }
        view.addView(row)
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place(animate = false) }
    }

    fun select(index: Int) {
        selected = index
        icons.forEachIndexed { i, v -> v.imageTintList = android.content.res.ColorStateList.valueOf(if (i == index) Ui.PERIWINKLE else Ui.MUTED) }
        labels.forEachIndexed { i, v -> v.setTextColor(if (i == index) Ui.PAPER else Ui.MUTED) }
        place(animate = placed)
    }

    private fun place(animate: Boolean) {
        if (view.width == 0) return
        val cell = view.width / icons.size
        val x = (cell * selected + (cell - indicator.layoutParams.width) / 2).toFloat()
        indicator.animate().cancel()
        if (animate) indicator.animate().translationX(x).setDuration(260).setInterpolator(DecelerateInterpolator(1.8f)).start()
        else indicator.translationX = x
        placed = true
    }
}
