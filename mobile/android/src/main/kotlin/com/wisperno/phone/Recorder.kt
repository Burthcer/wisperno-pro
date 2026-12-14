package com.wisperno.phone

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.sqrt

/**
 * Records 16 kHz, 16-bit mono (exactly what Whisper wants, so the laptop does no resampling) and
 * hands over ~100 ms chunks as they arrive.
 */
class Recorder(
    private val onChunk: (ByteArray) -> Unit,
    private val onLevel: (Float) -> Unit,
    /** Debug builds only: this raw PCM is "spoken" at real speed instead of the mic (tests, emulator). */
    private val testAudio: java.io.File? = null,
) {
    @Volatile private var running = false
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (testAudio != null) return playTestAudio(testAudio.readBytes())
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 4))
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("The microphone is busy or not allowed.")
        }
        running = true
        rec.startRecording()
        thread = Thread({
            val buf = ByteArray(CHUNK)
            try {
                while (running) {
                    var got = 0
                    while (got < CHUNK && running) {
                        val n = rec.read(buf, got, CHUNK - got)
                        if (n <= 0) break
                        got += n
                    }
                    if (got > 0) {
                        val chunk = buf.copyOf(got)
                        onLevel(level(chunk))
                        onChunk(chunk)
                    }
                }
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
            }
        }, "wisperno-recorder").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    private fun playTestAudio(pcm: ByteArray) {
        running = true
        thread = Thread({
            var at = 0
            while (running) {
                Thread.sleep(100)
                val chunk = if (at < pcm.size) pcm.copyOfRange(at, minOf(at + CHUNK, pcm.size)) else ByteArray(CHUNK)
                at += CHUNK
                onLevel(level(chunk))
                onChunk(chunk)
            }
        }, "wisperno-test-audio").apply { start() }
    }

    /** Stops and waits for the last chunk to be delivered. */
    fun stop() {
        running = false
        thread?.join(1000)
        thread = null
    }

    private fun level(pcm: ByteArray): Float {
        var sum = 0.0
        val n = pcm.size / 2
        for (i in 0 until n) {
            val s = ((pcm[2 * i + 1].toInt() shl 8) or (pcm[2 * i].toInt() and 0xff)).toShort().toDouble()
            sum += s * s
        }
        val rms = sqrt(sum / maxOf(1, n)) / 32768.0
        return (rms * 6).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val RATE = 16000
        const val CHUNK = 3200 // 100 ms
    }
}
