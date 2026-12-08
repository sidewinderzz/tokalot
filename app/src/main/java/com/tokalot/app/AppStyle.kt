package com.tokalot.app

/**
 * How typing goes in each app, so autocorrect can fit it (Settings › Keyboard › Smart autocorrect):
 *  - how often its corrections are undone there. An app where they keep being put back (a terminal, a game chat,
 *    a notes app full of part numbers) gets one [Strength] step gentler by itself;
 *  - whether texting short forms ("u", "thx") are written out. That starts from the writing style already picked
 *    for the app's kind in Settings › Style (Formal writes them out), and stops for an app where the user keeps
 *    putting the short form back.
 *
 * Only counts are kept per app (never what was typed), on this phone only: not synced, not backed up.
 * Pure Kotlin, tested in AppStyleTest. Callers lock on the keyboard's lock.
 */
class AppStyle {
    private class App(var fixes: Float = 0f, var undos: Float = 0f, var shortKept: Int = 0)
    private val apps = HashMap<String, App>()
    var changed = false
        private set

    fun saved() { changed = false }

    /** Autocorrect changed a word in [pkg]. */
    fun fixed(pkg: String?) {
        val a = app(pkg) ?: return
        if (a.fixes >= WINDOW) {
            // Older ones fade, so an app follows how it is used now.
            val keep = (WINDOW - 1) / a.fixes
            a.fixes *= keep; a.undos *= keep
        }
        a.fixes += 1f
        changed = true
    }

    /** A correction was undone in [pkg]. [style]: it was a short form written out (see [Autocorrect.formal]). */
    fun undid(pkg: String?, style: Boolean = false) {
        val a = app(pkg) ?: return
        a.undos = minOf(a.undos + 1f, a.fixes)
        if (style) a.shortKept++
        changed = true
    }

    /** The share of corrections undone in [pkg], or null before there are enough to say. */
    fun undoRate(pkg: String?): Float? {
        val a = apps[pkg ?: return null] ?: return null
        return if (a.fixes < MIN_FIXES) null else a.undos / a.fixes
    }

    /** [base], or one step gentler where corrections keep being undone. */
    fun strength(pkg: String?, base: Strength): Strength {
        val rate = undoRate(pkg) ?: return base
        return if (rate >= UNDONE) base.gentler() else base
    }

    /** Whether short forms are written out in [pkg], whose kind of app is set to [style]. */
    fun formal(pkg: String?, style: Style): Boolean =
        style == Style.FORMAL && (apps[pkg ?: ""]?.shortKept ?: 0) < KEPT

    /** The apps counted so far, most corrections first: package, corrections, undone. */
    fun all(): List<Triple<String, Int, Int>> =
        apps.entries.sortedByDescending { it.value.fixes }.map { Triple(it.key, it.value.fixes.toInt(), it.value.undos.toInt()) }

    fun clear() { apps.clear(); changed = true }

    private fun app(pkg: String?): App? {
        if (pkg.isNullOrBlank() || pkg.any { it == '\t' || it == '\n' }) return null
        if (apps.size >= MAX && pkg !in apps) apps.entries.minByOrNull { it.value.fixes }?.let { apps.remove(it.key) }
        return apps.getOrPut(pkg) { App() }
    }

    /** Lines of "package, corrections, undone, short forms put back", tab-separated. */
    fun serialize(): String = buildString {
        for ((k, a) in apps) append(k).append('\t').append(a.fixes).append('\t').append(a.undos).append('\t').append(a.shortKept).append('\n')
    }

    companion object {
        /** Corrections are counted over about this many, the oldest fading. */
        const val WINDOW = 60f
        /** Corrections an app needs before its undo rate says anything. */
        const val MIN_FIXES = 12f
        /** An app with this share of its corrections undone goes one step gentler. */
        const val UNDONE = 0.25f
        /** A short form put back this often stays as typed in that app. */
        const val KEPT = 2
        const val MAX = 200

        fun parse(text: String): AppStyle {
            val s = AppStyle()
            for (line in text.lineSequence()) {
                val p = line.split('\t')
                if (p.size != 4 || p[0].isBlank()) continue
                val f = p[1].toFloatOrNull() ?: continue
                val u = p[2].toFloatOrNull() ?: continue
                val k = p[3].toIntOrNull() ?: continue
                if (f < 0f || u < 0f || k < 0) continue
                s.apps[p[0]] = App(f, minOf(u, f), k)
            }
            return s
        }
    }
}
