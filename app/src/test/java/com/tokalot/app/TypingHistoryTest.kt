package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TypingHistoryTest {
    private fun word(i: Int) = "w$i"

    /** A history that is already full of words typed twice: 4,000 of them. */
    private fun seasoned(): TypingHistory {
        val h = TypingHistory()
        repeat(2) { for (i in 0 until 4000) h.used(word(i), null) }
        return h
    }

    @Test fun aNewWordSurvivesWhenTheHistoryIsFull() {
        val h = seasoned()
        // 2,500 more new words, each typed once: the table goes over its limit on the way.
        for (i in 4000 until 6500) h.used(word(i), null)
        assertEquals("the newest word is still there", 1, h.count(word(6499)))
        assertEquals("so is one from before the table was full", 1, h.count(word(5000)))
    }

    @Test fun wordsTypedOftenOutliveNewOnes() {
        val h = TypingHistory()
        repeat(12) { h.used("often", null) }
        for (i in 0 until 9000) h.used(word(i), null)
        assertEquals(12, h.count("often"))
    }

    @Test fun pairsAreKeptToo() {
        val h = TypingHistory()
        for (i in 0 until 8000) h.used(word(i + 1), word(i))
        assertEquals(1, h.pairCount(word(7998), word(7999)))
        assertEquals(1, h.pairCount(word(7999), word(8000)))
    }

    @Test fun staysWithinItsLimit() {
        val h = TypingHistory()
        for (i in 0 until 20000) h.used(word(i), word(i - 1), word(i - 2))
        val kept = h.serialize().lines().count { it.isNotEmpty() }
        assertTrue("$kept lines", kept <= 3 * TypingHistory.MAX)
    }

    @Test fun savedAndLoadedAgainItKeepsTheSameThings() {
        val h = seasoned()
        for (i in 4000 until 6500) h.used(word(i), null)
        val again = TypingHistory.parse(h.serialize())
        for (i in listOf(0, 3999, 4000, 6499)) assertEquals(word(i), h.count(word(i)), again.count(word(i)))
        // and it goes on keeping the newest after a reload
        for (i in 6500 until 9000) again.used(word(i), null)
        assertEquals(1, again.count(word(8999)))
    }
}
