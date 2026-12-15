package com.tokalot.app

/**
 * What the keyboard has noticed about the user's own words and fixes, short of learning anything yet. Kept on
 * this phone only, as a small text file beside the typing history, never synced.
 *
 *  - New words on their way to the dictionary: one is learned after [KeyboardLearn.TIMES] uses on
 *    [KeyboardLearn.DAYS] different days, and forgotten after [EXPIRE_DAYS] without another use.
 *  - Corrections the user undid: after [UNDO_KEEPS] undos the word is left as typed. It is not a word of
 *    theirs for that, and nothing goes into the dictionary.
 *  - Words the AI check called a typo ([refuse]): they stop counting towards the dictionary.
 *  - The user's own fixes: a typo they went back and changed into a real word, or kept picking a suggestion
 *    for. After a few of those the keyboard makes that fix itself.
 *
 * Pure Kotlin. The caller holds the keyboard's lock around changes while a search may be reading.
 */
class LearnLog(
    /** Today as a day number (the tests set it). */
    var today: () -> Long = { (System.currentTimeMillis() + java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis())) / 86_400_000L },
) {
    private class Cand(var uses: Int, var days: Int, var last: Long)
    private class Fix(var word: String, var points: Int, var last: Long)
    private class Undo(var n: Int, var last: Long)

    private val cands = HashMap<String, Cand>()
    private val undos = HashMap<String, Undo>()
    private val fixes = HashMap<String, Fix>()
    /** Words the AI check called a typo, by lower case, with the day: they are not counted towards learning again. */
    private val refused = HashMap<String, Long>()
    var changed = false
        private set

    companion object {
        const val EXPIRE_DAYS = 30L
        /** A correction undone this many times is no longer made. */
        const val UNDO_KEEPS = 2
        /** What a fix needs before the keyboard makes it: two edits by hand, or three picks from the bar. */
        const val FIX_READY = 6
        const val EDIT_POINTS = 3
        const val PICK_POINTS = 2
        private const val MAX = 400

        fun parse(text: String): LearnLog {
            val log = LearnLog()
            for (line in text.lineSequence()) {
                val t = line.split('\t')
                when {
                    t.size == 5 && t[0] == "c" -> log.cands[t[1]] = Cand(t[2].toIntOrNull() ?: continue, t[3].toIntOrNull() ?: continue, t[4].toLongOrNull() ?: continue)
                    t.size == 4 && t[0] == "u" -> log.undos[t[1]] = Undo(t[2].toIntOrNull() ?: continue, t[3].toLongOrNull() ?: continue)
                    t.size == 3 && t[0] == "x" -> log.refused[t[1]] = t[2].toLongOrNull() ?: continue
                    t.size == 5 && t[0] == "f" -> log.fixes[t[1]] = Fix(t[2], t[3].toIntOrNull() ?: continue, t[4].toLongOrNull() ?: continue)
                }
            }
            return log
        }

        /** [a] and [b] are near enough that one is plausibly a slip for the other ("wrold", "world"), and not the same. */
        fun close(a: String, b: String): Boolean {
            val x = a.lowercase()
            val y = b.lowercase()
            if (x == y || x.isEmpty() || y.isEmpty()) return false
            val limit = if (maxOf(x.length, y.length) <= 4) 2 else 3
            if (kotlin.math.abs(x.length - y.length) > limit) return false
            var prev = IntArray(y.length + 1) { it }
            for (i in 1..x.length) {
                val row = IntArray(y.length + 1)
                row[0] = i
                for (j in 1..y.length) {
                    row[j] = minOf(prev[j] + 1, row[j - 1] + 1, prev[j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1)
                }
                prev = row
            }
            return prev[y.length] <= limit
        }
    }

    // ---- new words

    /** [word] was typed and stayed. True when that makes it worth learning: it then leaves the log. */
    fun used(word: String): Boolean {
        if (refused(word)) return false
        val day = today()
        val c = cands[word]
        changed = true
        if (c == null || day - c.last > EXPIRE_DAYS) {
            cands[word] = Cand(1, 1, day)
            trim(cands) { it.last }
            return false
        }
        c.uses++
        if (day != c.last) { c.days++; c.last = day }
        if (c.uses >= KeyboardLearn.TIMES && c.days >= KeyboardLearn.DAYS) { cands.remove(word); return true }
        return false
    }

    fun uses(word: String) = cands[word]?.uses ?: 0

    /** Forgets everything about [word]: it was saved, removed, or turned out to be a typo. */
    fun drop(word: String) {
        val lower = word.lowercase()
        if (cands.keys.removeAll { it.lowercase() == lower }) changed = true
        if (refused.remove(lower) != null) changed = true
    }

    /** The check on [word] couldn't be made: it is one use short again, so its next use asks once more. */
    fun again(word: String) {
        if (refused(word)) return
        cands[word] = Cand(KeyboardLearn.TIMES - 1, KeyboardLearn.DAYS, today())
        changed = true
    }

    /** The AI check called [word] a typo: it stops counting towards the dictionary (saving it by hand still works). */
    fun refuse(word: String) {
        val lower = word.lowercase()
        cands.keys.removeAll { it.lowercase() == lower }
        refused[lower] = today()
        if (refused.size > MAX) {
            val keep = refused.entries.sortedByDescending { it.value }.take(MAX / 2).map { it.key }.toSet()
            refused.keys.retainAll(keep)
        }
        changed = true
    }

    fun refused(word: String) = word.lowercase() in refused

    // ---- corrections undone

    /** A correction of [typed] was undone. */
    fun undid(typed: String) {
        val k = typed.lowercase()
        val u = undos.getOrPut(k) { Undo(0, today()) }
        u.n++; u.last = today()
        // Undone for good: whatever fix was being made for it stops too.
        if (u.n >= UNDO_KEEPS) fixes.remove(k)
        trim(undos) { it.last }
        changed = true
    }

    /** "Never again" in the autocorrect diary: [typed] is left as it is from now on, as if its fix had been undone often enough. */
    fun never(typed: String) {
        val k = typed.lowercase()
        val u = undos.getOrPut(k) { Undo(0, today()) }
        u.n = maxOf(u.n, UNDO_KEEPS); u.last = today()
        fixes.remove(k)
        trim(undos) { it.last }
        changed = true
    }

    /** The undo was itself taken back: the correction was wanted after all. */
    fun redid(typed: String) {
        val k = typed.lowercase()
        val u = undos[k] ?: return
        if (--u.n <= 0) undos.remove(k)
        changed = true
    }

    /** [typed] has had its correction undone often enough that it is left alone. */
    fun keeps(typed: String) = (undos[typed.lowercase()]?.n ?: 0) >= UNDO_KEEPS

    // ---- the user's own fixes

    /** The user turned [typo] into [word] themselves, worth [points] ([EDIT_POINTS] or [PICK_POINTS]). */
    fun fixed(typo: String, word: String, points: Int) {
        val k = typo.lowercase()
        val f = fixes[k]
        if (f == null || f.word != word) fixes[k] = Fix(word, points, today())
        else { f.points = minOf(f.points + points, 4 * FIX_READY); f.last = today() }
        // A typo is not a word on its way to the dictionary, and fixing it by hand says the fix is wanted.
        drop(typo)
        undos.remove(k)
        trim(fixes) { it.last }
        changed = true
    }

    /** What the user keeps changing [typed] into, once they have often enough. */
    fun fixFor(typed: String): String? = fixes[typed.lowercase()]?.takeIf { it.points >= FIX_READY }?.word

    fun clear() { cands.clear(); undos.clear(); fixes.clear(); refused.clear(); changed = true }

    fun serialize(): String {
        changed = false
        val day = today()
        return buildString {
            for ((k, c) in cands) if (day - c.last <= EXPIRE_DAYS) append("c\t").append(k).append('\t').append(c.uses).append('\t').append(c.days).append('\t').append(c.last).append('\n')
            for ((k, u) in undos) append("u\t").append(k).append('\t').append(u.n).append('\t').append(u.last).append('\n')
            for ((k, d) in refused) append("x\t").append(k).append('\t').append(d).append('\n')
            for ((k, f) in fixes) append("f\t").append(k).append('\t').append(f.word).append('\t').append(f.points).append('\t').append(f.last).append('\n')
        }
    }

    /** Past [MAX] entries the oldest half goes, so the log can't grow without end. */
    private fun <T> trim(map: HashMap<String, T>, last: (T) -> Long) {
        if (map.size <= MAX) return
        val keep = map.entries.sortedByDescending { last(it.value) }.take(MAX / 2).map { it.key }.toSet()
        map.keys.retainAll(keep)
    }
}
