package com.wisperno.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.wisperno.phone.link.LinkClient
import com.wisperno.phone.link.LinkException
import com.wisperno.phone.link.num
import com.wisperno.phone.link.str
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * One dictation at a time, shared by the app screen, the keyboard and the bubble.
 *
 * Tap: the mic starts at once and the laptop connection is made in parallel, so you can talk
 * straight away. Audio streams to the laptop while you speak; when you stop, only the last
 * ~100 ms is left to send, then Whisper runs and the text comes back.
 *
 * The audio is kept until text arrives. If the laptop drops, it reconnects and sends it all again;
 * if it still can't, the phone's own recogniser is tried, and failing that the recording is held
 * for [retry].
 */
object Dictation {
    interface Listener {
        fun onState(state: MicButton.State, message: String)
        fun onLevel(level: Float) {}
        fun onText(text: String)
    }

    /** What was said, in 100 ms chunks. Written by the mic, read (possibly more than once) by the sender. */
    private class Take(val app: String) {
        private val chunks = ArrayList<ByteArray>()
        @Volatile var ended = false
        @Synchronized fun add(c: ByteArray) { chunks.add(c) }
        @Synchronized fun chunk(i: Int): ByteArray? = chunks.getOrNull(i)
        @Synchronized fun pcm(): ByteArray = ByteArrayOutputStream().also { out -> chunks.forEach { out.write(it) } }.toByteArray()
    }

    /** How long after you stop it keeps trying to get back to a laptop that dropped mid-dictation. */
    private const val RECONNECT_MS = 15_000L

    private val main = Handler(Looper.getMainLooper())
    // Holds the app context, and the screen's listener only while a dictation is running.
    @SuppressLint("StaticFieldLeak")
    @Volatile private var current: Job? = null
    @Volatile private var held: Take? = null

    val busy: Boolean get() = current != null
    /** A recording that never reached the laptop is waiting to be sent again. */
    val canRetry: Boolean get() = held != null && current == null

    /** Starts listening. [app] is the package you're typing into (used for chat/code style). */
    fun start(context: Context, app: String, listener: Listener): Boolean {
        if (current != null) return false
        val ctx = context.applicationContext
        val prefs = Prefs(ctx)
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            listener.onState(MicButton.State.ERROR, "Allow the microphone in the Wisperno app first.")
            return false
        }
        if (prefs.runOn == "phone" && !PhoneFallback.available(ctx)) {
            listener.onState(MicButton.State.ERROR, "This phone has no offline speech recogniser, so Phone only can't work.")
            return false
        }
        if (prefs.runOn != "phone" && prefs.pairing == null && !(prefs.phoneFallback && PhoneFallback.available(ctx))) {
            listener.onState(MicButton.State.ERROR, "Pair with your laptop in the Wisperno app first.")
            return false
        }
        held = null
        val job = Job(ctx, prefs, Take(app), listener)
        current = job
        return job.record()
    }

    /** Sends the held recording again. */
    fun retry(context: Context, listener: Listener): Boolean {
        val take = held ?: return false
        if (current != null) return false
        val ctx = context.applicationContext
        val job = Job(ctx, Prefs(ctx), take, listener)
        current = job
        job.resend()
        return true
    }

    fun stop() { current?.finish() }
    fun cancel() { current?.abort() }
    fun toggle(context: Context, app: String, listener: Listener) {
        if (current == null) start(context, app, listener) else stop()
    }

    private class Job(val ctx: Context, val prefs: Prefs, val take: Take, val listener: Listener) {
        @Volatile private var stopped = false
        @Volatile private var aborted = false
        @Volatile private var stopAt = 0L
        @Volatile private var client: LinkClient? = null
        private val recorder = Recorder(
            onChunk = { take.add(it) },
            onLevel = { l -> main.post { listener.onLevel(l) } },
            testAudio = if (BuildConfig.DEBUG) File(ctx.filesDir, "test-audio.pcm").takeIf { it.exists() } else null,
        )

        fun record(): Boolean {
            try {
                recorder.start()
            } catch (e: Exception) {
                done()
                ui(MicButton.State.ERROR, e.message ?: "Couldn't start the microphone.")
                return false
            }
            buzz(20)
            val laptop = prefs.pairing?.laptopName?.takeIf { !Laptop.skip(ctx) }
            ui(MicButton.State.LISTENING, if (laptop != null) "Listening… (connecting to $laptop)" else "Listening… (on this phone)")
            Thread({ run() }, "wisperno-link").start()
            return true
        }

        fun resend() {
            stopped = true
            stopAt = SystemClock.elapsedRealtime()
            ui(MicButton.State.WORKING, "Sending your recording again…")
            Thread({ run() }, "wisperno-link").start()
        }

        fun finish() {
            if (stopped) return
            stopped = true
            stopAt = SystemClock.elapsedRealtime()
            buzz(12)
            ui(MicButton.State.WORKING, "Writing it up…")
            Thread { recorder.stop(); take.ended = true }.start()
        }

        fun abort() {
            aborted = true
            stopped = true
            Thread {
                recorder.stop(); take.ended = true
                try { client?.cancel() } catch (_: Exception) {}
                try { client?.close() } catch (_: Exception) {}
            }.start()
            done()
            ui(MicButton.State.IDLE, "Cancelled")
        }

        private fun run() {
            if (take.pcm().isNotEmpty() && stopped) take.ended = true
            var problem: String? = null
            val skipped = Laptop.skip(ctx) // "Phone only", or the laptop failed a moment ago: don't wait for it
            val pairing = prefs.pairing
            if (pairing != null && !skipped) {
                var dropped = false // we got through once, so it is worth insisting
                val id = UUID.randomUUID().toString().take(12)
                while (!aborted) {
                    val startedAfterStop = stopped
                    val c = LinkClient(pairing, prefs.deviceName)
                    try {
                        val welcome = c.connect(prefs.lastHost)
                        client = c
                        dropped = true
                        prefs.lastHost = c.connectedHost
                        prefs.pairingConfirmed = true
                        if (!stopped) ui(MicButton.State.LISTENING, "Listening… → ${welcome.str("laptop", pairing.laptopName)}")
                        c.start(id, if (prefs.mode.startsWith(PhoneRules.PREFIX)) "clean" else prefs.mode, AppStyle.forPackage(take.app), prefs.keepOnLaptop, take.app,
                            profanity = prefs.swearing.takeIf { it != "keep" } ?: "")
                        var sent = 0
                        while (!aborted) {
                            val ended = take.ended // read first: nothing is added after it is set
                            val chunk = take.chunk(sent)
                            if (chunk != null) { c.sendAudio(chunk); sent++ }
                            else if (ended) break
                            else Thread.sleep(20)
                        }
                        if (aborted) return
                        val res = c.end { st ->
                            if (st.str("engine") == "loading") ui(MicButton.State.WORKING, "Laptop is waking up its speech engine…")
                        }
                        val ms = SystemClock.elapsedRealtime() - stopAt
                        prefs.lastLatencyMs = ms
                        Laptop.set(Laptop.Status.READY)
                        // Asked for the AI but got the plain rules: the laptop's graphics card had no room.
                        val note = when {
                            res.str("cleanup") != "rules" -> ""
                            prefs.mode == "polish" -> " · no room for AI polish, used Clean"
                            prefs.mode.startsWith(Transforms.PREFIX) -> " · the laptop's AI couldn't do ${Transforms.modeName(ctx)}, used Clean"
                            else -> ""
                        }
                        deliver(PhoneRules.apply(prefs.mode, res.str("text").trim()), ms, "laptop", res.num("seconds"), note, res.str("raw"))
                        return
                    } catch (e: LinkException) {
                        problem = e.message // the laptop answered and said no: asking again won't help
                        Laptop.set(Laptop.Status.REFUSED, e.message ?: "")
                        break
                    } catch (e: IOException) {
                        Laptop.unreachable(ctx, e)
                        problem = "Couldn't reach ${pairing.laptopName}. ${Laptop.detail}"
                    } catch (e: Exception) {
                        problem = e.message ?: "Something went wrong talking to the laptop."
                        break
                    } finally {
                        c.close()
                        client = null
                    }
                    if (aborted) return
                    if (stopped) {
                        // Never got through, and this try began after you stopped: the laptop is off.
                        if (!dropped && startedAfterStop) break
                        if (dropped && SystemClock.elapsedRealtime() - stopAt > RECONNECT_MS) break
                        ui(MicButton.State.WORKING, if (dropped) "Laptop dropped. Holding your words, reconnecting…" else "Looking for your laptop…")
                    } else {
                        ui(MicButton.State.LISTENING, if (dropped) "Listening… (laptop dropped, reconnecting)" else "Listening… (looking for your laptop)")
                    }
                    Thread.sleep(700)
                }
            }
            if (aborted) return
            // Laptop not available: keep recording until you stop, then try the phone's own recogniser.
            if ((skipped || prefs.phoneFallback) && PhoneFallback.available(ctx)) {
                if (!stopped && !skipped) ui(MicButton.State.LISTENING, "Listening… (laptop offline, using this phone)")
                while (!take.ended) Thread.sleep(50)
                if (aborted) return
                val pcm = take.pcm()
                ui(MicButton.State.WORKING, "Writing it up on this phone…")
                PhoneFallback.transcribe(ctx, pcm) { text ->
                    if (text.isNullOrBlank()) fail(problem ?: "Didn't catch that.")
                    else deliver(onPhone(text), SystemClock.elapsedRealtime() - stopAt, "phone", pcm.size / 32000.0,
                        needsLaptop(), text)
                }
            } else {
                recorder.stop()
                take.ended = true
                fail(problem ?: "Couldn't reach the laptop.")
            }
        }

        /** What the laptop would have done, as far as the phone can: Clean rules, swearing, a simple style. */
        private fun onPhone(heard: String): String {
            val mode = prefs.mode
            val text = Swear.apply(if (mode == "raw") heard else PhoneClean.clean(heard), prefs.swearing)
            return PhoneRules.apply(mode, text)
        }

        private fun needsLaptop(): String = when {
            prefs.mode == "polish" -> " · AI polish needs the laptop, used Clean"
            prefs.mode.startsWith(Transforms.PREFIX) -> " · ${Transforms.modeName(ctx)} needs the laptop, used Clean"
            else -> ""
        }

        /** No text came out: hold the recording so [retry] can send it later. */
        private fun fail(why: String) {
            val keep = take.pcm().size > 16000 // more than half a second
            if (keep) held = take
            done()
            buzz(60)
            ui(MicButton.State.ERROR, if (keep) "$why Your words are saved: tap Retry." else why)
        }

        private fun deliver(text: String, ms: Long, where: String, seconds: Double, extra: String = "", raw: String = "") {
            held = null
            done()
            if (where == "phone" && prefs.runOn == "auto") main.post { Laptop.check(ctx) }
            if (text.isEmpty()) {
                ui(MicButton.State.IDLE, if (seconds < 0.4) "That was too short to catch." else "Didn't hear any words.")
                return
            }
            if (prefs.saveHistory) History(ctx).add(
                History.Item(System.currentTimeMillis(), text, take.app, ms, where, raw, seconds), take.pcm(), prefs.keepRecordings)
            main.post {
                listener.onText(text)
                val note = if (where == "phone") " (on this phone)$extra" else extra
                listener.onState(MicButton.State.IDLE, "Done in ${"%.1f".format(ms / 1000.0)} s$note")
            }
        }

        private fun done() { if (current === this) current = null }

        private fun ui(state: MicButton.State, message: String) {
            main.post { if (!aborted || state == MicButton.State.IDLE) listener.onState(state, message) }
        }

        private fun buzz(ms: Long) {
            if (!prefs.haptics) return
            try {
                val v = if (Build.VERSION.SDK_INT >= 31)
                    ctx.getSystemService(VibratorManager::class.java)!!.defaultVibrator
                else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } catch (_: Exception) {}
        }
    }
}
