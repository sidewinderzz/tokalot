package com.tokalot.app

import kotlin.math.abs

/**
 * Tells one-handed typing from two-thumb typing by its rhythm, so each can have its own key calibration
 * ([TapCalibration]): a thumb reaching across the keyboard lands differently from two thumbs each on their own half.
 *
 * With one thumb, a letter far from the last one takes longer to reach than a near one. With two thumbs, a letter
 * on the other half of the keyboard is hit by the other thumb, which was already waiting there, so it comes just
 * as fast or faster. So two running averages are kept: the time between taps close together, and the time
 * between taps far apart on opposite halves. Far taps clearly slower than near ones means one hand.
 *
 * Only the two averages are kept, in memory, while the keyboard is up. Pure Kotlin, tested in HandsTest.
 */
class Hands {
    private var lastX = Float.NaN
    private var lastAt = 0L
    private var near = 0f
    private var nearN = 0f
    private var far = 0f
    private var farN = 0f
    /** One-handed typing, as far as the rhythm shows. Changes only on clear evidence (see [ONE], [TWO]). */
    var oneHanded = false
        private set

    /** A letter was tapped at [x] key widths from the left edge, at [time] ms. */
    fun tap(x: Float, time: Long) {
        val dt = time - lastAt
        val dx = abs(x - lastX)
        val crossed = (x - MIDDLE) * (lastX - MIDDLE) < 0f
        lastX = x; lastAt = time
        if (dx.isNaN() || dt < FASTEST || dt > PAUSE) return
        if (dx <= NEAR) { near += (dt - near) / count(nearN); nearN = minOf(nearN + 1f, KEEP) }
        else if (dx >= FAR && crossed) { far += (dt - far) / count(farN); farN = minOf(farN + 1f, KEEP) }
        else return
        if (nearN < ENOUGH || farN < ENOUGH || near <= 0f) return
        val ratio = far / near
        if (ratio >= ONE) oneHanded = true else if (ratio <= TWO) oneHanded = false
    }

    /** Something other than a letter tap came between (a swipe, a symbol, a pause): the next tap starts afresh. */
    fun gap() { lastX = Float.NaN }

    private fun count(n: Float) = minOf(n + 1f, KEEP)

    companion object {
        /** The middle of the letter rows, in key widths. */
        const val MIDDLE = 5f
        /** Taps this close together (key widths) are "near"... */
        const val NEAR = 2f
        /** ...and this far apart, on opposite halves, "far". */
        const val FAR = 4f
        /** Gaps shorter than this (ms) are two fingers landing together; longer than [PAUSE], thinking. */
        const val FASTEST = 40L
        const val PAUSE = 700L
        /** Each average follows about this many taps. */
        const val KEEP = 24f
        const val ENOUGH = 8f
        /** Far taps this much slower than near ones: one hand. This much or less: two. Between, no change. */
        const val ONE = 1.22f
        const val TWO = 1.08f
    }
}
