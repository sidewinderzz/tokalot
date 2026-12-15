package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Placing a long-press popup (key accents, the period key's symbols, emoji tones) inside the keyboard. */
class PopupPlacementTest {

    private val margin = 5.25f // dp(2) on a Pixel 9 (density 2.625)

    @Test fun popupWiderThanTheViewNoLongerCrashes() {
        // The crash in 1.84-beta.332: the period key's 14 symbols at 36 dp (94.5 px) each on a 1080 px wide
        // keyboard. The old code asked for a value between 5.25 and -248.25 and threw.
        val (left, cell) = popupPlacement(wantedLeft = 900f, cell = 94.5f, count = 14, viewWidth = 1080f, margin = margin)
        assertEquals(margin, left, 0.001f)
        assertEquals((1080f - 2 * margin) / 14, cell, 0.001f)
        assertTrue(left + cell * 14 <= 1080f - margin + 0.001f)
    }

    @Test fun unmeasuredViewPinsToTheMargin() {
        val (left, cell) = popupPlacement(wantedLeft = 300f, cell = 94.5f, count = 3, viewWidth = 0f, margin = margin)
        assertEquals(margin, left, 0.001f)
        assertEquals(94.5f, cell, 0.001f)
    }

    @Test fun nearTheRightEdgeItSlidesLeftToFit() {
        val (left, cell) = popupPlacement(wantedLeft = 1000f, cell = 100f, count = 3, viewWidth = 1080f, margin = margin)
        assertEquals(100f, cell, 0.001f)
        assertEquals(1080f - 300f - margin, left, 0.001f)
    }

    @Test fun nearTheLeftEdgeItStaysInside() {
        val (left, _) = popupPlacement(wantedLeft = -40f, cell = 100f, count = 3, viewWidth = 1080f, margin = margin)
        assertEquals(margin, left, 0.001f)
    }

    @Test fun aPopupThatFitsIsLeftAlone() {
        // Unchanged from before the fix: same place, same cell width.
        val (left, cell) = popupPlacement(wantedLeft = 400f, cell = 100f, count = 3, viewWidth = 1080f, margin = margin)
        assertEquals(400f, left, 0.001f)
        assertEquals(100f, cell, 0.001f)
    }

    @Test fun sixEmojiTonesAcrossASixColumnGrid() {
        // A narrow screen gives the emoji panel 6 columns, so the 6 tones are as wide as the whole view.
        val width = 800f
        val cell = width / 6
        val (left, c) = popupPlacement(wantedLeft = cell * 2.5f - cell * 3, cell = cell, count = 6, viewWidth = width, margin = margin)
        assertEquals(margin, left, 0.001f)
        assertTrue(left + c * 6 <= width - margin + 0.001f)
    }
}
