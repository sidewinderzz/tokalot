package com.tokalot.app

import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.random.Random

/**
 * `real <file> <scenario> <seed> <reps>`: sentences typed the way thumbs really go wrong, through the whole keyboard.
 *
 * Every letter is a tap: the key's centre plus a finger offset taken from real touches (the first touch of real
 * swipes, app/src/test/resources/typing-offsets.tsv.gz), scaled by the scenario and moved a little low. The key that
 * registers is the one under the touch, with the space bar's reach over c, v, b and n while a word is in progress and
 * the keyboard's own letter-or-space call ([KeyboardLearn.letterFits]) there, as on the phone. On top of that, the
 * slips people make: a letter left out, tapped twice, two swapped, an extra tap on the key next door, a space that
 * didn't register, a space tap that lands on a letter, a word spelled the way people misspell it (data/misspell.txt),
 * and a contraction typed without its apostrophe.
 *
 * The taps then go through what the keyboard does with them: autocorrect at each space, putting a word back together
 * across a space the reach took ([KeyboardLearn.joinLetter], [KeyboardLearn.joinFits]), the tap decoder over the
 * last four words and the look back at earlier words ([TapDecoder], [SentenceCheck]). Each sentence ends with a full
 * stop. What stands in the text at the end is compared with what was meant, word by word, and each word is counted
 * under every kind of slip it had: how often it came out right.
 */
object Real {
    class Scenario(val name: String, val omit: Float, val double: Float, val swap: Float, val extra: Float,
                   val misspell: Float, val apos: Float, val join: Float, val noise: Float, val low: Float, val spaceSd: Float)

    val SCENARIOS = listOf(
        // Every word typed as meant, the taps near the middle of their keys: anything changed is the keyboard's doing ("keep" check).
        Scenario("clean", 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0.5f, 0f, 0.10f),
        Scenario("careful", 0.003f, 0.002f, 0.002f, 0.002f, 0.05f, 0.2f, 0.003f, 0.85f, 0.02f, 0.16f),
        Scenario("typical", 0.010f, 0.004f, 0.006f, 0.005f, 0.15f, 0.5f, 0.010f, 1.0f, 0.05f, 0.20f),
        Scenario("hurried", 0.022f, 0.010f, 0.014f, 0.012f, 0.25f, 0.7f, 0.025f, 1.3f, 0.10f, 0.26f),
    ).associateBy { it.name }

    /** As the keyboard does since 1.87: no reach right after a space (-Dreach=old for the earlier 0.08). */
    val idleAfterSpace = System.getProperty("reach") != "old"

    val offsets: List<FloatArray> by lazy {
        GZIPInputStream(File("src/test/resources/typing-offsets.tsv.gz").inputStream()).bufferedReader().readLines()
            .mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { floatArrayOf(it[0].toFloat(), it[1].toFloat()) } }
    }
    val misspell: Map<String, List<String>> by lazy {
        File("../tools/keyboard/bench/data/misspell.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1].split(',') } }.toMap()
    }

    // ---- the keys, in key widths across and rows down (row centres at 0, 1, 2; the space bar row below)
    private const val SPACE_TOP = 2.5f
    private const val SPACE_LEFT = 3.5f
    private const val SPACE_RIGHT = 7.5f
    private const val SPACE_MID = 3.04f
    private val ROWS = Qwerty.rows

    /** The letter under ([x], [y]) on rows 0-2 (y above [SPACE_TOP]). */
    fun letterAt(x: Float, y: Float): Char {
        val r = Math.round(y).coerceIn(0, 2)
        val row = ROWS[r]
        var best = row[0]; var bd = Float.MAX_VALUE
        for (c in row) { val d = abs(x - Qwerty.centers[c]!![0]); if (d < bd) { bd = d; best = c } }
        return best
    }

    /** What a touch registers as: a letter, or ' ' for the space bar. [inWord]: a word is being typed (the reach is then full). */
    fun keyAt(x: Float, y: Float, inWord: Boolean, word: String, ctx: List<String>, afterSpace: Boolean = false): Pair<Char, Char?> {
        val reach = if (inWord) Layouts.SPACE_REACH else if (afterSpace && idleAfterSpace) 0f else Layouts.SPACE_REACH_IDLE
        if (y >= SPACE_TOP) return if (x >= SPACE_LEFT && x < SPACE_RIGHT) ' ' to null else letterAt(x, 2f) to null
        val under = letterAt(x, y)
        if (y >= SPACE_TOP - reach && x >= SPACE_LEFT && x < SPACE_RIGHT && Math.round(y) >= 2) {
            // The keyboard's call: the letter if it carries the word on, otherwise the space bar (remembering the letter).
            val fits = word.isNotEmpty() && KeyboardLearn.letterFits(word, under, B.words, B.model?.after(ctx))
            return if (fits) under to null else ' ' to under
        }
        return under to null
    }

    class Tap(val c: Char, val x: Float, val y: Float)
    /** One word meant, and what was done to it. */
    class Meant(val word: String, val kinds: MutableSet<String> = LinkedHashSet())

    class Tally { var n = 0; var right = 0 }

    /**
     * `gen <n> <seed> <out>`: [n] sentences written by the sentence model itself (top 40, temperature 0.8), for
     * training the judge on text no bench file holds. Each word in the word list's own spelling (apostrophes back).
     */
    /** Words people type on purpose that a keyboard is tempted to change: three pools, drawn from equally. */
    private val deliberate: List<List<String>> by lazy {
        val w = B.words
        val abbr = ArrayList<String>(); val rare = ArrayList<String>()
        for (id in 0 until w.size) {
            val f = w.form(id)
            if (w.offensive(id) || w.swear(id)) continue
            val low = f.lowercase()
            if (f.length in 2..4 && f.all { it.isUpperCase() } && B.ac.abbreviation(low) != null) abbr += low
            else if (f.length >= 3 && f.all { it.isLowerCase() } && w.prob(id) in 60..140) rare += f
        }
        listOf(abbr.distinct(), Autocorrect.SHORTHAND.filter { it.all { c -> c.isLetter() } }, rare)
            .also { println("gen: deliberate pools ${it.map { p -> p.size }}") }
    }

    fun gen(n: Int, seed: Int, out: String) {
        val model = B.model ?: error("gen needs the model (lm)")
        val rnd = Random(seed)
        val bench = File("../tools/keyboard/bench/data").listFiles()!!.filter { it.name.endsWith(".txt") }
            .flatMap { it.readLines() }.map { it.trim().lowercase() }.toHashSet()
        val seen = HashSet<String>()
        File(out).printWriter().use { w ->
            var made = 0; var tries = 0
            while (made < n && tries < n * 20) {
                tries++
                val ctx = ArrayList<String>()
                val sent = ArrayList<String>()
                var ended = false
                while (sent.size < 20) {
                    val nw = model.after(ctx)
                    // The sentence ends where the model would end it (its own chance of ending, sharpened like the words).
                    if (sent.size >= 4 && rnd.nextDouble() < Math.exp(nw.endLogProb() / 0.8).coerceAtMost(1.0)) { ended = true; break }
                    val top = nw.top(40).filter { k -> B.words.formsOf(KeyboardWords.key(k)).any { B.words.prob(it) > 0 && !B.words.offensive(it) } }
                    if (top.isEmpty()) break
                    val ws = top.map { Math.exp(((nw.logProb(it) ?: -30f) / 0.8f).toDouble()) }
                    var r = rnd.nextDouble() * ws.sum(); var pick = top.last()
                    for ((i, x) in ws.withIndex()) { r -= x; if (r <= 0) { pick = top[i]; break } }
                    val id = B.words.formsOf(KeyboardWords.key(pick)).filter { B.words.prob(it) > 0 }.maxByOrNull { B.words.prob(it) }!!
                    val form = B.words.form(id)
                    sent += if (form.any { it.isUpperCase() } && form != "I" && !form.startsWith("I'")) form else form.lowercase()
                    ctx += pick
                }
                if (!ended) continue
                // About one sentence in three gets a word typed on purpose that the keyboard may not expect there: an
                // abbreviation's letters ("ai", "pdf"), a texting short form, or a rarer real word. The judge has to
                // learn to leave these alone, and plain model text almost never has them.
                if (rnd.nextFloat() < 0.33f) {
                    val pool = deliberate[rnd.nextInt(deliberate.size)]
                    sent[1 + rnd.nextInt(sent.size - 1)] = pool[rnd.nextInt(pool.size)]
                }
                val line = sent.joinToString(" ")
                if (line.lowercase() in bench || !seen.add(line)) continue
                w.println(line); made++
            }
            println("gen: $made sentences ($tries tries) -> $out")
        }
    }

    fun run(file: String, scenarioName: String, seed: Int, reps: Int) {
        val sc = SCENARIOS[scenarioName] ?: error("scenario: ${SCENARIOS.keys}")
        val rnd = Random(seed)
        val lines = (if (file.endsWith(".gz")) GZIPInputStream(File(file).inputStream()).bufferedReader().readLines() else File(file).readLines())
            .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val tally = LinkedHashMap<String, Tally>()
        val misses = LinkedHashMap<String, MutableList<String>>()
        var words = 0; var errors = 0; var sentences = 0; var perfect = 0
        var suggestNs = 0L; var suggests = 0; var lookNs = 0L; var looks = 0
        var slowest = 0L
        var decNs = 0L; var decs = 0; var chkNs = 0L; var chks = 0; var decScored = 0
        val lookTimes = ArrayList<Long>()
        val lm0 = B.decoder.lmCalls; val fz0 = B.decoder.tFuzzy
        val st0 = B.model?.steps ?: 0; val sc0 = B.model?.scored ?: 0
        val show = System.getProperty("show")?.toInt() ?: 0
        val t0 = System.nanoTime()
        repeat(reps) {
            for (line in lines) {
                val meant = line.split(' ').filter { it.isNotEmpty() }
                    .map { w -> w.lowercase().filter { it.isLetter() || it == '\'' }.let { if (it == "i") "I" else if (it.startsWith("i'")) "I" + it.substring(1) else it } }
                    .filter { it.any { c -> c.isLetter() } }
                if (meant.size < 2) continue
                val m = meant.map { Meant(it) }
                // ---- the thumbs: a stream of taps (letters and spaces), each tagged with the meant word it belongs to
                val taps = ArrayList<Pair<Tap, Int>>()
                for ((wi, mw) in m.withIndex()) {
                    var letters = mw.word.lowercase()
                    if (letters.contains('\'') && rnd.nextFloat() < sc.apos) { letters = letters.replace("'", ""); mw.kinds += "apos" }
                    misspell[letters]?.let { alts -> if (rnd.nextFloat() < sc.misspell) { letters = alts[rnd.nextInt(alts.size)]; mw.kinds += "spell" } }
                    var i = 0
                    while (i < letters.length) {
                        val c = letters[i]
                        val first = if (i == 0) 0.3f else 1f
                        val p = rnd.nextFloat()
                        var at = 0f
                        fun hit(pr: Float) = p < (at + pr).also { at += pr }
                        when {
                            Qwerty.centers[c] == null -> taps += Tap(c, Float.NaN, Float.NaN) to wi
                            hit(sc.omit * first) -> mw.kinds += "omit"
                            hit(sc.double) -> { taps += tap(c, sc, rnd) to wi; taps += tap(c, sc, rnd) to wi; mw.kinds += "double" }
                            hit(sc.swap * first) && i + 1 < letters.length && Qwerty.centers[letters[i + 1]] != null && letters[i + 1] != c -> {
                                taps += tap(letters[i + 1], sc, rnd) to wi; taps += tap(c, sc, rnd) to wi; i++; mw.kinds += "swap"
                            }
                            hit(sc.extra) -> {
                                val nb = neighbour(c, rnd)
                                if (rnd.nextBoolean()) { taps += tap(nb, sc, rnd) to wi; taps += tap(c, sc, rnd) to wi } else { taps += tap(c, sc, rnd) to wi; taps += tap(nb, sc, rnd) to wi }
                                mw.kinds += "extra"
                            }
                            else -> taps += tap(c, sc, rnd) to wi
                        }
                        i++
                    }
                    if (wi < m.size - 1) {
                        if (rnd.nextFloat() < sc.join) { mw.kinds += "nospace" }
                        else taps += Tap(' ', SPACE_LEFT + 0.3f + rnd.nextFloat() * (SPACE_RIGHT - SPACE_LEFT - 0.6f) + B.gauss(rnd) * 0.25f, SPACE_MID - 0.15f + B.gauss(rnd) * sc.spaceSd) to wi
                    }
                }
                // ---- the keyboard
                val kb = Keys(rnd)
                kb.meant = m.map { it.word }
                for ((t, wi) in taps) {
                    if (t.x.isNaN()) { kb.letter(t.c, Float.NaN, Float.NaN); continue }
                    val (k, over) = keyAt(t.x, t.y, kb.word.isNotEmpty(), kb.word.toString(), kb.ctx, kb.ctx.isNotEmpty())
                    if (t.c == ' ') {
                        if (k == ' ') kb.space(t.x, t.y, over) else { m[wi].kinds += "spacehit"; kb.letter(k, t.x, t.y) }
                    } else {
                        if (k == ' ') { m[wi].kinds += "letterspace"; kb.space(t.x, t.y, over) }
                        else { if (k != t.c) m[wi].kinds += "slip"; kb.letter(k, t.x, t.y) }
                    }
                }
                kb.end()
                suggestNs += kb.suggestNs; suggests += kb.suggests; lookNs += kb.lookNs; looks += kb.looks; slowest = maxOf(slowest, kb.slowest)
                decNs += kb.decNs; decs += kb.decs; decScored += kb.decScored; chkNs += kb.chkNs; chks += kb.chks; lookTimes += kb.lookTimes
                // ---- what came out against what was meant
                val got = kb.ctx.map { it.lowercase() }
                val want = m.map { it.word.lowercase() }
                val right = align(got, want)
                val e = editDistance(got, want)
                words += want.size; errors += e; sentences++; if (e == 0) perfect++
                for ((wi, mw) in m.withIndex()) {
                    if (mw.kinds.isEmpty()) mw.kinds += "clean"
                    for (k in mw.kinds) { val t = tally.getOrPut(k) { Tally() }; t.n++; if (right[wi]) t.right++ }
                    val all = tally.getOrPut("all") { Tally() }; all.n++; if (right[wi]) all.right++
                    if (!right[wi]) {
                        val key = mw.kinds.joinToString("+")
                        val list = misses.getOrPut(key) { ArrayList() }
                        if (list.size < 60) list += "${mw.word}: ${kb.ctx.joinToString(" ")}  (typed: ${kb.raw.joinToString(" ")})"
                    }
                }
            }
        }
        val ms = (System.nanoTime() - t0) / 1e6
        println(String.format("real %s %s seed %d x%d: %d words, word errors %d (%.2f%%), sentences fully right %d of %d (%.1f%%) | %.1f ms a word; autocorrect %.2f ms, look back %.2f ms, slowest step %.0f ms",
            File(file).name, sc.name, seed, reps, words, errors, 100.0 * errors / words, perfect, sentences, 100.0 * perfect / sentences,
            ms / words, suggestNs / 1e6 / suggests.coerceAtLeast(1), lookNs / 1e6 / looks.coerceAtLeast(1), slowest / 1e6))
        if (lookTimes.isNotEmpty()) {
            lookTimes.sort()
            fun pc(q: Double) = lookTimes[((lookTimes.size - 1) * q).toInt()] / 1e6
            println(String.format("  look back: p50 %.0f ms, p90 %.0f, p99 %.0f, max %.0f; decoder %.1f ms x%d (candidates %.0f ms in all, model asked %d, new contexts %d, longest lock %.1f ms), sentence check %.1f ms x%d; model steps %d, scored %d",
                pc(0.5), pc(0.9), pc(0.99), pc(1.0), decNs / 1e6 / decs.coerceAtLeast(1), decs, (B.decoder.tFuzzy - fz0) / 1e6, B.decoder.lmCalls - lm0, decScored, B.decoder.longestHold / 1e6, chkNs / 1e6 / chks.coerceAtLeast(1), chks, (B.model?.steps ?: 0) - st0, (B.model?.scored ?: 0) - sc0))
        }
        val order = listOf("all", "clean", "slip", "omit", "double", "swap", "extra", "spell", "apos", "nospace", "spacehit", "letterspace")
        println("  " + (order + (tally.keys - order.toSet())).filter { it in tally }.joinToString("  ") { k ->
            val t = tally[k]!!; String.format("%s %.1f%% (%d)", k, 100.0 * t.right / t.n, t.n) })
        if (show > 0) for ((k, list) in misses.entries.sortedByDescending { it.value.size }) {
            println("  -- $k: ${list.size}${if (list.size >= 60) "+" else ""}")
            list.take(show).forEach { println("     $it") }
        }
    }

    private fun tap(c: Char, sc: Scenario, rnd: Random): Tap {
        val centre = Qwerty.centers[c]!!
        val o = offsets[rnd.nextInt(offsets.size)]
        return Tap(c, centre[0] + o[0] * sc.noise, centre[1] + o[1] * sc.noise + sc.low)
    }

    private fun neighbour(c: Char, rnd: Random): Char {
        val me = Qwerty.centers[c] ?: return c
        val near = Qwerty.centers.filter { (k, v) -> k != c && abs(v[0] - me[0]) <= 1.01f && abs(v[1] - me[1]) <= 1f }.keys.toList()
        return if (near.isEmpty()) c else near[rnd.nextInt(near.size)]
    }

    /** For each word of [want], whether it stands in [got] in a cheapest word-by-word alignment. */
    fun align(got: List<String>, want: List<String>): BooleanArray {
        val n = got.size; val w = want.size
        val dp = Array(n + 1) { IntArray(w + 1) }
        for (a in 0..n) dp[a][0] = a
        for (b in 0..w) dp[0][b] = b
        for (a in 1..n) for (b in 1..w) dp[a][b] = minOf(dp[a - 1][b] + 1, dp[a][b - 1] + 1, dp[a - 1][b - 1] + if (got[a - 1] == want[b - 1]) 0 else 1)
        val ok = BooleanArray(w)
        var a = n; var b = w
        while (a > 0 && b > 0) {
            if (got[a - 1] == want[b - 1] && dp[a][b] == dp[a - 1][b - 1]) { ok[b - 1] = true; a--; b-- }
            else if (dp[a][b] == dp[a - 1][b - 1] + 1) { a--; b-- }
            else if (dp[a][b] == dp[a - 1][b] + 1) a-- else b--
        }
        return ok
    }

    fun editDistance(got: List<String>, want: List<String>): Int {
        val dp = Array(got.size + 1) { IntArray(want.size + 1) }
        for (a in 0..got.size) dp[a][0] = a
        for (b in 0..want.size) dp[0][b] = b
        for (a in 1..got.size) for (b in 1..want.size) dp[a][b] = minOf(dp[a - 1][b] + 1, dp[a][b - 1] + 1, dp[a - 1][b - 1] + if (got[a - 1] == want[b - 1]) 0 else 1)
        return dp[got.size][want.size]
    }

    /**
     * The keyboard, as far as words go: what [TokalotKeyboard] does at each letter and space, with autocorrect, the
     * space bar's reach put right, the tap decoder and the look back, all run at once instead of in the background.
     */
    class Keys(val rnd: Random) {
        /** The text box, a word at a time. */
        val ctx = ArrayList<String>()
        /** What was typed for each word in [ctx], before any fix. */
        val raw = ArrayList<String>()
        val word = StringBuilder(); val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        private val pieces = ArrayList<TapDecoder.Piece>()
        private val typed = ArrayList<SentenceCheck.Typed>()
        private class Reach(val letter: Char?, val typed: String, val final: String, val ctxSize: Int)
        private var reach: Reach? = null
        /** What the last word went in as (two words for a split). */
        private var lastOut = ""
        var suggestNs = 0L; var suggests = 0; var lookNs = 0L; var looks = 0; var slowest = 0L
        var decNs = 0L; var decs = 0; var chkNs = 0L; var chks = 0; var decScored = 0
        val lookTimes = ArrayList<Long>()
        /** The words meant, for labelling proposals ([B.record]). */
        var meant: List<String> = emptyList()
        private fun meantAt(a: Int, n: Int): String? = if (a >= 0 && a + n <= meant.size) meant.subList(a, a + n).joinToString(" ") else null

        fun letter(c: Char, x: Float, y: Float) {
            word.append(c); xs += x; ys += y
        }

        fun space(x: Float, y: Float, over: Char?) {
            if (word.isEmpty()) return // a second space: nothing to end
            val typedNow = word.toString()
            endWord(x, y)
            val went = lastOut
            reach = if (!went.contains(' ') && (over != null || went.equals(typedNow, ignoreCase = true))) Reach(over, typedNow, went, ctx.size) else null
            lookBack(false)
        }

        fun end() {
            if (word.isNotEmpty()) { endWord(Float.NaN, Float.NaN); lookBack(true) }
        }

        private fun endWord(x: Float, y: Float) {
            rejoin()
            var t = word.toString()
            val start = ctx.isEmpty()
            if (start) t = t.replaceFirstChar { it.uppercaseChar() }
            val wx = xs.toFloatArray(); val wy = ys.toFloatArray()
            val s0 = System.nanoTime()
            B.meantNow = meantAt(ctx.size, 1)
            val r = B.suggest(t, ctx, wx, wy, start)
            B.meantNow = null
            val dt = System.nanoTime() - s0; suggestNs += dt; suggests++; slowest = maxOf(slowest, dt)
            var out = r.correction ?: t
            if (out != t) {
                B.record(Judge.Source.SPACE, ctx, t, out, emptyList(), false, wx, wy, meantAt(ctx.size, out.split(' ').size).takeIf { out.lowercase() == it?.lowercase() } ?: meantAt(ctx.size, 1))
                if (!B.allowed(Judge.Source.SPACE, ctx, t, out, emptyList(), false, wx, wy)) out = t
            }
            lastOut = out
            val parts = out.split(' ')
            for (p in parts) { ctx += p; raw += t }
            if (parts.size == 1) {
                val known = wx.size == t.length && wx.none { it.isNaN() }
                pieces += TapDecoder.Piece(t, out, if (known) wx else null, if (known) wy else null, x, y)
                while (pieces.size > TapDecoder.WINDOW) pieces.removeAt(0)
                typed += SentenceCheck.Typed(out, if (out == t && known) wx else null, if (out == t && known) wy else null)
            } else { pieces.clear(); for (p in parts) typed += SentenceCheck.Typed(p) }
            word.setLength(0); xs.clear(); ys.clear()
        }

        /** As [TokalotKeyboard.rejoin]: the word before, the letter the reach took and this word, put back together. */
        private fun rejoin() {
            val r = reach ?: return
            reach = null
            val second = word.toString()
            if (second.isEmpty() || ctx.size != r.ctxSize || !ctx.last().equals(r.final, ignoreCase = true)) return
            val before = ctx.subList(0, ctx.size - 1).toList()
            val m = B.model
            val letter = r.letter ?: KeyboardLearn.joinLetter(r.typed, second, B.words, m?.after(before)) ?: return
            val fits = r.letter == null || KeyboardLearn.joinFits(r.typed, r.letter, second, B.words, m?.after(before)) ||
                (B.words.probOf(second) < 0 && B.words.probOf(second.lowercase()) < 0 && second.all { it.isLetter() } &&
                    B.ac.suggest(r.typed + r.letter + second, before.lastOrNull(), null, null, true, prev2 = before.getOrNull(before.size - 2), next = m?.after(before)).correction != null &&
                    B.ac.suggest(second, r.final, null, null, true, prev2 = before.lastOrNull(), next = m?.after(before + r.final)).correction == null)
            if (!fits) return
            ctx.removeAt(ctx.size - 1); raw.removeAt(raw.size - 1)
            if (typed.isNotEmpty()) typed.removeAt(typed.size - 1)
            if (pieces.lastOrNull()?.shown == r.final) pieces.removeAt(pieces.size - 1) else pieces.clear()
            val joined = r.typed + letter + second
            word.setLength(0); word.append(joined)
            xs.clear(); ys.clear(); repeat(joined.length) { xs += Float.NaN; ys += Float.NaN }
        }

        /** As [TokalotKeyboard.lookBack]: the tap decoder over the last words, else the look back at one earlier word. */
        private fun lookBack(ended: Boolean) {
            if (!B.retro || ctx.size < 2) return
            val s0 = System.nanoTime()
            try {
                var m = 0
                while (m < minOf(pieces.size, ctx.size) && pieces[pieces.size - 1 - m].shown == ctx[ctx.size - 1 - m]) m++
                if (B.useDecoder && m > 0) {
                    val window = pieces.takeLast(m)
                    val lead = ctx.subList(0, ctx.size - m).toList()
                    val d0 = System.nanoTime(); val s0c = B.model?.scored ?: 0
                    val d = B.decoder.decode(lead, window)
                    decNs += System.nanoTime() - d0; decs++; decScored += (B.model?.scored ?: 0) - s0c
                    if (System.getProperty("slow") != null && System.nanoTime() - d0 > 120_000_000L)
                        println("SLOW decode ${(System.nanoTime() - d0) / 1000000} ms, new contexts ${(B.model?.scored ?: 0) - s0c}: ${window.joinToString(" ") { it.typed + (if (it.shown != it.typed) "(" + it.shown + ")" else "") }}")
                    val dl = d?.let { ctx.size - m + it.first }
                    val dRight = d?.let { ctx.subList(ctx.size - m + it.last + 1, ctx.size).toList() } ?: emptyList()
                    if (d != null) B.record(Judge.Source.DECODER, ctx.subList(0, dl!!), d.from, d.to, dRight, ended, null, null,
                        meantAt(dl, d.to.split(' ').size).takeIf { d.to.lowercase() == it?.lowercase() } ?: meantAt(dl, d.from.split(' ').size))
                    if (d != null && B.allowed(Judge.Source.DECODER, ctx.subList(0, dl!!), d.from, d.to, dRight, ended, null, null)) {
                        val a = ctx.size - m + d.first; val b = ctx.size - m + d.last
                        val rawA = raw[a]
                        repeat(b - a + 1) { ctx.removeAt(a); raw.removeAt(a); if (a < typed.size) typed.removeAt(a) }
                        for ((j, w) in d.to.split(' ').withIndex()) { ctx.add(a + j, w); raw.add(a + j, rawA); typed.add(minOf(a + j, typed.size), SentenceCheck.Typed(w)) }
                        pieces.clear()
                        return
                    }
                }
                if (typed.size != ctx.size) { typed.clear(); ctx.forEach { typed += SentenceCheck.Typed(it) } }
                val from = maxOf(0, ctx.size - 1 - SentenceCheck.AFTER)
                val c0 = System.nanoTime()
                val fixes = (from until (if (ended) ctx.size else ctx.size - 1)).mapNotNull { B.check.checkAt(typed, it, ended) }
                chkNs += System.nanoTime() - c0; chks++
                val fix = fixes.filter { it.sure }.maxByOrNull { it.gain } ?: return
                val fRight = ctx.subList(fix.index + 1, ctx.size).toList()
                val tx = typed.getOrNull(fix.index)
                B.record(Judge.Source.CHECK, ctx.subList(0, fix.index), fix.from, fix.to, fRight, ended, tx?.xs, tx?.ys, meantAt(fix.index, 1))
                if (!B.allowed(Judge.Source.CHECK, ctx.subList(0, fix.index), fix.from, fix.to, fRight, ended, tx?.xs, tx?.ys)) return
                ctx[fix.index] = fix.to; typed[fix.index] = SentenceCheck.Typed(fix.to)
                val pi = pieces.size - (ctx.size - fix.index)
                if (pi >= 0 && pi < pieces.size) pieces[pi] = TapDecoder.Piece(pieces[pi].typed, fix.to, pieces[pi].xs, pieces[pi].ys, pieces[pi].endX, pieces[pi].endY)
            } finally {
                val dt = System.nanoTime() - s0; lookNs += dt; looks++; slowest = maxOf(slowest, dt); lookTimes += dt
                if (ended) pieces.clear()
            }
        }
    }
}
