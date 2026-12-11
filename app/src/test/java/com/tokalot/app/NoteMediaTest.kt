package com.tokalot.app

import com.tokalot.app.NoteMedia.Segment
import com.tokalot.app.NoteMedia.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shared voice notes: word times lined up with the text, what playback skips, and the index. */
class NoteMediaTest {
    private val segments = listOf(
        Segment(0.0, 2.0, " Hey, it's me."),
        Segment(3.5, 6.0, " So, um, grab the hose for the 4020."),
    )
    private val timed = listOf(
        Word("Hey", 0.1, 0.4), Word("it's", 0.5, 0.7), Word("me", 0.8, 1.0),
        Word("So", 3.6, 3.8), Word("grab", 4.4, 4.6), Word("the", 4.6, 4.7),
        Word("hose", 4.7, 5.0), Word("for", 5.0, 5.1), Word("the", 5.1, 5.2), Word("4020", 5.3, 5.9),
    )

    @Test fun wordsKeepTheirPunctuationAndTakeWhispersTimes() {
        val w = NoteMedia.align(segments, timed)
        assertEquals(listOf("Hey,", "it's", "me.", "So,", "um,", "grab", "the", "hose", "for", "the", "4020."), w.map { it.text })
        assertEquals(0.1, w[0].start, 1e-9)
        assertEquals(4.4, w[5].start, 1e-9)
        // "um" isn't in Whisper's word list: it sits between its neighbours.
        assertTrue(w[4].start >= w[3].end && w[4].end <= w[5].start)
    }

    @Test fun withNoWordTimesEachSegmentIsSharedOut() {
        val w = NoteMedia.align(listOf(Segment(2.0, 4.0, "one two")), emptyList())
        assertEquals(listOf(Word("one", 2.0, 3.0), Word("two", 3.0, 4.0)), w)
    }

    @Test fun aLongPauseStartsANewParagraph() {
        assertEquals("Hey, it's me.\n\nSo, um, grab the hose for the 4020.", NoteMedia.text(NoteMedia.align(segments, timed)))
    }

    @Test fun findsTheWordPlaying() {
        val w = NoteMedia.align(segments, timed)
        assertEquals(-1, NoteMedia.wordAt(w, 0.05))
        assertEquals(0, NoteMedia.wordAt(w, 0.2))
        assertEquals(2, NoteMedia.wordAt(w, 2.5)) // in the pause, still on "me."
        assertEquals(10, NoteMedia.wordAt(w, 9.0))
    }

    @Test fun silenceBetweenWordsIsSkipped() {
        val w = NoteMedia.align(segments, timed)
        val cuts = NoteMedia.gapCuts(w, duration = 8.0)
        assertEquals(1.06, cuts[0].start, 1e-9) // after "me." plus the pad
        assertEquals(3.54, cuts[0].endInclusive, 1e-9)
        assertEquals(8.0, cuts.last().endInclusive, 1e-9) // the quiet tail
        assertEquals(3.54, NoteMedia.skipTo(cuts, 2.0)!!, 1e-9)
        assertNull(NoteMedia.skipTo(cuts, 0.3))
    }

    @Test fun umsAndSetOffFillersAreSkippedButRealWordsStay() {
        val w = NoteMedia.align(segments, timed)
        val fillers = NoteMedia.fillerIndices(w)
        assertEquals(setOf(3, 4), fillers) // "So," and "um,"
        val like = listOf(Word("I", 0.0, 0.1), Word("like", 0.1, 0.3), Word("that", 0.3, 0.5))
        assertTrue(NoteMedia.fillerIndices(like).isEmpty())
    }

    @Test fun overlappingCutsAreJoined() {
        val m = NoteMedia.merge(listOf(2.0..3.0, 0.0..1.0, 0.9..1.5, 5.0..5.01))
        assertEquals(listOf(0.0..1.5, 2.0..3.0), m)
    }

    @Test fun indexLinesBecomePointsInOrder() {
        val raw = """
            2|Parts|Grab the hose for the 4020.
            - 1|Hello|It's me calling.
            not an index line
            9|Fuel?
        """.trimIndent()
        val p = NoteMedia.parseIndex(raw, segments)
        assertEquals(3, p.size)
        assertEquals(NoteMedia.Point(0.0, "Hello", "It's me calling."), p[0])
        assertEquals(NoteMedia.Point(3.5, "Parts", "Grab the hose for the 4020."), p[1])
        assertEquals(NoteMedia.Point(3.5, "", "Fuel?"), p[2]) // out of range: the last segment
    }

    @Test fun summaryShapeFollowsTheLevel() {
        assertTrue("single sentence" in NoteMedia.summarySystem(1, voice = true))
        assertTrue("up to 9 lines" in NoteMedia.summarySystem(5, voice = false))
        assertEquals(1200, NoteMedia.summaryMaxTokens(7)) // unknown level: medium
    }

    @Test fun clockReadsMinutesAndSeconds() {
        assertEquals("0:05", NoteMedia.clock(5.9))
        assertEquals("4:12", NoteMedia.clock(252.0))
    }

    @Test fun voiceIsFoundOverSteadyNoise() {
        // 1 s of engine-like hum at -40 dB, 1 s of speech at -15 dB, 2 s of hum, 1 s of speech.
        val db = FloatArray(250) { i -> if (i in 50 until 100 || i in 200 until 250) -15f else -40f }
        val speech = NoteMedia.speechFrames(db)
        assertTrue(speech[75] && speech[225])
        assertTrue(!speech[150])
        val cuts = NoteMedia.silenceCuts(speech, emptyList(), 5.0)
        assertEquals(1, cuts.filter { it.start > 1.5 && it.endInclusive < 4.5 }.size)
    }

    @Test fun silenceNeverCutsAWordWhisperHeard() {
        val speech = BooleanArray(250) { it < 50 }
        val cuts = NoteMedia.silenceCuts(speech, listOf(Word("soft", 2.0, 2.4)), 5.0)
        assertTrue(cuts.none { it.start < 2.3 && it.endInclusive > 2.1 })
    }

    @Test fun shortPausesStay() {
        val speech = BooleanArray(100) { it !in 40 until 60 } // a 0.4 s pause
        assertTrue(NoteMedia.silenceCuts(speech, emptyList(), 2.0).isEmpty())
    }

    /** Words at [voiced] frame ranges over a -50 dB floor, as a clean recording at -15 dB speech. */
    private fun clean(n: Int, vararg voiced: IntRange) = FloatArray(n) { i -> if (voiced.any { i in it }) -15f else -50f }

    @Test fun wordsAreTightenedToTheirVoiceNeverGrown() {
        // Voice 1.00-1.40 s, but Whisper says the word runs 0.90-2.00 s (it swallowed the pause after it).
        val voice = NoteMedia.voiceFrames(clean(200, 50 until 70))
        val w = NoteMedia.tighten(listOf(Word("hello", 0.9, 2.0)), voice)[0]
        assertTrue(w.start in 0.9..1.0)
        assertTrue(w.end in 1.4..1.55)
        // A word with no voice found (a very quiet speaker) keeps its times.
        assertEquals(Word("hm", 3.0, 3.5), NoteMedia.tighten(listOf(Word("hm", 3.0, 3.5)), BooleanArray(200))[0])
    }

    @Test fun pausesAreEvenedOutOnCleanRecordings() {
        // "one" 0.5-0.9 s, "two" 2.0-2.4 s; Whisper stretched "one" to 1.8 s, so the old silence cuts can't reach it.
        val db = clean(150, 25 until 45, 100 until 120)
        val words = listOf(Word("one", 0.5, 1.8), Word("two", 2.0, 2.4))
        assertTrue(NoteMedia.silenceCuts(NoteMedia.speechFrames(db), words, 3.0).none { it.start < 1.8 && it.endInclusive > 1.0 })
        val cuts = NoteMedia.quietCuts(db, words, 3.0)
        val between = cuts.filter { it.start >= 0.9 && it.endInclusive <= 2.0 }
        assertEquals(1, between.size)
        // What's left of the pause is about the clean-recording word gap (0.12 s) plus the kept word edges.
        val left = (2.0 - 0.9) - (between[0].endInclusive - between[0].start)
        assertTrue("left $left", left in 0.1..0.35)
        // Nothing with voice is cut.
        assertTrue(cuts.none { it.endInclusive > 0.5 && it.start < 0.9 })
        assertTrue(cuts.none { it.endInclusive > 2.0 && it.start < 2.4 })
    }

    @Test fun soundInAPauseIsKept() {
        // A laugh at 1.3-1.4 s that the transcript missed stays.
        val db = clean(150, 25 until 45, 65 until 70, 100 until 120)
        val cuts = NoteMedia.quietCuts(db, listOf(Word("one", 0.5, 0.9), Word("two", 2.0, 2.4)), 3.0)
        assertTrue(cuts.none { it.start < 1.4 && it.endInclusive > 1.3 })
    }

    @Test fun noisyRecordingsTrimGentlyOrNotAtAll() {
        assertEquals(0.12, NoteMedia.trimFor(35f)!!.word, 0.001)
        assertTrue(NoteMedia.trimFor(15f)!!.word > NoteMedia.trimFor(30f)!!.word)
        assertNull(NoteMedia.trimFor(8f))
        // Too noisy: only the long silences, as before.
        val db = FloatArray(150) { i -> if (i in 25 until 45 || i in 100 until 120) -30f else -38f }
        val words = listOf(Word("one", 0.5, 0.9), Word("two", 2.0, 2.4))
        assertEquals(NoteMedia.silenceCuts(NoteMedia.speechFrames(db), words, 3.0), NoteMedia.quietCuts(db, words, 3.0))
        // Where jumps restart the player, short pauses aren't worth one.
        assertEquals(0.5, NoteMedia.trimFor(30f, smoothSeek = false)!!.minCut, 0.001)
    }

    @Test fun sentenceEndsKeepALongerPause() {
        val db = clean(150, 25 until 45, 100 until 120)
        fun left(first: String) = NoteMedia.quietCuts(db, listOf(Word(first, 0.5, 0.9), Word("two", 2.0, 2.4)), 3.0)
            .filter { it.start >= 0.9 && it.endInclusive <= 2.0 }.let { c -> 1.1 - c.sumOf { it.endInclusive - it.start } }
        assertTrue(left("one.") > left("one") + 0.2)
    }

    @Test fun paceIgnoresAPauseHiddenInAWord() {
        // Ten words of 0.2 s, but each stretched to 0.6 s by loose times; the quiet part is known.
        val loose = List(10) { Word("go", it * 0.6, it * 0.6 + 0.6) }
        val quiet = List(10) { (it * 0.6 + 0.2)..(it * 0.6 + 0.6) }
        assertEquals(207.0, NoteMedia.paceAt(loose, 6.0, window = 6.0, quiet = quiet)!!, 1.0)
    }

    @Test fun titlesAreCleanedUp() {
        assertEquals("Hose for the 4020", NoteMedia.cleanTitle("\"Hose for the 4020.\"\n"))
        assertEquals("Grab the hose", NoteMedia.cleanTitle("Title: Grab the hose"))
        assertEquals(80, NoteMedia.cleanTitle("x".repeat(200))!!.length)
        assertNull(NoteMedia.cleanTitle("  \"\" "))
        assertTrue(NoteMedia.titleUser("a".repeat(5000)).contains("<note>\n" + "a".repeat(4000) + "\n</note>"))
    }

    @Test fun syllablesAndPace() {
        assertEquals(1, NoteMedia.syllables("the"))
        assertEquals(1, NoteMedia.syllables("tire"))
        assertEquals(3, NoteMedia.syllables("Saturday"))
        assertEquals(2, NoteMedia.syllables("knotter,"))
        assertEquals(1, NoteMedia.syllables("4020"))
        // Ten one-syllable words in two seconds of talking: 10 / 1.45 words in 2 s = about 207 a minute.
        val quick = List(10) { Word("go", it * 0.2, it * 0.2 + 0.2) }
        assertEquals(207.0, NoteMedia.paceAt(quick, 2.0)!!, 1.0)
        // Too little talking to tell.
        assertNull(NoteMedia.paceAt(listOf(Word("hey", 0.0, 0.4)), 0.4))
        // Long gaps between words don't make it count as slow: only the time saying words counts.
        val gappy = List(10) { Word("go", it * 1.0, it * 1.0 + 0.2) }
        assertEquals(207.0, NoteMedia.paceAt(gappy, 10.0, window = 10.0)!!, 1.0)
    }

    @Test fun autoSpeedAndGlide() {
        assertEquals(2f, NoteMedia.autoSpeed(115.0, 230), 0.001f)
        assertEquals(1f, NoteMedia.autoSpeed(300.0, 230), 0.001f) // never slows down
        assertEquals(NoteMedia.AUTO_MAX, NoteMedia.autoSpeed(20.0, 230), 0.001f)
        assertEquals(1f, NoteMedia.autoSpeed(null, 230), 0.001f)
        // Half a second toward 2× from 1×: part of the way, on a 0.05 step.
        val g = NoteMedia.glide(1f, 2f, 0.5)
        assertTrue(g > 1f && g < 2f)
        assertEquals(0f, (g * 20) % 1, 0.001f)
        assertEquals(1.5f, NoteMedia.glide(1.5f, 1.51f, 0.5), 0.001f)
        assertEquals("1.5×", NoteMedia.speedLabel(1.5f))
        assertEquals("2×", NoteMedia.speedLabel(2f))
        assertEquals(36, NoteMedia.WHEEL_SPEEDS.size)
    }
}
