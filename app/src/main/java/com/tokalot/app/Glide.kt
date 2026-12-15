/*
 * Swipe typing: the shape-matching approach of FlorisBoard's StatisticalGlideTypingClassifier,
 * Copyright (C) 2025 The FlorisBoard Contributors, Licensed under the Apache License, Version 2.0
 * (http://www.apache.org/licenses/LICENSE-2.0). Ported to plain Kotlin for Tokalot and changed: scores
 * are added as log-probabilities, word frequency and the word before count in the ranking, ideal path
 * lengths are cached per layout, and the gesture is sampled at fewer points.
 * The method itself comes from Étienne Desticourt's write-up for AnySoftKeyboard
 * (https://github.com/AnySoftKeyboard/AnySoftKeyboard/pull/1870).
 */
package com.tokalot.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Turns a finger path across the letter keys into words. Every word has an "ideal" path (straight lines
 * from key centre to key centre). The user's path is compared with the ideal path of each likely word in
 * two ways: by shape (both scaled to the same size, so a small or offset swipe still matches) and by
 * location (where on the keyboard it actually went). Those two closeness scores, plus how common the word
 * is and whether it often follows the word before, rank the words.
 *
 * Only words whose first and last letters are near where the swipe started and ended, and whose ideal
 * path is about as long as the swipe, are compared at all, which keeps it fast.
 */
class Glide(private val words: KeyboardWords) {
    /** Key centres in pixels, by letter, and the size of a key. */
    private var centers: Map<Char, FloatArray> = emptyMap()
    private var keyW = 1f
    private var keyH = 1f

    /** Word ids grouped by first and last letter. */
    private var buckets = HashMap<Int, IntArray>()
    private var lengths = FloatArray(0)
    /** Each swipeable word's letters as keys ([letters]), worked out once. */
    private var keys = arrayOfNulls<String>(0)
    private var vocabSize = -1

    private val xs = FloatArray(MAX_POINTS)
    private val ys = FloatArray(MAX_POINTS)
    private var count = 0
    /** When each kept point was reached (ms), where the caller says; a finger that stops shows as a long gap. */
    private val ts = LongArray(MAX_POINTS)

    /** The network's opinion of a swipe, counted beside this one's own; null while it's switched off. */
    var net: SwipeNet? = null
    /** Every point as it came, for [net]: it was taught on whole swipes, where a slow finger leaves many close together. */
    private val rawX = FloatArray(MAX_RAW)
    private val rawY = FloatArray(MAX_RAW)
    private val rawT = LongArray(MAX_RAW)
    private var raw = 0

    companion object {
        private const val MAX_POINTS = 500
        private const val MAX_RAW = 2000
        /** Weight of [net]'s log-probability for a word. Picked on 6,000 of FUTO's real swipes, checked on 6,000 from other people. */
        @JvmField var NET = 0.7f
        private const val SAMPLES = 64
        /** How far, in key widths, a swipe's length may be from a word's ideal length. */
        @JvmField var LENGTH_SLACK = 8.42f
        @JvmField var SHAPE_STD = 22.08f * SAMPLES / 200f * 0.7f // the original's figure was a sum over 200 points; a little stricter here
        @JvmField var LOCATION_STD = 0.35f
        /** The close look's check that the word's letters are passed in order, and that each sharp turn is on one. */
        @JvmField var ORDER_WEIGHT = 2f
        @JvmField var TURN_WEIGHT = 0.6f
        /** Resting this long (ms) on one spot in the middle of a swipe says "this letter is in the word". */
        @JvmField var PAUSE_MS = 250L
        /** How heavily a word without the paused-on letter is marked down, per squared key of distance. */
        @JvmField var PAUSE_WEIGHT = 16f
        /** How near (in keys) a letter must be to a pause to count as the one meant. */
        private const val PAUSE_NEAR = 0.4f
        private const val TURN = 0.8f
        private const val FAR_TURN = 4f
        /** Words rarer than this (0-255) are left out of swipe typing; they're still in the list for tapping. */
        const val MIN_PROB = 30
        @JvmField var WORD_WEIGHT = 1f / 28f // without the sentence model; fitted on real swipes by tester flyboy-byte (PR #98)
        private const val END_WEIGHT = 1f
        /** How far (in keys) from where a swipe starts or ends its first or last letter may be. */
        @JvmField var NEAR = 1.3f
        /** How many keys closest to where a swipe starts, and to where it ends, are always tried. More at the end: on real swipes people lift early or overshoot far more often than they start on the wrong key (tester flyboy-byte, PR #98). */
        @JvmField var START_KEYS = 3
        @JvmField var END_KEYS = 6
        /** How much the word's likelihood counts in the quick first pass. */
        @JvmField var ROUGH_PRIOR = 1f
        /** How many words' sampled paths are kept between swipes (about 1 KB each). */
        private const val IDEALS = 4000
        /** How many words get the close look. */
        @JvmField var CLOSE = 60
        /** How far (in samples) the close look may stretch one path against the other. */
        @JvmField var BAND = 20
        /** Weight of the lined-up distance (in keys), and of missing the first and last keys. */
        @JvmField var WARP = 12f
        @JvmField var END = 1f
        /** Weight of the sentence model's log-probability, and of plain word frequency beside it (0-255). */
        @JvmField var LM = 1f
        @JvmField var LM_WORD = 1f / 128f
        /** Per nat of lift from the everyday-sentence pair table for the word before (tester flyboy-byte, PR #102). */
        @JvmField var PAIR_WEIGHT = 0.6f
        @JvmField var PAIR_WEIGHT_LM = 0f
        /** The log-probability given to a word the sentence model doesn't list. */
        @JvmField var UNKNOWN = -13f

        private fun pair(a: Char, b: Char) = a.code * 65536 + b.code

        /** How much better (in log-probability) another of a swipe's words must be, once the words after it are known. */
        @JvmField var RETHINK = 1.5f
        /** How many of the words after a swiped word count when it is looked at again. */
        const val RETHINK_AFTER = 2

        /**
         * A second look at a swiped word once the words after it are in: each of the swipe's words [cands]
         * (as [candidates] scored them, the word before in mind) gains how well [after] follows it. Returns
         * the word that should be there instead of [shown], or null to leave it. Only a clear winner, by
         * [RETHINK], replaces it, so the user's text doesn't flicker between near-equal readings. [lock] is
         * held while the sentence model reads each one.
         */
        fun rethink(cands: List<Candidate>, shown: String, before: List<String>, after: List<String>, model: SentenceModel, lock: Any = Any()): String? {
            if (cands.size < 2 || after.isEmpty()) return null
            val follow = after.take(RETHINK_AFTER)
            // One reading at a time under [lock], so typing never waits for all of them.
            fun total(c: Candidate): Float = synchronized(lock) {
                var n = model.after(before + c.form)
                var sum = c.score
                for ((i, w) in follow.withIndex()) {
                    sum += LM * (n.logProb(w) ?: UNKNOWN)
                    if (i < follow.size - 1) n = n.then(w)
                }
                sum
            }
            val now = cands.firstOrNull { it.form.equals(shown, ignoreCase = true) } ?: return null
            val base = total(now)
            var best: Candidate? = null; var bestScore = base + RETHINK
            for (c in cands) {
                if (c === now) continue
                val t = total(c)
                if (t > bestScore) { best = c; bestScore = t }
            }
            return best?.form
        }
    }

    val points get() = count

    /** Call when the keyboard's size or the letters' positions change. */
    fun setLayout(centers: Map<Char, FloatArray>, keyWidth: Float, keyHeight: Float) {
        // By value: the positions come in new arrays each time, and those never equal the old ones by themselves.
        if (keyWidth == keyW && keyHeight == keyH && centers.size == this.centers.size &&
            centers.all { (c, p) -> this.centers[c]?.contentEquals(p) == true }) return
        // The word groups only depend on which keys there are; the words' paths and lengths on where the keys are.
        if (centers.keys != this.centers.keys) vocabSize = -1
        this.centers = centers
        keyW = keyWidth; keyH = keyHeight
        java.util.Arrays.fill(lengths, -1f)
        ideals.clear()
    }

    /** Rebuilds the word groups (after user words were added). */
    fun refreshWords() { vocabSize = -1 }

    private fun ensureVocab() {
        if (vocabSize == words.size && lengths.isNotEmpty()) return
        val b = HashMap<Int, ArrayList<Int>>()
        keys = arrayOfNulls(words.size)
        for (id in words.swipeable(MIN_PROB)) {
            val k = letters(id) ?: continue
            keys[id] = k
            if (k.length < 2) continue
            b.getOrPut(pair(k.first(), k.last())) { ArrayList() } += id
        }
        buckets = HashMap(b.mapValues { it.value.toIntArray() })
        lengths = FloatArray(words.size) { -1f }
        ideals.clear()
        vocabSize = words.size
    }

    /** A word's letters as keys on the keyboard (accents and apostrophes dropped), or null if one has no key. */
    private fun letters(id: Int): String? {
        val k = KeyboardWords.key(words.form(id))
        return if (k.all { it in centers }) k else null
    }

    fun start(x: Float, y: Float, time: Long = 0L) { count = 0; raw = 0; add(x, y, time) }

    fun add(x: Float, y: Float, time: Long = 0L) {
        if (raw < MAX_RAW) { rawX[raw] = x; rawY[raw] = y; rawT[raw] = time; raw++ }
        if (count >= MAX_POINTS) return
        if (count > 0) {
            val dx = xs[count - 1] - x
            val dy = ys[count - 1] - y
            val min = keyW / 4
            if (dx * dx + dy * dy < min * min) return
        }
        xs[count] = x; ys[count] = y; ts[count] = time; count++
    }

    /** One word the swipe could be, and how well it fits: [shape] from the path alone, [score] with everything. */
    class Candidate(val form: String, val shape: Float, val score: Float)

    /** The best [n] words for the swipe so far, best first. [prev]: the word before, for context. */
    fun words(n: Int, prev: String?, history: TypingHistory? = null, spoken: SpokenWords? = null, now: Long = 0L,
              context: List<String>? = null, model: SentenceModel? = null): List<String> =
        candidates(n, prev, history, spoken, now, context?.let { c -> model?.after(c) }).map { it.form }

    /**
     * The best [n] words with their scores. Two passes: a quick one over every word that starts and ends in
     * the right places (shape and position sampled at matching points, as FlorisBoard does), then a closer
     * look at the best [CLOSE] of those, where the swipe and each word's path are lined up point by point
     * (dynamic time warping) so a swipe that slows at some keys and hurries past others still matches. With
     * [next] (the sentence model's view of what comes next), how well the word fits the sentence counts too.
     */
    fun candidates(n: Int, prev: String?, history: TypingHistory? = null, spoken: SpokenWords? = null, now: Long = 0L,
                   next: SentenceModel.NextWords? = null): List<Candidate> {
        if (count < 2 || centers.isEmpty()) return emptyList()
        ensureVocab()
        val radius = min(keyW, keyH)
        val userLen = length(xs, ys, count)
        val user = resample(xs, ys, count, SAMPLES)
        val userNorm = normalize(user)
        val userKeys = FloatArray(user.size) { i -> user[i] / if (i % 2 == 0) keyW else keyH }
        val starts = near(xs[0], ys[0], START_KEYS)
        val ends = near(xs[count - 1], ys[count - 1], END_KEYS)
        val pairNext = prev?.let { words.next(it) }
        val lifts = prev?.let { words.pairLifts(it) }

        val pauses = pauses()
        // First pass: every likely word, roughly.
        val rough = ArrayList<Pair<Int, Float>>()
        for (s in starts) for (e in ends) {
            val ids = buckets[pair(s, e)] ?: continue
            for (id in ids) {
                val k = keys[id] ?: continue
                var len = lengths[id]
                if (len < 0f) {
                    len = idealLength(k)
                    lengths[id] = len
                }
                if (abs(userLen - len) > LENGTH_SLACK * radius) continue
                var fit = Float.NEGATIVE_INFINITY
                for (loops in if (hasDouble(k)) booleanArrayOf(false, true) else booleanArrayOf(false)) {
                    val (sampled, norm) = ideal(id, k, loops)
                    val shape = shapeDistance(norm, userNorm)
                    val location = locationDistance(sampled, user)
                    fit = max(fit, -0.5f * sq(shape / SHAPE_STD) - 0.5f * sq(location / (LOCATION_STD * radius)))
                }
                val first = centers.getValue(k.first()); val last = centers.getValue(k.last())
                val endMiss = sq(dist(xs[0] - first[0], ys[0] - first[1]) / radius) +
                    sq(dist(xs[count - 1] - last[0], ys[count - 1] - last[1]) / radius)
                val prior = if (next != null) LM * (next.logProb(words.form(id)) ?: UNKNOWN) + words.prob(id) * LM_WORD else words.prob(id) * WORD_WEIGHT
                keep(rough, id to fit - END_WEIGHT * endMiss - PAUSE_WEIGHT * pauseMiss(k, pauses) + ROUGH_PRIOR * prior, CLOSE)
            }
        }

        // Second pass: the best of those, closely, with the sentence around them.
        val best = ArrayList<Candidate>()
        val reading = net?.read(rawX, rawY, rawT, raw, centers, keyW, keyH)
        val turns = if (TURN_WEIGHT > 0f) turns(user) else IntArray(0)
        for ((id, _) in rough) {
            val k = keys[id] ?: continue
            val form = words.form(id)
            var warp = Float.MAX_VALUE
            for (loops in if (hasDouble(k)) booleanArrayOf(false, true) else booleanArrayOf(false)) {
                val sampled = ideal(id, k, loops).first.copyOf()
                for (i in sampled.indices) sampled[i] /= if (i % 2 == 0) keyW else keyH
                warp = min(warp, warpDistance(sampled, userKeys))
            }
            val first = centers.getValue(k.first()); val last = centers.getValue(k.last())
            val endMiss = sq(dist((xs[0] - first[0]) / keyW, (ys[0] - first[1]) / keyH)) +
                sq(dist((xs[count - 1] - last[0]) / keyW, (ys[count - 1] - last[1]) / keyH))
            var shape = -WARP * warp - END * endMiss
            if (ORDER_WEIGHT > 0f) shape -= ORDER_WEIGHT * orderMiss(k, user, radius)
            if (TURN_WEIGHT > 0f) shape -= TURN_WEIGHT * turnMiss(k, user, turns, radius)
            shape -= PAUSE_WEIGHT * pauseMiss(k, pauses)
            if (reading != null) shape += NET * reading.fit(k)
            var score = shape
            val lp = next?.logProb(form)
            score += if (next != null) LM * (lp ?: UNKNOWN) + words.prob(id) * LM_WORD
            else words.prob(id) * WORD_WEIGHT
            // Names and abbreviations ("Harry", "GWR") only win when clearly better than an ordinary word.
            if (form[0].isUpperCase() && form != "I" && !form.startsWith("I'")) score -= if (form.length > 1 && form[1].isUpperCase()) 1.5f else 1f
            val lift = lifts?.get(form.lowercase())
            if (lift != null) score += (if (next == null) PAIR_WEIGHT else PAIR_WEIGHT_LM) * lift / 4f
            if (next == null && pairNext != null) {
                val i = pairNext.indexOfFirst { it.equals(form, ignoreCase = true) }
                if (i >= 0) score += 1.5f - 0.3f * i
            }
            if (history != null) {
                val c = history.count(form)
                if (c > 0) score += min(2f, 0.6f * kotlin.math.ln(1f + c))
                if (prev != null && history.pairCount(prev, form) > 0) score += 1.5f
            }
            if (spoken != null) {
                // Words the user says in dictations, and what they say after the word before.
                score += 0.6f * spoken.weight(form, words.prob(id), now)
                if (prev != null && spoken.pairCount(prev, form) >= SpokenWords.PAIR_MIN) score += 1.2f
            }
            best += Candidate(form, shape, score)
        }
        best.sortByDescending { it.score }
        val out = ArrayList<Candidate>()
        for (c in best) {
            // The same letters in two forms (us, US): keep the better.
            if (out.any { KeyboardWords.key(it.form) == KeyboardWords.key(c.form) }) continue
            out += c
            if (out.size == n) break
        }
        return out
    }

    /**
     * How badly the swipe misses the word's letters taken in order: each letter is matched to a point of the swipe
     * no earlier than the one before's, as well as that can be done. The mean squared distance, in keys.
     * (From tester flyboy-byte's PR #98, fitted on FUTO's real swipes.)
     */
    private fun orderMiss(k: String, user: FloatArray, radius: Float): Float {
        val points = user.size / 2
        fun miss(letter: Char, i: Int): Float {
            val c = centers.getValue(letter)
            return sq(dist(user[2 * i] - c[0], user[2 * i + 1] - c[1]) / radius)
        }
        val cost = FloatArray(points) { Float.MAX_VALUE }
        cost[0] = miss(k[0], 0)
        for (j in 1 until k.length) {
            var before = Float.MAX_VALUE
            for (i in 0 until points) {
                before = min(before, cost[i])
                cost[i] = before + miss(k[j], i)
            }
        }
        return cost[points - 1] / k.length
    }

    /** The points where the swipe turns sharply: the sharpest within three points either way. */
    private fun turns(user: FloatArray): IntArray {
        val points = user.size / 2
        val angle = FloatArray(points)
        for (i in 3 until points - 3) {
            val into = atan2(user[2 * i + 1] - user[2 * i - 5], user[2 * i] - user[2 * i - 6])
            val out = atan2(user[2 * i + 7] - user[2 * i + 1], user[2 * i + 6] - user[2 * i])
            val d = abs(into - out)
            angle[i] = if (d > PI) 2 * PI.toFloat() - d else d
        }
        return (3 until points - 3).filter { i -> angle[i] > TURN && (i - 3..i + 3).all { angle[it] <= angle[i] } }.toIntArray()
    }

    /**
     * Where the finger deliberately stopped, as indexes into the swipe: the next point came [PAUSE_MS] or more
     * later. The start doesn't count (holding before moving off), and the end can't (nothing follows it).
     */
    private fun pauses(): IntArray = (1 until count - 1).filter { ts[it + 1] - ts[it] >= PAUSE_MS }.toIntArray()

    /** For each pause, how far (squared, in keys, past [PAUSE_NEAR], at most [FAR_TURN]) to the word's nearest letter. */
    private fun pauseMiss(k: String, pauses: IntArray): Float {
        var total = 0f
        for (i in pauses) {
            var nearest = FAR_TURN
            for (letter in k) {
                val c = centers.getValue(letter)
                val d = dist((xs[i] - c[0]) / keyW, (ys[i] - c[1]) / keyH)
                nearest = min(nearest, sq(max(0f, d - PAUSE_NEAR)))
            }
            total += nearest
        }
        return total
    }

    /** People turn on letters: for each turn, how far (squared, in keys, at most [FAR_TURN]) to the word's nearest one. */
    private fun turnMiss(k: String, user: FloatArray, turns: IntArray, radius: Float): Float {
        var total = 0f
        for (i in turns) {
            var nearest = FAR_TURN
            for (letter in k) {
                val c = centers.getValue(letter)
                nearest = min(nearest, sq(dist(user[2 * i] - c[0], user[2 * i + 1] - c[1]) / radius))
            }
            total += nearest
        }
        return total
    }

    /** Words' ideal paths, sampled and normalized, for the words swiped most lately (by id, twice over for a loop). */
    private val ideals = object : LinkedHashMap<Int, Pair<FloatArray, FloatArray>>(1024, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Pair<FloatArray, FloatArray>>?) = size > IDEALS
    }

    private fun ideal(id: Int, k: String, loops: Boolean): Pair<FloatArray, FloatArray> =
        ideals.getOrPut(id * 2 + if (loops) 1 else 0) {
            val path = idealPath(k, loops)
            val sampled = resample(path.first, path.second, path.third, SAMPLES)
            sampled to normalize(sampled)
        }

    /** Keeps the [n] best of [list] by score, unsorted except that it stays within [n]. */
    private fun keep(list: ArrayList<Pair<Int, Float>>, item: Pair<Int, Float>, n: Int) {
        if (list.size < n) { list += item; if (list.size == n) list.sortByDescending { it.second }; return }
        if (item.second <= list[n - 1].second) return
        var at = n - 1
        while (at > 0 && list[at - 1].second < item.second) at--
        list.add(at, item); list.removeAt(n)
    }

    /**
     * The average distance (in keys) between the two paths once lined up point by point, each point of one
     * matched to a nearby point of the other in order, so the paths may run at different paces.
     */
    private fun warpDistance(a: FloatArray, b: FloatArray): Float {
        val n = a.size / 2
        val inf = Float.MAX_VALUE / 4
        var prevRow = FloatArray(n + 1) { inf }; var row = FloatArray(n + 1) { inf }
        prevRow[0] = 0f
        for (i in 1..n) {
            java.util.Arrays.fill(row, inf)
            val lo = max(1, i - BAND); val hi = min(n, i + BAND)
            val ax = a[2 * i - 2]; val ay = a[2 * i - 1]
            for (j in lo..hi) {
                val dx = ax - b[2 * j - 2]; val dy = ay - b[2 * j - 1]
                val d = sqrt(dx * dx + dy * dy)
                row[j] = d + min(prevRow[j - 1], min(prevRow[j], row[j - 1]))
            }
            val t = prevRow; prevRow = row; row = t
        }
        return prevRow[n] / n
    }

    private fun sq(v: Float) = v * v

    /** The length of (dx, dy); kotlin.math.hypot is many times slower and the care it takes isn't needed here. */
    private fun dist(dx: Float, dy: Float) = sqrt(dx * dx + dy * dy)

    /** The keys a swipe starting or ending at x, y may have meant: the closest two, and any within [NEAR] keys. */
    private fun near(x: Float, y: Float, closest: Int): List<Char> {
        val by = centers.entries.map { it.key to dist((it.value[0] - x) / keyW, (it.value[1] - y) / keyH) }.sortedBy { it.second }
        return by.filterIndexed { i, p -> i < closest || p.second <= NEAR }.map { it.first }
    }

    private fun idealLength(k: String): Float {
        var len = 0f
        for (i in 1 until k.length) {
            val a = centers.getValue(k[i - 1]); val b = centers.getValue(k[i])
            len += dist(a[0] - b[0], a[1] - b[1])
        }
        return len
    }

    private fun hasDouble(k: String) = (1 until k.length).any { k[it] == k[it - 1] }

    /** Key centre to key centre; with [loops], a doubled letter gets a small loop so "pool" and "pol" differ. */
    private fun idealPath(k: String, loops: Boolean): Triple<FloatArray, FloatArray, Int> {
        val px = FloatArray(k.length * 5)
        val py = FloatArray(k.length * 5)
        var n = 0
        for (i in k.indices) {
            val c = centers.getValue(k[i])
            if (i > 0 && k[i] == k[i - 1]) {
                if (!loops) continue
                val dx = keyW / 4; val dy = keyH / 4
                px[n] = c[0] + dx; py[n++] = c[1] + dy
                px[n] = c[0] + dx; py[n++] = c[1] - dy
                px[n] = c[0] - dx; py[n++] = c[1] - dy
                px[n] = c[0] - dx; py[n++] = c[1] + dy
            }
            px[n] = c[0]; py[n++] = c[1]
        }
        return Triple(px, py, n)
    }

    private fun length(x: FloatArray, y: FloatArray, n: Int): Float {
        var len = 0f
        for (i in 1 until n) len += dist(x[i] - x[i - 1], y[i] - y[i - 1])
        return len
    }

    /** [n] points evenly spaced along the path (all at the start when it has no length). */
    private fun resample(x: FloatArray, y: FloatArray, size: Int, n: Int): FloatArray {
        val out = FloatArray(n * 2)
        val total = length(x, y, size)
        if (size < 2 || total <= 0f) {
            for (i in 0 until n) { out[2 * i] = x[0]; out[2 * i + 1] = y[0] }
            return out
        }
        val step = total / (n - 1)
        var seg = 1
        var segStart = 0f // distance along the path where segment [seg-1, seg] begins
        for (i in 0 until n) {
            val target = min(step * i, total)
            while (seg < size - 1 && segStart + dist(x[seg] - x[seg - 1], y[seg] - y[seg - 1]) < target) {
                segStart += dist(x[seg] - x[seg - 1], y[seg] - y[seg - 1])
                seg++
            }
            val segLen = dist(x[seg] - x[seg - 1], y[seg] - y[seg - 1])
            val t = if (segLen > 0f) ((target - segStart) / segLen).coerceIn(0f, 1f) else 0f
            out[2 * i] = x[seg - 1] + (x[seg] - x[seg - 1]) * t
            out[2 * i + 1] = y[seg - 1] + (y[seg] - y[seg - 1]) * t
        }
        return out
    }

    /** Scaled so the longer side of its bounding box is 1, and centred on 0. */
    private fun normalize(p: FloatArray): FloatArray {
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (i in 0 until p.size / 2) {
            minX = min(minX, p[2 * i]); maxX = max(maxX, p[2 * i])
            minY = min(minY, p[2 * i + 1]); maxY = max(maxY, p[2 * i + 1])
        }
        val side = max(max(maxX - minX, maxY - minY), 0.00001f)
        val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
        return FloatArray(p.size) { i -> (p[i] - if (i % 2 == 0) cx else cy) / side }
    }

    private fun shapeDistance(a: FloatArray, b: FloatArray): Float {
        var d = 0f
        for (i in 0 until a.size / 2) { val dx = a[2 * i] - b[2 * i]; val dy = a[2 * i + 1] - b[2 * i + 1]; d += sqrt(dx * dx + dy * dy) }
        return d
    }

    private fun locationDistance(a: FloatArray, b: FloatArray): Float {
        var d = 0f
        for (i in a.indices) d += abs(a[i] - b[i])
        return d / (a.size / 2) / 2
    }
}
