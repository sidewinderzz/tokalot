package com.tokalot.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

/**
 * The on-device Whisper model for recordings brought into Tokalot (shared voice notes, WhatsApp voice messages), so
 * they can be transcribed free, offline and without the audio leaving the phone. Separate from [Dictation]'s own
 * copy of the model so a long chat never holds up a dictation. One recording at a time; wrap a batch in [hold] so the
 * model's memory is given back when it's done.
 */
object LocalStt {
    private val lock = Any()
    private var ctx = 0L
    private var loaded: LocalModel? = null
    private val abort by lazy { WhisperBridge.newAbort() }

    /** The model to use, downloading the one picked in Settings first if none is on the phone (blocking). */
    fun ensureModel(app: Context, onProgress: (Int) -> Unit): LocalModel {
        ModelManager.active(app)?.let { return it }
        val m = Prefs(app).localModel
        val err = ModelManager.download(app, m, onProgress)
        if (err != null) throw IOException("Couldn't download the on-device model: $err")
        return ModelManager.active(app) ?: throw IOException("Couldn't download the on-device model")
    }

    /**
     * Blocking. The words said in [file] (any format the phone can play), from the on-device model. A long recording is
     * decoded and transcribed [PIECE_SECONDS] at a time, cut at a quiet moment, so an hour-long meeting never has to
     * sit in memory whole (an hour of 16 kHz audio is 230 MB, more than many phones give an app).
     */
    fun transcribe(app: Context, file: File): String {
        val parts = ArrayList<String>()
        try {
            decode16k(file, PIECE_SECONDS * 16_000) { samples -> transcribeSamples(app, samples).takeIf { it.isNotEmpty() }?.let { parts.add(it) } }
        } catch (e: OutOfMemoryError) {
            throw IllegalStateException("Not enough memory on this phone for that recording. Close some apps and try again, or pick a smaller on-device model in Settings.")
        }
        return parts.joinToString(" ").trim()
    }

    /** Ten minutes: small enough to hold in memory on any phone, long enough that cuts are rare. */
    const val PIECE_SECONDS = 600

    private fun transcribeSamples(app: Context, samples: FloatArray): String {
        if (samples.isEmpty()) return ""
        synchronized(lock) {
            val model = ModelManager.active(app) ?: throw IllegalStateException("The on-device model isn't downloaded")
            if (loaded != model) freeLocked()
            if (ctx == 0L) {
                ctx = WhisperBridge.init(ModelManager.modelFile(app, model).absolutePath)
                if (ctx == 0L) {
                    if (!ModelManager.verify(app, model)) {
                        ModelManager.delete(app, model)
                        throw IllegalStateException("The on-device model was damaged. Download it again in Settings.")
                    }
                    throw IllegalStateException("Not enough memory for the ${model.label} on-device model. Close some apps, or pick a smaller one in Settings.")
                }
                loaded = model
            }
            WhisperBridge.setAbort(abort, false)
            val bytes = WhisperBridge.transcribe(ctx, abort, Loudness.forSpeech(samples), model.threads(Runtime.getRuntime().availableProcessors()), "")
            return String(bytes, Charsets.UTF_8).trim()
        }
    }

    private val usersLock = Any()
    private var users = 0

    /**
     * Runs [block] (a recording, or a whole chat's voice messages) with the model kept loaded between calls, and frees
     * it (it can be hundreds of MB) once nothing else is using it.
     */
    fun <T> hold(block: () -> T): T {
        synchronized(usersLock) { users++ }
        try {
            return block()
        } finally {
            synchronized(usersLock) {
                users--
                if (users == 0) synchronized(lock) { freeLocked() }
            }
        }
    }

    private fun freeLocked() {
        if (ctx != 0L) WhisperBridge.free(ctx)
        ctx = 0L
        loaded = null
    }

    /**
     * Decodes a recording with the phone's own codecs into 16 kHz mono floats, which is what Whisper takes. WhatsApp's
     * Opus comes out at 48 kHz; each output sample is the average of the input samples it covers, which also keeps
     * high pitches from folding down into the speech range. Throws if the file can't be decoded.
     */
    fun decode16k(file: File): FloatArray {
        val all = FloatList()
        decode16k(file, Int.MAX_VALUE) { w -> for (v in w) all.add(v) }
        return all.toArray()
    }

    /**
     * Like [decode16k], but hands the audio over [window] samples at a time (the last piece shorter), each cut at the
     * quietest tenth of a second in its last 3 seconds so a word isn't split in two.
     */
    fun decode16k(file: File, window: Int, onWindow: (FloatArray) -> Unit) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(file.absolutePath)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IOException("No audio in that recording")
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            val out = Windows(window, onWindow)
            // Running state of the averaging resampler: input samples read so far, and the sum/count of the bucket being filled.
            var pos = 0L
            var sum = 0.0
            var n = 0
            var next = 1L // index of the next output sample
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val read = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                        if (read < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { c.queueInputBuffer(i, 0, read, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = c.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = c.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                } else if (o >= 0) {
                    val buf = c.getOutputBuffer(o)!!
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    val shorts = buf.slice().order(ByteOrder.nativeOrder()).asShortBuffer()
                    val frames = shorts.remaining() / channels
                    for (f in 0 until frames) {
                        var s = 0
                        for (ch in 0 until channels) s += shorts.get(f * channels + ch)
                        sum += s / channels / 32768.0
                        n++
                        pos++
                        // Output sample k covers input up to k * rate / 16000.
                        // Below 16 kHz (AMR is 8 kHz) one input sample fills more than one output sample.
                        if (pos * 16_000 >= next * rate) {
                            val v = (sum / n).toFloat()
                            while (pos * 16_000 >= next * rate) { out.add(v); next++ }
                            sum = 0.0; n = 0
                        }
                    }
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            if (n > 0) out.add((sum / n).toFloat())
            out.finish()
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            ex.release()
        }
    }

    /** Collects decoded samples and hands them on a window at a time, cut at a quiet moment near the window's end. */
    class Windows(private val window: Int, private val onWindow: (FloatArray) -> Unit) {
        private val buf = FloatList()
        fun add(v: Float) {
            buf.add(v)
            if (buf.size >= window) {
                val cut = quietCut(buf.raw(), buf.size)
                onWindow(buf.raw().copyOf(cut))
                buf.keepFrom(cut)
            }
        }
        fun finish() { if (buf.size > 0) onWindow(buf.toArray()); buf.keepFrom(buf.size) }

        companion object {
            /** Where to cut [a] (first [size] samples): the start of its quietest 0.1 s frame in the last 3 s. */
            fun quietCut(a: FloatArray, size: Int): Int {
                val frame = 1600
                val from = maxOf(0, size - 48_000)
                var best = size
                var bestE = Double.MAX_VALUE
                var i = from
                while (i + frame <= size) {
                    var e = 0.0
                    for (k in i until i + frame) e += a[k] * a[k]
                    if (e < bestE) { bestE = e; best = i + frame / 2 }
                    i += frame / 2
                }
                return best.coerceIn(1, size)
            }
        }
    }

    /** A growable float array, so a long recording isn't held as boxed Floats. */
    class FloatList {
        private var a = FloatArray(16_000 * 60)
        var size = 0
            private set
        fun add(v: Float) { if (size == a.size) a = a.copyOf(a.size * 2); a[size++] = v }
        fun toArray(): FloatArray = a.copyOf(size)
        fun raw(): FloatArray = a
        /** Drops everything before [from], keeping the rest at the start. */
        fun keepFrom(from: Int) { System.arraycopy(a, from, a, 0, size - from); size -= from }
    }
}
