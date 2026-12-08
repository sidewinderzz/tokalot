package com.tokalot.app

/**
 * What the user actually types on the keyboard, so suggestions follow them: how often each word was used,
 * which word followed which, and which followed two words in a row. Kept on this phone only, as a small text file (see [TokalotKeyboard]),
 * never synced: it is a record of what was typed. New words that are worth keeping go into Tokalot's
 * dictionary instead, which does sync (see [KeyboardLearn]).
 *
 * Bounded: past [MAX] entries the least used half is dropped, so it can't grow without end.
 */
class TypingHistory {
    private val uni = HashMap<String, Int>()
    private val bi = HashMap<String, Int>()
    private val tri = HashMap<String, Int>()
    var changed = false
        private set

    /** Written to disk: [changed] until the next use. */
    fun saved() { changed = false }

    companion object {
        const val MAX = 6000

        /** At most this many words' counts are shared with the user's other devices. */
        const val SHARED_MAX = 800
        /** A word typed fewer times than this isn't shared: it may be a one-off or a slip. */
        const val SHARED_MIN = 3

        /** A count rounded down to 3, 5, 8, 12, 18, 27... so the shared numbers change rarely, not on every word typed. */
        fun rounded(n: Int): Int {
            var step = SHARED_MIN
            while (true) {
                val next = (step * 3 + 1) / 2
                if (next > n) return step
                step = next
            }
        }

        /** Per word, the larger of the two counts. */
        fun most(a: Map<String, Int>, b: Map<String, Int>): Map<String, Int> {
            val out = HashMap(a)
            for ((k, v) in b) if (v > (out[k] ?: 0)) out[k] = v
            return if (out.size <= SHARED_MAX) out else out.entries.sortedByDescending { it.value }.take(SHARED_MAX).associate { it.key to it.value }
        }

        fun encodeShared(m: Map<String, Int>): String = org.json.JSONObject().also { o -> for (k in m.keys.sorted()) o.put(k, m.getValue(k)) }.toString()

        fun decodeShared(json: String?): Map<String, Int> = runCatching {
            val o = org.json.JSONObject(json ?: return emptyMap())
            val out = HashMap<String, Int>()
            for (k in o.keys()) {
                val n = (o.opt(k) as? Number)?.toInt() ?: continue
                if (n >= 1 && k.isNotBlank() && k.length <= 40 && !k.contains(' ')) out[k] = minOf(n, 100000)
            }
            out
        }.getOrDefault(emptyMap())

        fun parse(text: String): TypingHistory {
            val h = TypingHistory()
            for (line in text.lineSequence()) {
                val t = line.split('\t')
                if (t.size != 2) continue
                val n = t[1].toIntOrNull() ?: continue
                when (t[0].count { it == ' ' }) { 0 -> h.uni[t[0]] = n; 1 -> h.bi[t[0]] = n; 2 -> h.tri[t[0]] = n }
            }
            return h
        }
    }

    /** One word typed and kept, after [prev] (null at the start of a sentence or field) and [prev2] before that. */
    fun used(word: String, prev: String?, prev2: String? = null) {
        if (word.isBlank() || word.length > 40) return
        bump(uni, word)
        if (prev != null) bump(bi, "$prev $word")
        if (prev != null && prev2 != null) bump(tri, "$prev2 $prev $word")
        changed = true
    }

    /**
     * Takes back one [used] (a correction was undone, so the corrected word wasn't what the user meant).
     */
    fun unused(word: String, prev: String?, prev2: String? = null) {
        drop(uni, word)
        if (prev != null) drop(bi, "$prev $word")
        if (prev != null && prev2 != null) drop(tri, "$prev2 $prev $word")
        changed = true
    }

    private fun drop(map: HashMap<String, Int>, k: String) {
        val n = map[k] ?: return
        if (n <= 1) map.remove(k) else map[k] = n - 1
    }

    /**
     * What goes in the sync file with "Sync my typing habits" on: how often each of the most typed words was
     * typed, rounded (see [rounded]). Single words only: never what followed what, so no sentence can be read from it.
     */
    fun shared(): Map<String, Int> =
        uni.entries.asSequence().filter { it.value >= SHARED_MIN && !it.key.contains(' ') && it.key.any { c -> c.isLetter() } }
            .sortedByDescending { it.value }.take(SHARED_MAX).associate { it.key to rounded(it.value) }

    /** Takes counts typed on the user's other devices: each word counts as typed at least that often here too. */
    fun absorb(counts: Map<String, Int>) {
        for ((w, n) in counts) if (n > (uni[w] ?: 0)) { uni[w] = n; changed = true }
    }

    fun count(word: String) = uni[word] ?: 0
    fun pairCount(prev: String, word: String) = bi["$prev $word"] ?: 0
    fun tripleCount(prev2: String, prev: String, word: String) = tri["$prev2 $prev $word"] ?: 0

    /** The words most often typed after [prev], most often first. */
    fun after(prev: String, n: Int): List<String> {
        val start = "$prev "
        return bi.entries.asSequence().filter { it.key.startsWith(start) && it.value >= 2 }
            .sortedByDescending { it.value }.take(n).map { it.key.substring(start.length) }.toList()
    }

    /** The words most often typed after [prev2] then [prev] (at least twice), most often first. */
    fun afterTwo(prev2: String, prev: String, n: Int): List<String> {
        val start = "$prev2 $prev "
        return tri.entries.asSequence().filter { it.key.startsWith(start) && it.value >= 2 }
            .sortedByDescending { it.value }.take(n).map { it.key.substring(start.length) }.toList()
    }

    /** Forgets a word entirely (it was removed from the dictionary, say). */
    fun forget(word: String) {
        uni.remove(word)
        bi.keys.removeAll { k -> k.split(' ').contains(word) }
        tri.keys.removeAll { k -> k.split(' ').contains(word) }
        changed = true
    }

    fun clear() { uni.clear(); bi.clear(); tri.clear(); changed = true }

    fun serialize(): String {
        changed = false
        return buildString {
            for ((k, v) in uni) append(k).append('\t').append(v).append('\n')
            for ((k, v) in bi) append(k).append('\t').append(v).append('\n')
            for ((k, v) in tri) append(k).append('\t').append(v).append('\n')
        }
    }

    private fun bump(map: HashMap<String, Int>, k: String) {
        map[k] = (map[k] ?: 0) + 1
        if (map.size > MAX) {
            val keep = map.entries.sortedByDescending { it.value }.take(MAX / 2).associate { it.key to it.value }
            map.clear(); map.putAll(keep)
        }
    }
}
