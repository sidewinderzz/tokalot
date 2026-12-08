package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Per-app counts, the autocorrect diary, one hand or two, and the shared typing counts. */
class AutocorrectFitTest {
    @Test fun anAppWhereFixesAreUndoneGoesGentler() {
        val s = AppStyle()
        repeat(20) { s.fixed("app.a") }
        assertEquals(Strength.NORMAL, s.strength("app.a", Strength.NORMAL))
        repeat(6) { s.undid("app.a") }
        assertEquals(Strength.GENTLE, s.strength("app.a", Strength.NORMAL))
        assertEquals(Strength.NORMAL, s.strength("app.a", Strength.BOLD))
        assertEquals(Strength.GENTLE, s.strength("app.a", Strength.GENTLE))
        // Another app is its own, and one with little typing says nothing yet.
        assertEquals(Strength.NORMAL, s.strength("app.b", Strength.NORMAL))
        repeat(3) { s.fixed("app.c"); s.undid("app.c") }
        assertNull(s.undoRate("app.c"))
        assertEquals(Strength.NORMAL, s.strength(null, Strength.NORMAL))
    }

    @Test fun oldCountsFade() {
        val s = AppStyle()
        repeat(20) { s.fixed("a"); s.undid("a") }
        assertTrue(s.undoRate("a")!! > 0.9f)
        repeat(300) { s.fixed("a") }
        assertTrue(s.undoRate("a")!! < AppStyle.UNDONE)
    }

    @Test fun formalFollowsTheStyleUntilShortFormsArePutBack() {
        val s = AppStyle()
        assertTrue(s.formal("mail", Style.FORMAL))
        assertFalse(s.formal("chat", Style.CASUAL))
        s.fixed("mail"); s.undid("mail", style = true)
        assertTrue(s.formal("mail", Style.FORMAL))
        s.fixed("mail"); s.undid("mail", style = true)
        assertFalse(s.formal("mail", Style.FORMAL))
        assertTrue(s.formal("other", Style.FORMAL))
    }

    @Test fun appCountsSurviveSaving() {
        val s = AppStyle()
        repeat(15) { s.fixed("a.b") }; repeat(5) { s.undid("a.b", style = true) }
        assertTrue(s.changed)
        val back = AppStyle.parse(s.serialize())
        assertEquals(s.undoRate("a.b")!!, back.undoRate("a.b")!!, 0.001f)
        assertFalse(back.formal("a.b", Style.FORMAL))
        assertEquals(listOf(Triple("a.b", 15, 5)), back.all())
        assertTrue(AppStyle.parse("junk\n\ta\tb\tc\nx\t-1\t0\t0\n").all().isEmpty())
        s.clear(); assertTrue(s.all().isEmpty())
    }

    @Test fun diaryKeepsTheLastFixes() {
        val log = FixLog()
        assertNull(log.add(1, "app", "same", "same", "slip"))
        assertNull(log.add(1, "app", " ", "x", "slip"))
        val e = log.add(5, "app", "teh", "the", Autocorrect.Why.SLIP)
        assertNotNull(e)
        log.add(6, null, "by", "buy", Autocorrect.Why.SOUND)
        log.undone(e)
        assertEquals(listOf("by", "teh"), log.entries().map { it.typed })
        assertEquals(1, log.undoneCount)
        val back = FixLog.parse(log.serialize())
        assertEquals(2, back.size)
        assertTrue(back.entries().last().undone)
        assertEquals("the", back.entries().last().fixed)
        assertEquals(Autocorrect.Why.SOUND, back.entries().first().why)
        repeat(FixLog.MAX + 50) { log.add(10L + it, "a", "w$it", "x$it", "") }
        assertEquals(FixLog.MAX, log.size)
        assertEquals("w${FixLog.MAX + 49}", log.entries().first().typed)
        assertEquals(0, FixLog.parse("garbage\n1\t2\n").size)
        log.clear(); assertEquals(0, log.size)
    }

    @Test fun neverAgainKeepsAWordAsTyped() {
        val l = LearnLog()
        assertFalse(l.keeps("Thx"))
        l.never("Thx")
        assertTrue(l.keeps("thx"))
        assertTrue(LearnLog.parse(l.serialize()).keeps("thx"))
    }

    /** Taps alternating near and far (crossing the middle), [near] and [far] ms apart. */
    private fun type(h: Hands, near: Long, far: Long, pairs: Int = 40) {
        var t = 1000L
        repeat(pairs) {
            h.tap(2f, t); t += near; h.tap(3f, t)          // near, same side
            t += far; h.tap(8f, t)                          // far, across
            t += near; h.tap(7.5f, t)
            t += far
        }
    }

    @Test fun oneHandIsToldFromTwoByRhythm() {
        val h = Hands()
        assertFalse(h.oneHanded)
        type(h, near = 180, far = 300)
        assertTrue(h.oneHanded)
        // Two thumbs: the far key is as quick as the near one.
        type(h, near = 200, far = 170)
        assertFalse(h.oneHanded)
    }

    @Test fun pausesAndUnclearRhythmChangeNothing() {
        val h = Hands()
        type(h, near = 180, far = 2000) // every far gap is a pause: not counted
        assertFalse(h.oneHanded)
        type(h, near = 180, far = 300)
        assertTrue(h.oneHanded)
        type(h, near = 200, far = 230) // in between: stays as it was
        assertTrue(h.oneHanded)
        h.gap()
        h.tap(1f, 5_000_000)
        assertTrue(h.oneHanded)
    }

    @Test fun sharedCountsAreRoundedSingleWords() {
        assertEquals(3, TypingHistory.rounded(3)); assertEquals(3, TypingHistory.rounded(4)); assertEquals(5, TypingHistory.rounded(7)); assertEquals(8, TypingHistory.rounded(8))
        assertEquals(TypingHistory.rounded(1000), TypingHistory.rounded(1001))
        val h = TypingHistory()
        repeat(7) { h.used("tokalot", "the", "open") }
        repeat(2) { h.used("rare", null) }
        val shared = h.shared()
        assertEquals(mapOf("tokalot" to 5), shared)
        assertTrue(shared.keys.none { it.contains(' ') })
    }

    @Test fun countsFromOtherPhonesOnlyAdd() {
        val h = TypingHistory()
        repeat(5) { h.used("mine", null) }
        h.saved()
        h.absorb(mapOf("mine" to 3, "theirs" to 9))
        assertEquals(5, h.count("mine")); assertEquals(9, h.count("theirs"))
        assertTrue(h.changed)
        assertEquals(mapOf("a" to 4, "b" to 2), TypingHistory.most(mapOf("a" to 4), mapOf("a" to 1, "b" to 2)))
        val text = TypingHistory.encodeShared(mapOf("b" to 2, "a" to 4))
        assertEquals("{\"a\":4,\"b\":2}", text)
        assertEquals(mapOf("a" to 4, "b" to 2), TypingHistory.decodeShared(text))
        assertTrue(TypingHistory.decodeShared("not json").isEmpty())
        assertTrue(TypingHistory.decodeShared("{\"two words\":3,\"x\":\"y\",\"z\":0}").isEmpty())
        val big = (1..2000).associate { "w$it" to it }
        assertEquals(TypingHistory.SHARED_MAX, TypingHistory.most(big, emptyMap()).size)
    }
}
