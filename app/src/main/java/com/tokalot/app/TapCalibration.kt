package com.tokalot.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Key calibration: where this person's taps really land on each letter, learned from words they meant.
 *
 * Every tap of a finished word (one the keyboard is sure about: typed as a real word, or fixed by autocorrect to a
 * word of the same length, and not undone) adds that tap's offset from its letter's centre, in key widths across
 * and rows down. After enough taps the keyboard suggests a calibration (Settings › Keyboard); once applied,
 * each letter's touch spot moves toward where the person actually hits it. The drawn keys move only with
 * Show the moved keys on.
 *
 * Only the averages are kept (never what was typed), on this phone only: they are not synced or backed up.
 * Pure Kotlin, tested in TapCalibrationTest. Callers lock on the instance (the keyboard and Settings share it).
 */
class TapCalibration {
    /** Per letter: taps counted (older ones fade, see [MAX_N]), and the summed offsets. */
    private val n = HashMap<Char, Float>()
    private val sx = HashMap<Char, Float>()
    private val sy = HashMap<Char, Float>()
    /** The calibration in use: per letter, how far its touch spot moved (key widths, rows). */
    var applied: Map<Char, FloatArray> = emptyMap()
        private set
    var changed = false
        private set

    /**
     * Notes the taps of [word], meant as typed: [xs] and [ys] are each letter's tap in key widths and rows (NaN
     * where it wasn't a tap), [centers] the letters' plain (uncalibrated) centres in the same units.
     */
    fun add(word: String, xs: FloatArray, ys: FloatArray, centers: Map<Char, FloatArray>) {
        if (word.length != xs.size || word.length != ys.size) return
        for (i in word.indices) {
            val c = word[i].lowercaseChar()
            val center = centers[c] ?: continue
            if (xs[i].isNaN() || ys[i].isNaN()) continue
            val dx = xs[i] - center[0]
            val dy = ys[i] - center[1]
            // Far off (a slip onto another key that autocorrect then fixed): says nothing about aim.
            if (abs(dx) > FAR || abs(dy) > FAR) continue
            var count = n[c] ?: 0f
            var x = sx[c] ?: 0f
            var y = sy[c] ?: 0f
            if (count >= MAX_N) {
                // Older taps fade, so the calibration follows a new phone case or a new way of holding the phone.
                val keep = (MAX_N - 1) / count
                count *= keep; x *= keep; y *= keep
            }
            n[c] = count + 1; sx[c] = x + dx; sy[c] = y + dy
            changed = true
        }
    }

    /** Per letter: the average tap offset (key widths, rows) and how many taps it's from, for the touch map. */
    fun averages(): Map<Char, FloatArray> =
        n.filterValues { it >= 1f }.mapValues { (c, count) -> floatArrayOf(sx.getValue(c) / count, sy.getValue(c) / count, count) }

    /** All taps counted so far. */
    val taps: Int get() = n.values.sum().toInt()

    /** Per letter with enough taps: the offset a calibration would use, pulled toward 0 while taps are few. */
    fun measured(): Map<Char, FloatArray> {
        val out = HashMap<Char, FloatArray>()
        for ((c, count) in n) {
            if (count < MIN_KEY) continue
            val trust = count / (count + PRIOR)
            out[c] = floatArrayOf(
                (sx.getValue(c) / count * trust).coerceIn(-LIMIT_X, LIMIT_X),
                (sy.getValue(c) / count * trust).coerceIn(-LIMIT_Y, LIMIT_Y),
            )
        }
        return out
    }

    /** How far, at most, a letter's measured spot is from where the calibration in use puts it (key widths). */
    fun drift(): Float {
        var most = 0f
        for ((c, m) in measured()) {
            val a = applied[c]
            val dx = m[0] - (a?.get(0) ?: 0f)
            val dy = m[1] - (a?.get(1) ?: 0f)
            most = max(most, sqrt(dx * dx + dy * dy))
        }
        return most
    }

    /** Whether there's a calibration worth suggesting: enough typing watched, and some keys clearly off. */
    fun ready(): Boolean = taps >= MIN_TAPS && measured().size >= MIN_KEYS && drift() >= SUGGEST

    /**
     * Whether Settings can offer Calibrate (or Update): half the typing [ready] wants, a few letters measured, and
     * some letter's spot clearly away from where it is now. Looser than [ready], which decides the bar's offer.
     */
    fun canApply(): Boolean = taps >= MIN_TAPS / 2 && measured().size >= MIN_KEYS / 2 && drift() >= SUGGEST / 2

    /** How far along the watching is, 0 to 1, before [ready] can be true. */
    fun progress(): Float = minOf(1f, taps.toFloat() / MIN_TAPS)

    /** Uses the measured offsets from now on. */
    fun apply() { applied = measured(); changed = true }

    /** Back to the plain keys; with [forget], the watched taps go too. */
    fun reset(forget: Boolean) {
        applied = emptyMap()
        if (forget) { n.clear(); sx.clear(); sy.clear() }
        changed = true
    }

    fun saved() { changed = false }

    /** Lines of "a n sx sy" (watched) and "=a dx dy" (applied). */
    fun serialize(): String = buildString {
        for (c in n.keys.sorted()) append("$c ${n[c]} ${sx[c]} ${sy[c]}\n")
        for (c in applied.keys.sorted()) applied[c]?.let { append("=$c ${it[0]} ${it[1]}\n") }
    }

    companion object {
        /** Taps further than this from the centre (key widths or rows) aren't counted. */
        const val FAR = 0.75f
        /** A letter's taps are averaged over about this many, the oldest fading. */
        const val MAX_N = 200f
        /** Taps a letter needs before it is calibrated at all. */
        const val MIN_KEY = 8f
        /** Pulls a letter's offset toward 0 as if it had this many taps right on the centre. */
        const val PRIOR = 12f
        /** The most a touch spot moves: across, and up or down. */
        const val LIMIT_X = 0.35f
        const val LIMIT_Y = 0.3f
        /** Typing watched before a calibration is suggested: taps in all, and letters with [MIN_KEY] taps. */
        const val MIN_TAPS = 300
        const val MIN_KEYS = 12
        /** A calibration is suggested once some letter is this far (key widths) from where it is now. */
        const val SUGGEST = 0.08f

        fun parse(text: String): TapCalibration {
            val t = TapCalibration()
            val applied = HashMap<Char, FloatArray>()
            for (line in text.lineSequence()) {
                val p = line.trim().split(' ')
                if (p.size == 4 && p[0].length == 1) {
                    val c = p[0][0]
                    val count = p[1].toFloatOrNull() ?: continue
                    val x = p[2].toFloatOrNull() ?: continue
                    val y = p[3].toFloatOrNull() ?: continue
                    if (count <= 0f || !c.isLetter()) continue
                    t.n[c] = count; t.sx[c] = x; t.sy[c] = y
                } else if (p.size == 3 && p[0].length == 2 && p[0][0] == '=') {
                    val x = p[1].toFloatOrNull() ?: continue
                    val y = p[2].toFloatOrNull() ?: continue
                    applied[p[0][1]] = floatArrayOf(x.coerceIn(-LIMIT_X, LIMIT_X), y.coerceIn(-LIMIT_Y, LIMIT_Y))
                }
            }
            t.applied = applied
            return t
        }

        /**
         * A short plain description of how the person's taps miss the keys ("a little low and to the left"), from
         * the average of [offsets] (key widths and rows), or null if they're on target.
         */
        fun describe(offsets: Map<Char, FloatArray>): String? {
            if (offsets.isEmpty()) return null
            val ax = offsets.values.map { it[0] }.average().toFloat()
            val ay = offsets.values.map { it[1] }.average().toFloat()
            val parts = ArrayList<String>()
            if (ay > 0.06f) parts += "low" else if (ay < -0.06f) parts += "high"
            if (ax > 0.06f) parts += "to the right" else if (ax < -0.06f) parts += "to the left"
            if (parts.isEmpty()) return "on target overall, but off on some keys"
            return "a little " + parts.joinToString(" and ") + " of the keys"
        }
    }
}
