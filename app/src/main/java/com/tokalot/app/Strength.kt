package com.tokalot.app

/**
 * How hard autocorrect works, as one setting (Settings › Keyboard › Autocorrect strength):
 *  - Gentle: only clear typos. Run-together words need to be an obvious pair, a real word is swapped for another
 *    only on strong evidence, and earlier words are never changed unasked (they are offered on the bar instead).
 *  - Normal: the default.
 *  - Bold: fixes harder. Looser on slips and on run-together words, and readier to fix an earlier word.
 * With "Adjust for each app" on, an app where corrections keep being undone goes one step gentler by itself
 * (see [AppStyle]).
 */
enum class Strength(val label: String, val blurb: String) {
    GENTLE("Gentle", "Only clear typos"),
    NORMAL("Normal", "The usual"),
    BOLD("Bold", "Fixes harder");

    fun gentler() = if (this == BOLD) NORMAL else GENTLE

    /** Sets [ac] and (where the language model is in use) [check] to this strength. */
    fun apply(ac: Autocorrect, check: SentenceCheck?, decoder: TapDecoder? = null) {
        when (this) {
            GENTLE -> { ac.sureEnough = 7.5f; ac.closeEnough = 0.6f; ac.swapLead = 6f; ac.splitEdge = 1f; ac.ledMin = 0f; ac.completeMin = 0f }
            NORMAL -> { ac.sureEnough = Autocorrect.SURE_ENOUGH; ac.closeEnough = Autocorrect.CLOSE_ENOUGH; ac.swapLead = Autocorrect.SWAP_LEAD; ac.splitEdge = 0f; ac.ledMin = Autocorrect.LED_MIN; ac.completeMin = Autocorrect.COMPLETE_MIN }
            BOLD -> { ac.sureEnough = 5f; ac.closeEnough = 1.25f; ac.swapLead = 3.5f; ac.splitEdge = -0.5f; ac.ledMin = -5f; ac.completeMin = -4.5f }
        }
        // Gentle never changes earlier words; the decoder follows.
        decoder?.sure = when (this) { GENTLE -> Float.POSITIVE_INFINITY; NORMAL -> TapDecoder.SURE; BOLD -> 5f }
        check ?: return
        when (this) {
            GENTLE -> { check.sure = Float.POSITIVE_INFINITY; check.hint = 4.5f }
            NORMAL -> { check.sure = SentenceCheck.SURE; check.hint = SentenceCheck.HINT }
            BOLD -> { check.sure = 5f; check.hint = 3f }
        }
    }

    companion object {
        fun of(name: String?) = values().firstOrNull { it.name.equals(name, ignoreCase = true) } ?: NORMAL
    }
}
