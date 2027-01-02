package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The neural judge ([Judge]): the shipped weights load, and it lets plain fixes through and stops changes to words typed on purpose. */
class JudgeTest {
    private val judge: Judge by lazy {
        Judge.load(SmartAutocorrectTest.words, SmartAutocorrectTest.model,
            File("src/main/assets/keyboard/judge.txt").readText())!!
    }
    private fun ws(s: String) = if (s.isEmpty()) emptyList() else s.split(' ')

    @Test fun shippedWeightsLoad() {
        assertNotNull(Judge.load(SmartAutocorrectTest.words, null, File("src/main/assets/keyboard/judge.txt").readText()))
        assertNull(Judge.load(SmartAutocorrectTest.words, null, "3 2\n1 2 3"))
    }

    @Test fun featuresHaveTheRightSize() {
        assertEquals(Judge.IN, judge.features(Judge.Source.SPACE, ws("i asked"), "ai", "air", emptyList(), false, null, null).size)
    }

    @Test fun plainSlipFixesGoThrough() {
        assertTrue(judge.ok(Judge.Source.SPACE, ws("i think"), "tge", "the"))
        assertTrue(judge.ok(Judge.Source.SPACE, ws("can you"), "hrlp", "help"))
        assertTrue(judge.ok(Judge.Source.SPACE, ws("see you"), "tomorow", "tomorrow"))
    }

    @Test fun abbreviationLettersAreLessLikelyChanged() {
        val ai = judge.p(Judge.Source.SPACE, ws("i asked"), "ai", "air")
        val slip = judge.p(Judge.Source.SPACE, ws("i think"), "tge", "the")
        assertTrue("ai->air $ai vs tge->the $slip", ai < slip)
        assertFalse(judge.p(Judge.Source.SPACE, ws("i asked"), "ai", "air").isNaN())
    }
}
