package com.tokalot.app

/**
 * The words on screen around the text box being typed in (the message being replied to, the page being
 * answered), so a reply can pick up its names and its subject: a name in the message above is not "corrected"
 * into something else, and a word the conversation is about wins a close call.
 *
 * Read once when the keyboard opens in a text box, through Tokalot's accessibility service, only with "Read the
 * conversation" on (Settings › Privacy; on at "Everything on"), and never for a password box. It is held in
 * memory until the next text box, never saved and never sent anywhere.
 *
 * Pure Kotlin, tested in ScreenWordsTest.
 */
class ScreenWords(text: String) {
    /** Lower case, apostrophes dropped (see [KeyboardWords.key]) -> the word as written on screen. */
    private val seen = HashMap<String, String>()

    init {
        var n = 0
        for (m in WORD.findAll(text.take(MAX_CHARS))) {
            val w = m.value.trim('\'', '’')
            if (w.length < 2 || w.length > 24) continue
            val k = KeyboardWords.key(w)
            // As first written, but a lower-case sighting beats a capital (which may only start a sentence).
            val was = seen[k]
            if (was == null || (was[0].isUpperCase() && w[0].isLowerCase())) seen[k] = w
            if (++n >= MAX_WORDS) break
        }
    }

    val size get() = seen.size

    /** Whether [word] is on screen, in any capitalisation. */
    fun has(word: String) = seen.containsKey(KeyboardWords.key(word))

    /**
     * Words on screen that [words] doesn't know and that look like names or terms (see [KeyboardLearn.worth]),
     * as written, each with how common to count it: enough to be left alone and completed, below ordinary words.
     */
    fun unknown(words: KeyboardWords): List<Pair<String, Int>> =
        seen.values.filter { it.length >= 3 && it.none { c -> c.isDigit() } && words.probOf(it) < 0 && words.probOf(it.lowercase()) < 0 && KeyboardLearn.worth(it, words) }
            .take(MAX_NEW).map { it to NEW_PROB }

    companion object {
        const val MAX_CHARS = 4000
        const val MAX_WORDS = 600
        const val MAX_NEW = 40
        const val NEW_PROB = 70
        /** What being on screen adds to a word's score (see [Autocorrect]): enough to win a close call, no more. */
        const val BONUS = 1.2f
        private val WORD = Regex("[\\p{L}][\\p{L}'’]*")
    }
}
