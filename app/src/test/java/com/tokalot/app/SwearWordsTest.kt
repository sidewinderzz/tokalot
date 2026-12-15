package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/** "Allow strong language": off they are only left alone, on they are words like any other, except in place of a real one. */
class SwearWordsTest {
    private fun asset(name: String) = File("src/main/assets/keyboard/$name")
    private val words = GZIPInputStream(asset("en_US.txt.gz").inputStream()).bufferedReader().use {
        KeyboardWords.load(it, asset("en_US_extra.txt").bufferedReader(), asset("en_US_chat.txt").bufferedReader())
    }
    private val ac = Autocorrect(words)
    private fun fix(typed: String, prev: String? = null) = ac.suggest(typed, prev).correction

    @Test fun offTheyAreLeftAsTyped() {
        for (w in listOf("fuck", "shit", "bullshit", "dumbass")) assertNull(w, fix(w))
        for ((typed, swear) in TYPOS) {
            assertFalse(typed, fix(typed) == swear)
            assertFalse(typed, swear in ac.suggest(typed, null).shown)
        }
    }

    @Test fun onTheirTyposAreFixed() {
        words.allowSwears = true
        for ((typed, swear) in TYPOS) assertEquals(typed, swear, fix(typed))
        for (w in listOf("fuck", "shit", "bullshit", "dumbass")) assertNull(w, fix(w))
    }

    @Test fun aRealWordNeverBecomesOne() {
        words.allowSwears = true
        for (w in listOf("duck", "ducking", "shot", "shirt", "ship", "sit", "batch", "beach", "pitch", "dock", "as", "bass", "but", "back", "luck", "puck", "prick's"))
            assertFalse(w, fix(w)?.let { c -> words.formsOf(KeyboardWords.key(c)).any { words.swear(it) } } ?: false)
    }

    @Test fun nextToARealWordTheyStayOffTheBar() {
        words.allowSwears = true
        for (w in listOf("duck", "shot", "as", "sit", "beach")) {
            val bar = ac.suggest(w, null).shown
            assertTrue("$w $bar", bar.none { b -> words.formsOf(KeyboardWords.key(b)).any { words.swear(it) } })
        }
        assertTrue("fuck" in ac.suggest("fuc", null).shown)
    }

    @Test fun slursStayBlockedAndHiddenWordsStayHidden() {
        words.allowSwears = true
        val still = GZIPInputStream(asset("en_US.txt.gz").inputStream()).bufferedReader().readLines().count { l ->
            val t = l.split('\t'); t.size == 3 && t[2] == "x" && words.formsOf(KeyboardWords.key(t[0])).any { words.form(it) == t[0] && words.offensive(it) }
        }
        assertTrue("$still", still > 1000)
        fun off(w: String) = words.formsOf(w).all { words.offensive(it) }
        words.hide("damn"); assertTrue(off("damn"))
        words.allowSwears = false; words.allowSwears = true
        assertTrue(off("damn"))
        words.unhide("damn"); assertFalse(off("damn"))
        words.hide("damn"); words.allowSwears = false; words.unhide("damn"); assertTrue(off("damn"))
    }

    private companion object {
        val TYPOS = listOf("fuxk" to "fuck", "fcuk" to "fuck", "fuckimg" to "fucking", "bullshti" to "bullshit", "bitxh" to "bitch", "asshile" to "asshole", "dumbasss" to "dumbass")
    }
}
