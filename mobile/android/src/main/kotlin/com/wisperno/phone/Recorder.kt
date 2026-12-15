package com.wisperno.phone

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.pow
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
            var got = 0
            try {
                // Read in 20 ms frames so the waveform moves 50 times a second; send in 100 ms chunks.
                while (running) {
                    val n = rec.read(buf, got, minOf(FRAME, CHUNK - got))
                    if (n <= 0) break
                    onLevel(level(buf, got, n))
                    got += n
                    if (got == CHUNK) { onChunk(buf.copyOf()); got = 0 }
                }
                if (got > 0) onChunk(buf.copyOf(got))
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
                val chunk = if (at < pcm.size) pcm.copyOfRange(at, minOf(at + CHUNK, pcm.size)) else ByteArray(CHUNK)
                at += CHUNK
                for (from in chunk.indices step FRAME) {
                    Thread.sleep(20)
                    onLevel(level(chunk, from, minOf(FRAME, chunk.size - from)))
                }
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

    /** 0..1 loudness for the waveform: the PC pill's curve, with the phone mic's hiss gated out. */
    private fun level(pcm: ByteArray, from: Int, length: Int): Float {
        var sum = 0.0
        val n = length / 2
        for (i in 0 until n) {
            val at = from + 2 * i
            val s = ((pcm[at + 1].toInt() shl 8) or (pcm[at].toInt() and 0xff)).toShort().toDouble()
            sum += s * s
        }
        val rms = sqrt(sum / maxOf(1, n)) / 32768.0
        return ((rms - 0.004).coerceAtLeast(0.0) * 30).pow(0.7).toFloat().coerceAtMost(1f)
    }

    companion object {
        const val RATE = 16000
        const val CHUNK = 3200 // 100 ms
        private const val FRAME = 640 // 20 ms
    }
}
