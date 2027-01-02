package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The safety rules for big chats and long recordings (see NoteImport.runVoice and transcribeAudio). */
class BigImportTest {
    @Test fun retiredModelIsNotABadRecording() {
        assertTrue(NoteImport.modelGone(HttpException(404, "HTTP 404: The model `whisper-1` does not exist or you do not have access to it.")))
        assertTrue(NoteImport.modelGone(HttpException(400, "HTTP 400: The model whisper-large-v3 has been decommissioned")))
        assertTrue(NoteImport.modelGone(HttpException(400, "model_not_found")))
        assertFalse(NoteImport.modelGone(HttpException(400, "HTTP 400: Invalid file format. Supported formats: flac, m4a, mp3")))
        assertFalse(NoteImport.modelGone(HttpException(413, "HTTP 413: Maximum content size limit exceeded")))
        assertFalse(NoteImport.modelGone(HttpException(401, "HTTP 401: Invalid model key")))
    }

    @Test fun pricesFollowTheModel() {
        assertEquals(0.04, NoteImport.groqPerHour("whisper-large-v3-turbo"), 1e-9)
        assertEquals(0.111, NoteImport.groqPerHour("whisper-large-v3"), 1e-9)
    }

    @Test fun groqDaysCountAudioAndRecordings() {
        assertEquals(1, NoteImport.groqDays(3600.0, 50))
        assertEquals(3, NoteImport.groqDays(80_000.0, 100)) // 22 hours of audio at 8 a day
        assertEquals(3, NoteImport.groqDays(20_000.0, 5_000)) // many short messages: 2,000 a day
    }

    @Test fun longAudioIsCutIntoPiecesAtAQuietMoment() {
        val window = 16_000 * 10
        val cuts = ArrayList<Int>()
        val w = LocalStt.Windows(window) { cuts.add(it.size) }
        // 25 s of loud noise with a silent stretch from 8.5 s to 8.7 s and again at 18.2 s.
        for (i in 0 until 16_000 * 25) {
            val t = i / 16_000.0
            w.add(if (t in 8.5..8.7 || t in 18.2..18.4) 0f else if (i % 2 == 0) 0.5f else -0.5f)
        }
        w.finish()
        assertEquals(16_000 * 25, cuts.sum())
        assertEquals(3, cuts.size)
        assertTrue("first cut in the quiet stretch: ${cuts[0]}", cuts[0] in (16_000 * 8.5).toInt()..(16_000 * 8.7).toInt())
    }
}
