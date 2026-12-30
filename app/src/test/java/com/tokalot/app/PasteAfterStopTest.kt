package com.tokalot.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasteAfterStopTest {
    @Test
    fun aCopyComesBackAfterAFullStop() {
        val typedOn = ClipHistory.FRESH_MS / 2
        assertTrue(ClipHistory.offered(typedOn, dismissed = false, used = false, afterStop = false))
        assertFalse(ClipHistory.offered(typedOn, dismissed = true, used = false, afterStop = false))
        assertTrue(ClipHistory.offered(typedOn, dismissed = true, used = false, afterStop = true))
        assertFalse(ClipHistory.offered(typedOn, dismissed = true, used = true, afterStop = true))
        assertFalse(ClipHistory.offered(ClipHistory.STOP_MS + 1, dismissed = true, used = false, afterStop = true))
    }
}
