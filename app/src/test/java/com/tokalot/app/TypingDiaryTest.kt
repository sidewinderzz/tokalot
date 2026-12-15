package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TypingDiaryTest {
    private val common = setOf("the", "have", "i", "no", "idea", "call", "at", "about", "fence", "hey", "see", "you", "dinner", "th3n", "then")
    private val w = TypingDiary.Words({ it in common }, { it == "marisol" })

    private fun taps(s: String) = s.mapIndexed { i, c -> TypingDiary.Tap(c, i + 0.5f, 0.1f, 120L) }

    @Test fun masksNumbersEmailsLinksAndNames() {
        assertEquals("[number]", TypingDiary.mask("555-0142", w))
        assertEquals("[email]", TypingDiary.mask("me@example.com", w))
        assertEquals("[link]", TypingDiary.mask("example.com", w))
        assertEquals("[link]", TypingDiary.mask("https://x.y/z", w))
        assertEquals("[Name]", TypingDiary.mask("Marisol", w))
        assertEquals("[Name]", TypingDiary.mask("marisol", w)) // from the user's dictionary
        assertEquals("[Name]", TypingDiary.mask("Dana's", w))
        assertNull(TypingDiary.mask("The", w))
        assertNull(TypingDiary.mask("I", w))
        assertNull(TypingDiary.mask("th3n", w)) // a lone digit in a word is a slip, the data that matters
        assertNull(TypingDiary.mask("hav", w))
    }

    @Test fun masksInsideText() {
        assertEquals("Call [Name] at [number] about the fence.", TypingDiary.maskText("Call Marisol at 5550142 about the fence.", w))
        assertEquals("Hey, see you at [Name]?", TypingDiary.maskText("Hey, see you at Marisol's?", w))
        assertEquals("mail [email] or [link] now", TypingDiary.maskText("mail me@x.com or www.x.org now", w))
    }

    @Test fun wordKeepsTapsUnlessMasked() {
        val d = TypingDiary()
        d.word(7, "chat", taps("hav<e "), "have", "have", null, " ", one = false, w)
        d.word(7, "chat", taps("Marisol "), "Marisol", "Marisol", null, " ", one = true, w)
        val (a, b) = d.all()
        assertTrue(a, a.contains("\"keys\":\"hav<e \""))
        assertTrue(a, a.contains("\"x\":[0.500,1.500"))
        assertTrue(a, a.contains("\"dt\":[120,"))
        assertFalse(b, b.contains("keys"))
        assertFalse(b, b.contains("Marisol"))
        assertTrue(b, b.contains("\"one\":1"))
        assertEquals("have", TypingDiary.str(a, "out"))
        assertEquals(7, TypingDiary.num(a, "s"))
    }

    @Test fun groupsByBoxAndRoundSentence() {
        val d = TypingDiary()
        d.word(1, "chat", taps("ha "), "ha", "ha", null, " ", false, w)
        d.word(1, "chat", taps("e "), "e", "e", null, " ", false, w)
        d.fix(1, "ha e", "have", "phrase", w)
        d.text(1, "chat", "have no idea", w)
        d.word(2, "tokalot", taps("hey "), "hey", "hey", null, " ", false, w)
        d.round(2, "Hey you", "hey you", w)
        d.word(2, "tokalot", taps("see "), "see", "see", null, " ", false, w)
        d.round(2, "See you", "see you", w)
        val g = d.groups()
        assertEquals(3, g.size)
        assertEquals("have no idea", g[0].preview)
        assertEquals(2, g[0].words)
        assertEquals("chat", g[0].app)
        assertEquals("round", g[1].kind)
        assertEquals("hey you", g[1].preview)
        assertEquals("see you", g[2].preview)
        d.remove(g[0].index)
        assertEquals(2, d.groups().size)
    }

    @Test fun escapesAndParsesBack() {
        val d = TypingDiary()
        d.text(3, "notes", "he said \"no\"\nthen\tleft \\", w)
        val l = d.all().single()
        assertEquals("he said \"no\"\nthen\tleft \\", TypingDiary.str(l, "text"))
        val again = TypingDiary.parse(d.all().joinToString("\n"))
        assertEquals(1, again.size)
        assertEquals(1, d.taken().size)
        assertEquals(0, d.taken().size)
    }

    @Test fun appKindNeverName() {
        assertEquals("chat", TypingDiary.kind("com.whatsapp", "com.tokalot.app"))
        assertEquals("email", TypingDiary.kind("com.google.android.gm.mail", "com.tokalot.app"))
        assertEquals("browser", TypingDiary.kind("com.android.chrome", "com.tokalot.app"))
        assertEquals("tokalot", TypingDiary.kind("com.tokalot.app", "com.tokalot.app"))
        assertEquals("other", TypingDiary.kind("com.example.bank", "com.tokalot.app"))
        assertEquals("other", TypingDiary.kind(null, "com.tokalot.app"))
    }

    @Test fun roundsAreFreshEachTime() {
        val a = TypingDiary.pickRound(20, 1)
        assertEquals(20, a.size)
        assertEquals(20, a.toSet().size)
        assertTrue(a != TypingDiary.pickRound(20, 2))
    }
}
