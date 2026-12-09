package com.tokalot.app

import kotlin.random.Random

/**
 * Types real sentences the way a thumb does and scores what autocorrect and the suggestion bar do with them.
 *
 * Every letter is a tap: the key's centre plus a finger offset drawn from [offsets] (how far real people's touches
 * land from the centre of the key they meant, in key widths across and rows down; see tools/keyboard/make_swipes.py's
 * data). A [Scenario] adds slips on top: a letter left out, doubled, two swapped, or a tap that lands on the next key.
 * It is a model of typing, not a person: use the numbers to compare one version of the keyboard with another, never
 * as "how often it is right in real life".
 *
 * Words go in as the keyboard gets them: the previous word is whatever was committed (so a correction that was made
 * carries on into the next word's context), and the words before are never retyped.
 */
class TypingBenchmark(private val words: KeyboardWords, private val offsets: List<FloatArray>) {
    /** [join]: how often the space between two words is missed, per word boundary (the two words go in as one). */
    class Scenario(val name: String, val omit: Float, val double: Float, val swap: Float, val slip: Float, val join: Float = 0f)

    /** The same finger noise in all three; what changes is how often a slip happens (per letter). */
    companion object {
        val SCENARIOS = listOf(
            Scenario("careful (finger noise only)", 0f, 0f, 0f, 0f),
            Scenario("typical", 0.008f, 0.004f, 0.004f, 0.01f),
            Scenario("hurried", 0.025f, 0.012f, 0.012f, 0.03f),
        )
        /** Missed spaces are scored on their own so the three above keep their numbers. */
        val JOINS = Scenario("missed spaces (finger noise, 5% of word boundaries)", 0f, 0f, 0f, 0f, join = 0.05f)
    }

    /** Counts for one scenario. */
    class Result(val scenario: Scenario) {
        var clean = 0; var cleanKept = 0
        /** Words not in the list (names, slang): a correction of one of these is a wrong change too. */
        var unknown = 0; var unknownKept = 0
        var typos = 0; var fixed = 0; var offered = 0; var changedWrong = 0
        var joined = 0; var joinSplit = 0; var joinWrong = 0
        var predicted = 0; var predictionHit = 0
        val micros = ArrayList<Long>()
        /** A few of each kind of mistake, for reading: what was meant, what was typed, what the keyboard did, the word before. */
        val examples = ArrayList<String>()

        private fun pct(a: Int, b: Int) = if (b == 0) "n/a" else "%.2f%%".format(100.0 * a / b)
        val wrongChanges get() = (clean - cleanKept) + (unknown - unknownKept)
        fun lines(): List<String> = listOf(
            "${scenario.name}:",
            "  good words wrongly changed   ${pct(wrongChanges, clean + unknown)}   (${wrongChanges} of ${clean + unknown}; ${unknown - unknownKept} of ${unknown} not in the list)",
            "  typos fixed                  ${pct(fixed, typos)}   ($fixed of $typos)",
            "  typos not fixed, right word offered on the bar  ${pct(offered, typos)}",
            "  typos changed to a wrong word  ${pct(changedWrong, typos)}",
            "  next word among the 3 shown  ${pct(predictionHit, predicted)}   ($predicted words)",
        ) + (if (joined == 0) emptyList() else listOf(
            "  two words run together, split right  ${pct(joinSplit, joined)}   ($joinSplit of $joined)",
            "  two words run together, changed to something else  ${pct(joinWrong, joined)}",
        )) + listOf(
            "  time to work out one word    median %.2f ms, 95th percentile %.2f ms".format(
                micros.sorted().let { it[it.size / 2] } / 1000.0, micros.sorted().let { it[it.size * 95 / 100] } / 1000.0),
        )
    }

    private fun tokens(sentence: String): List<String> = sentence.lowercase().split(Regex("\\s+"))
        .map { t -> t.filter { it.isLetter() && it.code < 128 || it == '\'' }.trim('\'') }
        .filter { it.isNotEmpty() }

    fun run(sentences: List<String>, scenario: Scenario, seed: Int = 1): Result {
        val rnd = Random(seed)
        val ac = Autocorrect(words)
        val r = Result(scenario)
        val rows = Qwerty.centers
        for (sentence in sentences) {
            var prev: String? = null
            var prev2: String? = null
            val toks = tokens(sentence)
            var at = 0
            while (at < toks.size) {
                var intended = toks[at++]
                // A missed space: this word and the next go in as one.
                var second: String? = null
                if (scenario.join > 0f && at < toks.size && rnd.nextFloat() < scenario.join) { second = toks[at++]; intended += second }
                // What the thumbs did: each letter a tap near its key, plus the slips.
                val chars = StringBuilder(); val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
                fun tap(c: Char, slipTo: Char? = null) {
                    chars.append(c)
                    val centre = rows[slipTo ?: c]
                    if (centre == null) { xs += Float.NaN; ys += Float.NaN; return }
                    val o = offsets[rnd.nextInt(offsets.size)]
                    xs += centre[0] + o[0]; ys += centre[1] + o[1]
                }
                var i = 0
                while (i < intended.length) {
                    val c = intended[i]
                    val p = if (second != null) 1f else rnd.nextFloat() // run-together words get finger noise only
                    when {
                        c !in rows -> tap(c)
                        i == 0 && p < scenario.omit + scenario.double + scenario.swap -> tap(c) // the first letter is rarely dropped, doubled or swapped
                        p < scenario.omit -> {}
                        p < scenario.omit + scenario.double -> { tap(c); tap(c) }
                        p < scenario.omit + scenario.double + scenario.swap && i + 1 < intended.length && intended[i + 1] in rows -> { tap(intended[i + 1]); tap(c); i++ }
                        p < scenario.omit + scenario.double + scenario.swap + scenario.slip -> tap(c, neighbour(c, rnd))
                        else -> tap(c)
                    }
                    i++
                }
                val typed = chars.toString()
                if (typed.isEmpty()) continue
                val t0 = System.nanoTime()
                val res = ac.suggest(typed, prev, xs.toFloatArray(), ys.toFloatArray(), true, false, false, prev2)
                r.micros += (System.nanoTime() - t0) / 1000
                val committed = (res.correction ?: typed).lowercase()
                // "dont" meant, "don't" made: right (the sentences come with their apostrophes taken out).
                fun same(a: String, b: String) = KeyboardWords.key(a) == KeyboardWords.key(b)
                if (second != null) {
                    r.joined++
                    val parts = committed.trim().split(' ')
                    if (parts.size == 2 && same(parts[0], intended.dropLast(second.length)) && same(parts[1], second)) r.joinSplit++
                    else if (committed != typed.lowercase()) { r.joinWrong++; r.examples += "JOINWRONG\t${intended.dropLast(second.length)} $second\t$typed\t$committed\t${prev ?: ""}" }
                    else r.examples += "JOINMISSED\t${intended.dropLast(second.length)} $second\t$typed\t$committed\t${prev ?: ""}"
                    prev2 = if (parts.size >= 2) parts[parts.size - 2] else prev; prev = parts.last()
                    continue
                }
                val known = words.formsOf(KeyboardWords.key(intended)).isNotEmpty()
                if (typed == intended) {
                    if (known) { r.clean++; if (same(committed, intended)) r.cleanKept++ else r.examples += "WRONGCHANGE\t$intended\t$typed\t$committed\t${prev ?: ""}" } else { r.unknown++; if (same(committed, intended)) r.unknownKept++ }
                } else {
                    r.typos++
                    when {
                        same(committed, intended) -> r.fixed++
                        res.shown.any { same(it, intended) } -> { r.offered++; if (committed != typed.lowercase()) r.changedWrong++ }
                        committed != typed.lowercase() -> { r.changedWrong++; r.examples += "TYPOWRONG\t$intended\t$typed\t$committed\t${prev ?: ""}" }
                        else -> r.examples += "TYPOMISSED\t$intended\t$typed\t$committed\t${prev ?: ""}"
                    }
                }
                // Next word: the bar before anything is typed, after the words committed so far.
                val before = if (prev == null) ac.predict(null, 3) else ac.predict(prev, 3, prev2)
                r.predicted++
                if (before.any { same(it, intended) }) r.predictionHit++
                prev2 = prev; prev = committed
            }
        }
        return r
    }

    /** A tap that lands on a key beside the one meant. */
    private fun neighbour(c: Char, rnd: Random): Char {
        val me = Qwerty.centers[c] ?: return c
        val near = Qwerty.centers.filter { (k, v) ->
            k != c && kotlin.math.abs(v[0] - me[0]) <= 1.01f && kotlin.math.abs(v[1] - me[1]) <= 1f
        }.keys.toList()
        return if (near.isEmpty()) c else near[rnd.nextInt(near.size)]
    }
}
