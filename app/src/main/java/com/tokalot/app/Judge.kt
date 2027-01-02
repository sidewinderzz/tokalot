package com.tokalot.app

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * A small neural network that judges a change the keyboard wants to make, before it is made: "ai" into "air" at
 * space, or an earlier word changed by the look back. Today's engine still finds the change; the judge only says
 * whether it is likely to be what was meant, and a change it doesn't believe is left out (the words stay on the bar).
 *
 * It reads a few dozen numbers about the change ([features]): which part of the engine proposed it, how common both
 * words are, how much likelier the sentence model finds the new word before and after it, how far apart they are
 * in letters and in where the taps landed, and marks such as an abbreviation's letters or a texting short form.
 * Trained in tools/keyboard/net on proposals the realistic typing bench collects (label: was the change right),
 * over sentences sampled from the sentence model, never over the bench's own test sets.
 *
 * The weights are a small text file (assets/keyboard/judge.txt). Pure Kotlin, a few microseconds a change.
 */
class Judge(private val words: KeyboardWords, private val model: SentenceModel?, private val w: Weights) {

    enum class Source { SPACE, CHECK, DECODER }

    /** The trained network: [IN] inputs, one hidden layer of tanh, one output (logit of "the change is right"). */
    class Weights(val w1: Array<FloatArray>, val b1: FloatArray, val w2: FloatArray, val b2: Float, val mean: FloatArray, val sd: FloatArray) {
        companion object {
            /** "IN H" on the first line, then mean, sd, H rows of w1, b1, w2, b2: numbers separated by spaces. */
            fun parse(text: String): Weights? = runCatching {
                val nums = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }
                    .flatMap { it.trim().split(Regex("\\s+")).asSequence() }.map { it.toFloat() }.toList()
                var i = 0
                fun take(n: Int) = FloatArray(n) { nums[i++] }
                val inN = nums[i++].toInt(); val h = nums[i++].toInt()
                require(inN == IN)
                val mean = take(inN); val sd = take(inN)
                val w1 = Array(h) { take(inN) }
                val b1 = take(h); val w2 = take(h); val b2 = nums[i++]
                require(i == nums.size)
                Weights(w1, b1, w2, b2, mean, sd)
            }.getOrNull()
        }
    }

    /** Lowers or raises how sure the judge must be (log-odds added to the threshold), e.g. from Strength. */
    var bias = VETO_BIAS

    /**
     * How likely (0 to 1) that changing [from] into [to] is right. [left]: the words before (as typed or fixed),
     * [right]: up to 3 words after it (for the look back), [ended]: the sentence ends after [right].
     * [xs]/[ys]: where the letters of [from] were tapped, in key widths, if known.
     */
    fun p(source: Source, left: List<String>, from: String, to: String, right: List<String> = emptyList(), ended: Boolean = false,
          xs: FloatArray? = null, ys: FloatArray? = null): Float {
        val f = features(source, left, from, to, right, ended, xs, ys)
        var z = w.b2
        for (j in w.w1.indices) {
            var a = w.b1[j]
            val row = w.w1[j]
            for (i in 0 until IN) a += row[i] * (f[i] - w.mean[i]) / w.sd[i]
            z += w.w2[j] * tanh(a)
        }
        return (1.0 / (1.0 + exp(-(z - bias).toDouble()))).toFloat()
    }

    /** Whether the change may go in. */
    fun ok(source: Source, left: List<String>, from: String, to: String, right: List<String> = emptyList(), ended: Boolean = false,
           xs: FloatArray? = null, ys: FloatArray? = null): Boolean =
        p(source, left, from, to, right, ended, xs, ys) >= THRESHOLD

    fun features(source: Source, left: List<String>, from: String, to: String, right: List<String>, ended: Boolean,
                 xs: FloatArray?, ys: FloatArray?): FloatArray {
        val f = FloatArray(IN)
        f[source.ordinal] = 1f
        val lf = from.lowercase(); val lt = to.lowercase()
        f[3] = from.length / 10f; f[4] = to.length / 10f
        val pf = max(words.probOf(from), words.probOf(lf))
        val pt = max(words.probOf(to), words.probOf(lt))
        f[5] = if (pf >= 0) 1f else 0f
        f[6] = max(pf, 0) / 255f
        f[7] = max(pt, 0) / 255f
        val m = model
        val ctx = left.takeLast(8).map { it.lowercase() }
        val n = m?.after(ctx)
        val toWords = lt.split(' ')
        val fromWords = lf.split(' ')
        val lpt = n?.let { seqLp(it, toWords) } ?: UNKNOWN
        val lpf = n?.let { seqLp(it, fromWords) } ?: UNKNOWN
        f[8] = lpt / 10f; f[9] = lpf / 10f
        f[10] = if (n != null && fromWords.any { n.logProb(it) == null }) 1f else 0f
        f[11] = (lpt - lpf) / 10f
        // What the words after say: how likely they are after each reading.
        if (m != null && (right.isNotEmpty() || ended)) {
            val r = right.take(3).map { it.lowercase() }
            f[12] = (follow(m, ctx + toWords, r, ended) - follow(m, ctx + fromWords, r, ended)) / 10f
        }
        f[13] = min(lev(lf.replace("'", ""), lt.replace("'", "")), 5) / 5f
        f[14] = if (from.equals(to, ignoreCase = true)) 1f else 0f
        f[15] = if (lf.replace("'", "") == lt.replace("'", "") && lf != lt) 1f else 0f
        f[16] = if (from.split(' ').any { isAbbreviationLetters(it) }) 1f else 0f
        f[17] = if (fromWords.any { it in Autocorrect.SHORTHAND }) 1f else 0f
        f[18] = (toWords.size - fromWords.size).toFloat()
        if (xs != null && ys != null && xs.size == from.length && xs.none { it.isNaN() }) {
            f[19] = tapFit(lf, xs, ys); f[20] = tapFit(lt, xs, ys); f[21] = 1f
        }
        f[22] = min(right.size, 3) / 3f
        f[23] = if (from.drop(1).any { it.isUpperCase() }) 1f else 0f
        f[24] = if (left.isEmpty()) 1f else 0f
        f[25] = if (ended) 1f else 0f
        f[26] = (n?.logProb(lt.substringBefore(' '))?.let { lp -> lp - (n.top(1).firstOrNull()?.let { n.logProb(it) } ?: lp) } ?: UNKNOWN) / 10f
        return f
    }

    private fun isAbbreviationLetters(t: String): Boolean {
        if (t.length !in 2..Autocorrect.ABBR_MAX || !t.all { it.isLetter() }) return false
        val forms = words.formsOf(KeyboardWords.key(t))
        if (forms.any { words.form(it) == t.lowercase() }) return false
        return forms.any { val f = words.form(it); f.length == t.length && f.all { c -> c.isUpperCase() } }
    }

    private fun seqLp(n: SentenceModel.NextWords, ws: List<String>): Float {
        var s = 0f; var cur = n
        for ((i, x) in ws.withIndex()) {
            s += cur.logProb(x) ?: UNKNOWN
            if (i < ws.size - 1) cur = cur.then(x)
        }
        return s
    }

    private fun follow(m: SentenceModel, ctx: List<String>, r: List<String>, ended: Boolean): Float {
        var s = 0f
        var c = ctx.takeLast(8)
        for (x in r) { s += m.after(c).logProb(x) ?: UNKNOWN; c = (c + x).takeLast(8) }
        if (ended) s += m.after(c).endLogProb()
        return s
    }

    /** How well taps at [xs],[ys] fit the letters of [word] (letter by letter if the same length, else 0). */
    private fun tapFit(word: String, xs: FloatArray, ys: FloatArray): Float {
        if (word.length != xs.size) return 0.5f
        var d = 0f
        for (i in word.indices) {
            val c = Qwerty.centers[word[i]] ?: return 0.5f
            d += sqrt((xs[i] - c[0]) * (xs[i] - c[0]) + (ys[i] - c[1]) * (ys[i] - c[1]))
        }
        return min(d / word.length, 3f) / 3f
    }

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val t = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = t
            }
        }
        return d[b.length]
    }

    companion object {
        const val IN = 27
        /** At or above this the change goes in. */
        var THRESHOLD = 0.5f
        /** The judge only stops a change it is quite sure is wrong (log-odds below -3, about 1 in 20): what the bench liked best. */
        const val VETO_BIAS = -3f
        private const val UNKNOWN = -20f

        fun load(words: KeyboardWords, model: SentenceModel?, text: String?): Judge? =
            text?.let { Weights.parse(it) }?.let { Judge(words, model, it) }

    }
}
