package com.wisperno.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.wisperno.phone.link.LinkClient
import com.wisperno.phone.link.LinkException
import com.wisperno.phone.link.str
import java.io.IOException
import java.util.UUID

/** Re-transcribe: the saved recording goes to the laptop again for its slower, more careful method. */
object Redo {
    private val main = Handler(Looper.getMainLooper())
    val running: MutableSet<Long> = HashSet() // main thread only

    /** [done] gets the new text, or an error to show. */
    fun start(context: Context, item: History.Item, done: (text: String?, error: String?) -> Unit) {
        val ctx = context.applicationContext
        val prefs = Prefs(ctx)
        val history = History(ctx)
        val pairing = prefs.pairing ?: return done(null, "Pair with your laptop first.")
        if (!running.add(item.time)) return
        Thread({
            var text: String? = null
            var error: String? = null
            val client = LinkClient(pairing, prefs.deviceName)
            try {
                val pcm = history.audio(item.time).readBytes()
                client.connect(prefs.lastHost)
                prefs.lastHost = client.connectedHost
                client.start(UUID.randomUUID().toString().take(12), prefs.mode, AppStyle.forPackage(item.app), false, item.app, careful = true,
                    profanity = prefs.swearing.takeIf { it != "keep" } ?: "")
                var at = 0
                while (at < pcm.size) {
                    val n = minOf(Recorder.CHUNK, pcm.size - at)
                    client.sendAudio(pcm, at, n)
                    at += n
                }
                val res = client.end()
                val new = res.str("text").trim()
                if (new.isEmpty()) error = "The careful pass heard no speech in that recording."
                else {
                    history.update(item.time, prefs.keepRecordings) { it.copy(text = new, raw = res.str("raw"), where = "laptop") }
                    text = new
                }
            } catch (e: LinkException) {
                error = e.message ?: "The laptop refused that."
            } catch (e: IOException) {
                Laptop.unreachable(ctx, e)
                error = "Couldn't reach ${pairing.laptopName}. ${Laptop.detail}"
            } catch (e: Exception) {
                error = e.message ?: "Couldn't re-transcribe that."
            } finally {
                client.close()
            }
            main.post { running.remove(item.time); done(text, error) }
        }, "wisperno-redo").start()
    }
}
