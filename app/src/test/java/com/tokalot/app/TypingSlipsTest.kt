package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The slips the realistic typing bench (tools/keyboard/bench, `real`) found most often in 1.85: apostrophes left out
 * or hit wrong, letters left out of short words, spaces missed with no letter on the space bar, and a wrong real word
 * at the end of a sentence.
 */
class TypingSlipsTest {
    private val model get() = SmartAutocorrectTest.model
    private fun after(s: String) = model.after(if (s.isEmpty()) emptyList() else s.split(' '))

    /** What space does to [typed] after [sentence] (lower case words), as the keyboard asks: with the sentence model. */
    private fun fixed(sentence: String, typed: String, autoCap: Boolean = false): String? {
        val ctx = if (sentence.isEmpty()) emptyList() else sentence.split(' ')
        return SmartAutocorrectTest.ac().suggest(typed, ctx.lastOrNull(), null, null, true, autoCap, prev2 = ctx.getOrNull(ctx.size - 2), next = after(sentence)).correction
    }

    @Test fun anApostropheLeftOutIsPutBack() {
        assertEquals("I'm", fixed("", "Im", autoCap = true))
        assertEquals("can't", fixed("i", "cant"))
        // At the start of a sentence "ill", "id" and "lets" are nearly always "I'll", "I'd" and "let's".
        assertEquals("I'll", fixed("", "Ill", autoCap = true))
        assertEquals("I'd", fixed("", "Id", autoCap = true))
        assertEquals("Let's", fixed("", "Lets", autoCap = true))
        // "lets" with someone to do it is the verb; where the next word is "us" it isn't.
        assertEquals("let's", fixed("so", "lets"))
        assertEquals("let's", fixed("come on", "lets"))
        assertNull(fixed("she never", "lets"))
        assertNull(fixed("my boss", "lets"))
    }

    @Test fun aWordWithItsApostropheKeepsIt() {
        // The apostrophe was typed: the word meant has one too, and usually the same ending.
        assertEquals("she's", fixed("and", "she'a"))
        assertEquals("I'm", fixed("", "O'm", autoCap = true))
        assertEquals("They're", fixed("", "Rhey're", autoCap = true))
        assertEquals("He's", fixed("", "Ge's", autoCap = true))
    }

    @Test fun aShortWordWithALetterLeftOut() {
        assertEquals("can", fixed("i", "cn"))
        // Mid-sentence, two letters no word explains stay: not an abbreviation the sentence doesn't expect, and not
        // a long word finished from a slip ("following").
        assertNull(fixed("i sent the", "fp"))
        assertNull(fixed("check the", "fp"))
    }

    @Test fun theGOfIngLeftOff() {
        // The g dropped on purpose, the way people text ("goin", "doin", "comin"), stays: casual English (2.05).
        assertNull(fixed("i'm", "goin"))
        assertNull(fixed("what are you", "doin"))
        assertNull(fixed("are you", "comin"))
        assertEquals("length", fixed("the", "lenth"))
        // Only after an n that was typed: "kub" is no "kung".
        assertNull(fixed("i use the", "kub"))
    }

    @Test fun commonTwoLetterWordsSplitOff() {
        assertEquals("if the", fixed("let me know", "ifthe"))
        assertEquals("if you", fixed("", "ifyou"))
    }

    @Test fun theEndOfTheSentenceCounts() {
        val c = SmartAutocorrectTest.check()
        val wide = c.checkAt(SmartAutocorrectTest.typed("let me check with my wide"), 5, ended = true)
        assertNotNull(wide)
        assertEquals("wife", wide!!.to)
        assertTrue(wide.sure)
        assertNull(c.checkAt(SmartAutocorrectTest.typed("the road is very wide"), 4, ended = true)?.takeIf { it.sure })
    }

    @Test fun shortFormsTheModelSpellsLikeOtherWords() {
        val c = SmartAutocorrectTest.check()
        fun sure(s: String) = c.check(SmartAutocorrectTest.typed(s), 0, true).filter { it.sure }.map { it.from + "->" + it.to }
        assertEquals(listOf("ill->I'll"), sure("ok ill be there in ten minutes"))
        assertEquals(listOf("id->I'd"), sure("i think id rather stay home"))
        assertEquals(listOf("shed->she'd"), sure("she said shed be here by six"))
        assertEquals(listOf("hell->he'll"), sure("he said hell call you tomorrow"))
        for (fine in listOf("he felt ill after lunch so he left early", "they asked for my id at the door", "we built a new shed this summer",
            "it was hot as hell today", "she found a big shell on the beach", "my boss lets me leave early on fridays"))
            assertEquals(fine, emptyList<String>(), sure(fine))
    }
}

/** Spaces missed where no letter took the space bar's place: "attje", "sawthefunniest", and lone letters left of a word. */
class MissedSpaceTest {
    private fun decoder() = TapDecoder(SmartAutocorrectTest.words, SmartAutocorrectTest.model, SmartAutocorrectTest.ac())
    private fun pieces(s: String) = s.split(' ').map { TapDecoder.Piece(if (it == "I") "i" else it, it) }
    private fun read(before: String, typed: String) =
        decoder().decode(if (before.isEmpty()) emptyList() else before.split(' '), pieces(typed))

    @Test fun twoWordsRunTogether() {
        assertEquals("at the", read("let's meet", "attje usual place")?.to)
        assertEquals("saw the funniest", read("i just", "sawthefunniest video")?.to)
        assertEquals("be a", read("it might", "bea while")?.to)
    }

    @Test fun aWordWithMostOfItLeftOut() {
        assertEquals("to", read("what are you up", "t this afternoon")?.to)
        assertEquals("me", read("could you send", "m that recipe")?.to)
    }
}

/**
 * Texting short forms typed on purpose stay as typed: "u" was read again as the "I" on the key beside it (1.89).
 * The bench's `real data/keep.txt clean` checks the whole list in sentences.
 */
class ShorthandTest {
    private fun decoder() = TapDecoder(SmartAutocorrectTest.words, SmartAutocorrectTest.model, SmartAutocorrectTest.ac())
    private fun pieces(s: String) = s.split(' ').map { TapDecoder.Piece(if (it == "I") "i" else it, it) }
    private fun read(before: String, typed: String) =
        decoder().decode(if (before.isEmpty()) emptyList() else before.split(' '), pieces(typed))
    private val check = SentenceCheck(SmartAutocorrectTest.words, SmartAutocorrectTest.model, SmartAutocorrectTest.ac())
    private fun fixes(sentence: String) = check.check(sentence.split(' ').map { SentenceCheck.Typed(it) }, 0, true).joinToString { "${it.from}>${it.to}" }

    @Test fun uIsNotReadAsI() {
        for (s in listOf("did u see the", "are u ok", "can u call me", "let me know if u need", "where are u now")) {
            val w = s.split(' ')
            assertNull(s, read(w.dropLast(4).joinToString(" "), w.takeLast(4).joinToString(" ")))
            assertEquals(s, "", fixes(s))
        }
    }

    @Test fun shortFormsAreNotSwappedForWords() {
        for (s in listOf("r u home yet", "what r u doing", "k see u then", "it was abt an hour", "ppl are crazy", "cya later")) {
            assertEquals(s, "", fixes(s))
            val w = s.split(' ')
            assertNull(s, read(w.dropLast(4).joinToString(" "), w.takeLast(4).joinToString(" ")))
        }
    }
}

/** The model keeps most contexts as a state and one number, and works a word's probability out again from them. */
class SentenceModelCacheTest {
    private val model get() = SmartAutocorrectTest.model

    @Test fun aWordReadsTheSameWithOrWithoutTheFullList() {
        val ctx = listOf("i", "want", "to", "go")
        val words = listOf("home", "there", "to", "back")
        val first = model.after(ctx)
        val listed = words.map { first.logProb(it) }
        val end = first.endLogProb()
        // Enough other sentences that this one's full list is let go.
        for (i in 0 until 40) model.after(listOf("we", "saw", "the", SmartAutocorrectTest.model.net.word(100 + i)))
        val again = model.after(ctx)
        assertEquals(listed, words.map { again.logProb(it) })
        assertEquals(end, again.endLogProb(), 0f)
        assertEquals(first.top(5), again.top(5))
        // Reading on from a context is the same as asking for the longer one.
        assertEquals(model.after(ctx + "home").logProb("now"), first.then("home").logProb("now"))
    }
}
