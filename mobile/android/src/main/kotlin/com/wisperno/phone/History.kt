package com.wisperno.phone

import android.content.Context
import com.wisperno.phone.link.MiniJson
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Your phone dictations, kept only in app-private storage: pinned first, then newest first.
 * The text of the last [MAX] is kept (pinned and favourite ones for as long as you like). The audio,
 * for re-transcribing, is kept only for the newest few and for pinned and favourite ones.
 */
class History(private val dir: File) {
    private var context: Context? = null
    constructor(context: Context) : this(context.applicationContext.filesDir) { this.context = context.applicationContext }

    data class Item(
        /** When it was said, in ms. Also its id and the name of its recording. */
        val time: Long, val text: String, val app: String, val ms: Long, val where: String,
        val raw: String = "", val seconds: Double = 0.0, val pinned: Boolean = false, val favorite: Boolean = false,
    ) {
        val saved get() = pinned || favorite
    }

    private val file = File(dir, "history.json")
    private val recordings = File(dir, "recordings")

    fun audio(time: Long) = File(recordings, "$time.pcm")

    fun all(): List<Item> = synchronized(LOCK) { read().sortedWith(compareByDescending<Item> { it.pinned }.thenByDescending { it.time }) }

    /** What the bubble's panel shows: everything pinned, then your newest three. */
    fun forPanel(): List<Item> = all().let { list -> list.filter { it.pinned } + list.filter { !it.pinned }.take(3) }

    fun add(item: Item, pcm: ByteArray? = null, keepAudio: Int = 0) = change {
        if (keepAudio > 0 && pcm != null && pcm.isNotEmpty()) {
            recordings.mkdirs()
            audio(item.time).writeBytes(pcm)
        }
        var others = 0
        (listOf(item) + it).filter { i -> i.saved || others++ < MAX }.also { list -> prune(list, keepAudio) }
    }

    fun update(time: Long, keepAudio: Int, edit: (Item) -> Item) = change { list ->
        list.map { if (it.time == time) edit(it) else it }.also { prune(it, keepAudio) }
    }

    fun delete(time: Long) = change { list -> audio(time).delete(); list.filter { it.time != time } }

    /** Everything except what you pinned or favourited. */
    fun clear() = change { list -> list.filter { it.saved }.also { prune(it, 0, savedToo = true) } }

    /** Deletes the recordings that are no longer wanted; [keep] = how many of the newest to hold on to. */
    fun prune(list: List<Item>, keep: Int, savedToo: Boolean = keep > 0) {
        val wanted = list.sortedByDescending { it.time }.filter { audio(it.time).exists() }.take(keep).map { it.time } +
            list.filter { savedToo && it.saved }.map { it.time }
        val names = wanted.map { "$it.pcm" }.toSet()
        recordings.listFiles()?.forEach { if (it.name !in names) it.delete() }
    }

    private fun change(edit: (List<Item>) -> List<Item>) {
        synchronized(LOCK) {
            val list = edit(read())
            val tmp = File(file.path + ".tmp")
            tmp.writeText(MiniJson.write(list.map {
                mapOf("t" to it.time, "x" to it.text, "a" to it.app, "ms" to it.ms, "w" to it.where, "r" to it.raw,
                    "s" to it.seconds, "p" to it.pinned, "f" to it.favorite)
            }))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
        listeners.forEach { it() }
        context?.let { Widgets.refresh(it) }
    }

    private fun read(): List<Item> = try {
        (MiniJson.parse(file.readText()) as List<*>).mapNotNull { e ->
            val m = e as? Map<*, *> ?: return@mapNotNull null
            Item((m["t"] as Number).toLong(), m["x"] as String, (m["a"] as? String) ?: "",
                (m["ms"] as? Number)?.toLong() ?: 0, (m["w"] as? String) ?: "laptop", (m["r"] as? String) ?: "",
                (m["s"] as? Number)?.toDouble() ?: 0.0, m["p"] == true, m["f"] == true)
        }
    } catch (e: Exception) {
        emptyList()
    }

    companion object {
        private const val MAX = 200
        private val LOCK = Any()
        /** Told after every change, on whatever thread made it. */
        val listeners = CopyOnWriteArraySet<() -> Unit>()
    }
}
