package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Autocorrect and suggestions on typed sentences (see [TypingBenchmark]). The bundled sample is 700 English sentences
 * (Mozilla Common Voice, CC0) and 4,160 real finger offsets (FUTO swipe.futo.org, MIT): tools/keyboard/make_typing_data.py.
 *
 * The limits below sit a little outside today's numbers. They catch a change that breaks something, not one that
 * makes it a point worse; to compare versions, read the printed report (gradle testReleaseUnitTest --tests
 * com.tokalot.app.TypingBenchmarkTest -i). Each [TypingBenchmark.Result] keeps examples of what went wrong
 * ([TypingBenchmark.Result.examples]). TYPING_SENTENCES=<text file> scores your own sentences instead (the limits
 * are then skipped).
 */
class TypingBenchmarkTest {
    private fun resource(name: String) = GZIPInputStream(javaClass.getResourceAsStream("/$name")!!).bufferedReader().readLines()
        .filter { it.isNotBlank() }

    private val offsets = resource("typing-offsets.tsv.gz").map { l -> l.split('\t').let { floatArrayOf(it[0].toFloat(), it[1].toFloat()) } }
    private val bundled = resource("typing-sentences.txt.gz")
    private val benchmark = TypingBenchmark(KeyboardTest.words, offsets)

    @Test fun sameSeedSameNumbers() {
        val a = benchmark.run(bundled.take(150), TypingBenchmark.SCENARIOS[1])
        val b = benchmark.run(bundled.take(150), TypingBenchmark.SCENARIOS[1])
        assertEquals(a.typos, b.typos); assertEquals(a.fixed, b.fixed); assertEquals(a.wrongChanges, b.wrongChanges)
    }

    @Test fun typedSentences() {
        val own = System.getenv("TYPING_SENTENCES")?.let { File(it).readLines().filter { l -> l.isNotBlank() } }
        val results = TypingBenchmark.SCENARIOS.map { benchmark.run(own ?: bundled, it) }
        results.forEach { r -> r.lines().forEach(::println) }
        if (own != null) return
        val (careful, typical, hurried) = results
        fun pct(a: Int, b: Int) = 100.0 * a / b
        // Good words left alone.
        assertTrue(pct(careful.wrongChanges, careful.clean + careful.unknown) < 1.5)
        assertTrue(pct(typical.wrongChanges, typical.clean + typical.unknown) < 1.5)
        // Typos: fixed, and not turned into the wrong word.
        assertTrue(pct(typical.fixed, typical.typos) > 48)
        assertTrue(pct(hurried.fixed, hurried.typos) > 47)
        assertTrue(pct(typical.changedWrong, typical.typos) < 14)
        // The bar before anything is typed.
        assertTrue(pct(typical.predictionHit, typical.predicted) > 12.5)
    }

    @Test fun runTogetherWords() {
        val r = benchmark.run(bundled, TypingBenchmark.JOINS)
        r.lines().forEach(::println)
        fun pct(a: Int, b: Int) = 100.0 * a / b
        // Missing a space must not make the keyboard rewrite good words, and the splitting that exists keeps working.
        assertTrue(pct(r.wrongChanges, r.clean + r.unknown) < 1.5)
        assertTrue(pct(r.joinSplit, r.joined) > 20)
        assertTrue(pct(r.joinWrong, r.joined) < 6)
    }
}
