package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Test

class HealthLogTest {
    @Test
    fun countsWhatCleanupTookOut() {
        assertEquals(0, TextTools.wordsLost("send it to me today", "Send it to me today."))
        assertEquals(2, TextTools.wordsLost("um send it uh today", "Send it today."))
        assertEquals(1, TextTools.wordsLost("very very good", "very good"))
    }
}
