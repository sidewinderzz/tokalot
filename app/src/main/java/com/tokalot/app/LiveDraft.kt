package com.tokalot.app

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * The words shown while the user is still talking (Settings › "Show words as I talk"), for every place Tokalot
 * records: the keyboard, the floating mic and Record on Home.
 *
 * Two sources, best first:
 *  - the phone's own on-device speech engine ([DeviceStt], Android 13+): a rough draft, word by word, offline;
 *  - otherwise the pieces "Transcribe while I talk" already sends at each pause ([LiveStt]): a sentence or two at a time.
 * The draft is only for showing. When the user stops, the recording is transcribed and cleaned up as before and the
 * clean text replaces the draft. If that fails, [text] is still there to fall back on.
 *
 * Main thread only. [onText] runs on the main thread with the whole draft so far.
 */
class LiveDraft(
    ctx: Context,
    private val recorder: Recorder,
    /** The pieces sent while talking, if "Transcribe while I talk" is on. Handed back by [stopRecording]. */
    private var pieces: LiveStt?,
    private val onText: (String) -> Unit,
) {
    companion object {
        /** How often new sound is passed on, in ms. */
        private const val TICK = 200L
    }

    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val showWords = Prefs(app).liveWords
    private var device: DeviceStt? = null
    private var written = 0
    private var piecesText = ""
    private var running = false

    /** The draft so far ("" when there is none). */
    var text = ""
        private set

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val count = recorder.count
            pieces?.feed(count, recorder.lastVoiceSample, recorder::snapshot)
            device?.let { d ->
                if (count > written) { d.feed(recorder.snapshot(written, count)); written = count }
            }
            main.postDelayed(this, TICK)
        }
    }

    fun start() {
        running = true
        if (showWords) {
            if (Build.VERSION.SDK_INT >= 33) device = DeviceStt.start(app, english = !Prefs(app).autoLanguage) { show(it, fromDevice = true) }
            pieces?.onProgress = { t -> main.post { piecesText = t; show(t, fromDevice = false) } }
        }
        main.postDelayed(tick, TICK)
    }

    private fun show(t: String, fromDevice: Boolean) {
        // The phone's engine wins while it's working; the pieces fill in when it has nothing (or gave up).
        val d = device
        val next = when {
            fromDevice -> t.ifBlank { piecesText }
            d != null && !d.failed && d.text.isNotBlank() -> return
            else -> t
        }
        if (next == text) return
        text = next
        runCatching { onText(next) }
    }

    /**
     * The user stopped talking: no more sound is passed on, and the pieces are handed back for
     * [Dictation.process]. The phone's engine finishes what it heard, so the draft can still grow a little.
     */
    fun stopRecording(): LiveStt? {
        if (running) tick.run() // the last bit of sound
        running = false
        main.removeCallbacks(tick)
        device?.finish()
        pieces?.onProgress = null
        return pieces.also { pieces = null }
    }

    /** Dictation is over (done, failed or cancelled): nothing more is shown. */
    fun close() {
        running = false
        main.removeCallbacks(tick)
        device?.cancel()
        device = null
        pieces?.cancel()
        pieces = null
    }
}
