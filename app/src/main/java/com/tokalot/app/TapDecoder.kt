package com.tokalot.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Reads the last few words again as one stream of taps, the way swipe typing reads one stroke.
 *
 * Typing goes in a tap at a time, and each tap is taken at its word: this key is a letter, that one is the space
 * bar, the word ends here. Fast thumbs don't type that way. A tap meant for b lands on the space bar and a word
 * is cut in two ("a solutely"); a tap meant for the space bar lands on b and two words run together
 * ("thebdoctors"); and each half is then judged alone, as a word nobody meant.
 *
 * So once a word is finished, the taps of the last [WINDOW] words are laid out in a row, the space bar's taps
 * among them, and every way of reading that row is tried at once: each space may have been the letter above it
 * (or nothing at all), each c, v, b, n or m inside a word that isn't one may have been the space, and each
 * stretch between two spaces is any word the taps could have been ([Autocorrect.fuzzy]: where each finger
 * landed, measured against the keys as this user hits them). A reading costs what its slips cost, and earns how
 * well its words follow each other and the sentence so far ([SentenceModel]). The best one is compared with
 * what stands in the text; when it is better by [sure], the text is changed.
 *
 * Plain Kotlin, no Android: tested in SmartAutocorrectTest.
 */
class TapDecoder(private val words: KeyboardWords, private val model: SentenceModel, private val ac: Autocorrect) {
    /**
     * One word as it was tapped ([typed], taps at [xs], [ys] in key widths and rows, null or NaN where not
     * known), what stands in the text for it ([shown]), and where the tap on the space bar that ended it landed.
     */
    class Piece(val typed: String, val shown: String, val xs: FloatArray? = null, val ys: FloatArray? = null, val endX: Float = Float.NaN, val endY: Float = Float.NaN)

    /** The pieces [first]..[last] read better as [to] than as [from], what stands there now. */
    class Reading(val first: Int, val last: Int, val from: String, val to: String, val gain: Float, val sure: Boolean, val why: String)

    /** How much better a reading must be for the text to be changed. */
    var sure = SURE
    /** Words never changed: the user's own, and ones whose fix they undid. Lower case. */
    var keep: (String) -> Boolean = { false }
    /** For the test bench. */
    var trace: ((String) -> Unit)? = null
    var tFuzzy = 0L
    /** For the bench: how many times the sentence model was stepped. */
    var lmCalls = 0
    /**
     * The word list and the model are shared with the typing thread. They are only touched while holding this,
     * and it is let go between steps, so a key never waits for a whole reading.
     */
    var lock: Any = Any()
    /** Asked between steps: true when the text has moved on and the reading is no longer wanted. */
    var stop: () -> Boolean = { false }
    /** True while a key press is waiting for [lock]: the next step holds off (briefly) so the key goes first. */
    var busy: () -> Boolean = { false }
    private inline fun <T> held(f: () -> T): T {
        giveWay(busy)
        return synchronized(lock) { val t = System.nanoTime(); try { f() } finally { longestHold = max(longestHold, System.nanoTime() - t) } }
    }
    /** The longest the lock was held for one step, in nanoseconds (for the bench). */
    var longestHold = 0L

    companion object {
        /** Waits, a few milliseconds at most, while [busy]: a monitor isn't fair, and a reader that lets go and takes it straight back can keep a key press waiting. */
        fun giveWay(busy: () -> Boolean) { var n = 0; while (n++ < 40 && busy()) Thread.sleep(1) }

        const val SURE = 6.5f
        /** How many words back are read again. */
        const val WINDOW = 4
        /** What one whole slip costs against the sentence's log probability (as in [SentenceCheck]). */
        private const val EDIT = 3.0f
        /** Readings kept at each step. */
        private const val BEAM = 8
        /** How far behind the best reading of the same taps one may be and still be read on (4 changed nothing in the bench either). */
        private const val PRUNE = 6f
        /** Readings kept where a piece was cut in two. */
        private const val INNER_BEAM = 4
        /** Words tried for one stretch of taps. */
        private const val TRIES = 8
        /** A word no list knows, where it stands: this, and one more for each letter (a long one is less likely a word). */
        private const val UNKNOWN = -12f
        private const val PER_LETTER = 1.3f
        /** Where everything a reading changes is no word as it stands, it has this much less to prove: there is little to lose. */
        private const val NO_WORD = 2f
        /** A space bar tap that was no key at all. */
        private const val STRAY = 1.3f
        /** A space bar tap that was a letter, or a letter tap that was the space bar, where the spot isn't known. */
        private const val BLIND = 0.7f
        /** A word found by joining or splitting must be at least this common. */
        private const val COMMON = 100
        private const val SPACE_ROW = 3f
        /** What each change in a reading must be worth by itself. */
        private const val EACH = 4f
        /** Words this short may have every letter a key off; how far that search reaches, and how common the word found must be. */
        private const val SHORT = 3
        /**
         * The letters that are words by themselves: "a", "I", and "u" for "you" in a text. Typed alone, each is left as it
         * is and isn't taken for part of a word split by a space. ("r" and "k" are kept as typed by [Autocorrect.SHORTHAND]
         * but may still be a letter of a split word: "the I k" is "ink".)
         */
        private val WORD_LETTERS = setOf("a", "i", "u")
        private const val BOTH = 1.7f
        private const val BOTH_PROB = 140
        private const val JOINED = 1.3f
        /** A space that wasn't typed at all, between two words run together ("ifthe"). */
        private const val MISSED = 1.3f
        /** The most a letter by itself costs read as a two-letter word ("t" for "to"). */
        private const val LONE = 1.0f
        /** The longest word read between two cuts in one piece. */
        private const val MIDDLE = 4
        /** How common a word found by splitting or joining must be: short ones very ([COMMON] and more), long ones less so ("funniest"). */
        fun splitCommon(length: Int) = when { length <= 2 -> 140; length <= 4 -> COMMON; else -> 60 }
    }

    private class Tap(val c: Char, val x: Float, val y: Float, val piece: Int)
    private class Cand(val form: String, val lower: String, val cost: Float, val prob: Int)
    /** A stretch of taps up to [end], read as one of [cands]; the next stretch starts [gap] taps on (past the space, or straight on where no space was typed). */
    private class Edge(val end: Int, val cands: List<Cand>, val extra: Float, val caseFrom: String, val piece: Int, val closes: Int, val gap: Int = 1)
    /** Where a piece that is no word may be two: the first word stops at [stop], the next starts at [resume] (one tap on when the letter there was the space bar). */
    private class Cut(val stop: Int, val resume: Int, val cost: Float)
    /** A word of a reading: what it cost to read the taps that way, and the pieces it [closes] (the last one, or -1 inside a split). */
    private class Item(val word: String, val lower: String, val prob: Int, val local: Float, val piece: Int, val closes: Int)
    private inner class Hyp(val parent: Hyp?, val item: Item?, val score: Float, private val before: List<String>) {
        val word get() = item?.word ?: ""
        val lower get() = item?.lower ?: ""
        fun items(): List<Item> { val out = ArrayList<Item>(); var h: Hyp? = this; while (h?.parent != null) { out += h.item!!; h = h.parent }; out.reverse(); return out }
        // Through the model's own memory of sentences: the next reading starts with most of the same words.
        val lm: SentenceModel.NextWords by lazy { lmCalls++; held { model.after(before + list().map { it.lowercase() }) } }
        fun list(): List<String> { val out = ArrayList<String>(); var h: Hyp? = this; while (h?.parent != null) { out += h.word; h = h.parent }; out.reverse(); return out }
        fun key(): String { val sb = StringBuilder(); var h: Hyp? = this; while (h?.parent != null) { sb.append(h.lower).append(' '); h = h.parent }; return sb.toString() }
    }

    private val cache = object : LinkedHashMap<String, List<Cand>>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<Cand>>?) = size > 1024
    }

    /**
     * The best reading of [pieces] (the last words typed, oldest first, each followed by a space; no punctuation
     * between them) after the sentence so far, [before], when it beats what is shown by [sure]. The last piece
     * has nothing after it yet, so by itself it is left to autocorrect: it only changes by joining or splitting.
     */
    fun decode(before: List<String>, pieces: List<Piece>): Reading? {
        if (pieces.isEmpty()) return null
        val n = pieces.size
        // Flatten: every letter tap, and the space bar's tap after each piece but the last.
        val taps = ArrayList<Tap>()
        val start = IntArray(n); val end = IntArray(n) // the piece's first tap, and the tap after its last (its space, or the end)
        val locked = BooleanArray(n)
        for ((i, p) in pieces.withIndex()) {
            start[i] = taps.size
            val known = p.xs != null && p.ys != null && p.xs.size == p.typed.length && p.ys.size == p.typed.length
            for ((j, c) in p.typed.withIndex()) taps += Tap(c, if (known) p.xs!![j] else Float.NaN, if (known) p.ys!![j] else Float.NaN, i)
            end[i] = taps.size
            if (i < n - 1) taps += Tap(' ', p.endX, p.endY, i)
            locked[i] = held { locked(p, i, before.isEmpty()) }
        }
        val total = taps.size
        fun wordy(i: Int) = pieces[i].typed.all { it.isLetter() }
        fun isWord(s: String) = max(words.probOf(s), words.probOf(s.lowercase())) >= 0
        // As typed: "bea" is no word, though "Bea" is a name.
        fun asTyped(s: String) = words.idOf(s) >= 0 || words.idOf(s.lowercase()) >= 0

        // Where a word may end: at each space tap, at the end, and at a c v b n m inside a piece that is no word.
        val splitAt = BooleanArray(total)
        held {
            for (i in 0 until n) {
                val p = pieces[i]
                if (locked[i] || p.typed.length < 3 || !wordy(i) || asTyped(p.typed)) continue
                for (j in 1 until p.typed.length - 1) if (p.typed[j].lowercaseChar() in KeyboardLearn.OVER_SPACE) splitAt[start[i] + j] = true
            }
        }

        val t0 = System.nanoTime()
        val edges = HashMap<Int, MutableList<Edge>>()
        fun add(from: Int, e: Edge) { if (e.cands.isNotEmpty()) edges.getOrPut(from) { ArrayList() } += e }
        val shownCost = FloatArray(n)
        // Each look in the word list takes the lock for itself (see [cands]): a long piece is split many ways.
        for (i in 0 until n) {
            if (stop()) return null
            val p = pieces[i]
            val low = p.shown.lowercase()
            // The piece as it stands, and (not for the last one, or one that is locked) what else its taps could be.
            val others = if (locked[i] || !wordy(i)) emptyList() else cands(p.typed, taps, start[i], end[i], null, null)
            shownCost[i] = others.firstOrNull { it.lower == low }?.cost ?: 0f
            // The letters of an abbreviation ("ai", "ttf") are a word as typed, not a garble to be read again freely.
            val asShown = held { Cand(p.shown, low, shownCost[i], max(max(words.probOf(p.shown), words.probOf(low)), ac.abbreviationProb(p.shown))) }
            // The last piece has nothing after it yet, and autocorrect has had its say: only a piece that is no word gets another.
            val plain = if (locked[i] || i == n - 1 && held { isWord(p.shown) }) listOf(asShown) else listOf(asShown) + others.filter { it.lower != low }
            add(start[i], Edge(end[i], plain, 0f, p.typed, i, i))
            if (locked[i] || !wordy(i)) continue

            // Split: a letter over the space bar was the space bar ("thebdog"), or the space wasn't typed at all ("ifthe",
            // "attje"). Each stretch must be a word the taps could be. Only for a piece that is no word as typed.
            if (p.typed.length >= 3 && !held { asTyped(p.typed) }) {
                val cuts = ArrayList<Cut>()
                for (j in start[i] + 1 until end[i]) {
                    cuts += Cut(j, j, MISSED)
                    if (j < end[i] - 1 && splitAt[j]) cuts += Cut(j, j + 1, asSpace(taps[j]))
                }
                fun stretch(a: Int, b: Int) = cands(p.typed.substring(a - start[i], b - start[i]), taps, a, b, null, splitCommon(b - a))
                val seen = HashSet<Long>()
                for (c in cuts) {
                    if (stop()) return null
                    add(start[i], Edge(c.stop, stretch(start[i], c.stop), c.cost, p.typed, i, -1, c.resume - c.stop))
                    if (seen.add(c.resume.toLong() * 4096 + end[i])) add(c.resume, Edge(end[i], stretch(c.resume, end[i]), 0f, "a", i, i))
                    // A short word between two of them ("sawthefunniest", "onbthebway").
                    for (d in cuts) if (d.stop > c.resume && d.stop - c.resume <= MIDDLE) {
                        val id = (c.resume.toLong() * 4096 + d.stop) * 4 + (d.resume - d.stop) * 2 + (if (d.cost == MISSED) 1 else 0)
                        if (seen.add(-id)) add(c.resume, Edge(d.stop, stretch(c.resume, d.stop), d.cost, "a", i, -1, d.resume - d.stop))
                    }
                }
            }

            // Join: the space after this piece was a letter (or nothing), and so, maybe, was the next one.
            for (span in 1..2) {
                val lastPiece = i + span
                if (lastPiece >= n || (i..lastPiece).any { locked[it] || !wordy(it) }) break
                // Two words side by side are two words: one of the pieces has to be none, or a letter by itself.
                if (held { (i..lastPiece).none { pieces[it].typed.let { t -> if (t.length == 1) t.lowercase() !in WORD_LETTERS else max(words.probOf(t), words.probOf(t.lowercase())) < COMMON } } }) continue
                // Texting short forms side by side ("r u") were typed as they are, not one word with a space hit by mistake.
                if ((i..lastPiece).all { pieces[it].typed.lowercase() in Autocorrect.SHORTHAND }) continue
                if (span == 2 && pieces[i + 1].typed.length > 3) break
                if (end[lastPiece] - start[i] > 22) break
                val spaces = (i until lastPiece).map { end[it] }
                val found = ArrayList<Pair<Cand, Float>>()
                fun vary(at: Int, fill: CharArray, cost: Float) {
                    if (at == spaces.size) {
                        val f = fill.copyOf().let { f -> spaces.zip(f.toList()).toMap() }
                        for (c in cands(null, taps, start[i], end[lastPiece], f, splitCommon(end[lastPiece] - start[i] - f.values.count { it == '\u0000' }))) found += c to cost
                        return
                    }
                    val t = taps[spaces[at]]
                    for (c in KeyboardLearn.OVER_SPACE) {
                        val center = ac.centers[c] ?: continue
                        if (!t.x.isNaN() && abs(t.x - center[0]) > 1.3f) continue
                        fill[at] = c
                        vary(at + 1, fill, cost + asLetter(t, center))
                    }
                    fill[at] = '\u0000'
                    vary(at + 1, fill, cost + STRAY)
                }
                vary(0, CharArray(spaces.size), 0f)
                // Each word once, at its cheapest.
                // A word no longer than one of its pieces isn't the pieces put together: it is one of them thrown away.
                val longest = (i..lastPiece).maxOf { pieces[it].typed.length }
                val best = LinkedHashMap<String, Pair<Cand, Float>>()
                for (f in found) {
                    if (f.first.lower.length <= longest) continue
                    val was = best[f.first.lower]; if (was == null || f.first.cost + f.second < was.first.cost + was.second) best[f.first.lower] = f
                }
                for ((c, extra) in best.values.sortedBy { it.first.cost + it.second }.take(TRIES)) add(start[i], Edge(end[lastPiece], listOf(c), extra, p.typed, i, lastPiece))
            }
        }

        tFuzzy += System.nanoTime() - t0
        // The beam: readings of the taps up to each point, best first.
        val root = Hyp(null, null, 0f, before)
        val at = HashMap<Int, MutableList<Hyp>>()
        at[0] = arrayListOf(root)
        var finished: List<Hyp> = emptyList()
        val boundary = start.toHashSet()
        for (pos in 0..total) {
            val here = at.remove(pos) ?: continue
            if (stop()) return null
            val sorted = here.sortedByDescending { it.score }.distinctBy { it.key() }
            // A reading far behind the best one over the same taps won't catch up: the words after are the same for both.
            // Inside a piece (where it was cut in two) fewer are read on: a long garbled piece can be cut many ways.
            val kept = sorted.take(if (pos == total || pos in boundary) BEAM else INNER_BEAM).filter { it.score >= sorted[0].score - PRUNE }
            if (pos == total) { finished = kept; break }
            val out = edges[pos] ?: continue
            for (h in kept) for (e in out) for (c in e.cands) {
                val form = if (c.form.any { it.isUpperCase() }) c.form else Autocorrect.matchCase(c.form, e.caseFrom)
                val next = min(e.end + e.gap, total)
                val local = EDIT * (c.cost + e.extra)
                at.getOrPut(next) { ArrayList() } += Hyp(h, Item(form, c.lower, c.prob, local, e.piece, e.closes), h.score + lp(h.lm, c) - local, before)
            }
        }
        val best = finished.firstOrNull() ?: return null
        trace?.let { t -> finished.take(4).forEach { h -> t("   ${h.list().joinToString(" ")}  ${h.score}") } }

        // What stands in the text, as a reading of its own.
        val asShown = held { (0 until n).map { i ->
            val low = pieces[i].shown.lowercase()
            Item(pieces[i].shown, low, max(max(words.probOf(pieces[i].shown), words.probOf(low)), ac.abbreviationProb(pieces[i].shown)), EDIT * shownCost[i], i, i)
        } }
        fun score(items: List<Item>): Float {
            var t = 0f
            val ctx = ArrayList(before.map { it.lowercase() })
            for (it in items) { t += lp(held { model.after(ctx) }, Cand(it.word, it.lower, 0f, it.prob)) - it.local; ctx += it.lower }
            return t
        }
        // Every change has to pay its own way: a weak one doesn't ride along with a strong one. Each stretch
        // that differs from the text is put back in turn; if the reading is barely worse without it, it stays back.
        var cur = best.items()
        var curScore = score(cur)
        var again = true
        while (again) {
            again = false
            if (stop()) return null
            var a = 0
            while (a < cur.size) {
                var b = a
                while (cur[b].closes < 0) b++
                val firstPiece = cur[a].piece; val lastPiece = cur[b].closes
                val same = b - a == lastPiece - firstPiece && (a..b).all { cur[it].lower == asShown[firstPiece + it - a].lower }
                if (!same) {
                    val alt = cur.subList(0, a) + asShown.subList(firstPiece, lastPiece + 1) + cur.subList(b + 1, cur.size)
                    val altScore = score(alt)
                    if (curScore - altScore < EACH) { cur = alt; curScore = altScore; again = true; break }
                }
                a = b + 1
            }
        }
        val to = cur.map { it.word }
        val from = pieces.map { it.shown }
        if (to.map { it.lowercase() } == from.map { it.lowercase() }) return null
        val gain = curScore - score(asShown)
        trace?.invoke("${from.joinToString(" ")} => ${to.joinToString(" ")} ($gain); first ${best.list().joinToString(" ")}")
        val garbled = (0 until n).all { i -> cur.any { it.piece == i && it.closes == i && it.lower == asShown[i].lower } || asShown[i].prob < 0 }
        if (gain < sure - (if (garbled) NO_WORD else 0f)) return null
        // Only the words that differ are touched.
        var a = 0
        while (a < min(to.size, n) - 1 && to[a].equals(from[a], ignoreCase = true)) a++
        var z = 0
        while (z < min(to.size, n) - a - 1 && to[to.size - 1 - z].equals(from[n - 1 - z], ignoreCase = true)) z++
        val why = if (to.size != n) Autocorrect.Why.SPACE else Autocorrect.Why.BACK
        return Reading(a, n - 1 - z, from.subList(a, n - z).joinToString(" "), to.subList(a, to.size - z).joinToString(" "), gain, true, why)
    }

    /** A piece nothing may change: a number, a name or a word in capitals, or one the user wants kept. */
    private fun locked(p: Piece, i: Int, sentenceStart: Boolean): Boolean {
        val w = p.shown
        if (w.isEmpty() || w.length > 24 || w.any { it.isDigit() } || w.drop(1).any { it.isUpperCase() }) return true
        if (w[0].isUpperCase() && w != "I" && !(i == 0 && sentenceStart)) return true
        // A word spelled the way it sounds ("cud", "luv"), left as typed, was typed so on purpose.
        if (w == p.typed && (ac.soundSpelling(w) != null || w.length > 1 && Autocorrect.deliberate(w))) return true
        return keep(w.lowercase()) || keep(p.typed.lowercase())
    }

    /** How likely [c] is next, in natural-log units: the model's word, or a guess from how common the word is. */
    private fun lp(lm: SentenceModel.NextWords, c: Cand): Float =
        lm.logProb(c.lower) ?: if (c.prob >= 0) -8f - (160 - c.prob).coerceAtLeast(0) / 12f else UNKNOWN - PER_LETTER * c.lower.length

    /** What a space bar tap costs read as the key at [center]: less the nearer it landed. */
    private fun asLetter(t: Tap, center: FloatArray): Float {
        if (t.x.isNaN() || t.y.isNaN()) return BLIND
        val dx = t.x - center[0]
        val dy = (t.y - center[1]) * Autocorrect.ROW_ASPECT
        return (0.3f + (sqrt(dx * dx + dy * dy) - 0.5f) * 0.5f).coerceIn(0.25f, 1.3f)
    }

    /** What a letter tap costs read as the space bar: less the lower on its key it landed. */
    private fun asSpace(t: Tap): Float {
        if (t.y.isNaN()) return BLIND
        return (0.3f + (SPACE_ROW - t.y) * Autocorrect.ROW_ASPECT * 0.5f - 0.25f).coerceIn(0.25f, 1.0f)
    }

    /**
     * The words the taps [from] until [to] could be. [fill] says what each space bar tap among them stands for (a
     * letter, or nothing); [typed] is the text when there are none. With [common], only words at least that
     * common, and only ones within reach of the taps; without, the taps' own word is among them whatever it costs.
     */
    private fun cands(typed: String?, taps: List<Tap>, from: Int, to: Int, fill: Map<Int, Char>?, common: Int?): List<Cand> = held {
        val sb = StringBuilder(); val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        for (i in from until to) {
            val t = taps[i]
            if (t.c == ' ') { val c = fill?.get(i) ?: continue; if (c == '\u0000') continue; sb.append(c); xs += Float.NaN; ys += Float.NaN }
            else { sb.append(t.c.lowercaseChar()); xs += t.x; ys += t.y }
        }
        val text = typed?.lowercase() ?: sb.toString()
        val k = KeyboardWords.key(text)
        if (k.isEmpty()) return@held emptyList()
        val fits = k.length == xs.size
        val id = k + '|' + (common ?: 0) + '|' + (if (fits) xs.hashCode() * 31 + ys.hashCode() else 0)
        cache[id]?.let { return@held it }
        val found = HashMap<String, Cand>()
        val lone = k.length == 1 && common == null && k !in WORD_LETTERS
        // A texting short form the word list knows, typed as one piece: kept to itself below.
        val shorthand = fill == null && text in Autocorrect.SHORTHAND && words.probOf(text) > 0
        // A short word can be wrong at every letter and still be a word ("hi" for "go"): those are tried too.
        val short = k.length <= SHORT
        // Pieces put together have paid for the space already: the word they make has to be close.
        val reach = if (fill != null) min(JOINED, Autocorrect.budget(k.length)) else if (short) max(BOTH, Autocorrect.budget(k.length)) else Autocorrect.budget(k.length)
        ac.fuzzy(k, if (fits) xs.toFloatArray() else null, if (fits) ys.toFloatArray() else null, reach) { w, cost ->
            val f = words.form(w)
            val prob = words.prob(w)
            if (words.offensive(w) || words.swear(w) || prob < (if (cost == 0f) common ?: 0 else max(common ?: 0, COMMON))) return@fuzzy
            // A letter by itself that is no word ("t", "m") may be a common two-letter word with a letter left out ("to", "me").
            val two = lone && f.length == 2 && cost <= LONE && prob >= BOTH_PROB
            if (cost > Autocorrect.budget(k.length) && !two && (f.length != k.length || prob < BOTH_PROB)) return@fuzzy
            // Otherwise a letter by itself is only ever the "a" or "I" on the key next door, and a letter that is a
            // word already stays itself ("u" is not the "I" beside it).
            if (k.length == 1 && cost > 0f && !two && (f.length != 1 || cost > 0.6f || k in WORD_LETTERS)) return@fuzzy
            // Putting pieces together or taking them apart never makes a name.
            if (common != null && f != "I" && f.any { it.isUpperCase() }) return@fuzzy
            val low = f.lowercase()
            // A texting short form typed as one piece is that short form, never a word a key or two away.
            if (shorthand && low != text) return@fuzzy
            val was = found[low]
            if (was == null || cost < was.cost || cost == was.cost && prob > was.prob) found[low] = Cand(f, low, cost, prob)
        }
        val out = found.values.sortedByDescending { it.prob / 16f - EDIT * it.cost }.take(TRIES)
        cache[id] = out
        out
    }
}
