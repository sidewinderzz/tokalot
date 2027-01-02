package com.tokalot.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Casual English typed on purpose stays: stretched words, laughing, chat words (2.05). */
class CasualWordsTest {
    @Test fun stretchedAtTheEndIsEmphasis() {
        Autocorrect.known = { it in setOf("yes", "no", "hey", "book", "i'll", "so") }
        assertTrue(Autocorrect.stretched("yesss"))
        assertTrue(Autocorrect.stretched("nooo"))
        assertTrue(Autocorrect.stretched("heyyy"))
        assertTrue(Autocorrect.stretched("sooooo"))
        // A double tap on a letter that is doubled anyway, or three inside a word, is a slip.
        assertFalse(Autocorrect.stretched("boook"))
        assertFalse(Autocorrect.stretched("i'lll"))
        assertFalse(Autocorrect.stretched("oneeels"))
        assertFalse(Autocorrect.stretched("hello"))
    }

    @Test fun laughingIsDeliberate() {
        for (w in listOf("hahaha", "hahah", "hehe", "lolol", "ahaha")) assertTrue(w, Autocorrect.deliberate(w))
        assertFalse(Autocorrect.deliberate("have"))
    }
}
