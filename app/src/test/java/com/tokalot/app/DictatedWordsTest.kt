package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dictated words stay as the cleanup wrote them, and run-together words stay out of the speech prompts. */
class DictatedWordsTest {
    @Test fun gluedWordsAreSpotted() {
        for (w in listOf("did.We", "page.Also", "verticalAlso", "sideOf", "circle.But")) assertTrue(w, TextTools.glued(w))
        for (w in listOf("iPhone", "eBay", "GitHub", "McKay", "macOS", "Tokalot", "K8s", "NASA", "cloudflare", "x.Y", "i.E"))
            assertFalse(w, TextTools.glued(w))
    }

    @Test fun speechWordsDropOnlyGluedOnes() {
        val words = listOf("Kowalski", "Tokalot", "did.We", "tiguan", "page.Also", "sideOf", "iPhone")
        assertEquals(listOf("Kowalski", "Tokalot", "tiguan", "iPhone"), TextTools.speechWords(words))
        assertFalse(Dictation.hintWords(TextTools.speechWords(words), emptySet()).contains("did.We"))
    }

    @Test fun gluedWordsAreNeverLearned() {
        assertFalse(Learn.worth("page.", "page.Also", false, emptyList()))
        assertFalse(Learn.worth("side", "sideOf", false, emptyList()))
        assertTrue(Learn.worth("github", "GitHub", false, emptyList()))
    }

    private fun spans(before: String) = SentenceModel.spans(before).map { it.start to it.end }

    @Test fun dictatedSpansAreFound() {
        val before = "ok so Tomorrow the store opens late and we can go after lunch"
        val said = "Tomorrow the store opens late"
        val at = TextTools.spansInside(before, said, spans(before))
        val words = SentenceModel.spans(before).map { it.word }
        assertEquals(listOf("Tomorrow", "the", "store", "opens", "late"), at.sorted().map { words[it] })
        assertTrue(TextTools.spansInside(before, null, spans(before)).isEmpty())
        assertTrue(TextTools.spansInside(before, "not in there", spans(before)).isEmpty())
    }

    @Test fun windowStartingInsideADictation() {
        // The window before the cursor starts partway into a long dictation: the part that is there still counts.
        val said = "We waited for an hour and the store opens late"
        val before = "store opens late and then I typed"
        val at = TextTools.spansInside(before, said, spans(before))
        val words = SentenceModel.spans(before).map { it.word }
        assertEquals(listOf("store", "opens", "late"), at.sorted().map { words[it] })
    }
}

class SttAllowanceTest {
    private val groq = "https://api.groq.com/openai/v1"

    @Test fun lowAllowanceStopsPieces() {
        SttAllowance.reset()
        assertFalse(SttAllowance.low(groq))
        SttAllowance.heard(groq, 200, "84")
        assertFalse(SttAllowance.low(groq))
        SttAllowance.heard(groq, 200, "12")
        assertTrue(SttAllowance.low(groq))
        SttAllowance.heard(groq, 200, null) // no count: unchanged
        assertTrue(SttAllowance.low(groq))
        SttAllowance.heard(groq, 200, "2000") // a new day
        assertFalse(SttAllowance.low(groq))
        SttAllowance.heard(groq, 429, null)
        assertTrue(SttAllowance.low(groq))
        assertFalse(SttAllowance.low("https://api.openai.com/v1"))
        SttAllowance.reset()
    }

    @Test fun troubleIsSaidPlainly() {
        assertEquals("Groq Whisper's daily limit is used up (it resets within a day)", TextTools.sttTrouble("Groq Whisper",
            "HTTP 429: Rate limit reached for model `whisper-large-v3-turbo` in organization `(key)` service tier `on_demand` on requests per day (RPD): Limit 100, Used 100, Requested 1."))
        assertEquals("OpenAI has no credit left on its account", TextTools.sttTrouble("OpenAI",
            "HTTP 429: You have no credits remaining. Add credits to continue using the API"))
        assertTrue(TextTools.sttTrouble("Groq Whisper", "HTTP 500: oops").startsWith("Groq Whisper failed: HTTP 500"))
    }
}
