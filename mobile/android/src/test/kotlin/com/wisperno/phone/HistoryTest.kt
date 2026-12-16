package com.wisperno.phone

import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HistoryTest {
    private val history = History(Files.createTempDirectory("history").toFile())
    private val pcm = ByteArray(64)

    private fun say(n: Long) = history.add(History.Item(n, "words $n", "", 500, "laptop", "raw $n", 2.0), pcm, 2)

    private fun recordings(vararg times: Long) = times.map { history.audio(it).exists() }

    @Test fun onlyTheNewestAndSavedKeepTheirRecording() {
        say(1); say(2)
        history.update(1, 2) { it.copy(pinned = true) }
        say(3); say(4)
        assertEquals(listOf(true, false, true, true), recordings(1, 2, 3, 4))
        assertEquals(listOf(1L, 4L, 3L, 2L), history.all().map { it.time }) // pinned first, then newest
    }

    @Test fun clearKeepsWhatYouSaved() {
        say(1); say(2); say(3)
        history.update(2, 2) { it.copy(favorite = true) }
        history.clear()
        assertEquals(listOf(2L), history.all().map { it.time })
        assertTrue(history.audio(2).exists())
        assertFalse(history.audio(3).exists())
        assertEquals("raw 2", history.all().first().raw)
    }

    @Test fun keepingNoneDeletesEveryRecording() {
        say(1)
        history.update(1, 0) { it.copy(pinned = true) }
        assertFalse(history.audio(1).exists())
        history.delete(1)
        assertTrue(history.all().isEmpty())
    }
}
