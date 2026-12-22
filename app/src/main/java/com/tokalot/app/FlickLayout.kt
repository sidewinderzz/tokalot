package com.tokalot.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The flick menu on the floating mic (beta): press and hold the button, then slide toward Note, Reminder or List and
 * let go to start that kind of recording. This is the geometry, with no Android types, so it is unit-tested.
 *
 * Angles are in screen terms: 0 points right, -90° points up (y grows downward), in radians.
 */
object FlickLayout {
    enum class Choice(val label: String) { NOTE("Note"), REMINDER("Reminder"), LIST("List"), FLOAT("Float") }

    /** The order the three are laid out in: left to right, or top to bottom. Always the same, so it can be learned. */
    val ORDER = listOf(Choice.NOTE, Choice.REMINDER, Choice.LIST)

    /** What the floating mic's menu offers: the three recordings, then Float (a note over the screen, see NoteFloat). */
    val MENU = ORDER + Choice.FLOAT

    /** Degrees between neighbouring choices. */
    const val SPREAD = 50.0

    class Item(val choice: Choice, val angle: Double, val x: Float, val y: Float)

    /**
     * Where the three choices go around a button centred at ([cx], [cy]) on a [w] x [h] screen, [reach] from its centre,
     * each a circle of radius [itemR] that must stay [margin] inside the screen.
     *
     * The fan points up when there's room (the usual spot, just above the keyboard). Near an edge it turns away from it:
     * first to the diagonal toward the middle of the screen, then sideways, then down. So a button parked against the
     * right edge fans out up and to the left, and nothing ever sits off screen.
     */
    fun layout(cx: Float, cy: Float, w: Float, h: Float, reach: Float, itemR: Float, margin: Float, order: List<Choice> = ORDER): List<Item> {
        val towardMiddle = if (cx <= w / 2) 1.0 else -1.0 // +1: the middle is to the right
        val up = -90.0
        val bases = listOf(
            up,
            up + 45 * towardMiddle, // diagonal up, toward the middle
            up + 90 * towardMiddle, // sideways, toward the middle
            up - 45 * towardMiddle, // diagonal up, toward the edge (still fits when the edge is far)
            90.0, // straight down (a button near the top)
            90.0 - 45 * towardMiddle, // diagonal down, toward the middle
        )
        fun items(baseDeg: Double, spread: Double = SPREAD): List<Item> {
            val angles = order.indices.map { (baseDeg + (it - (order.size - 1) / 2.0) * spread) * PI / 180 }
            val placed = angles.map { a -> Triple(a, cx + reach * cos(a).toFloat(), cy + reach * sin(a).toFloat()) }
            // Left to right when the fan is roughly vertical; top to bottom when it's sideways.
            val sideways = abs(cos(baseDeg * PI / 180)) > 0.75
            val sorted = if (sideways) placed.sortedBy { it.third } else placed.sortedBy { it.second }
            return sorted.mapIndexed { i, (a, x, y) -> Item(order[i], a, x, y) }
        }
        fun fits(list: List<Item>) = list.all {
            it.x - itemR >= margin && it.x + itemR <= w - margin && it.y - itemR >= margin && it.y + itemR <= h - margin
        }
        for (b in bases) items(b).let { if (fits(it)) return it }
        // In a corner none of those may fit: try every direction, nearest to pointing up first, toward the middle on a tie,
        // and then the three a little closer together.
        val sweep = (0 until 72).map { -90.0 + it * 5 }.sortedWith(compareBy<Double> {
            val d = abs(((it + 90) % 360 + 360) % 360); minOf(d, 360 - d)
        }.thenBy { if (sin((it + 90) * PI / 180) * towardMiddle > 0) 0 else 1 })
        for (spread in listOf(SPREAD, 40.0, 32.0)) for (b in sweep) items(b, spread).let { if (fits(it)) return it }
        // A tiny screen: point at the middle of it and accept what overlaps.
        val toMiddle = atan2((h / 2 - cy).toDouble(), (w / 2 - cx).toDouble()) * 180 / PI
        return items(toMiddle)
    }

    /**
     * Which choice a finger [dx], [dy] away from where it pressed is pointing at: none inside the [dead] zone around the
     * button, else the nearest choice by angle, if it's within half the spread plus a little.
     */
    fun pick(dx: Float, dy: Float, items: List<Item>, dead: Float): Choice? {
        if (hypot(dx, dy) < dead) return null
        val a = atan2(dy.toDouble(), dx.toDouble())
        val best = items.minByOrNull { diff(it.angle, a) } ?: return null
        return if (diff(best.angle, a) <= (SPREAD / 2 + 15) * PI / 180) best.choice else null
    }

    /** The smaller angle between two directions, in radians. */
    private fun diff(a: Double, b: Double): Double {
        var d = abs(a - b) % (2 * PI)
        if (d > PI) d = 2 * PI - d
        return d
    }
}
