package com.tokalot.app

import kotlin.math.max

/**
 * A second look at words already typed, once the words after them are in.
 *
 * Autocorrect fixes a word the moment it ends, knowing only what came before. Some mistakes are real words that
 * look fine until the sentence goes on: "I need to by a new phone", "see you their", "what tine is it". With the
 * on-phone language model ([SentenceModel]) the keyboard can read the sentence both ways round: how likely is
 * it with the word as typed, and how likely with a word it is easily mistaken for?
 *
 * The words tried in its place are few: ones from the hand-kept sets of sound-alikes below ([SETS]), and common
 * words one slip of the finger away, judged by where the taps landed when those are still known. A swap must make
 * the sentence far likelier ([SURE]) to be made by itself, and clearly likelier ([HINT]) to be offered. Names,
 * the user's own words, anything the model doesn't know and anything the user has put back are never touched.
 *
 * Pure Kotlin. Called under the keyboard's lock, off the main thread.
 */import kotlin.math.max

class SentenceCheck(private val words: KeyboardWords, private val model: SentenceModel, private val ac: Autocorrect) {

    /** A word that reads better as another. [sure]: enough to change it without asking. */
    class Fix(val index: Int, val from: String, val to: String, val gain: Float, val sure: Boolean, val why: String)

    /** A typed word and, where it was tapped out just now, where the taps landed (see [Autocorrect.suggest]). */
    class Typed(val word: String, val xs: FloatArray? = null, val ys: FloatArray? = null)

    /** How much likelier a swap must make the sentence (natural log, after what the slip itself costs) to be made unasked... */
    var sure = SURE
    /** ...and to be offered. */
    var hint = HINT
    /** Words never changed: the user's own, and ones whose fix they undid. Lower case. */
    var keep: (String) -> Boolean = { false }

    companion object {
        /** A plain word, the short form the model can't tell it from, and the long ways of saying that. */
        class Twin(val plain: String, val short: String, val says: List<List<String>>)
        private val TWIN_LIST = listOf(
            Twin("its", "it's", listOf(listOf("it", "is"), listOf("it", "has"))),
            Twin("were", "we're", listOf(listOf("we", "are"))),
            Twin("well", "we'll", listOf(listOf("we", "will"))),
        )
        private val HAS_BEFORE = setOf("been", "got", "gotten", "had", "gone", "taken", "become", "happened", "started", "stopped", "changed")
        private val TWINS: Map<String, Twin> = TWIN_LIST.flatMap { listOf(it.plain to it, it.short to it) }.toMap()
        /**
         * How the sentence reads with the long way in place, against how it reads as typed (natural log; the long
         * way is two words, so it always reads a little worse): at least [TWIN_SHORT], the short form is meant; at
         * most [TWIN_PLAIN], the plain word. [TWIN_SURE] further than that, it is changed without asking.
         */
        const val TWIN_SHORT = -2.6f
        const val TWIN_PLAIN = -3.6f
        const val TWIN_SURE = 0.4f
        const val SURE = 6.5f
        const val HINT = 3.5f
        /** How many following words are read. */
        const val AFTER = 3
        /** Most stand-ins tried for one word. */
        private const val TRIES = 4
        /** A stand-in found by its closeness on the keys must be at least this common. */
        private const val NEAR_PROB = 110
        /** What one whole slip costs, as in [Autocorrect]'s scores. */
        private const val EDIT = 3.0f
        /** Words this short may have every letter a key off; how far that search reaches, and how common the word found must be. */
        private const val SHORT = 3
        private const val BOTH = 1.7f
        private const val BOTH_PROB = 140
        /** A sound-alike wasn't a slip of the finger, but swapping one still has to be earned. */
        private const val SET_COST = 0.5f

        /** Words mistaken for each other when typing fast. Written as the word list writes them. */
        val SETS: List<List<String>> = listOf(
            listOf("their", "there", "they're"), listOf("your", "you're"), listOf("to", "too", "two"),
            listOf("then", "than"), listOf("by", "buy", "bye"), listOf("of", "off"), listOf("no", "know", "now"),
            listOf("new", "knew"), listOf("hear", "here"), listOf("where", "wear"), listOf("weather", "whether"),
            listOf("affect", "effect"), listOf("accept", "except"), listOf("loose", "lose"), listOf("quiet", "quite"),
            listOf("right", "write"), listOf("are", "our"), listOf("an", "and"), listOf("form", "from"),
            listOf("for", "four"), listOf("whose", "who's"), listOf("passed", "past"), listOf("piece", "peace"),
            listOf("break", "brake"), listOf("week", "weak"), listOf("wait", "weight"), listOf("meet", "meat"),
            listOf("see", "sea"), listOf("one", "won"), listOf("which", "witch"), listOf("would", "wood"),
            listOf("whole", "hole"), listOf("threw", "through"), listOf("advice", "advise"), listOf("lead", "led"),
            listOf("bare", "bear"), listOf("desert", "dessert"), listOf("lets", "let's"), listOf("were", "where"),
            listOf("its", "it's"), listOf("thing", "think"), listOf("a", "and"), listOf("want", "what", "went"), listOf("this", "thus"),
        )
        private val setOf: Map<String, List<String>> = HashMap<String, List<String>>().also { m ->
            for (s in SETS) for (w in s) m[w] = (m[w] ?: emptyList()) + s.filter { it != w }
        }
    }

    /**
     * The words of [sentence] from [from] on that read better as another word, given up to [AFTER] words after
     * each. The last word is only looked at with [last] (the sentence is finished or the user has paused):
     * with nothing after it, autocorrect has already had its say.
     */
    fun check(sentence: List<Typed>, from: Int = 0, last: Boolean = false): List<Fix> {
        val out = ArrayList<Fix>()
        val plain = sentence.map { it.word }
        val end = if (last) sentence.size else sentence.size - 1
        for (i in from.coerceAtLeast(0) until end) one(sentence, plain, i)?.let { out += it }
        return out
    }

    /** The same for the one word at [i], so a long sentence can be read a word at a time without holding the keyboard up. */
    fun checkAt(sentence: List<Typed>, i: Int): Fix? = if (i < 0 || i >= sentence.size) null else one(sentence, sentence.map { it.word }, i)

    /**
     * The word list and the model are shared with the typing thread. Each step of a check takes this for itself
     * and lets go, so a key press waits for one step at most, not a whole word's reading (see [TapDecoder.lock]).
     */
    var lock: Any = Any()
    /** True while a key press is waiting for [lock]. */
    var busy: () -> Boolean = { false }
    private inline fun <T> held(f: () -> T): T { TapDecoder.giveWay(busy); return synchronized(lock, f) }

    private fun one(sentence: List<Typed>, plain: List<String>, i: Int): Fix? {
        val typed = sentence[i]
        val w = typed.word
        val lower = w.lowercase()
        // A capital inside or at the start of a word mid-sentence is a name or the user's own choice; so is
        // anything with a digit. (A capital the keyboard put at the start of the sentence says nothing.)
        if (w.length > 24 || w.any { it.isDigit() } || w.drop(1).any { it.isUpperCase() } || (i > 0 && w[0].isUpperCase() && w != "I")) return null
        if (held { keep(lower) }) return null
        val net = model.net
        if (!net.knows(lower)) return null
        val left = held { model.after(plain.subList(0, i)) }
        val rest = plain.subList(i + 1, minOf(plain.size, i + 1 + AFTER))
        val own = left.logProb(lower) ?: return null
        val twin = TWINS[lower]?.let { t -> twin(i, w, lower, t, left, rest, own) }
        // The short form put right first; a plain word ("were") may yet be another word altogether ("where"), which is looked for before its short form is.
        if (twin != null && lower.contains('\'')) return twin

        // Who could stand in: sound-alikes, and common words a slip away.
        val tries = LinkedHashMap<String, Float>()
        setOf[lower]?.forEach { tries[it] = SET_COST }
        if (lower.length >= 2) {
            val k = KeyboardWords.key(lower)
            // A short word can be wrong at every letter and still be a word ("hi" for "go", each tap one key
            // off): those are looked for too, at the price of both slips.
            val short = k.length <= SHORT
            val reach = if (short) max(BOTH, Autocorrect.budget(k.length)) else Autocorrect.budget(k.length)
            held { ac.fuzzy(k, typed.xs?.takeIf { it.size == k.length }, typed.ys?.takeIf { it.size == k.length }, reach) { id, cost ->
                val f = words.form(id)
                if ((cost <= 1.05f || short && f.length == k.length && words.prob(id) >= BOTH_PROB) && f.length >= 1 && f[0].isLowerCase() || f == "I") {
                    if (words.prob(id) >= NEAR_PROB && !words.offensive(id) && KeyboardWords.key(f) != k) {
                        val was = tries[f]
                        if (was == null || cost < was) tries[f] = cost
                    }
                }
            } }
        }
        if (tries.isEmpty()) return twin
        // The few that fit best after the words before, the slip counted in; only those are read on.
        val ranked = tries.entries.mapNotNull { (alt, cost) ->
            val lp = left.logProb(alt) ?: return@mapNotNull null
            Triple(alt, cost, lp - EDIT * cost)
        }.sortedByDescending { it.third }.take(TRIES)
        if (ranked.isEmpty()) return twin

        val base = own + held { follow(left, lower, rest) }
        var best: Fix? = null
        for ((alt, cost, _) in ranked) {
            val lp = left.logProb(alt) ?: continue
            // With nothing after it, or far behind already, reading on can't make up the difference.
            if (lp - EDIT * cost + 4f * rest.size < own + hint && rest.isNotEmpty()) continue
            val gain = lp + held { follow(left, alt, rest) } - base - EDIT * cost
            if (gain >= hint && (best == null || gain > best.gain)) {
                val form = Autocorrect.matchCase(alt, w)
                best = Fix(i, w, form, gain, gain >= sure, if (setOf[lower]?.contains(alt) == true) Autocorrect.Why.SOUND else Autocorrect.Why.BACK)
            }
        }
        return best ?: twin
    }

    /**
     * "its" or "it's", "were" or "we're": the model spells without apostrophes, so the two are one word to it
     * and it can't say which is meant. It does know the long way of saying the short form ("it is", "we are"):
     * where the sentence reads about as well with that in place, the short form is meant; where it reads far
     * worse, the plain word is. In between nothing is changed.
     */
    private fun twin(i: Int, w: String, lower: String, t: Twin, left: SentenceModel.NextWords, rest: List<String>, own: Float): Fix? {
        // One following word doesn't tell them apart ("its battery" reads like "its raining"); two do.
        if (rest.size < 2) return null
        val merged = own + held { follow(left, lower, rest) }
        var long = Float.NEGATIVE_INFINITY
        for (say in t.says) held {
            // "it has" stands for "it's" before a few words only ("it's been", "it's got"): before any other it
            // reads well for the wrong reason ("it has battery").
            if (say.last() == "has" && rest[0].lowercase() !in HAS_BEFORE) return@held
            var at = left
            var sum = 0f
            for (x in say) { sum += at.logProb(x) ?: return@held; at = at.then(x) }
            for ((n, r) in rest.withIndex()) { sum += at.logProb(r) ?: 0f; if (n < rest.size - 1) at = at.then(r) }
            if (sum > long) long = sum
        }
        val d = long - merged
        val short = lower == t.short
        return when {
            !short && d >= TWIN_SHORT -> Fix(i, w, Autocorrect.matchCase(t.short, w), d - TWIN_SHORT + hint, d >= TWIN_SHORT + TWIN_SURE && sure < Float.MAX_VALUE, Autocorrect.Why.SOUND)
            short && d <= TWIN_PLAIN -> Fix(i, w, Autocorrect.matchCase(t.plain, w), TWIN_PLAIN - d + hint, d <= TWIN_PLAIN - TWIN_SURE && sure < Float.MAX_VALUE, Autocorrect.Why.SOUND)
            else -> null
        }
    }

    /** How likely [rest] is to follow once [word] comes next (the sum of each word's log probability). */
    private fun follow(left: SentenceModel.NextWords, word: String, rest: List<String>): Float {
        if (rest.isEmpty()) return 0f
        var at = left.then(word)
        var sum = 0f
        for ((n, r) in rest.withIndex()) {
            // A following word the model doesn't know says nothing either way.
            sum += at.logProb(r) ?: 0f
            if (n < rest.size - 1) at = at.then(r)
        }
        return sum
    }
}
