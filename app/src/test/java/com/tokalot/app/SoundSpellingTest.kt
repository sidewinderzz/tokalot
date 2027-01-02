package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Words spelled the way they sound, texting style ("cud" for could, "luv"), stay as typed ([Autocorrect.soundSpelling]). */
class SoundSpellingTest {
    private val model get() = SmartAutocorrectTest.model
    private val ac = SmartAutocorrectTest.ac()

    @Test fun respellingsComeFromRules() {
        assertTrue(Autocorrect.respell("could").contains("cud"))
        assertTrue(Autocorrect.respell("love").contains("luv"))
        assertTrue(Autocorrect.respell("whatever").contains("whateva"))
        assertTrue(Autocorrect.respell("tonight").contains("tonite"))
    }

    @Test fun knownSoundSpellings() {
        for ((s, w) in listOf("cud" to "could", "wud" to "would", "shud" to "should", "luv" to "love", "wat" to "what",
                "neva" to "never", "thanx" to "thanks", "Cud" to "could"))
            assertEquals(s, w, ac.soundSpelling(s))
        // Real, common words are themselves ("were" isn't "where"); capitals inside mean something else.
        for (s in listOf("were", "the", "over", "cUd", "ud", "at")) assertNull(s, ac.soundSpelling(s))
    }

    @Test fun theyStayAtTheSpace() {
        for ((s, w) in listOf("i" to "cud", "we" to "cud", "u" to "shud", "i" to "wud", "i" to "luv", "" to "wat", "i dunno" to "wat")) {
            val ctx = if (s.isEmpty()) emptyList() else s.split(' ')
            assertNull("$s $w", ac.suggest(w, ctx.lastOrNull(), null, null, true, false, prev2 = ctx.getOrNull(ctx.size - 2), next = model.after(ctx)).correction)
        }
    }

    @Test fun theLookBackLeavesThemToo() {
        val c = SentenceCheck(SmartAutocorrectTest.words, model, ac)
        for (line in listOf("i cud go tomorrow if u want", "he cud have told me", "she shud be home soon", "i wud say yes")) {
            val ws = line.split(' ')
            val typed = ws.map { SentenceCheck.Typed(it) }
            for (i in ws.indices) {
                val f = c.checkAt(typed, i, true)
                assertTrue("$line: ${f?.from} -> ${f?.to}", f == null || ac.soundSpelling(f.from) == null)
            }
        }
    }
}
