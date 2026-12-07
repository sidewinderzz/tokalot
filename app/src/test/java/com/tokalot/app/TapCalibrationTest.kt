package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Key calibration: learning where taps land, suggesting, applying, and moving the touch spots. */
class TapCalibrationTest {

    private val centers = Qwerty.centers

    /** Types [word] [times] times, every tap off its letter's centre by ([dx], [dy]). */
    private fun TapCalibration.type(word: String, times: Int, dx: Float, dy: Float) {
        repeat(times) {
            val xs = FloatArray(word.length) { centers.getValue(word[it])[0] + dx }
            val ys = FloatArray(word.length) { centers.getValue(word[it])[1] + dy }
            add(word, xs, ys, centers)
        }
    }

    private val pangram = "thequickbrownfoxjumpsoverthelazydog"

    @Test fun tapsLowAndRightAreLearnedAndSuggested() {
        val t = TapCalibration()
        t.type(pangram, 12, 0.2f, 0.15f)
        assertTrue(t.taps >= TapCalibration.MIN_TAPS)
        assertTrue(t.ready())
        assertTrue(t.canApply())
        val m = t.measured().getValue('o')
        // Pulled a little toward 0 while taps are few, but clearly right and low.
        assertTrue(m[0] in 0.1f..0.2f)
        assertTrue(m[1] in 0.07f..0.15f)
        assertEquals("a little low and to the right of the keys", TapCalibration.describe(t.measured()))
        t.apply()
        assertFalse(t.ready()) // nothing new to suggest once applied
        assertTrue(t.drift() < 0.01f)
    }

    @Test fun onTargetTypingSuggestsNothing() {
        val t = TapCalibration()
        t.type(pangram, 12, 0.01f, -0.01f)
        assertFalse(t.ready())
        assertFalse(t.canApply())
    }

    @Test fun fewTapsSuggestNothing() {
        val t = TapCalibration()
        t.type(pangram, 3, 0.3f, 0.3f)
        assertFalse(t.ready())
        assertTrue(t.progress() < 1f)
    }

    @Test fun slipsOntoAnotherKeyAreIgnored() {
        val t = TapCalibration()
        // "cat" typed as "xat" and fixed: the c tap sat on x, a whole key left; it says nothing about aim.
        val xs = floatArrayOf(centers.getValue('x')[0], centers.getValue('a')[0], centers.getValue('t')[0])
        val ys = floatArrayOf(2f, 1f, 0f)
        t.add("cat", xs, ys, centers)
        assertNull(t.averages()['c'])
        assertNotNull(t.averages()['a'])
        // Swiped or missing taps (NaN) are skipped too, and a word whose taps don't line up is ignored.
        t.add("at", floatArrayOf(Float.NaN, 0f), floatArrayOf(Float.NaN, 0f), centers)
        t.add("cat", floatArrayOf(1f), floatArrayOf(1f), centers)
        assertEquals(2, t.taps)
    }

    @Test fun offsetsAreCapped() {
        val t = TapCalibration()
        t.type("aaaa", 200, 0.7f, 0.7f)
        val m = t.measured().getValue('a')
        assertEquals(TapCalibration.LIMIT_X, m[0], 0.001f)
        assertEquals(TapCalibration.LIMIT_Y, m[1], 0.001f)
    }

    @Test fun oldTapsFadeSoANewGripTakesOver() {
        val t = TapCalibration()
        t.type("eeee", 100, -0.3f, 0f)
        t.type("eeee", 300, 0.2f, 0f)
        assertTrue(t.averages().getValue('e')[0] > 0.1f)
        assertTrue(t.averages().getValue('e')[2] <= TapCalibration.MAX_N + 1)
    }

    @Test fun undoAndStartOver() {
        val t = TapCalibration()
        t.type(pangram, 12, 0.2f, 0.15f)
        t.apply()
        assertTrue(t.applied.isNotEmpty())
        t.reset(forget = false)
        assertTrue(t.applied.isEmpty())
        assertTrue(t.ready()) // the taps are still there, so it can be calibrated again
        t.reset(forget = true)
        assertEquals(0, t.taps)
    }

    @Test fun savesAndLoads() {
        val t = TapCalibration()
        t.type(pangram, 12, 0.2f, -0.1f)
        t.apply()
        val back = TapCalibration.parse(t.serialize())
        assertEquals(t.taps, back.taps)
        assertEquals(t.applied.keys, back.applied.keys)
        assertEquals(t.applied.getValue('e')[0], back.applied.getValue('e')[0], 0.0001f)
        assertEquals(t.measured().getValue('q')[1], back.measured().getValue('q')[1], 0.0001f)
        // Junk lines are skipped.
        assertEquals(0, TapCalibration.parse("hello world\n1 2 3 4\n=a x y\n").taps)
    }

    @Test fun calibratedPageMovesWhereKeysReactNotJustTheDrawing() {
        val page = Layouts.letters(numberRow = false, symbolHints = true)
        page.layout(1080f, 150f, 10f)
        val f = page.keys.first { it.code == 'f'.code }
        val g = page.keys.first { it.code == 'g'.code }
        // Just right of the f/g border: g, until f's spot moves right (this person taps f to the right).
        val x = (f.cx + g.cx) / 2 + 0.1f * page.unit
        assertEquals('g'.code, page.keyAt(x, f.cy)?.code)
        page.calibration = mapOf('f' to floatArrayOf(0.3f, 0f))
        assertEquals('f'.code, page.keyAt(x, f.cy)?.code)
        // g's own middle is still g, and keys that aren't letters are untouched.
        assertEquals('g'.code, page.keyAt(g.cx, g.cy)?.code)
        assertEquals(KeyCode.SPACE, page.keyAt(540f, 3 * 150f + 75f)?.code)
        // Autocorrect aims at the moved spot too.
        assertEquals(page.letterCenters().getValue('f')[0] + 0.3f, page.aimCenters().getValue('f')[0], 0.001f)
    }
}
