package com.wisperno.phone

import android.Manifest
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
import java.io.IOException
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * One dictation at a time, shared by the app screen, the keyboard and the bubble.
 *
 * Tap: the mic starts at once and the laptop connection is made in parallel, so you can talk
 * straight away. Audio streams to the laptop while you speak; when you stop, only the last
 * ~100 ms is left to send, then Whisper runs and the text comes back.
 */
object Dictation {
    interface Listener {
        fun onState(state: MicButton.State, message: String)
        fun onLevel(level: Float) {}
        fun onText(text: String)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var current: Job? = null

    val busy: Boolean get() = current != null

    /** Starts listening. [app] is the package you're typing into (used for chat/code style). */
    fun start(context: Context, app: String, listener: Listener): Boolean {
        if (current != null) return false
        val ctx = context.applicationContext
        val prefs = Prefs(ctx)
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            listener.onState(MicButton.State.ERROR, "Allow the microphone in the Wisperno app first.")
            return false
        }
        val pairing = prefs.pairing
        if (pairing == null && !(prefs.phoneFallback && PhoneFallback.available(ctx))) {
            listener.onState(MicButton.State.ERROR, "Pair with your laptop in the Wisperno app first.")
            return false
        }
        val job = Job(ctx, prefs, app, listener)
        current = job
        return job.begin()
    }

    fun stop() { current?.finish() }
    fun cancel() { current?.abort() }
    fun toggle(context: Context, app: String, listener: Listener) {
        if (current == null) start(context, app, listener) else stop()
    }

    private class Job(val ctx: Context, val prefs: Prefs, val app: String, val listener: Listener) {
        private val queue = LinkedBlockingQueue<ByteArray>()
        private val allAudio = ByteArrayOutputStream()
        @Volatile private var stopped = false
        @Volatile private var aborted = false
        @Volatile private var stopAt = 0L
        private var client: LinkClient? = null
        private val recorder = Recorder(
            onChunk = { synchronized(allAudio) { allAudio.write(it) }; queue.put(it) },
            onLevel = { l -> main.post { listener.onLevel(l) } },
        )

        fun begin(): Boolean {
            try {
                recorder.start()
            } catch (e: Exception) {
                done()
                ui(MicButton.State.ERROR, e.message ?: "Couldn't start the microphone.")
                return false
            }
            buzz(20)
            val laptop = prefs.pairing?.laptopName
            ui(MicButton.State.LISTENING, if (laptop != null) "Listening… (connecting to $laptop)" else "Listening… (on this phone)")
            Thread({ run() }, "wisperno-link").start()
            return true
        }

        fun finish() {
            if (stopped) return
            stopped = true
            stopAt = SystemClock.elapsedRealtime()
            buzz(12)
            ui(MicButton.State.WORKING, "Writing it up…")
            Thread { recorder.stop(); queue.put(END) }.start()
        }

        fun abort() {
            aborted = true
            stopped = true
            Thread {
                recorder.stop(); queue.put(END)
                try { client?.cancel() } catch (_: Exception) {}
                try { client?.close() } catch (_: Exception) {}
            }.start()
            done()
            ui(MicButton.State.IDLE, "Cancelled")
        }

        private fun run() {
            val pairing = prefs.pairing
            var laptopError: String? = null
            if (pairing != null) {
                val c = LinkClient(pairing, prefs.deviceName)
                try {
                    val welcome = c.connect(prefs.lastHost)
                    client = c
                    prefs.lastHost = c.connectedHost
                    prefs.pairingConfirmed = true
                    if (!stopped) ui(MicButton.State.LISTENING, "Listening… → ${welcome.str("laptop", pairing.laptopName)}")
                    c.start(UUID.randomUUID().toString().take(12), prefs.mode, AppStyle.forPackage(app), prefs.keepOnLaptop, app)
                    while (true) {
                        val chunk = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                        if (chunk === END) break
                        c.sendAudio(chunk)
                    }
                    if (aborted) return
                    val res = c.end { st ->
                        if (st.str("engine") == "loading") ui(MicButton.State.WORKING, "Laptop is waking up its speech engine…")
                    }
                    c.close()
                    val ms = SystemClock.elapsedRealtime() - stopAt
                    prefs.lastLatencyMs = ms
                    deliver(res.str("text").trim(), ms, "laptop", res.num("seconds"))
                    return
                } catch (e: LinkException) {
                    laptopError = e.message
                } catch (e: IOException) {
                    laptopError = "Couldn't reach ${pairing.laptopName}. Is it on, with Tailscale and Phone Link running?"
                } catch (e: Exception) {
                    laptopError = e.message ?: "Something went wrong talking to the laptop."
                }
                try { c.close() } catch (_: Exception) {}
                client = null
            }
            if (aborted) return
            // Laptop not available: keep recording until you stop, then try the phone's own recogniser.
            if (prefs.phoneFallback && PhoneFallback.available(ctx)) {
                if (!stopped) ui(MicButton.State.LISTENING, "Listening… (laptop offline, using this phone)")
                while (true) {
                    val chunk = queue.take()
                    if (chunk === END) break
                }
                if (aborted) return
                val pcm = synchronized(allAudio) { allAudio.toByteArray() }
                ui(MicButton.State.WORKING, "Writing it up on this phone…")
                PhoneFallback.transcribe(ctx, pcm) { text ->
                    if (text.isNullOrBlank()) {
                        done()
                        ui(MicButton.State.ERROR, laptopError ?: "Didn't catch that.")
                    } else {
                        deliver(text, SystemClock.elapsedRealtime() - stopAt, "phone", pcm.size / 32000.0)
                    }
                }
            } else {
                recorder.stop()
                done()
                ui(MicButton.State.ERROR, laptopError ?: "Couldn't reach the laptop.")
            }
        }

        private fun deliver(text: String, ms: Long, where: String, seconds: Double) {
            done()
            if (text.isEmpty()) {
                ui(MicButton.State.IDLE, if (seconds < 0.4) "That was too short to catch." else "Didn't hear any words.")
                return
            }
            if (prefs.saveHistory) History(ctx).add(History.Item(System.currentTimeMillis(), text, app, ms, where))
            main.post {
                listener.onText(text)
                val note = if (where == "phone") " (on this phone)" else ""
                listener.onState(MicButton.State.IDLE, "Done in ${"%.1f".format(ms / 1000.0)} s$note")
            }
        }

        private fun done() { if (current === this) current = null }

        private fun ui(state: MicButton.State, message: String) = main.post { listener.onState(state, message) }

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

    private val END = ByteArray(0)
}
