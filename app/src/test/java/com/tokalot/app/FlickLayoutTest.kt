package com.tokalot.app

import com.tokalot.app.FlickLayout.Choice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** The flick menu on the floating mic: where the choices go, and which one a slide picks. */
class FlickLayoutTest {
    // A 1080 x 2400 phone at 2.75 px per dp, as the app sizes it: choices 86 dp out, 39 dp with their labels, 8 dp in.
    private val w = 1080f
    private val h = 2400f
    private fun at(cx: Float, cy: Float) = FlickLayout.layout(cx, cy, w, h, 236f, 107f, 22f)

    private fun onScreen(items: List<FlickLayout.Item>) = items.all {
        it.x - 107 >= 22 && it.x + 107 <= w - 22 && it.y - 107 >= 22 && it.y + 107 <= h - 22
    }

    @Test fun inTheMiddleItFansUpNoteReminderListLeftToRight() {
        val items = at(540f, 1400f)
        assertEquals(listOf(Choice.NOTE, Choice.REMINDER, Choice.LIST), items.map { it.choice })
        assertTrue(items.all { it.y < 1400f })
        assertTrue(items[0].x < items[1].x && items[1].x < items[2].x)
        assertEquals(-90.0, Math.toDegrees(items[1].angle), 0.01) // Reminder straight up
    }

    /** Shelby's edge case: the button parked against the right edge. Nothing goes off screen. */
    @Test fun againstTheRightEdgeItTurnsLeft() {
        val items = at(970f, 1500f)
        assertTrue(onScreen(items))
        assertTrue(items.all { it.x < 970f })
        assertEquals(listOf(Choice.NOTE, Choice.REMINDER, Choice.LIST), items.map { it.choice })
    }

    @Test fun againstTheLeftEdgeItTurnsRight() {
        val items = at(110f, 1500f)
        assertTrue(onScreen(items))
        assertTrue(items.all { it.x > 110f })
    }

    @Test fun nearTheTopItFansDown() {
        val items = at(540f, 176f)
        assertTrue(onScreen(items))
        assertTrue(items.all { it.y > 176f })
    }

    @Test fun inACornerEverythingStillFits() {
        // As far into each corner as the button can be dragged (its centre is 40 dp from the sides, 64 dp from the top).
        for ((x, y) in listOf(110f to 176f, 970f to 176f, 110f to 2290f, 970f to 2290f)) assertTrue("$x,$y", onScreen(at(x, y)))
    }

    @Test fun aSlidePicksTheNearestChoice() {
        val items = at(540f, 1400f)
        for (item in items) {
            assertEquals(item.choice, FlickLayout.pick((100 * cos(item.angle)).toFloat(), (100 * sin(item.angle)).toFloat(), items, 30f))
        }
        // A bit off from straight up is still Reminder.
        assertEquals(Choice.REMINDER, FlickLayout.pick(15f, -100f, items, 30f))
    }

    @Test fun tooShortOrTheWrongWayPicksNothing() {
        val items = at(540f, 1400f)
        assertNull(FlickLayout.pick(5f, -20f, items, 30f)) // inside the dead zone
        assertNull(FlickLayout.pick(0f, 100f, items, 30f)) // straight down, away from all three
    }

    /** The floating mic's menu with Float added: four choices, in order, on screen in the middle and at either edge. */
    @Test fun withFloatAddedAllFourFitInOrder() {
        for ((cx, cy) in listOf(540f to 1400f, 970f to 1500f, 110f to 1500f, 540f to 176f)) {
            val items = FlickLayout.layout(cx, cy, w, h, 236f, 107f, 22f, FlickLayout.MENU)
            assertEquals(4, items.size)
            assertEquals(FlickLayout.MENU.toSet(), items.map { it.choice }.toSet())
            assertTrue("on screen at $cx,$cy", onScreen(items))
        }
        val middle = FlickLayout.layout(540f, 1400f, w, h, 236f, 107f, 22f, FlickLayout.MENU)
        assertEquals(FlickLayout.MENU, middle.map { it.choice })
    }
}
