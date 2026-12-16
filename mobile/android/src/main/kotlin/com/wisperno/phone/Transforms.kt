package com.wisperno.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import com.wisperno.phone.link.LinkClient
import com.wisperno.phone.link.LinkException
import com.wisperno.phone.link.MiniJson
import com.wisperno.phone.link.bool
import com.wisperno.phone.link.str
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet

/** One of the laptop's transforms. [locked] ones can't be edited (Emojify). */
class Transform(val id: String, val name: String, val about: String, val prompt: String, val builtin: Boolean, val locked: Boolean)

/**
 * The laptop's Transforms page (and Emojify), kept on the phone so the pickers open at once.
 * They live on the laptop: what you add or change here appears there, and the other way round.
 */
object Transforms {
    private val main = Handler(Looper.getMainLooper())
    /** Told (on the main thread) when the list changes. */
    val listeners = CopyOnWriteArraySet<() -> Unit>()

    /** [Prefs.mode] is "clean", "polish", "raw", or this followed by a transform's id. */
    const val PREFIX = "x:"
    private const val TOO_OLD = "none"
    private const val UPDATE = "Update Wisperno Pro on your laptop to use transforms."

    /** Your starred transforms first, then the rest in the laptop's order. */
    fun all(c: Context): List<Transform> = try {
        val stars = Prefs(c).favourites
        (MiniJson.parse(Prefs(c).transforms) as List<*>).map {
            @Suppress("UNCHECKED_CAST") val m = it as Map<String, Any?>
            Transform(m.str("id"), m.str("name"), m.str("about").replace("**", ""), m.str("prompt"), m.bool("builtin"), m.bool("locked"))
        }.sortedBy { it.id !in stars }
    } catch (e: Exception) {
        emptyList()
    }

    fun isFavourite(c: Context, id: String) = id in Prefs(c).favourites

    fun toggleFavourite(c: Context, id: String) {
        val prefs = Prefs(c)
        prefs.favourites = if (id in prefs.favourites) prefs.favourites - id else prefs.favourites + id
        main.post { listeners.forEach { it() } }
    }

    fun laptopTooOld(c: Context) = Prefs(c).transformsRev == TOO_OLD

    fun selected(c: Context): Transform? {
        val mode = Prefs(c).mode
        return if (mode.startsWith(PREFIX)) all(c).firstOrNull { PREFIX + it.id == mode } else null
    }

    fun modeName(c: Context): String = selected(c)?.name ?: PhoneRules.byMode(Prefs(c).mode)?.name ?: when (Prefs(c).mode) {
        "polish" -> "AI polish"; "raw" -> "Raw"; else -> "Clean"
    }

    /** On a fresh connection: fetch the list if it changed. Call off the main thread. */
    fun sync(c: Context, client: LinkClient, welcome: Map<String, Any?>) {
        val prefs = Prefs(c)
        val rev = welcome.str("transforms_rev")
        if (rev.isEmpty()) {
            if (prefs.transformsRev != TOO_OLD) store(c, emptyList<Any>(), TOO_OLD)
        } else if (rev != prefs.transformsRev) {
            val reply = client.ask(mapOf("op" to "transforms"))
            store(c, reply["items"], reply.str("rev"))
        }
    }

    private fun store(c: Context, items: Any?, rev: String) {
        val prefs = Prefs(c)
        prefs.transforms = MiniJson.write(items as? List<*> ?: return)
        prefs.transformsRev = rev
        if (prefs.mode.startsWith(PREFIX) && selected(c) == null) prefs.mode = "clean" // it was deleted
        main.post { listeners.forEach { it() } }
    }

    /** Add or edit ([id] empty = new). [done] gets null, or why it didn't work. */
    fun save(c: Context, id: String, name: String, prompt: String, done: (String?) -> Unit) =
        request(c, mapOf("op" to "transform_save", "id" to id, "name" to name, "about" to prompt.lineSequence().first().take(120),
            "prompt" to prompt)) { _, error -> done(error) }

    fun delete(c: Context, id: String, done: (String?) -> Unit) =
        request(c, mapOf("op" to "transform_delete", "id" to id)) { _, error -> done(error) }

    /** Runs [text] through a transform on the laptop. [done] gets the new text, or an error to show. */
    fun rewrite(c: Context, text: String, id: String, done: (text: String?, error: String?) -> Unit) =
        request(c, mapOf("op" to "rewrite", "text" to text, "transform" to id)) { reply, error -> done(reply?.str("text"), error) }

    /** One short connection for one request. [done] runs on the main thread. */
    private fun request(c: Context, message: Map<String, Any?>, done: (Map<String, Any?>?, String?) -> Unit) {
        val ctx = c.applicationContext
        val prefs = Prefs(ctx)
        val pairing = prefs.pairing ?: return done(null, "Pair with your laptop first.")
        Thread({
            var reply: Map<String, Any?>? = null
            var error: String? = null
            val client = LinkClient(pairing, prefs.deviceName)
            try {
                val welcome = client.connect(prefs.lastHost)
                prefs.lastHost = client.connectedHost
                if (welcome.str("transforms_rev").isEmpty()) throw LinkException(UPDATE)
                reply = client.ask(message, timeoutMs = 90_000)
                if (reply.str("op") == "transforms") store(ctx, reply["items"], reply.str("rev"))
            } catch (e: LinkException) {
                error = e.message ?: "The laptop refused that."
            } catch (e: IOException) {
                Laptop.unreachable(ctx, e)
                error = "Couldn't reach ${pairing.laptopName}. ${Laptop.detail}"
            } catch (e: Exception) {
                error = e.message ?: "That didn't work."
            } finally {
                client.close()
            }
            main.post { done(if (error == null) reply else null, error) }
        }, "wisperno-transform").start()
    }
}

/** The last rewrite, so it can be taken back: the box gets its old text again. */
object RewriteUndo {
    class Last(val original: String, val result: String, val at: Long)

    @Volatile var last: Last? = null
    private const val KEEP_MS = 15 * 60_000L

    fun remember(original: String, result: String) { last = Last(original, result, System.currentTimeMillis()) }

    /** The rewrite you can still undo, if there is one. */
    fun available(): Last? = last?.takeIf { System.currentTimeMillis() - it.at < KEEP_MS }
    fun clear() { last = null }
}

/** Auto / Laptop / Phone only: one tap decides where your words are worked out. */
object WherePicker {
    fun explain(where: String) = when (where) {
        "phone" -> "Everything happens on this phone and the laptop is never looked for, so there is no waiting."
        "laptop" -> "Always tries the laptop first, even if it just failed."
        else -> "Uses the laptop. If it just couldn't be reached, goes straight to the phone instead of waiting."
    }

    fun build(c: Context, onPick: () -> Unit = {}): Segmented {
        val prefs = Prefs(c)
        return Ui.segmented(c, listOf("auto" to "Auto", "laptop" to "Laptop", "phone" to "Phone only"), prefs.runOn) {
            prefs.runOn = it
            Laptop.check(c)
            onPick()
        }.apply { contentDescription = "Where it runs" }
    }
}

/** Clean / AI polish / Raw, with the laptop's transforms under them. Exactly one of all of these is on. */
object StylePicker {
    fun build(c: Context, compact: Boolean = false, onPick: () -> Unit = {}): LinearLayout {
        val box = Ui.vertical(c)
        val prefs = Prefs(c)
        // "Polish" is what AI polish already does to speech; it is only offered for rewriting typed text.
        val items = Transforms.all(c).filter { it.id != "polish" }
        // Phone only: AI polish is dimmed and says why, and the laptop's transforms are left out.
        val phoneOnly = prefs.runOn == "phone"
        fun needsLaptop() = android.widget.Toast.makeText(c, "That needs the laptop. Switch to Auto or Laptop.",
            android.widget.Toast.LENGTH_SHORT).show()
        lateinit var seg: Segmented
        lateinit var flow: FlowLayout
        lateinit var rules: FlowLayout
        // The views stay; only their highlight moves, so a pick slides and fades instead of jumping.
        fun paint() {
            seg.select(prefs.mode)
            items.forEachIndexed { i, t -> (flow.getChildAt(i) as Chip).setOn(Transforms.PREFIX + t.id == prefs.mode) }
            PhoneRules.all.forEachIndexed { i, r -> (rules.getChildAt(i) as Chip).setOn(PhoneRules.PREFIX + r.id == prefs.mode) }
        }
        fun pick(mode: String) {
            prefs.mode = if (prefs.mode == mode) "clean" else mode
            paint(); onPick()
        }
        seg = Ui.segmented(c, listOf("clean" to "Clean", "polish" to "AI polish", "raw" to "Raw"), prefs.mode) {
            if (phoneOnly && it == "polish") { needsLaptop(); seg.select(prefs.mode) } else { prefs.mode = it; paint(); onPick() }
        }
        if (phoneOnly) seg.dim("polish")
        box.addView(seg)
        flow = chipFlow(c, items, on = { Transforms.PREFIX + it.id == prefs.mode }) { pick(Transforms.PREFIX + it.id) }
        if (items.isNotEmpty() && !phoneOnly) box.addView(flow, Ui.lp(top = Ui.dp(c, 10))) // they need the laptop
        rules = FlowLayout(c)
        PhoneRules.all.forEach { r ->
            rules.addView(Ui.chip(c, r.name, on = PhoneRules.PREFIX + r.id == prefs.mode) { pick(PhoneRules.PREFIX + r.id) })
        }
        // In the bubble's small panel they only show when they matter, so the recent history stays in view.
        if (!compact || phoneOnly || prefs.mode.startsWith(PhoneRules.PREFIX)) {
            box.addView(Ui.text(c, "Simple styles (on the phone, no AI)", 11.5f, Ui.MUTED), Ui.lp(top = Ui.dp(c, 10)))
            box.addView(rules, Ui.lp(top = Ui.dp(c, 6)))
        }
        return box
    }

    /** The transforms as chips in rows that wrap: all of them are visible, none needs sideways scrolling. */
    fun chipFlow(c: Context, items: List<Transform>, on: (Transform) -> Boolean = { false }, pick: (Transform) -> Unit): FlowLayout {
        val flow = FlowLayout(c)
        items.forEach { t ->
            val star = if (Transforms.isFavourite(c, t.id)) "★ " else ""
            flow.addView(Ui.chip(c, star + t.name, on = on(t)) { pick(t) })
        }
        return flow
    }
}
