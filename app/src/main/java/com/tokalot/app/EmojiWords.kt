package com.tokalot.app

import java.io.BufferedReader

/**
 * The emoji the suggestion bar offers for a word ("pizza" 🍕), from assets/keyboard/emoji_words.txt. A short list
 * written by hand rather than the emoji page's search words: those are meant for looking things up, and would put
 * an emoji on the bar for "this", "hot" or "big".
 */
class EmojiWords private constructor(private val map: Map<String, String>) {
    val size get() = map.size
    val emoji: Collection<String> get() = map.values

    /** The emoji for [word], whatever its capitals, or null. A plural finds its singular ("dogs"). */
    fun find(word: String): String? {
        val w = word.lowercase()
        // Three letters at least under the s, so "his" isn't a lot of "hi".
        return map[w] ?: if (w.length >= 4 && w.endsWith('s')) map[w.dropLast(1)] else null
    }

    companion object {
        /** Letters typed before a word's emoji shows while it's still being typed. */
        const val MIN_TYPED = 3

        fun load(reader: BufferedReader): EmojiWords {
            val map = HashMap<String, String>()
            reader.forEachLine { line ->
                if (line.startsWith("#")) return@forEachLine
                val t = line.split('\t')
                if (t.size == 2) for (w in t[1].split(' ')) if (w.isNotEmpty()) map[w] = t[0]
            }
            return EmojiWords(map)
        }

        /**
         * [list] (the bar's words, of which space would put in [bold]) with [emoji] as its last one: added when there
         * is room, otherwise in the third word's place. Null when that place is taken by the word space would put in.
         */
        fun place(list: List<String>, bold: Int, emoji: String): List<String>? = when {
            list.size < 3 -> list + emoji
            bold == 2 -> null
            else -> list.take(2) + emoji
        }
    }
}
