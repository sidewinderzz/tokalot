package com.tokalot.app

/**
 * The autocorrect diary (Settings › Keyboard › Autocorrect diary): the last [MAX] words the keyboard changed by
 * itself, with what was typed, what it became, why, in which app, and whether it was put back. It is there so a
 * fix that keeps going wrong can be found and stopped ("Never again"), and so the keyboard never feels like it
 * is changing things behind the user's back.
 *
 * It is a record of typed words, so it is kept only where the keyboard may learn from typing (never in a password
 * or private box), on this phone only: not synced, not backed up, and cleared with the rest of what the keyboard
 * learned. Pure Kotlin, tested in FixLogTest. Callers lock on the keyboard's lock.
 */
class FixLog {
    class Entry(val time: Long, val app: String, val typed: String, val fixed: String, val why: String, var undone: Boolean = false)

    private val list = ArrayList<Entry>()
    var changed = false
        private set

    fun saved() { changed = false }

    /** Notes that [typed] became [fixed] in [app] (a package name, or "") for the reason [why] (see [Autocorrect.Why]). */
    fun add(time: Long, app: String?, typed: String, fixed: String, why: String?): Entry? {
        if (typed.isBlank() || fixed.isBlank() || typed == fixed || typed.length > 40 || fixed.length > 60) return null
        val e = Entry(time, clean(app ?: ""), clean(typed), clean(fixed), clean(why ?: ""))
        list += e
        if (list.size > MAX) list.subList(0, list.size - MAX).clear()
        changed = true
        return e
    }

    /** The user put [e] back. */
    fun undone(e: Entry?) {
        e ?: return
        e.undone = true
        changed = true
    }

    /** Newest first. */
    fun entries(): List<Entry> = list.asReversed().toList()

    val size get() = list.size

    /** How many of the fixes in the diary were put back. */
    val undoneCount get() = list.count { it.undone }

    fun clear() { list.clear(); changed = true }

    /** Lines of "time, app, typed, fixed, why, 1 if undone", tab-separated. */
    fun serialize(): String = buildString {
        for (e in list) append(e.time).append('\t').append(e.app).append('\t').append(e.typed).append('\t').append(e.fixed)
            .append('\t').append(e.why).append('\t').append(if (e.undone) 1 else 0).append('\n')
    }

    companion object {
        const val MAX = 300

        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

        fun parse(text: String): FixLog {
            val log = FixLog()
            for (line in text.lineSequence()) {
                val p = line.split('\t')
                if (p.size != 6) continue
                val t = p[0].toLongOrNull() ?: continue
                if (p[2].isBlank() || p[3].isBlank()) continue
                log.list += Entry(t, p[1], p[2], p[3], p[4], p[5] == "1")
            }
            if (log.list.size > MAX) log.list.subList(0, log.list.size - MAX).clear()
            return log
        }
    }
}
