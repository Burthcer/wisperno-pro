package com.wisperno.phone

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * When the laptop can't be reached: hands the audio you already recorded to the phone's
 * on-device speech recogniser. Only the on-device one is ever used, so audio never leaves the phone.
 * Needs Android 13+ (feeding recorded audio in) and a phone that has an offline recogniser.
 * Lower quality than Whisper, but you don't lose the words.
 */
object PhoneFallback {
    fun available(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    fun transcribe(context: Context, pcm: ByteArray, onDone: (String?) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        if (Build.VERSION.SDK_INT < 33 || !available(context) || pcm.size < 3200) { main.post { onDone(null) }; return }
        main.post {
            var finished = false
            val heard = ArrayList<String>() // one entry per stretch between your pauses
            fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
            // Whatever ends the session (done, error, timeout), what was already heard is never thrown away.
            fun finish(last: String = "") {
                if (finished) return
                finished = true
                if (last.isNotEmpty()) heard.add(last)
                onDone(heard.joinToString(" ").replaceFirstChar { it.uppercase() }.ifEmpty { null })
            }
            val rec = try { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) } catch (e: Exception) { null }
            if (rec == null) { finish(); return@post }
            val pipe = ParcelFileDescriptor.createPipe()
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) { rec.destroy(); finish(best(results)) }
                override fun onSegmentResults(segmentResults: Bundle) { best(segmentResults).takeIf { it.isNotEmpty() }?.let(heard::add) }
                override fun onEndOfSegmentedSession() { rec.destroy(); finish() }
                override fun onError(error: Int) { rec.destroy(); finish() }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Recorder.RATE)
                // keep going through pauses until the recording ends, instead of stopping at the first one
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            }
            try {
                rec.startListening(intent)
            } catch (e: Exception) {
                rec.destroy(); finish(); return@post
            }
            Thread {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(pcm) }
                } catch (_: Exception) {}
            }.start()
            // longer recordings get longer: their own length (16 kHz, 16-bit) on top of 20 seconds
            main.postDelayed({ try { rec.destroy() } catch (_: Exception) {}; finish() }, 20_000L + pcm.size / 32)
        }
    }
}
