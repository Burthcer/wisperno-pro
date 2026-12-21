package com.wisperno.phone

import android.Manifest
import android.app.UiAutomation
import android.content.ClipboardManager
import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.wisperno.phone.link.PairingInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.regex.Pattern
import kotlin.concurrent.thread

/**
 * Full dictations on an emulator against a real Phone Link (real Whisper) on this computer.
 * The spoken words come from assets/speech.pcm, fed in place of the microphone.
 *
 * Start Phone Link with --test-local, make a code with tests/emulator_pairing.py and pass it as the
 * "pairing" instrumentation argument (see EMULATOR.md). Without it these tests are skipped.
 */
@RunWith(AndroidJUnit4::class)
class EndToEndTest {
    @get:Rule val granted: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)

    private val instr = InstrumentationRegistry.getInstrumentation()
    private val app = instr.targetContext
    private val audioFile = File(app.filesDir, "test-audio.pcm")
    private lateinit var pairing: PairingInfo
    private lateinit var prefs: Prefs
    private lateinit var device: UiDevice
    private lateinit var shell: UiAutomation

    /** What was said, loosely: enough to prove the whole recording arrived and was understood. */
    private val spoken = Pattern.compile("(?si).*meeting notes.*friday.*")

    @Before fun setUp() {
        val code = InstrumentationRegistry.getArguments().getString("pairing")
        assumeTrue("No pairing code given (see EMULATOR.md)", !code.isNullOrBlank())
        pairing = PairingInfo.parse(code!!)
        // Without this flag UiAutomation switches our accessibility service off while testing.
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        shell = instr.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        device = UiDevice.getInstance(instr)
        prefs = Prefs(app)
        prefs.pairing = pairing
        prefs.mode = "clean"
        prefs.phoneFallback = false
        prefs.runOn = "auto"
        prefs.bubbleX = -1
        prefs.bubbleY = -1
        // not History.clear(): that keeps pinned and favourite items, and an earlier run may have left some
        File(app.filesDir, "history.json").delete()
        File(app.filesDir, "recordings").deleteRecursively()
        prefs.snoozeUntil = 0
        audioFile.writeBytes(instr.context.assets.open("speech.pcm").use { it.readBytes() })
    }

    @After fun tearDown() {
        if (!this::prefs.isInitialized) return
        instr.runOnMainSync { Dictation.cancel() }
        BubbleService.stop(app)
        audioFile.delete()
    }

    private class Heard : Dictation.Listener {
        val done = CountDownLatch(1)
        @Volatile var text = ""
        @Volatile var error = ""
        val messages = CopyOnWriteArrayList<String>()
        override fun onState(state: MicButton.State, message: String) {
            messages.add(message)
            if (state == MicButton.State.ERROR) { error = message; done.countDown() }
        }
        override fun onText(text: String) { this.text = text; done.countDown() }
        fun await(): Heard { assertTrue("no answer: $messages", done.await(90, TimeUnit.SECONDS)); return this }
    }

    private fun dictate(speakMs: Long = 4800, during: () -> Unit = {}): Heard {
        val heard = Heard()
        instr.runOnMainSync { assertTrue(Dictation.start(app, "com.example.notes", heard)) }
        during()
        Thread.sleep(speakMs)
        instr.runOnMainSync { Dictation.stop() }
        return heard.await()
    }

    private fun run(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(shell.executeShellCommand(command)).use { String(it.readBytes()) }

    // --- the protocol and the dictation logic -----------------------------------------------------------------

    @Test fun fullRoundTrip() {
        val heard = dictate()
        assertTrue("got: ${heard.text} ${heard.error}", spoken.matcher(heard.text).matches())
        assertEquals(heard.text, History(app).all().first().text)
    }

    @Test fun laptopOffHoldsTheRecordingAndRetrySendsIt() {
        prefs.pairing = pairing.copy(port = 9) // nothing listens there
        val first = dictate()
        assertTrue(first.error, first.error.contains("Retry"))
        assertTrue(Dictation.canRetry)

        prefs.pairing = pairing // the laptop is back
        val heard = Heard()
        instr.runOnMainSync { assertTrue(Dictation.retry(app, heard)) }
        assertTrue(heard.await().text, spoken.matcher(heard.text).matches())
    }

    @Test fun laptopDroppingMidSentenceLosesNothing() {
        Proxy(pairing.hosts.first(), pairing.port).use { proxy ->
            prefs.pairing = pairing.copy(hosts = listOf("127.0.0.1"), port = proxy.port)
            val heard = dictate(speakMs = 3000) {
                Thread.sleep(1800)
                proxy.dropAll()
            }
            assertTrue("got: ${heard.text} ${heard.error} ${heard.messages}", spoken.matcher(heard.text).matches())
            assertTrue("reconnected", proxy.accepted >= 2)
        }
    }

    @Test fun retranscribeRunsTheSavedRecordingAgain() {
        dictate()
        val item = History(app).all().first()
        assertTrue("recording kept", History(app).audio(item.time).exists())
        val done = CountDownLatch(1)
        var text = ""
        var error = ""
        instr.runOnMainSync { Redo.start(app, item) { t, e -> text = t ?: ""; error = e ?: ""; done.countDown() } }
        assertTrue("no answer", done.await(90, TimeUnit.SECONDS))
        assertTrue("got: $text $error", spoken.matcher(text).matches())
        assertEquals(listOf(item.time), History(app).all().map { it.time })
    }

    // --- the on/off switch, the panel and snooze ----------------------------------------------------------------

    @Test fun switchHoldPanelSnoozeAndWake() {
        run("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
        run("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        prefs.bubbleOn = false
        prefs.snoozeUntil = 0
        val bubble = By.desc("Wisperno dictate")
        openApp()
        device.wait(Until.findObject(By.desc("Wisperno off")), 10_000).click()
        assertNotNull("switched on", device.wait(Until.findObject(By.desc("Wisperno on")), 5_000))
        assertTrue("out of the app's way", device.wait(Until.gone(bubble), 3_000))

        device.pressHome()
        assertNotNull("bubble over other apps", device.wait(Until.findObject(bubble), 10_000))
        Thread.sleep(1200)
        val at = device.findObject(bubble).visibleBounds
        device.swipe(at.centerX(), at.centerY(), at.centerX(), at.centerY(), 160) // held, not moved
        assertNotNull("panel", device.wait(Until.findObject(By.text("Snooze the bubble")), 5_000))
        device.findObject(By.text("1 hour")).click()
        assertTrue("snoozed", device.wait(Until.gone(bubble), 8_000))
        assertTrue(prefs.snoozeUntil > System.currentTimeMillis() + 50 * 60_000)

        openApp()
        device.wait(Until.findObject(By.text("Wake now")), 10_000).click()
        assertTrue("awake", device.wait(Until.gone(By.text("Wake now")), 5_000))
        device.pressHome()
        assertNotNull("bubble back", device.wait(Until.findObject(bubble), 10_000))
        openApp()
        device.wait(Until.findObject(By.desc("Wisperno on")), 10_000).click()
        assertNotNull(device.wait(Until.findObject(By.desc("Wisperno off")), 5_000))
        device.pressHome()
        assertTrue("off", device.wait(Until.gone(bubble), 8_000))
        assertTrue(!prefs.bubbleOn && !BubbleService.running)
    }

    private fun seedHistory() {
        val h = History(app)
        val base = System.currentTimeMillis() - 100_000
        h.add(History.Item(base + 1, "First dictation about lunch", "a", 1, "laptop"))
        h.add(History.Item(base + 2, "Second one about the meeting", "a", 1, "laptop"))
        h.add(History.Item(base + 3, "Third one about trains", "a", 1, "laptop"))
        h.add(History.Item(base + 4, "Fourth newest one about cats", "a", 1, "laptop"))
        h.add(History.Item(base - 500_000, "An old pinned note", "a", 1, "laptop", pinned = true))
    }

    private fun holdTheBubble(): UiObject2 {
        run("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
        run("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        prefs.bubbleOn = true
        prefs.snoozeUntil = 0
        BubbleService.start(app)
        device.pressHome()
        val bubble = By.desc("Wisperno dictate")
        assertNotNull("bubble", device.wait(Until.findObject(bubble), 10_000))
        Thread.sleep(1200)
        val at = device.findObject(bubble).visibleBounds
        device.swipe(at.centerX(), at.centerY(), at.centerX(), at.centerY(), 160)
        return requireNotNull(device.wait(Until.findObject(By.text("Snooze the bubble")), 5_000)) { "panel" }
    }

    @Test fun appShortcutsAreListedAndTurnWispernoOnAndOff() {
        run("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
        run("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        val shortcuts = app.getSystemService(android.content.pm.ShortcutManager::class.java).manifestShortcuts.associateBy { it.id }
        assertEquals(setOf("toggle", "on", "off", "style"), shortcuts.keys)
        fun fire(id: String) = app.startActivity(Intent(shortcuts.getValue(id).intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        fun waitFor(what: String, ok: () -> Boolean) {
            val end = System.currentTimeMillis() + 10_000
            while (!ok() && System.currentTimeMillis() < end) Thread.sleep(200)
            assertTrue(what, ok())
        }
        prefs.bubbleOn = false; prefs.snoozeUntil = 0; prefs.mode = "clean"
        BubbleService.stop(app)
        waitFor("starts off") { !BubbleService.running }
        fire("on"); waitFor("on shortcut turns it on") { BubbleService.running && prefs.bubbleOn }
        fire("toggle"); waitFor("toggle turns it off") { !BubbleService.running && !prefs.bubbleOn }
        fire("toggle"); waitFor("toggle turns it on again") { BubbleService.running && prefs.bubbleOn }
        fire("off"); waitFor("off shortcut turns it off") { !BubbleService.running && !prefs.bubbleOn }
        fire("style"); waitFor("style shortcut moves to the next style") { prefs.mode != "clean" }
        prefs.mode = "clean"
    }

    @Test fun onOffAppIconIsInTheAppListAndFlipsWisperno() {
        run("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
        run("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        val icon = app.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName), 0)
            .map { it.activityInfo }.firstOrNull { it.name.endsWith("OnOffIcon") }
        assertTrue("a second icon \"Wisperno on/off\" is in the app list (so an edge panel can hold it)", icon != null)
        fun waitFor(what: String, ok: () -> Boolean) {
            val end = System.currentTimeMillis() + 10_000
            while (!ok() && System.currentTimeMillis() < end) Thread.sleep(200)
            assertTrue(what, ok())
        }
        prefs.bubbleOn = false; prefs.snoozeUntil = 0
        BubbleService.stop(app)
        waitFor("starts off") { !BubbleService.running }
        val tap = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(app.packageName, icon!!.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(tap); waitFor("tapping the icon turns it on") { BubbleService.running && prefs.bubbleOn }
        app.startActivity(tap); waitFor("tapping again turns it off") { !BubbleService.running && !prefs.bubbleOn }
    }

    @Test fun quickPanelTileIsOfferedAndTurnsWispernoOnAndOff() {
        run("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
        run("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        val tile = "${app.packageName}/${app.packageName}.ToggleTile"
        val offered = app.packageManager.queryIntentServices(Intent("android.service.quicksettings.action.QS_TILE"), 0)
            .any { it.serviceInfo.packageName == app.packageName && it.serviceInfo.permission == "android.permission.BIND_QUICK_SETTINGS_TILE" }
        assertTrue("the system lists a Wisperno quick panel tile", offered)
        fun waitFor(what: String, ok: () -> Boolean) {
            val end = System.currentTimeMillis() + 10_000
            while (!ok() && System.currentTimeMillis() < end) Thread.sleep(200)
            assertTrue(what, ok())
        }
        prefs.bubbleOn = false; prefs.snoozeUntil = 0
        BubbleService.stop(app)
        waitFor("starts off") { !BubbleService.running }
        run("cmd statusbar add-tile $tile")
        Thread.sleep(800)
        run("cmd statusbar click-tile $tile"); waitFor("tapping the tile turns it on") { BubbleService.running && prefs.bubbleOn }
        run("cmd statusbar click-tile $tile"); waitFor("tapping again turns it off") { !BubbleService.running && !prefs.bubbleOn }
        run("cmd statusbar remove-tile $tile")
    }

    @Test fun modeTilesSlideAndChipsFadeInsteadOfJumping() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var seg: Segmented
            lateinit var chip: Chip
            scenario.onActivity { a ->
                val ctx = a as android.content.Context
                val holder = android.widget.FrameLayout(ctx)
                seg = Ui.segmented(ctx, listOf("a" to "Alpha", "b" to "Beta", "c" to "Gamma"), "a") {}
                chip = Ui.chip(ctx, "Chip") {}
                holder.addView(seg, android.widget.FrameLayout.LayoutParams(900, -2))
                holder.addView(chip, android.widget.FrameLayout.LayoutParams(-2, -2).apply { topMargin = 400 })
                a.addContentView(holder, android.view.ViewGroup.LayoutParams(-1, -1))
            }
            Thread.sleep(500)
            fun x() = AtomicReference(0f).also { r -> scenario.onActivity { r.set(seg.getChildAt(0).translationX) } }.get()
            assertEquals("starts on the first tile", 0f, x(), 0.5f)
            // Record the highlight's position on every frame for half a second, on the UI thread itself.
            val seen = java.util.Collections.synchronizedList(ArrayList<Float>())
            scenario.onActivity {
                seg.select("c"); chip.setOn(true)
                val handler = android.os.Handler(android.os.Looper.getMainLooper())
                val end = android.os.SystemClock.uptimeMillis() + 500
                handler.post(object : Runnable {
                    override fun run() {
                        seen.add(seg.getChildAt(0).translationX)
                        if (android.os.SystemClock.uptimeMillis() < end) handler.postDelayed(this, 8)
                    }
                })
            }
            Thread.sleep(800)
            val end = x()
            val top = seen.max()
            assertTrue("the highlight is seen part-way while sliding: ${seen.size} samples up to $top",
                seen.any { it > 1f && it < top - 1f })
            assertTrue("and finishes two tiles along", end > 400f)
            scenario.onActivity { assertEquals("c", seg.selectedKey); assertTrue(chip.isOn) }
            scenario.onActivity { seg.select("nothing") }
            Thread.sleep(500)
            scenario.onActivity { assertEquals(null, seg.selectedKey); assertEquals(0f, seg.getChildAt(0).alpha, 0.01f) }
        }
    }

    @Test fun panelShowsRecentHistoryWithoutSettingsAndTapCopies() {
        fetchTransforms()
        seedHistory()
        holdTheBubble()
        assertNotNull("recent heading", device.findObject(By.text("Recent")))
        assertNotNull("pinned one is there", device.findObject(By.descContains("An old pinned note")))
        assertNotNull("newest is there", device.findObject(By.descContains("Fourth newest")))
        assertTrue("only the newest three", device.findObject(By.descContains("First dictation")) == null)
        assertTrue("no Settings row", device.findObject(By.text("Settings")) == null)
        assertNotNull("write/rewrite switch", device.findObject(By.text("Rewrite the box")))
        // every style is visible without sideways scrolling: the last chip is on screen too
        assertNotNull("all styles shown", device.findObject(By.text(Pattern.compile("(★ )?Emojify"))))
        device.findObject(By.descContains("Fourth newest")).click()
        Thread.sleep(700)
        openTextBox(bubble = false) // Android only lets the app in front read the clipboard
        Thread.sleep(500)
        val copied = AtomicReference<String>()
        instr.runOnMainSync { copied.set(app.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()) }
        assertEquals("Fourth newest one about cats", copied.get())
    }

    @Test fun widgetsInflateAndTheirTapsWork() {
        fetchTransforms()
        seedHistory()
        // every widget layout inflates and shows what it should
        val holder = android.widget.FrameLayout(app)
        val toggle = Widgets.views(app, ToggleWidget::class.java).apply(app, holder)
        val style = Widgets.views(app, StyleWidget::class.java).apply(app, holder)
        val history = Widgets.views(app, HistoryWidget::class.java).apply(app, holder)
        assertEquals("Off", toggle.findViewById<android.widget.TextView>(R.id.label).text.toString())
        assertEquals("Clean", style.findViewById<android.widget.TextView>(R.id.name).text.toString())
        assertEquals("Fourth newest one about cats", history.findViewById<android.widget.TextView>(R.id.row0).text.toString())

        // the style widget steps Clean -> AI polish -> the next transform -> ...
        prefs.mode = "clean"
        val cycle = AtomicReference<List<String>>()
        instr.runOnMainSync { cycle.set(Widgets.cycle(app)) }
        assertEquals(listOf("clean", "polish"), cycle.get().take(2))
        assertTrue(cycle.get().size > 4)
        app.sendBroadcast(Intent(app, WidgetActions::class.java).setAction(Widgets.ACTION_CYCLE))
        waitFor("polish") { prefs.mode == "polish" }
        app.sendBroadcast(Intent(app, WidgetActions::class.java).setAction(Widgets.ACTION_CYCLE))
        waitFor("a transform") { prefs.mode.startsWith("x:") }

        // the history widget copies the row you tap
        val newest = History(app).all().first { !it.pinned }
        app.sendBroadcast(Intent(app, WidgetActions::class.java).setAction(Widgets.ACTION_COPY)
            .setData(android.net.Uri.parse("wisperno://copy/${newest.time}")))
        Thread.sleep(1500)

        // the switch turns the bubble off
        prefs.bubbleOn = true
        app.sendBroadcast(Intent(app, WidgetActions::class.java).setAction(Widgets.ACTION_OFF))
        waitFor("off") { !prefs.bubbleOn }
        assertTrue(!Widgets.isOn(app))
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!ok() && System.currentTimeMillis() < until) Thread.sleep(150)
        assertTrue(what, ok())
    }

    @Test fun phoneOnlyIsOneTapAndNeverLooksForTheLaptop() {
        openApp()
        device.wait(Until.findObject(By.text("Phone only")), 10_000).click()
        waitFor("switched to phone only") { prefs.runOn == "phone" && Laptop.phoneOnly }
        assertTrue("a dictation would not try the laptop", Laptop.skip(app))
        Laptop.check(app)
        assertEquals("nothing is looked for", "Phone only", Laptop.short())
        prefs.mode = "clean"
        device.wait(Until.findObject(By.text("AI polish")), 5_000).click()
        Thread.sleep(500)
        assertEquals("AI polish needs the laptop, so it is not picked", "clean", prefs.mode)
        device.wait(Until.findObject(By.text("Auto")), 5_000).click()
        waitFor("back to auto") { prefs.runOn == "auto" && !Laptop.phoneOnly }
    }

    /** Screenshots of the screens I changed, for a look: they are left in /sdcard/Download (not part of what passes or fails). */
    @Test fun reviewScreens() {
        fetchTransforms()
        seedHistory()
        fun shot(name: String) { Thread.sleep(2200); run("screencap -p /sdcard/Download/wp-$name.png") }
        listOf(MainActivity.TAB_HOME to "home", MainActivity.TAB_TRANSFORMS to "transforms", MainActivity.TAB_HISTORY to "history", MainActivity.TAB_SETTINGS to "settings").forEach { (tab, name) ->
            app.startActivity(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            shot(name)
            if (tab == MainActivity.TAB_SETTINGS) { device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 1f); shot("settings2") }
        }
        // the widgets, drawn at the size they have on a home screen (1x1, 2x1, 2x2 cells)
        val dp = app.resources.displayMetrics.density
        val sizes = listOf(ToggleWidget::class.java to (72 to 72), StyleWidget::class.java to (160 to 72), HistoryWidget::class.java to (160 to 160))
        val holder = android.widget.FrameLayout(app)
        val sheet = android.graphics.Bitmap.createBitmap((420 * dp).toInt(), (180 * dp).toInt(), android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(sheet).apply { drawColor(0xFF444B55.toInt()) }
        var x = 8 * dp
        instr.runOnMainSync {
            sizes.forEach { (cls, wh) ->
                val v = Widgets.views(app, cls).apply(app, holder)
                v.measure(android.view.View.MeasureSpec.makeMeasureSpec((wh.first * dp).toInt(), android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec((wh.second * dp).toInt(), android.view.View.MeasureSpec.EXACTLY))
                v.layout(0, 0, v.measuredWidth, v.measuredHeight)
                canvas.save(); canvas.translate(x, 8 * dp); v.draw(canvas); canvas.restore()
                x += v.measuredWidth + 8 * dp
            }
        }
        File(app.getExternalFilesDir(null), "w.png").outputStream().use { sheet.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        run("cp ${File(app.getExternalFilesDir(null), "w.png").path} /sdcard/Download/wp-widgets.png")
        holdTheBubble()
        shot("panel")
        device.findObject(By.text("Phone only"))?.click()
        shot("panel-phone")
        device.findObject(By.text("Auto"))?.click()
        device.findObject(By.text("Rewrite the box"))?.click()
        shot("panel-rewrite")
        device.pressBack()
        shot("bubble")
    }

    private fun openApp() = app.startActivity(Intent(app, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))

    // --- transforms -----------------------------------------------------------------------------------------------
    // The test laptop's "AI" (emulator_server.py) shouts whatever it rewrites.

    private fun fetchTransforms(): List<Transform> {
        val until = System.currentTimeMillis() + 20_000
        while (Transforms.all(app).isEmpty() && System.currentTimeMillis() < until) {
            instr.runOnMainSync { Laptop.check(app) }
            Thread.sleep(500)
        }
        return Transforms.all(app)
    }

    private fun shouted(text: String) = text == text.uppercase() && spoken.matcher(text).matches()

    /** Scrolls the page (or dialog) down until [what] shows up. */
    private fun scrollTo(what: BySelector): UiObject2 {
        repeat(8) {
            device.wait(Until.findObject(what), 1500)?.let { return it }
            device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.7f)
        }
        return requireNotNull(device.findObject(what)) { "never saw $what" }
    }

    @Test fun theLaptopsTransformsArriveAndOneWritesTheDictation() {
        val ids = fetchTransforms().map { it.id }
        assertTrue("got $ids", ids.containsAll(listOf("polish", "prompt_engineer", "code_fix", "grammar_correct", "ai_relay",
            "tone_polite", "tone_professional", "tone_casual", "tone_concise", "style_emojify")))
        prefs.mode = "x:tone_casual"
        val heard = dictate()
        assertTrue("got: ${heard.text} ${heard.messages}", shouted(heard.text))
    }

    @Test fun addEditAndDeleteATransform() {
        fetchTransforms()
        app.startActivity(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_TRANSFORMS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val save = By.text(Pattern.compile("(?i)save"))
        val delete = By.text(Pattern.compile("(?i)delete"))
        fun names() = Transforms.all(app).map { it.name }
        fun await(what: String, ok: () -> Boolean) {
            val until = System.currentTimeMillis() + 15_000
            while (!ok() && System.currentTimeMillis() < until) Thread.sleep(200)
            assertTrue("$what: ${names()}", ok())
        }

        device.wait(Until.findObject(By.text("+ New transform")), 10_000).click()
        device.wait(Until.findObject(By.desc("Transform name")), 5_000).text = "Pirate"
        device.findObject(By.desc("Transform instruction")).text = "Talk like a pirate."
        device.findObject(save).click()
        await("added") { "Pirate" in names() }

        scrollTo(By.desc("Edit Pirate")).click()
        device.wait(Until.findObject(By.desc("Transform name")), 5_000).text = "Sailor"
        device.findObject(save).click()
        await("renamed") { "Sailor" in names() && "Pirate" !in names() }

        scrollTo(By.desc("Edit Sailor")).click()
        device.wait(Until.findObject(delete), 5_000).click()
        device.wait(Until.findObject(By.text("It's removed from your laptop too.")), 5_000)
        device.findObject(delete).click()
        await("deleted") { "Sailor" !in names() }
    }

    @Test fun starredTransformsComeFirstEverywhere() {
        val before = fetchTransforms().map { it.id }
        assertTrue("concise starts out in the middle", before.first() != "tone_concise")
        app.startActivity(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_TRANSFORMS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        scrollTo(By.desc("Make Concise a favourite")).click()
        val until = System.currentTimeMillis() + 10_000
        while (Transforms.all(app).first().id != "tone_concise" && System.currentTimeMillis() < until) Thread.sleep(200)
        assertEquals("tone_concise", Transforms.all(app).first().id)
        repeat(5) { device.findObject(By.scrollable(true))?.scroll(Direction.UP, 1f) } // it moved to the top
        assertNotNull("the card shows its star", device.wait(Until.findObject(By.desc("Remove Concise from favourites")), 5_000))
        instr.runOnMainSync { Transforms.toggleFavourite(app, "tone_concise") }
        assertEquals(before, Transforms.all(app).map { it.id })
    }

    @Test fun anUnreachableLaptopSaysWhy() {
        prefs.pairing = pairing.copy(port = 9)
        instr.runOnMainSync { Laptop.check(app) }
        val until = System.currentTimeMillis() + 20_000
        while (Laptop.status != Laptop.Status.OFFLINE && System.currentTimeMillis() < until) Thread.sleep(200)
        assertEquals(Laptop.Status.OFFLINE, Laptop.status)
        assertTrue("reason: ${Laptop.detail}", Laptop.detail.length > 20)
        assertTrue(Laptop.describe(), Laptop.describe().endsWith("Tap to try again."))
        val heard = dictate()
        assertTrue("dictation error says why: ${heard.error}", heard.error.contains(Laptop.detail))
    }

    @Test fun speedAndBatterySettingAndSetupChecklist() {
        app.startActivity(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        prefs.checkMode = "quick"
        scrollTo(By.text("Saver")).click()
        val until = System.currentTimeMillis() + 5_000
        while (prefs.checkMode != "saver" && System.currentTimeMillis() < until) Thread.sleep(100)
        assertEquals("saver", prefs.checkMode)
        assertEquals(0L, prefs.checkEveryMs)
        prefs.checkMode = "quick"
        assertEquals(60_000L, prefs.checkEveryMs)
        assertNotNull("setup checklist with a fix-next button", scrollTo(By.text(Pattern.compile("Fix next: .*"))))
    }

    @Test fun selectedTextFromAnyAppIsRewritten() {
        fetchTransforms()
        val menu = app.packageManager.queryIntentActivities(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain"), 0)
        assertTrue("in the selection menu", menu.any { it.activityInfo.name == RewriteActivity::class.java.name })
        val intent = Intent(Intent.ACTION_PROCESS_TEXT).setClass(app, RewriteActivity::class.java).setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT, "hello there")
        ActivityScenario.launchActivityForResult<RewriteActivity>(intent).use { screen ->
            scrollTo(By.text("Casual")).click()
            assertEquals("HELLO THERE", screen.result.resultData.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
        }
    }

    @Test fun aHistoryItemCanBeRewritten() {
        fetchTransforms()
        dictate()
        app.startActivity(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_HISTORY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.wait(Until.findObject(By.desc("Transform")), 10_000).click()
        val casual = By.text("Casual")
        device.wait(Until.findObject(By.text("Rewrite with")), 5_000)
        scrollTo(casual).click()
        val until = System.currentTimeMillis() + 20_000
        while (!shouted(History(app).all().first().text) && System.currentTimeMillis() < until) Thread.sleep(200)
        val item = History(app).all().first()
        assertTrue("got: ${item.text}", shouted(item.text))
        assertTrue("what was said is kept", item.raw.isNotEmpty() && !shouted(item.raw))
    }

    // --- pairing ------------------------------------------------------------------------------------------------

    @Test fun pairingByPastedCode() {
        prefs.pairing = null
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.wait(Until.findObject(By.text("Pair with laptop").clickable(true)), 10_000).click()
        device.wait(Until.findObject(By.text("Paste code instead")), 10_000).click()
        val box = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 10_000)
        box.text = InstrumentationRegistry.getArguments().getString("pairing")
        device.findObject(By.text(Pattern.compile("(?i)pair"))).click()
        assertNotNull("paired", device.wait(Until.findObject(By.textStartsWith("Paired with")), 20_000))
        assertEquals(pairing, prefs.pairing)
        assertTrue(prefs.pairingConfirmed)
    }

    // --- the three places you dictate from --------------------------------------------------------------------

    @Test fun appScreen() {
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val mic = device.wait(Until.findObject(By.desc("Try dictation")), 10_000)
        assertNotNull(mic)
        mic.click()
        Thread.sleep(4800)
        device.findObject(By.desc("Try dictation")).click()
        assertNotNull("text on screen", device.wait(Until.findObject(By.text(spoken)), 60_000))
    }

    @Test fun voiceKeyboardTypesIntoATextBox() {
        val ime = "${app.packageName}/.DictationIme"
        run("ime enable $ime")
        run("ime set $ime")
        try {
            openTextBox(bubble = false)
            val mic = device.wait(Until.findObject(By.desc("Dictate")), 10_000)
                ?: run { device.findObject(By.desc("Test text box")).click(); device.wait(Until.findObject(By.desc("Dictate")), 10_000) }
            assertNotNull("keyboard is up", mic)
            mic.click()
            Thread.sleep(4800)
            device.findObject(By.desc("Dictate")).click()
            assertNotNull("text in the box", device.wait(Until.findObject(By.desc("Test text box").text(spoken)), 60_000))
        } finally {
            run("ime reset")
        }
    }

    @Test fun bubbleTypesThroughAccessibility() {
        val service = "${app.packageName}/${app.packageName}.WisperA11yService"
        run("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
        run("settings delete secure enabled_accessibility_services") // an unchanged value would not restart it
        Thread.sleep(500)
        run("settings put secure enabled_accessibility_services $service")
        run("settings put secure accessibility_enabled 1")
        try {
            val deadline = System.currentTimeMillis() + 15_000
            while (WisperA11yService.instance == null && System.currentTimeMillis() < deadline) Thread.sleep(200)
            assertNotNull("accessibility service connected", WisperA11yService.instance)
            fetchTransforms()
            openTextBox(bubble = true)
            val bubble = device.wait(Until.findObject(By.desc("Wisperno dictate")), 10_000)
            assertNotNull("bubble is on screen", bubble)

            // the x on the left cancels: nothing is typed
            bubble.click()
            Thread.sleep(1500)
            val pill = device.findObject(By.desc("Wisperno dictate")).visibleBounds
            device.click(pill.left + pill.height() / 2, pill.centerY())
            Thread.sleep(1500)
            assertTrue("cancelled", !Dictation.busy)
            assertTrue("nothing typed", History(app).all().isEmpty())

            // your clipboard is left alone: whatever was on it before is still there after the dictation is typed in
            instr.runOnMainSync { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("t", "my own clipboard")) }
            device.findObject(By.desc("Wisperno dictate")).click()
            Thread.sleep(4800)
            device.findObject(By.desc("Wisperno dictate")).click()
            assertNotNull("text in the box", device.wait(Until.findObject(By.desc("Test text box").text(spoken)), 60_000))
            val clip = AtomicReference<String>()
            instr.runOnMainSync { clip.set(app.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()) }
            assertEquals("the clipboard was not touched", "my own clipboard", clip.get())

            // hold the bubble, pick a transform: what's in the box is rewritten
            Thread.sleep(2000)
            val at = device.findObject(By.desc("Wisperno dictate")).visibleBounds
            device.swipe(at.centerX(), at.centerY(), at.centerX(), at.centerY(), 160)
            device.wait(Until.findObject(By.text("Rewrite the box")), 5_000).click()
            val row = device.wait(Until.findObject(By.desc("Rewrite what's in the box")), 5_000)
            assertNotNull("rewrite row", row)
            row.findObject(By.text("Casual")).click()
            val rewritten = device.wait(Until.findObject(By.desc("Test text box")
                .text(Pattern.compile("(?s)[^a-z]*MEETING NOTES[^a-z]*"))), 30_000)
            assertNotNull("rewritten: ${device.findObject(By.desc("Test text box"))?.text}", rewritten)

            // ...and it can be taken back: hold the bubble, tap Undo, and the spoken words are in the box again
            Thread.sleep(2000)
            val again = device.findObject(By.desc("Wisperno dictate")).visibleBounds
            device.swipe(again.centerX(), again.centerY(), again.centerX(), again.centerY(), 160)
            val undo = device.wait(Until.findObject(By.text("Undo last rewrite")), 5_000)
            assertNotNull("undo row", undo)
            undo.click()
            assertNotNull("old text back: ${device.findObject(By.desc("Test text box"))?.text}",
                device.wait(Until.findObject(By.desc("Test text box").text(Pattern.compile("(?s)(?=.*(?i:meeting notes))(?=.*[a-z]{3}).*"))), 15_000))
        } finally {
            run("settings delete secure enabled_accessibility_services")
        }
    }

    private fun openTextBox(bubble: Boolean) {
        app.startActivity(Intent().setClassName(app.packageName, "${app.packageName}.TextBoxActivity")
            .putExtra("bubble", bubble).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertNotNull(device.wait(Until.findObject(By.desc("Test text box")), 10_000))
    }

    /** A tiny relay, so a test can cut the connection the way a flaky network does. */
    private class Proxy(private val host: String, private val hostPort: Int) : AutoCloseable {
        private val server = ServerSocket(0)
        private val sockets = CopyOnWriteArrayList<Socket>()
        @Volatile var accepted = 0
        val port: Int = server.localPort

        init {
            thread {
                try {
                    while (true) {
                        val a = server.accept()
                        val b = Socket(host, hostPort)
                        sockets.add(a); sockets.add(b)
                        accepted++
                        pipe(a, b); pipe(b, a)
                    }
                } catch (_: Exception) {}
            }
        }

        private fun pipe(from: Socket, to: Socket) = thread {
            try { from.getInputStream().copyTo(to.getOutputStream(), 4096) } catch (_: Exception) {}
            try { to.close() } catch (_: Exception) {}
        }

        fun dropAll() = sockets.forEach { try { it.close() } catch (_: Exception) {} }

        override fun close() { try { server.close() } catch (_: Exception) {}; dropAll() }
    }
}
