package com.wisperno.phone

import android.content.Context
import com.wisperno.phone.link.MiniJson
import java.io.File

/** Your phone dictations, kept only on the phone (app-private storage), newest first, last 200. */
class History(context: Context) {
    data class Item(val time: Long, val text: String, val app: String, val ms: Long, val where: String)

    private val file = File(context.applicationContext.filesDir, "history.json")

    @Synchronized
    fun all(): List<Item> = try {
        (MiniJson.parse(file.readText()) as List<*>).mapNotNull { e ->
            val m = e as? Map<*, *> ?: return@mapNotNull null
            Item((m["t"] as Number).toLong(), m["x"] as String, (m["a"] as? String) ?: "",
                (m["ms"] as? Number)?.toLong() ?: 0, (m["w"] as? String) ?: "laptop")
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun add(item: Item) {
        val list = (listOf(item) + all()).take(200)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(MiniJson.write(list.map { mapOf("t" to it.time, "x" to it.text, "a" to it.app, "ms" to it.ms, "w" to it.where) }))
        tmp.renameTo(file)
    }

    @Synchronized
    fun clear() { file.delete() }
}
