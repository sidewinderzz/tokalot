package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The emoji the bar offers for a word, on the real list. */
class EmojiWordsTest {
    private val words = File("src/main/assets/keyboard/emoji_words.txt").bufferedReader().use { EmojiWords.load(it) }

    @Test fun everyEmojiIsOnTheEmojiPage() {
        val page = File("src/main/assets/keyboard/emoji.txt").bufferedReader().use { EmojiData.load(it) }
        val known = page.groups.flatMap { g -> g.emoji.map { it.text } }.toSet()
        assertTrue(words.size > 350)
        assertEquals(emptyList<String>(), words.emoji.filter { it !in known })
    }

    @Test fun eachWordIsListedOnce() {
        val all = File("src/main/assets/keyboard/emoji_words.txt").readLines().filter { !it.startsWith("#") }
            .flatMap { it.substringAfter('\t').split(' ') }
        assertEquals(emptyList<String>(), all.groupBy { it }.filter { it.value.size > 1 }.keys.toList())
    }

    @Test fun findsWordsCapitalsAndPlurals() {
        assertEquals("🍕", words.find("pizza"))
        assertEquals("🍕", words.find("Pizza"))
        assertEquals("🐶", words.find("dogs"))
        assertEquals("🦋", words.find("butterflies"))
    }

    @Test fun everydayWordsStayPlain() {
        for (w in "his this is as us like fine right good big hot new see the does was yes has bus news pass less gas's".split(' '))
            if (w != "bus") assertNull(w, words.find(w))
    }

    @Test fun takesTheLastPlaceButNeverTheWordSpaceWouldPutIn() {
        assertEquals(listOf("pizza", "🍕"), EmojiWords.place(listOf("pizza"), -1, "🍕"))
        assertEquals(listOf("piza", "pizza", "🍕"), EmojiWords.place(listOf("piza", "pizza", "plaza"), 1, "🍕"))
        assertNull(EmojiWords.place(listOf("a", "b", "pizza"), 2, "🍕"))
    }
}
