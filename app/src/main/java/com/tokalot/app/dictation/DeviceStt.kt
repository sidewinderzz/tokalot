package com.tokalot.app

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.annotation.TargetApi
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue

/**
 * The phone's own on-device speech engine (Android 13+), used only for the rough live draft shown while the
 * user talks. It never opens the microphone: Tokalot keeps recording exactly as before and hands the same sound
 * to it through a pipe. Nothing leaves the phone. The final text still comes from the usual speech service.
 *
 * Create, feed and stop it on the main thread. [onText] gets the whole draft so far, on the main thread.
 * Any failure just ends the draft quietly ([failed]); dictation itself never depends on it.
 */
@TargetApi(33)
class DeviceStt private constructor(ctx: Context, english: Boolean, private val onText: (String) -> Unit) {
    companion object {
        /** True when this phone has an on-device engine Tokalot can feed. */
        fun available(ctx: Context): Boolean =
            Build.VERSION.SDK_INT >= 33 && runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx) }.getOrDefault(false)

        /** For Settings: where the live words come from on this phone. */
        fun describe(ctx: Context): String = when {
            Build.VERSION.SDK_INT < 33 -> "This phone (Android ${Build.VERSION.RELEASE}) shows the words each time you pause. Word by word needs Android 13 or newer."
            !available(ctx) -> "This phone has no on-device speech engine Tokalot can use, so the words show each time you pause."
            else -> "This phone's own speech engine writes the words as you talk."
        }

        private var checked = false

        /** Starts a draft session, or returns null when the phone can't do one. */
        fun start(ctx: Context, english: Boolean, onText: (String) -> Unit): DeviceStt? {
            if (!available(ctx)) {
                if (!checked) {
                    checked = true
                    MicLog.add(ctx, "Live draft: no on-device speech engine on this phone (Android ${Build.VERSION.SDK_INT}); showing words at each pause")
                }
                return null
            }
            return try {
                DeviceStt(ctx, english, onText).also { it.begin() }
            } catch (e: Throwable) {
                MicLog.add(ctx, "Live draft: couldn't start the phone's speech engine (${e.javaClass.simpleName})")
                null
            }
        }

        private val END = ByteArray(0)
    }

    private val app = ctx.applicationContext
    private val sr: SpeechRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
    private val pipe = ParcelFileDescriptor.createPipe()
    private val out: OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
    private val queue = LinkedBlockingQueue<ByteArray>()
    /** Tokalot's language setting: English only unless "Detect language automatically" is on. */
    private val language = if (english) "en-US" else java.util.Locale.getDefault().toLanguageTag()
    private val began = android.os.SystemClock.elapsedRealtime()
    private var firstWords = false

    /** Segments the engine has finished with, and the one it's still working on. */
    private var done = ""
    private var partial = ""

    @Volatile var failed = false
        private set
    private var closed = false

    val text: String get() = join(done, partial)

    private fun join(a: String, b: String) = when {
        a.isBlank() -> b.trim()
        b.isBlank() -> a.trim()
        else -> a.trim() + " " + b.trim()
    }

    private fun begin() {
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(results: Bundle?) {
                partial = best(results) ?: return
                if (!firstWords) {
                    firstWords = true
                    val ms = android.os.SystemClock.elapsedRealtime() - began
                    if (ms > 4000) MicLog.add(app, "Live draft: first words took ${ms / 1000.0} s")
                }
                publish()
            }
            override fun onSegmentResults(segmentResults: Bundle) {
                best(segmentResults)?.let { done = join(done, it) }
                partial = ""
                publish()
            }
            override fun onResults(results: Bundle?) {
                best(results)?.let { done = join(done, it) }
                partial = ""
                publish()
                ended()
            }
            override fun onEndOfSegmentedSession() { ended() }
            override fun onError(error: Int) {
                // Once the pipe is closed the engine may report "no match" or "client": that's just the end.
                if (!closed) {
                    failed = true
                    MicLog.add(app, "Live draft: the phone's speech engine stopped (${errorName(error)}, $language); showing words at each pause instead")
                }
                stopWriter()
                ended()
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Recorder.SAMPLE_RATE)
            // Keep going through pauses until the sound stops coming, rather than ending at the first silence.
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            // Punctuation where the engine can add it, without slowing the words down.
            putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_LATENCY)
            putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true)
        }
        sr.startListening(intent)
        pipe[0].close() // the engine holds its own copy now
        writer.start()
    }

    private fun errorName(e: Int) = when (e) {
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "language not supported"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language not downloaded on this phone"
        SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "can't check support"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "busy"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "no permission"
        SpeechRecognizer.ERROR_NO_MATCH -> "no match"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "speech timeout"
        SpeechRecognizer.ERROR_CLIENT -> "client error"
        SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "engine error"
        SpeechRecognizer.ERROR_AUDIO -> "audio error"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "too many requests"
        else -> "error $e"
    }

    private fun best(b: Bundle?): String? =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    private var gone = false

    private fun publish() {
        if (!gone) runCatching { onText(text) }
    }

    /** The session is over: let the engine go. */
    private fun ended() {
        if (gone) return
        gone = true
        runCatching { sr.destroy() }
    }

    // Writes happen off the main thread: a slow engine would otherwise make the pipe block the UI.
    private val writer = Thread {
        try {
            while (true) {
                val b = queue.take()
                if (b === END) break
                out.write(b)
            }
        } catch (_: Exception) {
        } finally {
            runCatching { out.close() }
        }
    }.apply { name = "tokalot-draft"; isDaemon = true }

    /** More of the recording (16 kHz mono floats). */
    fun feed(samples: FloatArray) {
        if (failed || closed || samples.isEmpty()) return
        val b = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt()
            b[2 * i] = (v and 0xff).toByte()
            b[2 * i + 1] = (v shr 8 and 0xff).toByte()
        }
        queue.offer(b)
    }

    private fun stopWriter() { queue.offer(END) }

    /** No more sound: the engine finishes what it has and the session ends. */
    fun finish() {
        if (closed) return
        closed = true
        stopWriter()
    }

    /** Throws the session away. */
    fun cancel() {
        closed = true
        stopWriter()
        if (gone) return
        gone = true
        runCatching { sr.cancel() }
        runCatching { sr.destroy() }
    }
}
