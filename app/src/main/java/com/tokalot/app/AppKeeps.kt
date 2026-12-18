package com.tokalot.app

/**
 * Words the user has said to leave alone, per app, for a while: a correction they put back (with backspace, the
 * bar's Undo, or by deleting it and typing their word again), or a word they picked by hand.
 *
 * This used to last only for one text box, and many chat apps start the text box over (after a send, or now and
 * then while typing), so a word that had been put back could be "fixed" again a few words later by the look back.
 * Now it holds for [HOLD_MS] in the same app, whatever the app does with its text box. Words kept for good still
 * come from [LearnLog] (undone twice). Not thread-safe: used under the keyboard's lock. Lower-case words.
 */
class AppKeeps(private val now: () -> Long = System::currentTimeMillis) {
    private val at = HashMap<String, Long>()

    private fun key(app: String?, word: String) = (app ?: "") + "\u0000" + word.lowercase()

    fun add(app: String?, word: String) {
        if (word.isBlank()) return
        if (at.size >= MAX) prune()
        at[key(app, word)] = now()
    }

    fun remove(app: String?, word: String) { at.remove(key(app, word)) }

    fun has(app: String?, word: String): Boolean {
        val k = key(app, word)
        val t = at[k] ?: return false
        if (now() - t > HOLD_MS) { at.remove(k); return false }
        return true
    }

    private fun prune() {
        val cut = now() - HOLD_MS
        at.entries.removeAll { it.value < cut }
        while (at.size >= MAX) at.remove(at.minByOrNull { it.value }!!.key)
    }

    companion object {
        /** How long a word put back stays put back in that app. */
        const val HOLD_MS = 3 * 60 * 60 * 1000L
        const val MAX = 400
    }
}
