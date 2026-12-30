package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the user typed on purpose stays: the letters of an abbreviation typed in lower case ("ai" isn't "air",
 * "ttf" isn't another word), and a word put back stays put back in that app even when the app starts its text
 * box over ([AppKeeps]).
 */
class DeliberateInputTest {
    private val model get() = SmartAutocorrectTest.model
    private fun after(s: String) = model.after(if (s.isEmpty()) emptyList() else s.split(' '))
    private fun fixed(sentence: String, typed: String): String? {
        val ctx = if (sentence.isEmpty()) emptyList() else sentence.split(' ')
        return SmartAutocorrectTest.ac().suggest(typed, ctx.lastOrNull(), null, null, true, false, prev2 = ctx.getOrNull(ctx.size - 2), next = after(sentence)).correction
    }

    @Test fun abbreviationLettersAreKnown() {
        val ac = SmartAutocorrectTest.ac()
        for (w in listOf("ai", "Ai", "ttf", "pdf")) assertNotNull(w, ac.abbreviation(w))
        // Real words, short forms and capitals inside a word are not abbreviations here.
        for (w in listOf("air", "u", "idk", "aI", "the", "a", "us", "ok")) assertNull(w, ac.abbreviation(w))
    }

    @Test fun abbreviationLettersStayAsTyped() {
        for ((s, w) in listOf("i asked" to "ai", "we use" to "ai", "i saved it as" to "ttf", "send me the" to "pdf", "" to "ai"))
            assertNull("$s $w", fixed(s, w))
    }

    @Test fun slangAndHeldLettersStayAsTyped() {
        for ((s, w) in listOf("i am" to "tf", "" to "alr", "it is" to "soo", "that is" to "wayyyy")) assertNull("$s $w", fixed(s, w))
        // Slips from the same day's typing are still fixed.
        for ((s, w, to) in listOf(Triple("i", "havw", "have"), Triple("i am", "usinf", "using"))) assertEquals(to, fixed(s, w))
    }

    @Test fun aSlipTheSentencePlainlyWantsIsStillFixed() {
        // WS and BT are abbreviations too, but here they are slips ("was" or "as", "by"), not abbreviations.
        assertNotNull(fixed("sorry i missed your call", "ws"))
        assertEquals("by", fixed("can you believe how fast this year went", "bt"))
    }

    @Test fun theLookBackLeavesThemToo() {
        val check = SentenceCheck(SmartAutocorrectTest.words, model, SmartAutocorrectTest.ac())
        for (s in listOf("i asked ai about it", "ai is getting better", "i need the ttf file")) {
            val fixes = check.check(s.split(' ').map { SentenceCheck.Typed(it) }, 0, true)
            assertTrue(s, fixes.none { it.from.equals("ai", true) || it.from.equals("ttf", true) })
        }
    }

    @Test fun aWordPutBackStaysPutBackInThatApp() {
        var now = 1_000_000L
        val k = AppKeeps { now }
        k.add("chat", "Ai")
        assertTrue(k.has("chat", "ai"))
        assertFalse(k.has("mail", "ai"))
        now += AppKeeps.HOLD_MS - 1
        assertTrue(k.has("chat", "AI"))
        now += 2
        assertFalse(k.has("chat", "ai"))
        k.add(null, "x"); k.remove(null, "X")
        assertFalse(k.has(null, "x"))
    }

    @Test fun itStaysSmall() {
        var now = 0L
        val k = AppKeeps { now }
        repeat(AppKeeps.MAX * 2) { now++; k.add("a", "w$it") }
        assertTrue(k.has("a", "w${AppKeeps.MAX * 2 - 1}"))
        assertFalse(k.has("a", "w0"))
    }
}

/** With the sentence model, slips that happen to spell an abbreviation are still fixed where the sentence wants the word. */
class AbbreviationSlipTest {
    @Test fun nadIsAnd() {
        val model = SmartAutocorrectTest.model
        val r = SmartAutocorrectTest.ac().suggest("nad", "bread", null, null, true, false, next = model.after(listOf("bread"))).correction
        assertEquals("and", r)
    }
}
