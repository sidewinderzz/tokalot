package com.tokalot.app

import kotlin.math.exp
import kotlin.math.ln

/**
 * The on-phone language model ([NextWordModel]) as the keyboard asks it things: "after these words, how much
 * more (or less) likely than usual is this word?".
 *
 * That "than usual" matters. The word list already says how common each word is; what the model adds is the
 * sentence. So its answer is given as a lift: the log of (how likely the word is here) over (how likely the model
 * finds it anywhere, [usual]). "buy" after "I need to" has a big lift, "by" a big drop, and a word that fits
 * no better or worse than ever gets 0. Words the model doesn't list (names, new words) get no opinion at all.
 *
 * States are kept for the last few contexts, so typing on in the same sentence costs one step per word.
 * Used under the keyboard's lock, one thread at a time.
 */
class SentenceModel(val net: NextWordModel, usualBytes: ByteArray?) {
    /** Per token: the natural log of how likely the model finds the word with no context at all. */
    private val usual: FloatArray? = usualBytes?.takeIf { it.size == net.size + 3 }?.let { b -> FloatArray(b.size) { -(b[it].toInt() and 0xff) / USUAL_STEP } }

    /**
     * Where the model stands after a context. Most keep only that and [logZ], from which any one word's
     * probability is quick to work out again ([NextWordModel.score]); the full list ([lp], about 95 kB) is kept
     * for the few contexts the bar asks for its likeliest words.
     */
    internal class Kept(val state: NextWordModel.State) {
        var logZ = Float.NaN
        var out: NextWordModel.Out? = null
        @Volatile var lp: FloatArray? = null
    }
    private val cache = object : LinkedHashMap<String, Kept>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Kept>?) = size > KEEP
    }
    /** The contexts that have their full list, oldest first. */
    private val withList = ArrayDeque<Kept>()

    companion object {
        /** [usual] is stored one byte a word: minus the log, times this. */
        const val USUAL_STEP = 8f
        /** The most words of a sentence that are read: older ones barely matter and typing a long one stays fast. */
        const val MAX_WORDS = 24
        /** A context at least this long may go on from where the model already stands in the same words (see [entry]). */
        const val CARRY = 12
        /**
         * How many contexts are kept (about 5 kB each). The second look at a sentence goes over the same few
         * words again as each new one is typed, in many readings: kept, a reading costs nothing the second time.
         */
        private const val KEEP = 1024
        /** How many of the kept contexts keep their full list of next-word scores (about 95 kB each). */
        private const val KEEP_SCORES = 16

        /**
         * The words of the sentence that ends [before] (the text before the word being typed), oldest first:
         * everything since the last full stop, question mark, exclamation mark or line break.
         */
        fun sentence(before: CharSequence?): List<String> = spans(before).map { it.word }

        /** A word of the sentence and where it sits in the text it was cut from. */
        class Span(val word: String, val start: Int, val end: Int)

        /** The words of the sentence the end of [before] is in, with their places in [before]. */
        fun spans(before: CharSequence?): List<Span> {
            val t = before ?: return emptyList()
            var end = t.length
            while (end > 0 && t[end - 1] == ' ') end--
            var start = end
            while (start > 0) {
                val c = t[start - 1]
                if (c == '\n' || c == '!' || c == '?') break
                // A full stop ends the sentence unless it sits inside a word or number ("3.5", "e.g.x").
                if (c == '.' && (start == end || !t[start].isLetterOrDigit())) break
                start--
            }
            val out = ArrayList<Span>()
            var from = -1
            for (i in start..end) {
                val c = if (i < end) t[i] else ' '
                if (c.isLetterOrDigit() || c == '\'' || c == '’') { if (from < 0) from = i }
                else if (from >= 0) { out += Span(t.subSequence(from, i).toString(), from, i); from = -1 }
            }
            return out
        }

        /** [text] cut into words: letters, digits and apostrophes; anything else parts them. */
        fun words(text: CharSequence): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            for (c in text) {
                if (c.isLetterOrDigit() || c == '\'' || c == '’') sb.append(c)
                else if (sb.isNotEmpty()) { out += sb.toString(); sb.setLength(0) }
            }
            if (sb.isNotEmpty()) out += sb.toString()
            return if (out.size > MAX_WORDS) out.subList(out.size - MAX_WORDS, out.size) else out
        }
    }

    /** What the model expects after [context] (the sentence so far, oldest word first; empty at its start). */
    fun after(context: List<String>): NextWords = after(context, true)

    /** [remember]: a context being typed, which a long sentence goes on from (see [entry]); not one only tried. */
    private fun after(context: List<String>, remember: Boolean): NextWords {
        val ctx = if (context.size > MAX_WORDS) context.subList(context.size - MAX_WORDS, context.size) else context
        val keys = ctx.map { KeyboardWords.key(it) }
        val e = entry(ctx, keys, keys.size)
        if (remember && keys.size >= CARRY) latest = Latest(keys, e)
        if (e.logZ.isNaN()) { e.out = net.out(e.state); list(e); scored++ }
        return NextWords(this, e, keys)
    }

    /** Every word's log probability after [e]'s context, kept for the newest few (a new list each time: a reader may still hold an old one). */
    private fun listed(e: Kept): FloatArray = e.lp ?: list(e)

    private fun list(e: Kept): FloatArray {
        val lp = FloatArray(net.tokens)
        val logZ = net.scores(e.state, lp)
        for (t in lp.indices) lp[t] -= logZ
        e.logZ = logZ
        e.lp = lp
        withList.addLast(e)
        while (withList.size > KEEP_SCORES) withList.removeFirst().lp = null
        return lp
    }

    /** The last long context worked out: its words (as keys) and where the model stood after them. */
    private class Latest(val keys: List<String>, val kept: Kept)
    private var latest: Latest? = null
    /** How many words the model has read in all: what a long sentence costs shows here (see the tests). */
    var steps = 0
        private set
    /** How many times the scores for every next word were worked out: the costly part of a step. */
    var scored = 0
        private set

    /** The model after the first [n] of [ctx] ([keys]: the same words as keys). */
    private fun entry(ctx: List<String>, keys: List<String>, n: Int): Kept {
        val key = if (n == keys.size) keys.joinToString(" ") else keys.subList(0, n).joinToString(" ")
        cache[key]?.let { return it }
        // A long sentence slides through the window: its oldest word drops off the front as a new one arrives, so
        // nothing kept starts where this context starts. The model already stands at the end of those same words,
        // having read more of the sentence before them: it goes on from there, not back to the start.
        latest?.let { l ->
            if (n >= CARRY && endsWith(l.keys, keys, n)) return l.kept.also { cache[key] = it }
        }
        val state = if (n == 0) net.start() else entry(ctx, keys, n - 1).state.copy().also { net.step(it, net.token(ctx[n - 1])); steps++ }
        return Kept(state).also { cache[key] = it }
    }

    /** [all] ends with the first [n] of [keys]. */
    private fun endsWith(all: List<String>, keys: List<String>, n: Int): Boolean {
        val from = all.size - n
        if (from < 0) return false
        for (i in 0 until n) if (all[from + i] != keys[i]) return false
        return true
    }

    /**
     * The model's opinion after one context ([keys]). Single words are read from it from any thread; the
     * likeliest words ([top], [topBy]) and [then] go through the model, under the keyboard's lock.
     */
    class NextWords internal constructor(private val model: SentenceModel, private val kept: Kept, private val keys: List<String>) {
        /** The natural-log probability of token [t] coming next. */
        private fun at(t: Int): Float = kept.lp?.get(t) ?: (model.net.score(t, kept.out!!) - kept.logZ)

        /** The natural-log probability of [word] coming next, or null when the model doesn't list it. */
        fun logProb(word: String): Float? {
            val t = model.net.token(word)
            return if (t == NextWordModel.UNK) null else at(t)
        }

        /**
         * How much likelier than usual [word] is here, in natural-log units (0.7 is twice as likely, -0.7 half),
         * or null when the model doesn't list it.
         */
        fun lift(word: String): Float? {
            val t = model.net.token(word)
            if (t == NextWordModel.UNK) return null
            val u = model.usual ?: return null
            return at(t) - u[t]
        }

        /** The natural-log probability that the sentence ends here. */
        fun endLogProb(): Float = at(NextWordModel.EOS)

        /** The [n] likeliest next words, as the model spells them (lower case, no apostrophes). */
        fun top(n: Int): List<String> = model.net.top(model.listed(kept), n)

        /** The [n] best next words by likelihood less [cost] (infinity leaves a word out), best first. */
        fun topBy(n: Int, cost: (String) -> Float): List<String> = model.net.topBy(model.listed(kept), n, cost)

        /** What the model expects once [word] has come next too (kept like any other context, so asked again it costs nothing). */
        fun then(word: String): NextWords = model.after(keys + KeyboardWords.key(word), false)
    }

    /**
     * Works out [usual] by letting the model write [contexts] words of its own and averaging what it expects
     * next along the way. Run once when the model file changes (see the test bench); the result ships as
     * assets/keyboard/en.nwp.usual.
     */
    fun measureUsual(contexts: Int, seed: Long): ByteArray {
        val rnd = java.util.Random(seed)
        val n = net.size + 3
        val sum = DoubleArray(n)
        var state = net.start()
        var len = 0
        val lp = FloatArray(n)
        repeat(contexts) {
            net.logProbs(state, lp)
            var r = rnd.nextDouble()
            var pick = n - 1
            for (t in 0 until n) { val p = exp(lp[t].toDouble()); sum[t] += p; if (r >= 0) { r -= p; if (r < 0) pick = t } }
            len++
            if (pick == NextWordModel.EOS || len >= 30) { state = net.start(); len = 0 } else net.step(state, pick)
        }
        return ByteArray(n) { t -> (-ln(sum[t] / contexts + 1e-12) * USUAL_STEP).toInt().coerceIn(0, 255).toByte() }
    }
}
