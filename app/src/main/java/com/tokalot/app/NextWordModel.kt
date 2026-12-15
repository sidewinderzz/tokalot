package com.tokalot.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * A small neural language model that runs on the phone: it reads the sentence so far and says how likely every
 * word is to come next. The keyboard uses it to rank what was probably meant ([Autocorrect]), to notice that an
 * earlier word was wrong once the next words are in ([SentenceCheck]) and for next-word suggestions.
 *
 * The model is one LSTM layer (1,024 units squeezed to 128, word vectors shared with the output) with 8-bit
 * weights, about 4.7 MB for 23,775 English words, in assets/keyboard/en.nwp.bin. It was trained and released by
 * Destin Moss (youcoded.ai, 2026) for the OpenSwipe keyboard on FineWeb and Tatoeba text; this reader follows
 * OpenSwipe's MIT-licensed engine/src/nwp_model.cpp. See [Licenses]. Nothing here is from Google.
 *
 * The file's layout, all little-endian: "SWKBNWP1", six u32 (version 1, data type 1 = int8, vocabulary V, vector
 * size D, hidden size H, bytes of the word list), two f32 (blend weight, unknown-word offset), the words (one per
 * line, padded to 16 bytes), then the word vectors (V×D), the output bias (V f32), the input weights (4H×D), the
 * recurrent weights (4H×D), the gate bias (4H f32), the projection (D×H) and an FNV-1a checksum. An int8 matrix is
 * its rows (padded to 16 bytes) followed by one f32 scale per row.
 *
 * Words are lower case with apostrophes left out ("dont", "youre"), the same as [KeyboardWords.key], so "its"
 * and "it's" are one word to the model.
 *
 * Pure Kotlin, no Android. One instance is used from one thread at a time (the keyboard's suggestion thread).
 */
class NextWordModel private constructor(
    private val vocab: Int, private val dim: Int, private val hidden: Int,
    private val words: Array<String>,
    private val emb: ByteArray, private val embScale: FloatArray, private val outBias: FloatArray,
    private val wih: ByteArray, private val wihScale: FloatArray,
    private val whh: ByteArray, private val whhScale: FloatArray, private val bias: FloatArray,
    private val proj: ByteArray, private val projScale: FloatArray,
) {
    private val ids = HashMap<String, Int>(words.size * 2).also { m -> words.forEachIndexed { i, w -> m[w] = i + 3 } }
    private val gates = FloatArray(4 * hidden)
    private val full = FloatArray(hidden)
    private val xq = IntArray(maxOf(dim, hidden))

    /** What the model remembers of the sentence so far. */
    class State(val h: FloatArray, val c: FloatArray) {
        fun copy() = State(h.copyOf(), c.copyOf())
    }

    val size get() = vocab - 3

    companion object {
        const val UNK = 0
        const val BOS = 1
        const val EOS = 2
        private const val HEADER = 40
        private fun pad16(n: Int) = (n + 15) and 15.inv()

        /** The model in [bytes], or null when they aren't one (cut short, damaged, another version). */
        fun parse(bytes: ByteArray): NextWordModel? = runCatching {
            if (bytes.size < HEADER + 8 || String(bytes, 0, 8, Charsets.US_ASCII) != "SWKBNWP1") return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val version = b.getInt(8); val dtype = b.getInt(12)
            val v = b.getInt(16); val d = b.getInt(20); val h = b.getInt(24); val wordBytes = b.getInt(28)
            if (version != 1 || dtype != 1 || v < 4 || v > 262144 || d <= 0 || d > 1024 || h <= 0 || h > 2048 || wordBytes < 0) return null
            fun mat(rows: Int, cols: Int) = pad16(rows * cols) + rows * 4
            var at = HEADER + pad16(wordBytes)
            val embAt = at; at += mat(v, d)
            val outBiasAt = at; at += v * 4
            val wihAt = at; at += mat(4 * h, d)
            val whhAt = at; at += mat(4 * h, d)
            val biasAt = at; at += 4 * h * 4
            val projAt = at; at += mat(d, h)
            if (at + 8 != bytes.size) return null
            var sum = -0x340d631b7bdddcdbL          // FNV-1a 64 offset basis
            for (i in 0 until at) sum = (sum xor (bytes[i].toLong() and 0xff)) * 0x100000001b3L
            if (sum != b.getLong(at)) return null
            var used = wordBytes
            while (used > 0 && bytes[HEADER + used - 1] == 0.toByte()) used--
            val words = String(bytes, HEADER, used, Charsets.UTF_8).split('\n').toTypedArray()
            if (words.size != v - 3) return null
            fun floats(from: Int, n: Int) = FloatArray(n) { b.getFloat(from + 4 * it) }
            fun rows(from: Int, r: Int, c: Int) = bytes.copyOfRange(from, from + r * c)
            fun scales(from: Int, r: Int, c: Int) = floats(from + pad16(r * c), r)
            NextWordModel(
                v, d, h, words,
                rows(embAt, v, d), scales(embAt, v, d), floats(outBiasAt, v),
                rows(wihAt, 4 * h, d), scales(wihAt, 4 * h, d),
                rows(whhAt, 4 * h, d), scales(whhAt, 4 * h, d), floats(biasAt, 4 * h),
                rows(projAt, d, h), scales(projAt, d, h),
            )
        }.getOrNull()

        private fun sigmoid(v: Float) = 1f / (1f + exp(-v))
    }

    /** The model's number for [word] (any capitals, apostrophes or not), or [UNK]. */
    fun token(word: String): Int = ids[KeyboardWords.key(word)] ?: UNK

    fun knows(word: String) = token(word) != UNK

    /** The word of token [t] (3 and up), in lower case without apostrophes. */
    fun word(t: Int) = words[t - 3]

    /** Nothing read yet: the start of a sentence. */
    fun start(): State = State(FloatArray(dim), FloatArray(hidden)).also { step(it, BOS) }

    /** Reads one more word. */
    fun step(s: State, token: Int) {
        if (token < 0 || token >= vocab) return
        // The word vector is whole numbers already, with its own scale.
        val row = token * dim
        for (i in 0 until dim) xq[i] = emb[row + i].toInt()
        dot(wih, wihScale, xq, embScale[token], gates, 4 * hidden, dim, false)
        val hs = quantize(s.h, dim)
        dot(whh, whhScale, xq, hs, gates, 4 * hidden, dim, true)
        val c = s.c
        for (j in 0 until hidden) {
            val i = sigmoid(gates[j] + bias[j])
            val f = sigmoid(gates[hidden + j] + bias[hidden + j])
            val g = tanh(gates[2 * hidden + j] + bias[2 * hidden + j])
            val o = sigmoid(gates[3 * hidden + j] + bias[3 * hidden + j])
            c[j] = f * c[j] + i * g
            full[j] = o * tanh(c[j])
        }
        val fs = quantize(full, hidden)
        dot(proj, projScale, xq, fs, s.h, dim, hidden, false)
    }

    /** How likely each word is to come next, as natural-log probabilities indexed by token. */
    fun logProbs(s: State, out: FloatArray = FloatArray(vocab)): FloatArray {
        val logZ = scores(s, out)
        for (t in 0 until vocab) out[t] -= logZ
        return out
    }

    /**
     * Every word's score after [s], in [out], before they are made probabilities; returns what is taken off a
     * score to make it one (the log of all of them, exponentiated and summed). The costly part of the model: a pass
     * over the whole vocabulary.
     */
    fun scores(s: State, out: FloatArray): Float {
        val hs = quantize(s.h, dim)
        dot(emb, embScale, xq, hs, out, vocab, dim, false)
        var best = Float.NEGATIVE_INFINITY
        for (t in 0 until vocab) { out[t] += outBias[t]; if (out[t] > best) best = out[t] }
        var sum = 0.0
        for (t in 0 until vocab) sum += exp((out[t] - best).toDouble())
        return best + ln(sum).toFloat()
    }

    /** What [s] says, rounded the way the model reads it, kept apart so one word's [score] can be had later. */
    class Out internal constructor(val q: IntArray, val scale: Float)
    fun out(s: State): Out { val hs = quantize(s.h, dim); return Out(xq.copyOf(dim), hs) }

    /** The score of token [t] after the state [o] came from, worked out exactly as [scores] does: one row, not the whole vocabulary. Safe from any thread. */
    fun score(t: Int, o: Out): Float {
        val x = o.q
        var acc = 0
        var at = t * dim
        var c = 0
        val end = at + dim
        while (at + 3 < end) {
            acc += emb[at] * x[c] + emb[at + 1] * x[c + 1] + emb[at + 2] * x[c + 2] + emb[at + 3] * x[c + 3]
            at += 4; c += 4
        }
        while (at < end) { acc += emb[at] * x[c]; at++; c++ }
        val v = acc * (embScale[t] * o.scale)
        return v + outBias[t]
    }

    /** How many tokens there are, the three marks included. */
    val tokens get() = vocab

    /** The [n] likeliest next words (never the unknown or end marks). */
    fun top(lp: FloatArray, n: Int): List<String> {
        val best = IntArray(n) { -1 }
        for (t in 3 until vocab) {
            var i = n - 1
            if (best[i] >= 0 && lp[best[i]] >= lp[t]) continue
            while (i > 0 && (best[i - 1] < 0 || lp[best[i - 1]] < lp[t])) { best[i] = best[i - 1]; i-- }
            best[i] = t
        }
        return best.filter { it >= 0 }.map { word(it) }
    }

    /**
     * The [n] best next words by likelihood less [cost] of the word (a cost of infinity leaves it out), best first.
     * [cost] is never negative, so most words are passed over on their likelihood alone.
     */
    fun topBy(lp: FloatArray, n: Int, cost: (String) -> Float): List<String> {
        val best = IntArray(n) { -1 }
        val score = FloatArray(n)
        for (t in 3 until vocab) {
            var i = n - 1
            if (best[i] >= 0 && score[i] >= lp[t]) continue
            val s = lp[t] - cost(word(t))
            if (s == Float.NEGATIVE_INFINITY || best[i] >= 0 && score[i] >= s) continue
            while (i > 0 && (best[i - 1] < 0 || score[i - 1] < s)) { best[i] = best[i - 1]; score[i] = score[i - 1]; i-- }
            best[i] = t; score[i] = s
        }
        return best.filter { it >= 0 }.map { word(it) }
    }

    // out[r] (+)= scale[r] * xs * sum of q[r][c] * x[c], in whole numbers (127 × 8191 × 2048 columns fits an Int).
    private fun dot(q: ByteArray, scale: FloatArray, x: IntArray, xs: Float, out: FloatArray, rows: Int, cols: Int, add: Boolean) {
        var at = 0
        for (r in 0 until rows) {
            var acc = 0
            var c = 0
            val end = at + cols
            while (at + 3 < end) {
                acc += q[at] * x[c] + q[at + 1] * x[c + 1] + q[at + 2] * x[c + 2] + q[at + 3] * x[c + 3]
                at += 4; c += 4
            }
            while (at < end) { acc += q[at] * x[c]; at++; c++ }
            val v = acc * (scale[r] * xs)
            out[r] = if (add) out[r] + v else v
        }
    }

    /** Rounds [x] into [xq] as whole numbers up to ±8191; returns what turns them back. */
    private fun quantize(x: FloatArray, n: Int): Float {
        var peak = 0f
        for (i in 0 until n) { val a = abs(x[i]); if (a > peak) peak = a }
        if (peak == 0f) { for (i in 0 until n) xq[i] = 0; return 1f }
        val mul = 8191f / peak
        for (i in 0 until n) xq[i] = (x[i] * mul).roundToInt()
        return peak / 8191f
    }
}
