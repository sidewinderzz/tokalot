package com.tokalot.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max

/**
 * A small network that has seen a lot of real swipes: for each moment of a swipe, how likely the finger is to be
 * writing each letter. [Reading.fit] turns that into how well a whole word explains the swipe, and [Glide] counts
 * it beside its own look at the path. It only ever re-scores words [Glide] found, so it can't type a non-word.
 *
 * The model (assets/keyboard/swipe.net.bin) is OpenSwipe's, trained and released by Destin Moss (youcoded.ai, 2026,
 * MIT) on FUTO's MIT-licensed swipes; this reader follows OpenSwipe's MIT-licensed engine/src/swipe_net.cpp. See
 * [Licenses]. It knows keys by where they are, not by name, so key size and number row make no difference.
 *
 * The file, all little-endian: "SKNN", u32s (version 1, data type 0 = f32, steps, features, key features, number of
 * convolutions, kernel, hidden size, recurrent layers, pointer size, then each convolution's channels), then the f32
 * weights in the order [parse] reads them.
 *
 * Pure Kotlin, no Android. Nothing in it changes after loading: any thread.
 */
class SwipeNet private constructor(
    private val steps: Int, private val kernel: Int, private val hidden: Int, private val pointer: Int,
    private val convs: List<Conv>, private val dirs: List<Dir>,
    private val a: FloatArray, private val aBias: FloatArray, private val b: FloatArray, private val bBias: FloatArray,
    private val w: FloatArray, private val wBias: Float, private val blank: FloatArray, private val blankBias: Float,
) {
    /** Weights are kept with the output index innermost, so the multiply-add loop runs several at a time. */
    private class Conv(val cin: Int, val cout: Int, val w: FloatArray, val bias: FloatArray)
    private class Dir(val wih: FloatArray, val whh: FloatArray, val bih: FloatArray, val bhh: FloatArray)

    /** The letters under a swipe, moment by moment: log-probabilities, [steps] rows of (no letter, then each key). */
    class Reading internal constructor(private val steps: Int, private val width: Int, private val lp: FloatArray, private val index: Map<Char, Int>) {
        /** The log-probability that the swipe writes [letters], over every way of spreading them along it. */
        fun fit(letters: String): Float {
            // A doubled letter is one stay on its key. Between letters the finger may be on none.
            val keys = IntArray(letters.length)
            var n = 0
            for (c in letters) {
                val k = index[c] ?: return WORST
                if (n == 0 || keys[n - 1] != k) keys[n++] = k
            }
            if (n == 0) return WORST
            val states = 2 * n + 1
            var now = FloatArray(states) { NONE }
            var then = FloatArray(states)
            now[0] = lp[0]
            now[1] = lp[1 + keys[0]]
            for (t in 1 until steps) {
                val row = t * width
                for (s in 0 until states) {
                    var v = now[s]
                    if (s >= 1) v = add(v, now[s - 1])
                    if (s % 2 == 1 && s >= 2) v = add(v, now[s - 2])
                    then[s] = if (v <= NONE) NONE else v + lp[row + if (s % 2 == 0) 0 else 1 + keys[s / 2]]
                }
                val x = now; now = then; then = x
            }
            return max(WORST, add(now[states - 1], now[states - 2]))
        }

        /** log(e^x + e^y) */
        private fun add(x: Float, y: Float): Float {
            val hi = max(x, y); val lo = if (x > y) y else x
            return if (lo <= NONE || hi - lo > 20f) hi else hi + ln1p(quickExp(lo - hi))
        }
    }

    /**
     * Reads a swipe: its first [count] points in pixels ([xs], [ys]) and when each was reached ([ts], ms), over keys
     * centred at [centers], [keyW] by [keyH] apart. Null when there's nothing to read.
     */
    fun read(xs: FloatArray, ys: FloatArray, ts: LongArray, count: Int, centers: Map<Char, FloatArray>, keyW: Float, keyH: Float): Reading? {
        if (count < 2 || centers.isEmpty() || keyW <= 0f || keyH <= 0f) return null
        // Everything is measured in key widths from the corner of the letters.
        val left = centers.values.minOf { it[0] } - keyW / 2
        val top = centers.values.minOf { it[1] } - keyH / 2
        val wide = (centers.values.maxOf { it[0] } + keyW / 2 - left) / keyW
        val high = (centers.values.maxOf { it[1] } + keyH / 2 - top) / keyW
        val px = FloatArray(steps); val py = FloatArray(steps)
        val feats = features(xs, ys, ts, count, left, top, keyW, wide, high, px, py)

        val chars = centers.keys.toCharArray()
        val keys = FloatArray(chars.size * KEY_FEATURES)
        for ((i, c) in chars.withIndex()) {
            val p = centers.getValue(c)
            keys[i * 4] = (p[0] - left) / keyW; keys[i * 4 + 1] = (p[1] - top) / keyW
            keys[i * 4 + 2] = 1f; keys[i * 4 + 3] = keyH / keyW
        }
        val lp = point(recur(convolve(feats)), px, py, keys, chars.size)
        return Reading(steps, chars.size + 1, lp, chars.withIndex().associate { it.value to it.index })
    }

    /** The swipe at [steps] evenly spaced places: where, which way and how fast. */
    private fun features(xs: FloatArray, ys: FloatArray, ts: LongArray, count: Int, left: Float, top: Float, keyW: Float,
                         wide: Float, high: Float, px: FloatArray, py: FloatArray): FloatArray {
        val x = DoubleArray(count) { (xs[it] - left).toDouble() / keyW }
        val y = DoubleArray(count) { (ys[it] - top).toDouble() / keyW }
        val along = DoubleArray(count)
        for (i in 1 until count) along[i] = along[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1])
        val total = along[count - 1]
        val out = FloatArray(steps * FEATURES)
        var i = 1
        var wasX = 0.0; var wasY = 0.0; var wasT = 0.0
        for (j in 0 until steps) {
            val target = total * j / (steps - 1)
            var nx = x[0]; var ny = y[0]; var nt = 0.0
            if (total < 1e-6) nt = (ts[count - 1] - ts[0]).toDouble() * j / (steps - 1)
            else if (j > 0) {
                while (i < count - 1 && along[i] < target) i++
                val d = along[i] - along[i - 1]
                val f = if (d > 0) (target - along[i - 1]) / d else 1.0
                nx = x[i - 1] + f * (x[i] - x[i - 1])
                ny = y[i - 1] + f * (y[i] - y[i - 1])
                nt = (ts[i - 1] - ts[0]) + f * (ts[i] - ts[i - 1])
            }
            val dx = if (j > 0) nx - wasX else 0.0; val dy = if (j > 0) ny - wasY else 0.0; val dt = if (j > 0) nt - wasT else 0.0
            px[j] = nx.toFloat(); py[j] = ny.toFloat()
            val at = j * FEATURES
            out[at] = (nx / wide).toFloat(); out[at + 1] = (ny / high).toFloat()
            out[at + 2] = dx.toFloat(); out[at + 3] = dy.toFloat()
            out[at + 4] = (ln1p(max(dt, 0.0)) / 4).toFloat()
            out[at + 5] = if (total >= 1e-6) j.toFloat() / (steps - 1) else 0f
            out[at + 6] = (hypot(dx, dy) / 2).toFloat()
            out[at + 7] = (ln1p(total) / 3).toFloat()
            wasX = nx; wasY = ny; wasT = nt
        }
        return out
    }

    private fun convolve(feats: FloatArray): FloatArray {
        var cur = feats
        for (c in convs) {
            val next = FloatArray(steps * c.cout)
            for (t in 0 until steps) {
                val o = t * c.cout
                c.bias.copyInto(next, o)
                for (k in 0 until kernel) {
                    val from = t + k - kernel / 2
                    if (from in 0 until steps) multiply(next, o, c.cout, cur, from * c.cin, c.cin, c.w, k * c.cin * c.cout)
                }
                for (i in o until o + c.cout) if (next[i] < 0f) next[i] = 0f
            }
            cur = next
        }
        return cur
    }

    /** The recurrent layers (GRU), each reading the swipe forwards and backwards. */
    private fun recur(input: FloatArray): FloatArray {
        val h = hidden
        var cur = input
        var width = input.size / steps
        val fromInput = FloatArray(3 * h); val fromLast = FloatArray(3 * h); val state = FloatArray(h)
        for (l in 0 until dirs.size / 2) {
            val out = FloatArray(steps * 2 * h)
            for (d in 0..1) {
                val dir = dirs[2 * l + d]
                state.fill(0f)
                for (s in 0 until steps) {
                    val t = if (d == 0) s else steps - 1 - s
                    dir.bih.copyInto(fromInput)
                    multiply(fromInput, 0, 3 * h, cur, t * width, width, dir.wih, 0)
                    dir.bhh.copyInto(fromLast)
                    multiply(fromLast, 0, 3 * h, state, 0, h, dir.whh, 0)
                    for (j in 0 until h) {
                        val reset = sigmoid(fromInput[j] + fromLast[j])
                        val keep = sigmoid(fromInput[h + j] + fromLast[h + j])
                        val fresh = tanh(fromInput[2 * h + j] + reset * fromLast[2 * h + j])
                        state[j] = (1f - keep) * fresh + keep * state[j]
                    }
                    state.copyInto(out, t * 2 * h + d * h)
                }
            }
            cur = out; width = 2 * h
        }
        return cur
    }

    /** Every moment scores every key, from where the finger is next to it. */
    private fun point(z: FloatArray, px: FloatArray, py: FloatArray, keys: FloatArray, count: Int): FloatArray {
        val p = pointer
        val lp = FloatArray(steps * (count + 1))
        val base = FloatArray(p)
        for (t in 0 until steps) {
            for (i in 0 until p) base[i] = aBias[i] + bBias[i]
            multiply(base, 0, p, z, t * 2 * hidden, 2 * hidden, a, 0)
            val row = t * (count + 1)
            var none = blankBias
            for (i in 0 until 2 * hidden) none += z[t * 2 * hidden + i] * blank[i]
            lp[row] = none
            for (k in 0 until count) {
                val dx = px[t] - keys[4 * k]; val dy = py[t] - keys[4 * k + 1]; val kw = keys[4 * k + 2]; val kh = keys[4 * k + 3]
                var sum = wBias
                for (i in 0 until p) sum += w[i] * tanh(base[i] + dx * b[i] + dy * b[p + i] + kw * b[2 * p + i] + kh * b[3 * p + i])
                lp[row + 1 + k] = sum
            }
            var top = none
            for (i in row..row + count) top = max(top, lp[i])
            var all = 0.0
            for (i in row..row + count) all += exp((lp[i] - top).toDouble())
            val norm = top + ln(all).toFloat()
            for (i in row..row + count) lp[i] -= norm
        }
        return lp
    }

    companion object {
        private const val FEATURES = 8
        private const val KEY_FEATURES = 4
        private const val NONE = -1e30f
        /** As badly as a word can fit: one impossible letter shouldn't outweigh everything else known about it. */
        const val WORST = -60f

        /**
         * e^x to about seven digits: 2^n times a short series for what's left. A swipe needs some 150,000 of these,
         * and the library's are many times slower on a phone.
         */
        internal fun quickExp(x: Float): Float {
            val v = if (x < -87f) -87f else if (x > 87f) 87f else x
            val n = (v * 1.442695f + 0.5f * (if (v < 0f) -1f else 1f)).toInt()
            val r = v - n * 0.6931472f
            val p = 1f + r * (1f + r * (0.5f + r * (1f / 6 + r * (1f / 24 + r * (1f / 120 + r * (1f / 720))))))
            return p * Float.fromBits((n + 127) shl 23)
        }

        private fun sigmoid(x: Float) = 1f / (1f + quickExp(-x))
        private fun tanh(x: Float) = 1f - 2f / (quickExp(2f * x) + 1f)

        /** Adds to [out], from [o], the [nIn] values of [x] from [at] times the weights from [from]. Four rows at a time: fewer trips to [out]. */
        private fun multiply(out: FloatArray, o: Int, nOut: Int, x: FloatArray, at: Int, nIn: Int, w: FloatArray, from: Int) {
            var i = 0
            while (i + 4 <= nIn) {
                val x0 = x[at + i]; val x1 = x[at + i + 1]; val x2 = x[at + i + 2]; val x3 = x[at + i + 3]
                val w0 = from + i * nOut; val w1 = w0 + nOut; val w2 = w1 + nOut; val w3 = w2 + nOut
                for (j in 0 until nOut) out[o + j] += x0 * w[w0 + j] + x1 * w[w1 + j] + x2 * w[w2 + j] + x3 * w[w3 + j]
                i += 4
            }
            while (i < nIn) {
                val v = x[at + i]; val r = from + i * nOut
                for (j in 0 until nOut) out[o + j] += v * w[r + j]
                i++
            }
        }

        /** The model in [bytes], or null when they aren't one (cut short, another version): swiping then goes on without it. */
        fun parse(bytes: ByteArray): SwipeNet? = runCatching {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (String(bytes, 0, 4, Charsets.US_ASCII) != "SKNN") return null
            b.position(4)
            val version = b.int; val type = b.int; val steps = b.int; val features = b.int; val keyFeatures = b.int
            val nConv = b.int; val kernel = b.int; val h = b.int; val layers = b.int; val p = b.int
            if (version != 1 || type != 0 || features != FEATURES || keyFeatures != KEY_FEATURES || steps !in 2..512 || nConv !in 0..8 ||
                kernel !in 1..15 || kernel % 2 == 0 || h !in 1..512 || layers !in 1..4 || p !in 1..256) return null
            val channels = IntArray(nConv) { b.int }
            if (channels.any { it !in 1..1024 }) return null
            fun floats(n: Int) = FloatArray(n).also { b.asFloatBuffer().get(it); b.position(b.position() + 4 * n) }
            /** [rows] outputs by [cols] inputs, turned so the outputs are innermost. */
            fun turned(rows: Int, cols: Int): FloatArray { val m = floats(rows * cols); return FloatArray(m.size) { m[it % rows * cols + it / rows] } }
            var cin = FEATURES
            val convs = channels.map { cout ->
                val raw = floats(cout * cin * kernel)
                val w = FloatArray(raw.size)
                for (o in 0 until cout) for (i in 0 until cin) for (k in 0 until kernel) w[(k * cin + i) * cout + o] = raw[(o * cin + i) * kernel + k]
                Conv(cin, cout, w, floats(cout)).also { cin = cout }
            }
            val into = cin
            val dirs = (0 until 2 * layers).map { d -> Dir(turned(3 * h, if (d < 2) into else 2 * h), turned(3 * h, h), floats(3 * h), floats(3 * h)) }
            val net = SwipeNet(steps, kernel, h, p, convs, dirs, turned(p, 2 * h), floats(p), turned(p, KEY_FEATURES), floats(p),
                floats(p), floats(1)[0], floats(2 * h), floats(1)[0])
            if (b.hasRemaining()) null else net
        }.getOrNull()
    }
}
