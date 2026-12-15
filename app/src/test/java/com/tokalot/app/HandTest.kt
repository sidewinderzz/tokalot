package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One-handed mode: where the keys go, and that every key can still be hit there. */
class HandTest {
    @Test fun fullWidthUsesAllOfIt() = assertEquals(0f to 1080f, Hand.OFF.place(1080f))

    @Test fun keysSitAgainstTheirSide() {
        val (left, width) = Hand.LEFT.place(1080f)
        assertEquals(0f, left, 0f)
        val (right, sameWidth) = Hand.RIGHT.place(1080f)
        assertEquals(width, sameWidth, 0f)
        assertEquals(1080f, right + sameWidth, 0.01f)
        assertTrue("the rail is wide enough to tap (48 dp on a 360 dp phone)", Hand.LEFT.place(360f).second <= 360f - 48f)
    }

    @Test fun swapGoesToTheOtherSideAndIdsRoundTrip() {
        assertEquals(Hand.RIGHT, Hand.LEFT.other)
        assertEquals(Hand.LEFT, Hand.RIGHT.other)
        for (h in Hand.entries) assertEquals(h, Hand.of(h.id))
        assertEquals(Hand.OFF, Hand.of(null))
        assertEquals(Hand.OFF, Hand.of("middle"))
    }

    @Test fun everyKeyIsHitAtItsCentreOnNarrowKeys() {
        for (page in listOf(Layouts.letters(true, true), Layouts.symbols(), Layouts.moreSymbols(), Layouts.numbers(false), Layouts.numbers(true))) {
            page.layout(Hand.RIGHT.place(1080f).second, 130f, 13f, 24f)
            for (k in page.keys) assertEquals(k, page.keyAt(k.cx, k.cy))
        }
    }

    @Test fun aTouchInTheSideMarginIsTheKeyBesideIt() {
        val page = Layouts.letters(false, true)
        page.layout(800f, 130f, 13f, 24f)
        val y = page.rows[0].keys[0].cy
        assertEquals('q'.code, page.keyAt(-5f, y)?.code)
        assertEquals('p'.code, page.keyAt(805f, y)?.code)
    }
}
