package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Picking each provider's newest model of the right kind from its model list. */
class AutoModelsTest {
    private fun l(vararg p: Pair<String, Long>) = p.map { AutoModels.Listed(it.first, it.second) }

    @Test fun openAiSpeechTakesNewestFileTranscribeModel() {
        val listed = l(
            "whisper-1" to 1, "gpt-4o-transcribe" to 10, "gpt-4o-mini-transcribe" to 11, "gpt-transcribe" to 20,
            "gpt-transcribe-2026-07-01" to 21, "gpt-live-transcribe" to 22, "gpt-4o-transcribe-diarize" to 12,
        )
        assertEquals("gpt-transcribe", AutoModels.pick("stt:OPENAI", listed))
        assertEquals("gpt-transcribe-2", AutoModels.pick("stt:OPENAI", listed + l("gpt-transcribe-2" to 30)))
    }

    @Test fun openAiCleanupFollowsLuna() {
        val listed = l("gpt-4.1-nano" to 1, "gpt-5.6-luna" to 5, "gpt-6-luna" to 9, "gpt-6.2-sol" to 10, "gpt-6-luna-2026-10-01" to 8)
        assertEquals("gpt-6-luna", AutoModels.pick("cleanup:OPENAI", listed))
        assertNull(AutoModels.pick("cleanup:OPENAI", l("gpt-4o" to 1)))
    }

    @Test fun claudeTakesNewestHaikuAndItsShortName() {
        val listed = l("claude-haiku-4-5-20251001" to 1, "claude-haiku-5-5-20261001" to 9, "claude-sonnet-5-5" to 10)
        assertEquals("claude-haiku-5-5-20261001", AutoModels.pick("cleanup:CLAUDE", listed))
        assertEquals("claude-haiku-5-5", AutoModels.pick("cleanup:CLAUDE", listed + l("claude-haiku-5-5" to 8)))
    }

    @Test fun geminiPrefersNewestStableFlashLite() {
        val listed = l(
            "models/gemini-3.1-flash-lite" to 0, "models/gemini-3.5-flash-lite" to 0, "models/gemini-4-flash-lite-preview" to 0,
            "models/gemini-3.5-flash-lite-tts" to 0, "models/gemini-3.5-flash" to 0,
        )
        assertEquals("gemini-3.5-flash-lite", AutoModels.pick("cleanup:GEMINI", listed))
        assertEquals("gemini-4-flash-lite-preview", AutoModels.pick("cleanup:GEMINI", l("models/gemini-4-flash-lite-preview" to 0)))
    }

    @Test fun groqKeepsTurboWhisperAndSmallGptOss() {
        val listed = l("whisper-large-v3" to 5, "whisper-large-v3-turbo" to 4, "openai/gpt-oss-20b" to 1, "openai/gpt-oss-120b" to 2)
        assertEquals("whisper-large-v3-turbo", AutoModels.pick("stt:GROQ", listed))
        assertEquals("openai/gpt-oss-20b", AutoModels.pick("cleanup:GROQ", listed))
    }

    @Test fun parsesOpenAiAndAnthropicLists() {
        val oa = AutoModels.parse("""{"data":[{"id":"gpt-6-luna","created":1760000000}]}""")
        assertEquals(1760000000L, oa.single().created)
        val an = AutoModels.parse("""{"data":[{"id":"claude-haiku-5-5","created_at":"2026-10-01T00:00:00Z"}],"has_more":false}""")
        assertTrue(an.single().created > 0)
    }

    @Test fun tellsRetiredModelsFromOtherFailures() {
        assertTrue(AutoModels.retired(HttpException(404, "HTTP 404: The model `gpt-4.1-nano` does not exist")))
        assertTrue(AutoModels.retired(HttpException(400, "HTTP 400: The model `x` has been decommissioned")))
        assertFalse(AutoModels.retired(HttpException(401, "HTTP 401: Incorrect API key")))
        assertFalse(AutoModels.retired(HttpException(400, "HTTP 400: Invalid file format")))
    }

    @Test fun reasoningKeptShort() {
        assertEquals("none", AutoModels.reasoningEffort("gpt-6-luna"))
        assertEquals("low", AutoModels.reasoningEffort("openai/gpt-oss-20b"))
        assertNull(AutoModels.reasoningEffort("gemini-3.5-flash-lite"))
        assertNull(AutoModels.reasoningEffort("claude-haiku-5-5"))
    }

    @Test fun gptTranscribeGetsLanguageList() {
        assertTrue(AutoModels.languagesList("gpt-transcribe"))
        assertFalse(AutoModels.languagesList("gpt-4o-transcribe"))
        assertFalse(AutoModels.languagesList("whisper-large-v3-turbo"))
        assertTrue(CloudStt.head("B", "gpt-transcribe", "", true, Upload("a.wav", "audio/wav", 0) {}).contains("languages[]"))
    }
}
