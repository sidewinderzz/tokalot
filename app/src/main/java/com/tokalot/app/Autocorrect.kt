package com.tokalot.app

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Suggestions and autocorrect for the keyboard, all on the phone.
 *
 * Each candidate word gets a score, in rough log-odds:
 *   how common the word is (the dictionary's 0-255 scale / 16, so 32 steps ≈ 7× as common)
 * − 3.5 × how far the typing is from the word (see [EditCosts]: a slip onto the next key costs about
 *   half an edit, a letter typed twice or two letters swapped a little more, anything else a whole one)
 * + what came before (the dictionary's likeliest next words, and pairs the user has typed before)
 * + how often the user types the word themselves
 * + how often they say it in dictations, and whether they just did (see [SpokenWords]).
 * Where a letter was touched matters, not just which key it landed on: a tap on the edge between O and I
 * makes both nearly free.
 *
 * Autocorrect replaces the word when space or punctuation follows it only if the typing isn't a word at all
 * and something close is, or (rarely) it is a rare word and the context strongly wants a near miss of it
 * ("fir sure"). Two words run together ("ofthe", or "thebdog" where the thumb hit B instead of space) are
 * split. Names, numbers, web addresses and words in capitals are left alone, and a name or abbreviation
 * ("Mich", "NAD") never wins over an ordinary word that is much likelier ("much", "and").
 */
class Autocorrect(private val words: KeyboardWords, private val history: TypingHistory? = null) {

    /** How good a correction's score must be to replace a word the list doesn't know (see [choose]). */
    var sureEnough = SURE_ENOUGH
    /** A correction this close (a slip onto a neighbouring key or two, letters swapped) is made whatever its score. */
    var closeEnough = CLOSE_ENOUGH

    /**
     * What the user says in dictations, or null where that isn't used (switched off, or a private box). It only
     * ever protects a real word from being swapped; it never talks autocorrect into swapping one (see [choose]).
     */
    var spoken: SpokenWords? = null
    /** The words on screen around this text box (see [ScreenWords]), or null. */
    var screen: ScreenWords? = null
    /** A word whose correction the user has undone more than once: it is left as typed (see [LearnLog.keeps]). */
    var keep: ((String) -> Boolean)? = null
    /** What the user keeps changing a typo into themselves, if anything (see [LearnLog.fixFor]). */
    var ownFix: ((String) -> String?)? = null
    /** The time, for "said in the last few hours" (the tests set it). */
    var now: () -> Long = { System.currentTimeMillis() }

    /** Where each letter's key sits, in key widths (rows are [ROW_ASPECT] key widths apart). */
    var centers: Map<Char, FloatArray> = Qwerty.centers

    /**
     * What the on-phone language model expects next in this sentence, for the search in hand ([suggest] and
     * [predict] set it). With it, "what came before" is the whole sentence so far, not just a word or two.
     */
    private var next: SentenceModel.NextWords? = null
    /** The learned picker ([Picker]): where set, it picks the word at the space from the engine's shortlist. */
    var picker: Picker? = null
    /** For the test bench: each shortlist the picker would see (the forms, item 0 the word as typed, and their numbers). */
    var observe: ((typed: String, forms: List<String>, items: List<FloatArray>) -> Unit)? = null
    /** [choose] left the word alone because the user protected it (kept, put back, typed on purpose): the picker isn't asked. */
    private var guarded = false

    /** A real word is only swapped for a near miss of it when that is this much likelier (see [choose]). */
    /** How strongly (natural log of its chance) the model must expect a word for a short non-word one letter off to become it. */
    var ledMin = LED_MIN
    var swapLead = SWAP_LEAD
    /** Added to what a split into two words must score: more for a gentler autocorrect. */
    var splitEdge = 0f
    /** How expected (log probability) the rest of a half-typed word must be for space to finish it; 0 switches it off. */
    var completeMin = COMPLETE_MIN
    /**
     * Texting short forms are written out here ("u" becomes "you"): the app the user is typing in has a formal
     * style, and they haven't shown they write that way in it (see [AppStyle]).
     */
    var formal = false
    /** The word being worked out starts a sentence (its capital was put there by the keyboard). */
    private var atStart = false
    /** For the test bench: what [choose] weighed. */
    var trace: ((String) -> Unit)? = null
    /** Why [choose] picked what it did, for the last search (see [Result.why]). */
    private var reason: String? = null

    class Result(
        /** Up to three words for the suggestion bar, left to right. */
        val shown: List<String>,
        /** Which of [shown] space would put in, or -1 to keep what was typed. */
        val pick: Int,
        /** What was typed is a word already (any capitalisation). */
        val known: Boolean,
        /**
         * How far the typing is from the nearest other real word, in edits (see [EditCosts]); infinite when none is
         * within reach. Typing one slip from a real word is more likely that slip than a new word (see [KeyboardLearn]).
         */
        val nearest: Float = Float.POSITIVE_INFINITY,
        /** Why the correction is what it is, one of the [Why] words, when there is one. */
        val why: String? = null,
    ) {
        val correction: String? get() = if (pick >= 0) shown[pick] else null
    }

    /** [cost]: as typed so far (a completion counts its missing letters lightly); [whole]: as a finished word, null if it isn't one within reach. */
    private class Cand(val id: Int, var cost: Float, var whole: Float?, var score: Float = 0f, var wholeScore: Float = 0f) {
        /** For a word still being typed: what reading the letters so far as its start costs (0 when they are its start). */
        var start = 0f
    }

    /** The reasons a word is changed, as kept in the autocorrect diary ([FixLog]) and said on a long press. */
    object Why {
        const val SLIP = "slip"; const val SPELLING = "spelling"; const val SHORTCUT = "shortcut"; const val SPLIT = "split"
        const val SENTENCE = "sentence"; const val YOURS = "yours"; const val NAME = "name"; const val STYLE = "style"
        const val BACK = "back"; const val SOUND = "sound"; const val SPACE = "space"; const val COMPLETE = "complete"

        fun say(why: String?): String = when (why) {
            SLIP -> "a slip onto a nearby key"
            SPELLING -> "the same letters, written properly"
            SHORTCUT -> "a common misspelling"
            SPLIT -> "two words run together"
            SENTENCE -> "it fits the sentence better"
            YOURS -> "you fix it this way yourself"
            NAME -> "the list only has it with a capital"
            STYLE -> "written out, for this app's style"
            BACK -> "the words after it showed what was meant"
            SOUND -> "a sound-alike that fits the sentence better"
            SPACE -> "a letter that landed on the space bar"
            COMPLETE -> "the sentence was waiting for this word, and you had started it"
            else -> "it looked like a typo"
        }
    }

    companion object {
        const val SWAP_LEAD = 4.5f
        /** At most this many words on the picker's shortlist ([pickerItems]). */
        const val PICK_MAX = 8
        /** How sure (softmax share) the picker must be to swap a real word the engine left alone. */
        var PICK_REAL = 0.9f
        /** ...and to change an unknown word the engine would have left ("nesral", "tokalot"). */
        var PICK_NEW = 0.9f
        private const val UNKNOWN_LP = -20f
        /** About one chance in fifty: among the ten likeliest next words. */
        const val LED_MIN = -4f
        private const val LED_TRIES = 12
        /** How texting respells a word by its sound: each part, wherever it stands in the word, and what it becomes. */
        val SOUND_RULES = listOf("ould" to "ud", "ight" to "ite", "ough" to "u", "ough" to "o",
            "ause" to "uz", "ks" to "x", "ph" to "f")
        /** Rules for the start or the end of a word only: "wh" at the start ("wat", "wen"); "er" ("neva") and "ove" ("luv") at the end. */
        val SOUND_START = listOf("wh" to "w")
        val SOUND_END = listOf("er" to "a", "ove" to "uv")
        /** Only words at least this common get texting spellings. */
        const val SOUND_SOURCE = 140
        /** How likely (natural log) the word a respelling spells must be after the words before for it to stay. */
        var SOUND_FIT = -7.5f
        /** A respelling this common as a word itself is that word. */
        const val SOUND_TAKEN = 100

        /** Every spelling of [w] that one or two of the sound rules make. */
        fun respell(w: String): Set<String> {
            fun once(x: String): List<String> {
                val r = ArrayList<String>()
                for ((a, b) in SOUND_RULES) { var i = x.indexOf(a); while (i >= 0) { r += x.substring(0, i) + b + x.substring(i + a.length); i = x.indexOf(a, i + 1) } }
                for ((a, b) in SOUND_START) if (x.startsWith(a)) r += b + x.substring(a.length)
                for ((a, b) in SOUND_END) if (x.endsWith(a) && x.length > a.length) r += x.substring(0, x.length - a.length) + b
                return r
            }
            val one = once(w)
            return (one + one.flatMap { once(it) }).toSet()
        }

        /** Texting short forms and what a formal style writes instead. Only ever applied with [formal]. */
        val WRITTEN_OUT = mapOf("u" to "you", "ur" to "your", "r" to "are", "thx" to "thanks", "pls" to "please", "plz" to "please",
            "bc" to "because", "tmrw" to "tomorrow", "ppl" to "people", "rn" to "right now", "abt" to "about", "msg" to "message")
        /**
         * Texting short forms typed on purpose ("u", "r", "k", "idk"): the second look at earlier words and the tap
         * decoder never swap one for another word, however well that other word would read. Being short, each is a
         * key or two away from a common word ("u" from "I", "r" from "e", "k" from "j"), so a sentence that reads a
         * little better with that word is no evidence of a slip. Autocorrect at the space still decides with
         * the word list, which knows them, and a formal style still writes them out ([WRITTEN_OUT]).
         */
        val SHORTHAND: Set<String> = WRITTEN_OUT.keys + setOf(
            "k", "kk", "ya", "yea", "ye", "yup", "nah", "idk", "ik", "ikr", "lol", "lmao", "omg", "btw", "tbh", "imo", "ty",
            "np", "nvm", "jk", "cuz", "cus", "tho", "thru", "smh", "fyi", "brb", "gtg", "ttyl", "wyd", "hbu", "wbu", "hmu",
            "omw", "ily", "tmr", "tmw", "ofc", "rly", "obv", "bro", "bruh", "yall", "y'all", "gonna", "wanna", "gotta",
            "alr", "tf", "wtf", "um", "uh", "hm", "hmm", "ie", "rn", "fr", "ong", "istg", "af", "soo", "sooo", "noo",
            "kinda", "sorta", "dunno", "lemme", "gimme", "prolly", "tonite", "nite", "cya", "b4", "2day", "2nite", "w/", "w/o")
        const val ROW_ASPECT = 1.35f
        private const val EDIT = 3.5f
        private const val INS = 1.0f
        private const val DEL = 0.9f
        private const val TRANSPOSE = 0.6f
        /** One letter's possessive or plural: "D's", "x's". */
        private val LETTER_S = Regex("[A-Za-z]['’]s")
        /** How much likelier an ordinary word must be to beat a name with exactly the typed letters. */
        private const val NAME_EDGE = 1f
        /** What a missed space costs, against a single word; more when a letter was typed in its place. */
        private const val SPLIT = 2f
        /** A long non-word is also fixed below [SURE_ENOUGH] when one reading stands this far above every other word
         *  and still scores at least [CLEAR_SCORE] ("seperste": nothing else comes near "separate"). */
        private const val CLEAR_LEAD = 3f
        private const val CLEAR_LENGTH = 7
        private const val CLEAR_SCORE = 2f
        /** A correction's score (word frequency / 16 minus 3.5 per edit, plus context) needed to replace unknown typing. */
        const val SURE_ENOUGH = 6f
        const val CLOSE_ENOUGH = 1.0f
        /** ...and the score a close correction still needs: a common word, not any word at all. */
        private const val CLOSE_SCORE = 4f
        /** The most a wrong letter can cost, for a key far across the keyboard. */
        private const val FAR = 1.3f
        /** With caps lock on, words this long are fixed. */
        private const val CAPS_MIN = 4
        private val POSSESSIVE = setOf("s", "d", "ll", "ve", "re")
        /** A split ("of the") must score this well: only very common pairs, not compounds ("low key", "block chain"). */
        private const val SPLIT_SURE = 7f
        /** ...or this, when no single word is near at all... */
        private const val SPLIT_ALONE = 6.5f
        /** ...and this when the two words aren't known to follow each other. */
        private const val SPLIT_UNKNOWN = 7.75f
        private const val SPACE_ROW = "cvbnm"
        /** The keys most of the space bar sits under: one of these for a space is as likely as a space missed outright. */
        private const val SPACE_KEYS = "bnv"
        private const val VOWELS = "aeiou"
        private const val VOWEL = 0.65f
        /** How much of the language model's lift (see [SentenceModel.NextWords.lift]) goes into a word's score... */
        const val LIFT = 0.6f
        /** ...and the most it may add or take away: the sentence helps pick between near words, it never outvotes the typing. */
        const val LIFT_MOST = 3.5f
        const val DROP_MOST = 2.5f

        /** Most edits a word of this many letters can be corrected by. */
        const val COMPLETE_MIN = -3.5f
        /** ...and how common the finished word must be. */
        const val COMPLETE_PROB = 110
        /** With only two letters typed, how likely the model must find the word (natural log; -1 is about 37%). */
        const val COMPLETE_SHORT = -1f
        /** How much likelier (natural log) an unfinished word must be than the nearest fix to be believed over it, and more per letter still to type. */
        /** The next-word bar with the model: how many of its words are tried, how far under its third choice a word it doesn't list starts, and what the user's own habit adds (natural log; see [ranked]). */
        const val NEXT_TRIES = 10
        const val NEXT_UNLISTED = 1.5f
        const val NEXT_PAIR = 0.9f
        const val NEXT_PAIR_MOST = 2.5f
        const val NEXT_THREE = 2f
        const val NEXT_THREE_MORE = 1.5f
        const val NEXT_THREE_MOST = 6f
        /** Reading the letters so far as the start of a word: how many of the model's words are tried, what a slip costs against likelihood, and how much slipping is allowed (each letter, and in all). */
        const val LIVE_TRIES = 6
        /** Each digit and the letter under it on the keys; a word with a stray digit is put right only if at least this common. */
        val DIGIT_ROW = mapOf('1' to 'q', '2' to 'w', '3' to 'e', '4' to 'r', '5' to 't', '6' to 'y', '7' to 'u', '8' to 'i', '9' to 'o', '0' to 'p')
        const val DIGIT_PROB = 100
        /** Up to this many letters, the bar is in the model's order (see [suggest]). */
        const val LIVE_LEAD = 2
        const val LIVE_EDIT = 3f
        const val LIVE_EACH = 0.45f
        const val LIVE_MOST = 1.3f
        const val AHEAD = 1f
        const val AHEAD_LETTER = 0.25f
        /** So far ahead of the fix (natural log) that the unfinished word goes in even when only fairly likely ([COMPLETE_SLACK] under the usual bar). */
        const val FAR_AHEAD = 3.5f
        const val COMPLETE_SLACK = 2.5f

        /** The most a slip costs for two typed letters, except a letter left out ([budget] reaches that too). */
        const val TWO_LETTERS = 0.6f
        /** How common a word must be for its spelling without the final g to be read as it ("goin" for "going"). */
        private const val DROPPED_G = 100

        fun budget(n: Int) = when {
            n <= 1 -> 0f
            // Two letters also reach a word with one left out ("ar" is "are", "cn" is "can"), but only that: see [reaches].
            n == 2 -> 0.95f
            n == 3 -> 1.0f
            n == 4 -> 1.45f
            n <= 6 -> 1.9f
            else -> 2.4f
        }

        /** A name or an abbreviation ("Jack", "NASA"): capitalised, and not "I" or one of its short forms ("I'm", "I'll"). */
        fun named(form: String) = form.isNotEmpty() && form[0].isUpperCase() && form != "I" && !form.startsWith("I'")

        /** What comes after the apostrophe of a short form ("don't", "I'm", "she'll", "John's"). */
        val TAILS = setOf("s", "m", "d", "ll", "re", "ve", "t")
        /** A word without the apostrophe that was typed ("on" for "O'm"): the apostrophe was meant, so this costs as much as a slip and a half. */
        const val APOS_LOST = 1.5f
        /** One with a different ending after it ("she'd" for "she's"). */
        const val APOS_OTHER = 0.6f
        /** A short form with the ending that was typed needs this much less of a score to go in ("sge'd" is "she'd"). */
        const val APOS_EASE = 2f
        /** A word rarer than this, typed, can still be a slip for a word with one letter more ("py" is "pay"). */
        const val RARE_WORD = 70
        /** How common a typed word the list won't suggest ("dang", offensive or not) counts as when deciding to change it. */
        const val FLAGGED_KEPT = 100
        /**
         * An abbreviation or a short name typed in lower case ("fp", "bea") is only put in as one ("FP", "Bea") when
         * the sentence makes it at least this likely (natural log): otherwise it is more likely a slip.
         */
        const val NAME_LP = -13f
        /**
         * "lets" is "let's" where the sentence expects someone to do something next ("so lets go", "ok lets eat"), the
         * way it expects "I", "we" or "you" there, at least this much (natural log). After someone ("my boss lets me
         * leave", "this app lets you") it doesn't, and "lets" stays.
         */
        const val SUBJECT_LP = -4f
        /** At the start of a sentence these are always the short form ("Ill be there" is "I'll be there"). */
        /** Longest abbreviation [abbreviation] knows by its letters. */
        const val ABBR_MAX = 4
        /** How much likelier (natural log) the sentence must find a near word than typed abbreviation letters to swap them. */
        var ABBR_GAP = 4f
        /** What the sentence model is taken to give abbreviation letters it doesn't know. */
        const val ABBR_UNKNOWN = -14f
        val START_SHORT = mapOf("ill" to "I'll", "id" to "I'd", "lets" to "let's")

        /** Typing that autocorrect leaves alone whatever it looks like. */
        fun leaveAlone(typed: String): Boolean =
            typed.any { it.isDigit() || it == '@' || it == '/' || it == '_' || it == '#' } ||
                typed.contains("www") || typed.contains(".com") || shouted(typed)

        /**
         * Typed that way on purpose: a short form ("tf", "alr") or a letter held down ("wayyyy"). The one test the
         * space bar, the tap decoder and the sentence check all ask, so none of them changes what another left.
         */
        fun deliberate(typed: String): Boolean {
            val lower = typed.lowercase()
            return lower in SHORTHAND || lower in casual || lower.replace("'", "").replace("’", "") in casual ||
                stretched(lower) || LAUGH.matches(lower)
        }

        /**
         * A letter held for emphasis: any letter four times or more ("sooooo"), or the last letter three times where
         * the word has it once ("yesss", "heyyy", "nooo"). Three where the word has two is a double tap on a doubled
         * letter ("boook", "I'lll"), and three inside a word ("oneeels") is a slip: both left to the usual rules.
         */
        fun stretched(lower: String): Boolean {
            var i = 0
            while (i < lower.length) {
                var j = i
                while (j < lower.length && lower[j] == lower[i]) j++
                val run = j - i
                if (lower[i].isLetter() && run >= 4) return true
                if (lower[i].isLetter() && run == 3 && j == lower.length) {
                    val two = lower.substring(0, i + 2)
                    if (known?.invoke(two) != true || two in casual) return true
                }
                i = j
            }
            return false
        }

        /** Whether a word is in the list (set by [KeyboardWords.load]); used by [stretched]. */
        @Volatile var known: ((String) -> Boolean)? = null
        /** Chat words typed on purpose that the word list barely has ([KeyboardWords.casualForms]). */
        @Volatile var casual: Set<String> = emptySet()
        /** Laughing: "hahaha", "ahah", "hehe", "lolol". */
        private val LAUGH = Regex("a?(ha){2,}h?|(ah){2,}a?|(he){2,}h?|lo(lo)+l?")

        /** All in capitals ("STOP", "NASA"). */
        fun shouted(typed: String) = typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } && typed.any { it.isLetter() }

        /** [form] written the way [typed] was capitalised: "Hello" for "Helo", "HELLO" for "HELO". */
        fun matchCase(form: String, typed: String): String {
            if (typed.isEmpty() || form.isEmpty()) return form
            val letters = typed.filter { it.isLetter() }
            if (letters.length > 1 && letters.all { it.isUpperCase() }) return form.uppercase()
            if (typed[0].isUpperCase() && form[0].isLowerCase()) return form[0].uppercaseChar() + form.substring(1)
            return form
        }
    }

    // ------------------------------------------------------------------ suggestions while typing

    /**
     * Suggestions for the word being typed. [xs]/[ys]: where each letter was touched, in key widths
     * (NaN where unknown, e.g. a word picked back up from the text). [prev]: the word before it, if any.
     */
    fun suggest(
        typed: String, prev: String?, xs: FloatArray? = null, ys: FloatArray? = null, auto: Boolean = true,
        /** The first letter's capital was put there by the keyboard (the start of a sentence), not by the user. */
        autoCap: Boolean = false,
        /** Typed with caps lock on. */
        capsLock: Boolean = false,
        /** The word before [prev], when only a space parts them. */
        prev2: String? = null,
        /** What the language model expects after the sentence so far, where it is in use. */
        next: SentenceModel.NextWords? = null,
    ): Result {
        this.next = next
        if (typed.isEmpty()) return Result(predict(prev, 3, prev2, next), -1, false)
        // A capital the keyboard added says nothing about the word: "Mich" at the start of a sentence is "much"
        // mistyped, not the name, and is worked out in lower case.
        if (autoCap && typed[0].isUpperCase() && typed.drop(1).none { it.isUpperCase() }) {
            atStart = true
            val r = try { suggest(typed.lowercase(), prev, xs, ys, auto, prev2 = prev2, next = next) } finally { atStart = false }
            fun cap(w: String) = if (w.drop(1).any { it.isUpperCase() }) w else w.replaceFirstChar { it.uppercaseChar() }
            val shown = r.shown.map { cap(it) }
            // "i" to "I" is no change once the capital is back: the word is simply right.
            if (r.pick >= 0 && shown[r.pick] == typed) return Result(shown.distinct(), -1, true, r.nearest)
            return Result(shown.distinct(), if (r.pick >= 0) shown.distinct().indexOf(shown[r.pick]) else -1, r.known, r.nearest, r.why)
        }
        // With caps lock on, a longer word is fixed like any other and stays in capitals. Short ones are left
        // alone (they're mostly abbreviations), and so is anything capitalised one letter at a time.
        if (capsLock && typed.length >= CAPS_MIN && typed.all { it.isUpperCase() || it == '\'' }) {
            val r = suggest(typed.lowercase(), prev, xs, ys, auto, prev2 = prev2, next = next)
            return Result(r.shown.map { it.uppercase() }, r.pick, r.known, r.nearest, r.why)
        }
        // A number in the middle of a word is a thumb that went one row too high ("th3n" is "then": 3 sits over e),
        // or one tap too many. Real numbers ("mp3", "web3", "2day", "covid19") are left alone below.
        strayDigit(typed, prev, xs, ys, auto, autoCap, prev2, next)?.let { return it }
        val k = KeyboardWords.key(typed)
        val lowerTyped = typed.lowercase()
        val exact = words.formsOf(k)
        // A form the list has but never offers ("america", "monday" in lower case) doesn't count when a proper one exists.
        val typedForm = exact.firstOrNull { (words.form(it) == typed || words.form(it) == lowerTyped) && (words.prob(it) > 0 || exact.none { o -> words.prob(o) > 0 }) }
        val known = typedForm != null || history?.count(typed)?.let { it >= 2 } == true
        val leave = leaveAlone(typed)

        val cands = LinkedHashMap<Int, Cand>()
        if (!leave && k.isNotEmpty()) {
            fuzzy(k, xs, ys) { id, cost -> keep(cands, id, cost, true) }
            for (id in words.complete(k, 6)) keep(cands, id, 0.12f * (words.form(id).length - typed.length).coerceAtLeast(0), false)
            // And what this sentence is waiting for that starts this way, however far down the list's own order.
            // The letters so far are read as where the finger landed, not as gospel: "tji" is the start of "think".
            next?.let { n ->
                val costs = EditCosts(k, xs, ys, centers)
                val most = min(LIVE_MOST, LIVE_EACH * k.length)
                fun start(w: String): Float {
                    if (w.length <= k.length) return Float.POSITIVE_INFINITY
                    var c = 0f
                    for (i in k.indices) { c += costs.substitute(i, w[i]); if (c > most) return Float.POSITIVE_INFINITY }
                    return c
                }
                val exact = n.topBy(LIVE_TRIES) { if (it.length > k.length && it.startsWith(k)) 0f else Float.POSITIVE_INFINITY }
                for (w in (exact + n.topBy(LIVE_TRIES) { LIVE_EDIT * start(it) }).distinct()) {
                    val c = start(w)
                    for (id in words.formsOf(w)) if (words.prob(id) > 0) {
                        keep(cands, id, c + 0.12f * (words.form(id).length - typed.length).coerceAtLeast(0), false)
                        if (c > 0f) cands[id]?.start = c
                    }
                }
            }
            // Words the user often says that start this way, however rare the list has them.
            spoken?.complete(k, 4)?.forEach { said ->
                val lower = said.lowercase()
                for (id in words.formsOf(KeyboardWords.key(said))) {
                    if (words.form(id).lowercase() == lower) keep(cands, id, 0.12f * (lower.length - typed.length).coerceAtLeast(0), false)
                }
            }
        } else if (k.isNotEmpty()) {
            for (id in exact) keep(cands, id, 0f, true)
        }
        // An apostrophe that was typed was meant: "O'm" is "I'm" with a slip, not "on"; "she'a" is "she's", not "she".
        val cut = typed.lastIndexOf('\'')
        if (cut > 0) {
            val tail = typed.substring(cut + 1).lowercase()
            for (c in cands.values) {
                val f = words.form(c.id)
                val at = f.lastIndexOf('\'')
                val extra = when {
                    at < 0 -> APOS_LOST
                    tail in TAILS && !f.substring(at + 1).equals(tail, ignoreCase = true) -> APOS_OTHER
                    else -> 0f
                }
                if (extra > 0f) { c.cost += extra; c.whole = c.whole?.plus(extra) }
            }
        }
        for (c in cands.values) {
            c.score = score(c.id, c.cost, prev, typed, prev2)
            c.wholeScore = c.whole?.let { score(c.id, it, prev, typed, prev2) } ?: Float.NEGATIVE_INFINITY
        }

        // The typed word's own score, to compare corrections with.
        val typedScore = typedForm?.let { score(it, 0f, prev, prev2 = prev2) }
        reason = null
        guarded = false
        var picked = if (auto && !leave && typed.length >= 1) choose(typed, typedForm, typedScore, cands.values, prev, prev2) else null
        // The same letters written properly ("i" is "I", "dont" is "don't") is settled: the picker isn't asked.
        if (picked != null && reason == Why.SPELLING) guarded = true
        if (auto && !leave && !guarded && typed.length >= 1 && (picker != null || observe != null)) {
            val (forms, items) = pickerItems(typed, typedForm, cands.values, picked)
            observe?.invoke(typed, forms, items)
            picker?.let { p ->
                val (i, sure) = p.pick(items)
                // A real word left alone by the engine ("far") is only swapped when the picker is very sure.
                // The same for a word the list doesn't know that the engine would leave: names and slang are those.
                val chosen = if (i <= 0) null else if (picked == null && sure < (if (typedForm != null) PICK_REAL else PICK_NEW)) null else forms[i]
                if (chosen != picked) { picked = chosen; reason = if (chosen == null) null else Why.SENTENCE }
            }
        }
        val pickForm = picked

        val pickWord = pickForm?.let { matchCase(it, typed) }
        val offer = cands.values.filter { words.form(it.id) != pickForm && !words.offensive(it.id) && words.prob(it.id) > 0 &&
            // Beside a word that's right as typed, a swear word only shows as its ending ("dam", "damn"), never as a near miss ("duck").
            !(known && words.swear(it.id) && (typed.length < 3 || !words.form(it.id).startsWith(lowerTyped))) }
        // One or two letters fit a great many words, and how common a word is says little about which: with the
        // sentence model, the bar offers the words the sentence most expects of those that fit (likelihood, less
        // what reading the letters that way costs). From three letters on the letters themselves say more, and
        // the usual order, which also knows the words the model doesn't, does better.
        val expected = next?.takeIf { typed.length <= LIVE_LEAD }?.let { n ->
            offer.mapNotNull { c -> n.logProb(words.form(c.id))?.let { c to it - LIVE_EDIT * reading(c, lowerTyped) } }
                .filter { !words.form(it.first.id).equals(typed, ignoreCase = true) && (pickForm == null || KeyboardWords.key(words.form(it.first.id)) != KeyboardWords.key(pickForm)) }
                // The model spells without apostrophes: of "questions" and "question's" it means the commoner one.
                .groupBy { KeyboardWords.key(words.form(it.first.id)) }.values.map { same -> same.maxByOrNull { words.prob(it.first.id) }!! }
                .sortedByDescending { it.second }.take(3).map { it.first }
        } ?: emptyList()
        val others = (expected.asSequence() + offer.asSequence().sortedByDescending { it.score })
            .map { matchCase(words.form(it.id), typed) }
            .filter { it != typed && it != pickWord }
            .distinct().take(3).toList()
        val shown: List<String>
        val pick: Int
        when {
            pickWord != null && pickWord != typed -> { shown = listOfNotNull(typed, pickWord, others.firstOrNull()); pick = 1 }
            known -> { shown = listOfNotNull(others.getOrNull(0), typed, others.getOrNull(1)); pick = -1 }
            else -> { shown = listOf(typed) + others.take(2); pick = -1 }
        }
        val nearest = cands.values.filter { it.whole != null && words.prob(it.id) >= KeyboardLearn.NEAR_PROB && !words.form(it.id).equals(typed, ignoreCase = true) }
            .minOfOrNull { it.whole!! } ?: Float.POSITIVE_INFINITY
        return Result(shown, if (pick >= 0 && pick < shown.size) pick else -1, known, nearest, if (pick >= 0) reason else null)
    }

    /**
     * [typed] with one digit among two or more letters: read with the digit as the letter under it on the keys,
     * and with the digit left out, and the better of the two offered. Put in by space only when the digit sits
     * between letters, there are three letters or more and the word is a common one; a digit at either end is far more often meant ("web3", "4u").
     */
    private fun strayDigit(typed: String, prev: String?, xs: FloatArray?, ys: FloatArray?, auto: Boolean, autoCap: Boolean,
                           prev2: String?, next: SentenceModel.NextWords?): Result? {
        if (typed.count { it.isDigit() } != 1 || typed.count { it.isLetter() } < 2 || !typed.all { it.isLetterOrDigit() || it == '\'' }) return null
        // One the list or the user knows ("H2O", "MP3", "4x4") is meant.
        if (words.formsOf(KeyboardWords.key(typed)).isNotEmpty() || (history?.count(typed) ?: 0) > 0) return null
        val i = typed.indexOfFirst { it.isDigit() }
        val under = DIGIT_ROW[typed[i]] ?: return null
        val inner = i > 0 && i < typed.length - 1 && typed[i - 1].isLetter() && typed[i + 1].isLetter()
        val upper = typed.getOrNull(if (i > 0) i - 1 else i + 1)?.isUpperCase() == true && typed.count { it.isUpperCase() } > 1
        fun coords(a: FloatArray?, drop: Boolean) = a?.takeIf { it.size == typed.length }?.let { c ->
            if (drop) FloatArray(c.size - 1) { j -> c[if (j < i) j else j + 1] } else c.copyOf().also { it[i] = Float.NaN }
        }
        val tries = listOf(
            (typed.substring(0, i) + (if (upper) under.uppercaseChar() else under) + typed.substring(i + 1)) to false,
            typed.removeRange(i, i + 1) to true,
        )
        var best: Pair<String, Float>? = null
        for ((w, drop) in tries) {
            val r = suggest(w, prev, coords(xs, drop), coords(ys, drop), true, autoCap, prev2 = prev2, next = next)
            val word = r.correction ?: if (r.known) w else continue
            // Never shorter than the letters typed: "h1me" isn't "me".
            if (KeyboardWords.key(word).length < typed.count { it.isLetter() }) continue
            val id = words.formsOf(KeyboardWords.key(word)).maxByOrNull { words.prob(it) } ?: continue
            val s = score(id, if (word == w) 0f else 0.6f, prev, word, prev2)
            if (best == null || s > best.second) best = word to s
        }
        val (word, _) = best ?: return Result(listOf(typed), -1, false)
        // Two letters and a digit is as likely a code ("h2o", "b2b") as a slip: offered, never put in.
        val common = words.probOf(word) >= DIGIT_PROB && typed.count { it.isLetter() } >= 3
        reason = Why.SLIP
        return Result(listOf(typed, word), if (auto && inner && common) 1 else -1, false, why = if (auto && inner && common) Why.SLIP else null)
    }

    /**
     * The picker's shortlist for [typed]: the word as typed first, then the engine's pick ([engine]) and the best
     * other readings, at most [PICK_MAX] in all, each described by [Picker.F] numbers. Lower case, as the model spells.
     */
    private fun pickerItems(typed: String, typedForm: Int?, cands: Collection<Cand>, engine: String?): Pair<List<String>, List<FloatArray>> {
        val n = next
        val lowerTyped = typed.lowercase()
        val key = KeyboardWords.key(typed)
        val forms = ArrayList<String>(); val items = ArrayList<FloatArray>()
        val pool = cands.filter { !words.offensive(it.id) && words.prob(it.id) > 0 && words.form(it.id) != typed }
            .sortedByDescending { if (it.whole != null) it.wholeScore else it.score }
        fun lp(f: String): Float = f.lowercase().split(' ').let { ws -> if (ws.size == 1) n?.logProb(ws[0]) ?: UNKNOWN_LP else ws.sumOf { (n?.logProb(it) ?: UNKNOWN_LP).toDouble() }.toFloat() }
        fun add(form: String, c: Cand?, isTyped: Boolean) {
            if (forms.any { it == form }) return
            val x = FloatArray(Picker.F)
            val id = c?.id ?: if (isTyped) typedForm ?: -1 else words.idOf(form)
            x[0] = if (isTyped) 1f else 0f
            x[1] = if (form == (engine ?: typed)) 1f else 0f
            x[2] = (if (isTyped) 0f else c?.let { it.whole ?: it.cost } ?: 1f).coerceAtMost(4f)
            x[3] = if (c != null && c.whole == null) 1f else 0f
            x[4] = (if (id >= 0) words.prob(id) else -40) / 255f
            x[5] = lp(form) / 10f
            x[7] = (c?.let { if (it.whole != null) it.wholeScore else it.score } ?: (if (isTyped && typedForm != null) score(typedForm, 0f, null) else 0f)).coerceIn(-20f, 30f) / 10f
            x[8] = kotlin.math.ln(1f + (history?.count(form) ?: 0))
            x[9] = (form.length - typed.length) / 5f
            x[10] = if (!isTyped && KeyboardWords.key(form) == key) 1f else 0f
            x[11] = if (typed[0].isLowerCase() && named(form)) 1f else 0f
            x[12] = if (typedForm != null) 1f else 0f
            x[13] = typed.length / 10f
            x[14] = if (form.contains(' ')) 1f else 0f
            x[15] = ((n?.lift(form.lowercase()) ?: 0f) / 5f).coerceIn(-3f, 3f)
            forms += form; items += x
        }
        add(typed, cands.firstOrNull { words.form(it.id) == typed }, true)
        if (engine != null && engine != typed) add(engine, cands.firstOrNull { words.form(it.id) == engine }, false)
        for (c in pool) { if (forms.size >= PICK_MAX) break; add(words.form(c.id), c, false) }
        val best = items.maxOf { it[5] }
        for (x in items) x[6] = x[5] - best
        return forms to items
    }

    /**
     * The next words to offer after [prev] (nothing typed yet): what the user types or says after it (and after
     * [prev2] then [prev]) first, then the dictionary's likeliest. At the start of a sentence, how they usually begin one.
     */
    fun predict(prev: String?, n: Int, prev2: String? = null, next: SentenceModel.NextWords? = null): List<String> {
        this.next = next
        val sp = spoken
        if (prev == null) {
            val out = ArrayList<String>()
            sp?.starters(n)?.forEach { if (offerable(it)) out += it.replaceFirstChar { c -> c.uppercaseChar() } }
            for (w in listOf("I", "The", "Thanks")) if (out.size < n && w !in out) out += w
            return out.take(n)
        }
        if (next != null) return ranked(prev, n, prev2, next)
        // Typed pairs count double: there are far fewer of them than spoken ones, and they are about typing.
        val own = LinkedHashMap<String, Int>()
        history?.after(prev, n)?.forEach { own[it] = 2 * (history.pairCount(prev, it)) }
        sp?.after(prev2, prev, n + 2)?.forEach { (w, c) ->
            if (!offerable(w)) return@forEach
            val same = own.keys.firstOrNull { it.equals(w, ignoreCase = true) }
            own[same ?: w] = (own[same] ?: 0) + c
        }
        val out = ArrayList(own.entries.sortedByDescending { it.value }.map { it.key }.take(n))
        if (prev2 != null) words.pairNext("$prev2 $prev")?.forEach { if (out.size < n && out.none { o -> o.equals(it, ignoreCase = true) } && words.probOf(it) > 0 && offerable(it)) out += it }
        words.pairNext(prev)?.forEach { if (out.size < n && out.none { o -> o.equals(it, ignoreCase = true) } && words.probOf(it) > 0 && offerable(it)) out += it }
        words.next(prev)?.forEach { if (out.size < n && out.none { o -> o.equals(it, ignoreCase = true) } && words.probOf(it) > 0) out += it }
        return out.take(n)
    }

    /**
     * The next words with the sentence model in use: what the model expects, what the user has typed or said
     * after these words and the list's likely pairs are ranked together. The model's likelihood (natural log) is
     * the score; the user's own habit adds to it, more for the same three words in a row than for a pair, and
     * never without limit, so a pair typed twice can't push out what the sentence plainly calls for. A word the
     * model has no entry for (a name, say) starts just under the model's own third choice.
     */
    private fun ranked(prev: String, n: Int, prev2: String?, next: SentenceModel.NextWords): List<String> {
        val h = history; val sp = spoken
        val top = next.top(NEXT_TRIES)
        val floor = (top.getOrNull(2)?.let { next.logProb(it) } ?: -4f) - NEXT_UNLISTED
        val cands = LinkedHashMap<String, String>() // lower case -> as written
        fun add(w: String) { if (offerable(w)) cands.getOrPut(w.lowercase()) { w } }
        h?.after(prev, 6)?.forEach { add(it) }
        if (prev2 != null) h?.afterTwo(prev2, prev, 6)?.forEach { add(it) }
        sp?.after(prev2, prev, 8)?.forEach { add(it.first) }
        // The model's words, written the way the word list writes them ("im" is "I'm").
        for (w in top) usualForm(w)?.let { add(it) }
        words.next(prev)?.forEach { if (words.probOf(it) > 0) add(it) }
        return cands.values.map { w ->
            // Times typed, with times said counting half: there are far more of those, and they are about talking.
            var habit = 0f
            val pair = (h?.pairCount(prev, w) ?: 0) + (sp?.pairCount(prev, w) ?: 0) / 2f
            if (pair >= 1f) habit = min(NEXT_PAIR_MOST, NEXT_PAIR * ln(1f + pair))
            if (prev2 != null) {
                val three = (h?.tripleCount(prev2, prev, w) ?: 0) + (sp?.tripleCount(prev2, prev, w) ?: 0) / 2f
                if (three >= 1f) habit = max(habit, min(NEXT_THREE_MOST, NEXT_THREE + NEXT_THREE_MORE * ln(1f + three)))
            }
            w to (next.logProb(w) ?: floor) + habit
        }.sortedByDescending { it.second }.map { it.first }.take(n)
    }

    /** The model's [word] (lower case, no apostrophe) as the list's commonest way of writing it; null if it has none to offer. */
    private fun usualForm(word: String): String? {
        val id = words.formsOf(word).filter { words.prob(it) > 0 && !words.offensive(it) }.maxByOrNull { words.prob(it) } ?: return null
        return words.form(id)
    }

    /** Fit for the bar: not a word the list marks as offensive. */
    private fun offerable(word: String): Boolean {
        val lower = word.lowercase()
        return words.formsOf(KeyboardWords.key(word)).none { words.offensive(it) && words.form(it).lowercase() == lower }
    }

    /** Whether [c] is near enough to [typed] to put in: two letters reach further only for a word with a letter more ("ar" for "are", not "ag" for "at"). */
    private fun reaches(c: Cand, typed: String): Boolean =
        typed.length != 2 || c.whole!! <= TWO_LETTERS || words.form(c.id).length > typed.length

    /**
     * What reading the letters typed so far as the start of [c] costs: nothing for a word that starts with them,
     * even when it is also within reach as a whole word with a letter left out ("ar" is the start of "around" and
     * "are" short of a letter); otherwise what it costs as the whole word, or as the start of one.
     */
    private fun reading(c: Cand, lowerTyped: String): Float =
        if (words.form(c.id).lowercase().startsWith(lowerTyped)) c.start else c.whole ?: c.start

    private fun keep(m: LinkedHashMap<Int, Cand>, id: Int, cost: Float, complete: Boolean) {
        val c = m.getOrPut(id) { Cand(id, cost, null) }
        if (cost < c.cost) c.cost = cost
        if (complete && (c.whole == null || cost < c.whole!!)) c.whole = cost
    }

    private fun score(id: Int, cost: Float, prev: String?, typed: String = "", prev2: String? = null): Float {
        val form = words.form(id)
        var s = words.prob(id) / 16f - EDIT * cost
        // A name offered for something typed in lower case ("Jack" for "hack") needs to be clearly better,
        // an abbreviation ("UE" for "ur") more so.
        if (typed.isNotEmpty() && typed[0].isLowerCase() && named(form) && !form.equals(typed, ignoreCase = true)) {
            s -= if (form.length > 1 && form.all { !it.isLetter() || it.isUpperCase() }) 3.5f else 1.5f
        }
        val h = history
        if (h != null) {
            val n = h.count(form)
            if (n > 0) s += min(2.5f, 0.8f * ln(1f + n))
        }
        s += said(id)
        // A common word that is in the conversation on screen is a little likelier here.
        if (form.length >= 4 && screen?.has(form) == true) s += ScreenWords.BONUS
        // With no word before it there is no sentence to go on: a lone word in a search box or a form isn't the
        // start of one, so the model has no say there.
        if (prev != null) s += context(prev, form, prev2)
        return s
    }

    /** What being said in dictations adds to a word's score. */
    private fun said(id: Int): Float = spoken?.weight(words.form(id), words.prob(id), now()) ?: 0f

    /** How much [prev] (and [prev2] before it) makes [form] more likely to come next. */
    private fun context(prev: String, form: String, prev2: String? = null): Float {
        var bonus = pairs(prev, form)
        // The model has read the whole sentence: its view replaces the list of likely pairs, and can count against
        // a word as well as for it. A word it doesn't list keeps what the pairs say.
        next?.lift(form)?.let { bonus = (LIFT * it).coerceIn(-DROP_MOST, LIFT_MOST) }
        return own(prev, form, prev2, bonus)
    }

    /** What the word list's likely pairs say for [form] after [prev]. */
    private fun pairs(prev: String, form: String): Float {
        val list = words.next(prev) ?: return 0f
        val i = list.indexOfFirst { it.equals(form, ignoreCase = true) }
        return if (i >= 0) max(1.5f, 2.5f - 0.5f * i) else 0f
    }

    /** [bonus], or more where the user's own typing and dictations have [form] after these words. */
    private fun own(prev: String, form: String, prev2: String?, start: Float): Float {
        var bonus = start
        if (prev2 != null) {
            // The same three words in a row before, typed or said, says more than any pair.
            val t = (history?.tripleCount(prev2, prev, form) ?: 0) + (spoken?.tripleCount(prev2, prev, form) ?: 0)
            if (t > 0) bonus = max(bonus, min(4f, 1.5f * ln(1f + t) + 1.5f))
        }
        val n = history?.pairCount(prev, form) ?: 0
        if (n > 0) bonus = max(bonus, min(3.5f, 1.5f * ln(1f + n) + 1f))
        val m = spoken?.pairCount(prev, form) ?: 0
        if (m >= SpokenWords.PAIR_MIN) bonus = max(bonus, min(3f, 1.2f * ln(1f + m) + 0.6f))
        return bonus
    }

    /** What autocorrect would put in place of [typed], or null to leave it. */
    private fun choose(typed: String, typedForm: Int?, typedScore: Float?, cands: Collection<Cand>, prev: String?, prev2: String? = null): String? {
        // A word the user has kept typing is theirs, and so is one whose correction they keep undoing.
        if ((history?.count(typed) ?: 0) >= 2) { guarded = true; return null }
        if (keep?.invoke(typed) == true) { guarded = true; return null }
        // A typo the user keeps fixing the same way by hand is fixed that way.
        if (typedForm == null) ownFix?.invoke(typed)?.let { reason = Why.YOURS; return it }
        val lowerTyped = typed.lowercase()
        // A texting short form ("u", "np") is the engine's to decide, as before: the picker never sees it.
        if (lowerTyped in SHORTHAND) guarded = true
        // In an app with a formal style, texting short forms are written out.
        if (formal) WRITTEN_OUT[lowerTyped]?.let { reason = Why.STYLE; return it }
        if (deliberate(typed)) { guarded = true; return null }
        // A word spelled the way it sounds ("cud", "luv") where the word it spells fits was typed so on purpose; a
        // formal style writes it out. Where that word makes no sense ("on my wat") it was a slip after all.
        soundFits(typed, next)?.let { full -> guarded = true; if (formal) { reason = Why.STYLE; return if (typed[0].isUpperCase()) full.replaceFirstChar { it.uppercaseChar() } else full }; return null }
        val sc = words.shortcut(typed)
        if (sc != null && sc.second >= 14) {
            val typedProb = typedForm?.let { words.prob(it) } ?: -1
            // "alot" -> "a lot", "andteh" -> "and the": only ever for something that isn't a word itself.
            if (sc.first.contains(' ')) { if (typedForm == null) { reason = Why.SPLIT; return sc.first } }
            else {
                // A real word is never swapped for another by this list ("mow" stays "mow", not "now").
                if (typedForm == null && words.idOf(sc.first) >= 0) { reason = Why.SHORTCUT; return sc.first }
            }
        }
        val whole = cands.filter { it.whole != null && !words.offensive(it.id) && words.prob(it.id) > 0 }
        // The exact letters of an abbreviation, typed in lower case ("ai", "ttf", "pdf"): typed on purpose far more
        // often than they are a slip, however rarely the list offers the abbreviation. Left as typed, with the
        // near words on the bar, unless the sentence expects one of them far more than these letters ("the ai is
        // cold" is "air", "sorry I missed your call ws" is "was"): the sentence model is the judge, not the list.
        // Without the sentence model there is no judge, and the usual rules below decide.
        val n = next
        if (typedForm == null && n != null) abbreviation(typed)?.let { abbr ->
            val best = whole.filter { it.id != abbr && it.whole!! <= 1.0f && !words.swear(it.id) }
                .maxByOrNull { (n.logProb(words.form(it.id).lowercase()) ?: -20f) - EDIT * it.whole!! } ?: return null
            val form = words.form(best.id)
            val gap = (n.logProb(form.lowercase()) ?: return null) - EDIT * best.whole!! - (n.logProb(typed.lowercase()) ?: ABBR_UNKNOWN)
            trace?.invoke("abbreviation $typed: best $form gap=${"%.2f".format(gap)}")
            if (gap < ABBR_GAP) { guarded = true; return null }
            reason = Why.SENTENCE
            return form
        }
        if (typedForm != null) {
            // Already a word. Only the same word written properly ("i" -> "I", "toyota" -> "Toyota" when only the
            // capitalised one exists is handled below), or a rare word where context strongly wants a near miss.
            // A word the list only hides from suggestions ("dang") is still a word when typed: as common as [FLAGGED_KEPT].
            val typedProb = if (words.offensive(typedForm)) max(words.prob(typedForm), FLAGGED_KEPT) else words.prob(typedForm)
            // An apostrophe that was typed was meant ("time's" isn't "times").
            if (typed.contains('\'')) { guarded = true; return null }
            // "Ill", "Id" and "Lets" don't start a message: "I'll", "I'd" and "Let's" do.
            if (atStart && prev == null) START_SHORT[lowerTyped]?.let { reason = Why.SPELLING; return it }
            if (lowerTyped == "lets") next?.let { n ->
                val subject = listOf("i", "we", "you", "they").maxOf { n.logProb(it) ?: -20f }
                if (subject >= SUBJECT_LP) { reason = Why.SENTENCE; return "let's" }
            }
            // A real word the user says in dictations is theirs, however rare the list has it.
            if ((spoken?.count(typed) ?: 0) >= 2) { guarded = true; return null }
            // A word the list barely has may be a common one with a letter left out ("py" for "pay").
            val reach = if (typedProb < RARE_WORD) 1.0f else if (typed.length == 2) TWO_LETTERS else 0.65f
            // A swear word is never put in place of a real word ("duck", "shot").
            val best = whole.filter { it.id != typedForm && it.whole!! <= reach && !words.swear(it.id) }.maxByOrNull { it.wholeScore } ?: return null
            // Saying the other word a lot is no reason to swap a real word for it; only what came before is.
            val lead = best.wholeScore - (typedScore ?: 0f) - max(0f, said(best.id) - said(typedForm))
            trace?.invoke("real word $typed ($typedProb, ${"%.2f".format(typedScore)}): best ${words.form(best.id)} cost=${"%.2f".format(best.whole)} score=${"%.2f".format(best.wholeScore)} lead=${"%.2f".format(lead)}")
            val supported = prev != null && context(prev, words.form(best.id), prev2) > context(prev, words.form(typedForm), prev2)
            reason = if (supported) Why.SENTENCE else Why.SLIP
            return if (lead >= swapLead && (typedProb < 90 || supported && typedProb < 140)) words.form(best.id) else null
        }
        // A hyphen between two words was meant ("re-enter", "set-up" stay as typed).
        if (typed.contains('-')) {
            val parts = typed.split('-').filter { it.isNotEmpty() }
            if (parts.isNotEmpty() && parts.all { it.length <= 2 || words.probOf(it) > 0 }) { guarded = true; return null }
        }
        // An apostrophe that was typed stays, when the word before it is one ("time's", "minute's").
        val cut = typed.lastIndexOf('\'')
        if (cut > 0 && typed.length - cut <= 3 && typed.substring(0, cut).let { stem -> words.formsOf(KeyboardWords.key(stem)).any { words.form(it) == stem && words.prob(it) > 0 } } &&
            words.formsOf(KeyboardWords.key(typed)).none { words.form(it).equals(typed, ignoreCase = true) } &&
            typed.substring(cut + 1).lowercase() in POSSESSIVE) { guarded = true; return null }
        // Not a word as typed. The same letters with an apostrophe or accent (don't, I'm, café) win outright.
        val key = KeyboardWords.key(typed)
        // Not a lone letter's possessive, though ("ds" is a slip, never "D's"): that one has to be typed.
        val same = whole.filter { it.whole == 0f && KeyboardWords.key(words.form(it.id)) == key }
            .filter { typed.contains('\'') || !LETTER_S.matches(words.form(it.id)) }
        val plain = same.filter { val f = words.form(it.id); f[0].isLowerCase() || f.startsWith("I'") || f == "I" || f[0] == typed[0] }
        if (plain.isNotEmpty()) {
            val lower = plain.firstOrNull { words.form(it.id).lowercase() == lowerTyped }
            reason = Why.SPELLING
            return words.form((lower ?: plain.maxByOrNull { it.wholeScore }!!).id)
        }
        val others = whole.filter { it !in same }
        val bestOther = others.filter { reaches(it, typed) }.maxByOrNull { it.wholeScore }?.takeIf { it.whole!! <= budget(typed.length) }
        trace?.invoke("choose $typed: " + whole.sortedByDescending { it.wholeScore }.take(6).joinToString { "${words.form(it.id)} cost=${"%.2f".format(it.whole)} score=${"%.2f".format(it.wholeScore)}" } +
            " | same=${same.map { words.form(it.id) }} best=${bestOther?.let { words.form(it.id) }}")
        // Only a name or abbreviation has these letters ("Toyota", "Mich", "NAD"): it wins unless an ordinary
        // word close by is far likelier ("much", "and").
        val name = same.maxByOrNull { it.wholeScore }
        if (name != null && (bestOther == null || name.wholeScore + NAME_EDGE >= bestOther.wholeScore) && likely(words.form(name.id), typed, prev)) { reason = Why.NAME; return words.form(name.id) }
        // Two words run together.
        val split = split(typed, prev)
        // When a slip onto the next key explains the typing ("doon" is "soon", "areive" is "arrive"), only a pair
        // that is known to go together is likelier than that.
        val slip = bestOther != null && bestOther.whole!! < 0.6f
        // A pair that goes together ("thank you", "of the") needs less than two words that merely both exist,
        // which are more often a compound or a name ("squarespace").
        val splitNeed = (if (split == null || !split.third) SPLIT_UNKNOWN else if (bestOther == null) SPLIT_ALONE else SPLIT_SURE) + splitEdge
        if (split != null && split.second >= splitNeed &&
            (bestOther == null || split.second > bestOther.wholeScore) && (!slip || split.third)) { reason = Why.SPLIT; return split.first }
        if (typed.length < 2) return null
        // Something new (a name, an app, a technical term) is as likely as a fairly rare word: a correction has
        // to be clearly likelier than that, or what was typed stays ("kotlin" isn't "kaolin", "venmo" isn't "venom").
        // Space before the word is finished: where the sentence plainly expects one word that starts this way,
        // that word goes in ("it was absol" and a space is "absolutely").
        // The likeliest word here that starts with what was typed, how likely, and whether that is enough to put it in.
        fun ending(): Triple<String, Float, Boolean>? {
            val n = next ?: return null
            if (completeMin >= 0f || typed.length < 2 || !typed.all { it.isLetter() } || typed.drop(1).any { it.isUpperCase() }) return null
            val ends = cands.filter { c ->
                val f = words.form(c.id)
                // Two letters with a slip in them are too little to finish a word from ("i sent the fp" isn't "following").
                c.whole == null && f.length > typed.length && f[0].isLowerCase() && (f.startsWith(lowerTyped) || c.start > 0f && typed.length >= 3) && words.prob(c.id) >= COMPLETE_PROB && !words.offensive(c.id)
            }.mapNotNull { c -> n.logProb(words.form(c.id))?.let { words.form(c.id) to it - LIVE_EDIT * c.start } }.sortedByDescending { it.second }
            val top = ends.firstOrNull() ?: return null
            val lead = top.second - (ends.getOrNull(1)?.second ?: -20f)
            // Expected outright, or (with more of it typed) merely likely and well ahead of any other ending. Two
            // letters are little to go on: only a word the sentence all but demands.
            val sure = if (typed.length < 3) top.second >= COMPLETE_SHORT && lead >= 2f && completeMin <= COMPLETE_MIN
                else top.second >= completeMin || typed.length >= 5 && top.second >= completeMin - 3.5f && lead >= 2f
            return Triple(top.first, top.second, sure)
        }
        val end = ending()
        fun finished(): String? = end?.takeIf { it.third }?.let { reason = Why.COMPLETE; it.first }
        val best = bestOther ?: return finished() ?: led(typed, typedForm)
        val form = words.form(best.id)
        // Still typing, most likely: the sentence expects a word that starts this way far more than it expects the
        // nearest fix ("what do you thi" is on its way to "think", not a slip for "the"). That word goes in if it
        // is expected enough.
        if (end != null) {
            val fix = next?.logProb(form)
            if (fix != null && end.second >= fix + AHEAD + AHEAD_LETTER * (end.first.length - typed.length)) {
                finished()?.let { return it }
                // Not expected outright, but the fix is next to impossible here ("let me kn" is no slip for "km").
                if (end.second >= fix + FAR_AHEAD && end.second >= completeMin - COMPLETE_SLACK) { reason = Why.COMPLETE; return end.first }
            }
        }
        // A likely slip onto a common word, and never a lower-case word into a name or an abbreviation ("jk" isn't "HK").
        // A short form with the ending that was typed ("sge'd" and "she'd") is the word unless something is far likelier.
        val tail = typed.lastIndexOf('\'').let { if (it > 0) typed.substring(it + 1).lowercase() else null }
        val keepsTail = tail != null && tail in TAILS && form.lowercase().endsWith("'$tail")
        val near = best.whole!! <= closeEnough && best.wholeScore >= CLOSE_SCORE - (if (keepsTail) APOS_EASE else 0f) && !(typed[0].isLowerCase() && named(form))
        // Said to be the sentence's doing when the model's lift is what carried it over the line.
        val lifted = prev != null && (next?.lift(form) ?: 0f) * LIFT >= 1.5f
        reason = if (lifted && !near) Why.SENTENCE else if (best.whole!! <= 1.05f) Why.SLIP else null
        // Longer words leave less to chance: when nothing else is close to being what was typed, a fix that scores
        // low on frequency alone (two slips, a middling word) is still the reading. Lower case only, never into a name.
        // Other forms of the same word ("separated", "separates") are not rivals.
        val bestKey = KeyboardWords.key(form)
        val clear = typed.length >= CLEAR_LENGTH && typed.all { it.isLowerCase() || it == '\'' } && !named(form) &&
            best.wholeScore >= CLEAR_SCORE &&
            others.all { it === best || KeyboardWords.key(words.form(it.id)).startsWith(bestKey) || best.wholeScore - it.wholeScore >= CLEAR_LEAD }
        return if (near || clear || best.wholeScore >= sureEnough) form else finished() ?: led(typed, typedForm)
    }

    /**
     * A short non-word that the keys alone can't explain ("mj" for "my": j is two keys from y) is still a typo of
     * the word the sentence is plainly waiting for, when that word is one letter off: "what to do with mj life".
     * Only the model's few likeliest next words are tried, and only when it expects one strongly ([ledMin]).
     */
    private fun led(typed: String, typedForm: Int?): String? {
        val n = next ?: return null
        if (typedForm != null || typed.length !in 2..5 || !typed.all { it.isLetter() } || typed.any { it.isUpperCase() }) return null
        for (w in n.top(LED_TRIES)) {
            val lp = n.logProb(w) ?: continue
            if (lp < ledMin) break
            if (w[0] == typed[0] && oneOff(typed, w)) { reason = Why.SENTENCE; return usualForm(w) ?: continue }
        }
        return null
    }

    /**
     * Whether [form], an abbreviation or a short name with the letters of [typed] (typed in lower case), is likely
     * enough here to be meant: "the ceo" is the CEO, but "we'll need fp" is a slip, not FP.
     */
    private fun likely(form: String, typed: String, prev: String?): Boolean {
        val n = next ?: return true
        if (prev == null || typed.any { it.isUpperCase() }) return true
        val abbreviation = form.length > 1 && form.all { !it.isLetter() || it.isUpperCase() }
        if (!abbreviation && form.length > 3) return true
        return (n.logProb(form.lowercase()) ?: return false) >= NAME_LP
    }

    /**
     * The abbreviation (2 to [ABBR_MAX] capitals, "AI", "TTF") whose letters [typed] is, typed in lower case or
     * with only a first capital; null if there is none. The list's own marks don't count: AOSP's list has some
     * as "never offer", and it doesn't matter here, as nothing is offered: it only stops a swap.
     */
    fun abbreviation(typed: String): Int? {
        if (typed.length !in 2..ABBR_MAX || !typed.all { it.isLetter() } || typed.drop(1).any { it.isUpperCase() }) return null
        val lower = typed.lowercase()
        if (lower in SHORTHAND) return null
        val forms = words.formsOf(KeyboardWords.key(typed))
        // An ordinary word with these letters ("us", "ok") is that word.
        if (forms.any { words.form(it) == lower }) return null
        return forms.firstOrNull { id ->
            val f = words.form(id)
            f.length == typed.length && f.all { it.isUpperCase() } && f.lowercase() == lower && !words.swear(id)
        }
    }

    /**
     * The common word [typed] spells the way it sounds, texting style ("cud" for could, "shud", "luv", "wat",
     * "nite", "thru", "neva", "thanx"), or null. Worked out from the word list with a few sound rules
     * ([SOUND_RULES]), not listed by hand, so every common word gets its texting spellings. Such a word was typed
     * on purpose: autocorrect, the look back and the tap decoder leave it as it is (a formal style writes it out).
     * A spelling that is itself a common word ("were" from "where", "rite" is fine, "lite" too) is left to the
     * usual rules.
     */
    fun soundSpelling(typed: String): String? {
        if (typed.length < 3 || typed.drop(1).any { it.isUpperCase() }) return null
        return soundSpellings[typed.lowercase()]
    }

    /**
     * [soundSpelling], where the sentence model finds the word it spells likely enough after the words before
     * ([n], at least [SOUND_FIT]): "i cud" is "could", "on my wat" is a slip. Without the model, null: the usual rules.
     */
    fun soundFits(typed: String, n: SentenceModel.NextWords?): String? {
        if (n == null) return null
        val full = soundSpelling(typed) ?: return null
        return full.takeIf { (n.logProb(it) ?: return null) >= SOUND_FIT }
    }

    internal val soundSpellings: Map<String, String> by lazy {
        val out = HashMap<String, String>()
        for (id in 0 until words.size) {
            val w = words.form(id)
            if (words.prob(id) < SOUND_SOURCE || w.length < 3 || !w.all { it in 'a'..'z' } || words.offensive(id)) continue
            for (r in respell(w)) {
                if (r.length < 3 || r == w) continue
                // A real, common word in its own right is that word, not a respelling.
                if (max(words.probOf(r), words.probOf(r.replaceFirstChar { it.uppercaseChar() })) >= SOUND_TAKEN) continue
                val had = out[r]
                if (had == null || words.probOf(had) < words.probOf(w)) out[r] = w
            }
        }
        out
    }

    /** How common the abbreviation [typed] spells is in the list ([abbreviation]), or -1. */
    fun abbreviationProb(typed: String): Int = abbreviation(typed)?.let { words.prob(it) } ?: -1

    /** One letter changed, added or left out. */
    private fun oneOff(a: String, b: String): Boolean {
        if (a == b || kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        return when {
            a.length == b.length -> a.regionMatches(i + 1, b, i + 1, a.length - i - 1)
            a.length < b.length -> a.regionMatches(i, b, i + 1, a.length - i)
            else -> a.regionMatches(i + 1, b, i, b.length - i)
        }
    }

    /**
     * [typed] read as two words with the space missed: "ofthe" as "of the", or "thebdog" as "the dog" (B, N, V,
     * C and M sit just above the space bar, so a thumb meant for space lands on them). Both words must be
     * common; the result's score is on the same scale as a single word's.
     */
    fun split(typed: String, prev: String?): Triple<String, Float, Boolean>? {
        if (typed.length < 4 || !typed.all { it.isLetter() }) return null
        var best: Triple<String, Float, Boolean>? = null
        fun consider(a: String, b: String, penalty: Float) {
            val l = common(a) ?: return
            // "a" starts a word pair, never ends one ("canva" isn't "can a"); "I" may ("andi" is "and I").
            if (b.length == 1 && b.lowercase() != "i") return
            val r = common(b) ?: return
            val together = own(l, r, null, pairs(l, r))
            var s = min(words.probOf(l), words.probOf(r)) / 16f - penalty + together
            if (prev != null) s += 0.5f * max(0f, context(prev, l))
            if (best == null || s > best!!.second) best = Triple("$l $r", s, together > 0f)
        }
        // "goin", "doin": the g of -ing left off, not a word and "in".
        val dropped = typed.endsWith("in", ignoreCase = true) && words.probOf(typed.lowercase() + "g") >= DROPPED_G
        for (i in 1 until typed.length) {
            if (dropped && i == typed.length - 2) continue
            consider(typed.substring(0, i), typed.substring(i), SPLIT)
            if (i < typed.length - 1 && typed[i].lowercaseChar() in SPACE_ROW) consider(typed.substring(0, i), typed.substring(i + 1), if (typed[i].lowercaseChar() in SPACE_KEYS) SPLIT else SPLIT + 2.5f)
        }
        return best?.let { (w, s, known) -> Triple(matchCase(w, typed), s, known) }
    }

    /** [part] as a word common enough to split off (its usual form: "I" for "i"), or null. */
    private fun common(part: String): String? {
        if (part.length == 1 && part[0].lowercaseChar() !in "ai") return null
        val lower = part.lowercase()
        // As typed, or what it stands for without its apostrophe or capital ("dont" is "don't", "i" is "I").
        val id = words.formsOf(KeyboardWords.key(part)).filter { (words.form(it).lowercase() == lower || words.form(it).contains('\'') && part.length > 2 || words.form(it) == "I") && !words.offensive(it) }
            .maxByOrNull { words.prob(it) } ?: return null
        // Two letters: "if", "so", "go", "up", "ok" too ("ifthe"); "goin" is kept from "go in" in [split].
        val need = if (part.length <= 2) 145 else 120
        return if (words.prob(id) >= need) words.form(id) else null
    }

    // ------------------------------------------------------------------ the fuzzy match

    /**
     * Calls [found] with every word within [budget] edits of [k] (a key), and how far it is. A weighted
     * Damerau-Levenshtein distance computed down the trie one row per letter, so a whole branch is dropped as
     * soon as every way through it costs too much.
     */
    fun fuzzy(k: String, xs: FloatArray?, ys: FloatArray?, limit: Float = budget(k.length), found: (id: Int, cost: Float) -> Unit) {
        val n = k.length
        val costs = EditCosts(k, xs, ys, centers)
        val maxDepth = n + 4
        val rows = Array(maxDepth + 2) { FloatArray(n + 1) }
        val path = CharArray(maxDepth + 2)
        for (j in 0..n) rows[0][j] = if (j == 0) 0f else rows[0][j - 1] + costs.insert(j - 1)

        fun visit(node: Int, depth: Int) {
            if (depth >= maxDepth) return
            words.walk(node) { child, c ->
                val prev = rows[depth]
                val row = rows[depth + 1]
                path[depth] = c
                val before = if (depth > 0) path[depth - 1] else '\u0000'
                row[0] = prev[0] + costs.delete(c, before, 0)
                var best = row[0]
                for (j in 1..n) {
                    var v = prev[j - 1] + costs.substitute(j - 1, c)
                    v = min(v, prev[j] + costs.delete(c, before, j))
                    v = min(v, row[j - 1] + costs.insert(j - 1))
                    if (j > 1 && depth > 0 && c == k[j - 2] && before == k[j - 1] && c != before) {
                        v = min(v, rows[depth - 1][j - 2] + TRANSPOSE)
                    }
                    row[j] = v
                    if (v < best) best = v
                }
                if (best <= limit) {
                    if (row[n] <= limit) words.eachWordAt(child) { id -> found(id, row[n]) }
                    visit(child, depth + 1)
                }
            }
        }
        visit(0, 0)
    }

    /** The price of each kind of slip, for one typed word. */
    class EditCosts(private val k: String, private val xs: FloatArray?, private val ys: FloatArray?, private val centers: Map<Char, FloatArray>) {
        /** The typed letter [i] stood for [c]: free if it's the same letter, cheap if [c]'s key is close to where the finger landed. */
        fun substitute(i: Int, c: Char): Float {
            val t = k[i]
            if (t == c) return 0f
            // One vowel for another is how words get misspelled ("seperate", "wheet").
            val miss = if (t in VOWELS && c in VOWELS) VOWEL else 1f
            val target = centers[c] ?: return miss
            val (x, y) = touch(i) ?: return miss
            val dx = x - target[0]
            val dy = (y - target[1]) * ROW_ASPECT
            val d = sqrt(dx * dx + dy * dy)
            // The further the key from where the finger landed, the less likely it was the one meant: a key across
            // the keyboard costs more than a letter simply left out.
            return if (d <= 0.5f) 0.25f else min(if (miss == 1f) FAR else miss, 0.3f + (d - 0.5f) * 0.5f)
        }

        /** The typed letter [i] shouldn't be there: cheaper when it repeats the letter before (a double tap). */
        fun insert(i: Int): Float {
            if (i > 0 && k[i] == k[i - 1]) return 0.5f
            // A stray last letter is rarer than one left out ("windw" is window, not wind).
            return if (i == k.length - 1) INS + 0.1f else INS
        }

        /**
         * The word has [c] (after [before]) but it wasn't typed, with [typed] letters typed so far: cheap for a doubled
         * letter or a hyphen, and for the g of "-ing" typed as "-in" ("goin", "comin") or of "ngth" ("lenth").
         */
        fun delete(c: Char, before: Char, typed: Int): Float = when {
            c == '-' || c == '.' -> 0.3f
            c == before -> 0.35f
            c == 'g' && before == 'n' && droppedG(typed) -> 0.4f
            else -> DEL
        }

        private fun droppedG(typed: Int): Boolean {
            if (typed < 2 || k[typed - 1] != 'n') return false
            return if (typed == k.length) k[typed - 2] == 'i' else k[typed] == 't'
        }

        private fun touch(i: Int): Pair<Float, Float>? {
            val x = xs?.getOrNull(i)
            val y = ys?.getOrNull(i)
            if (x != null && y != null && !x.isNaN() && !y.isNaN()) return x to y
            val c = centers[k[i]] ?: return null
            return c[0] to c[1]
        }
    }
}

/** The standard QWERTY letter keys, in key widths: each row is offset as on a phone keyboard. */
object Qwerty {
    val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val offsets = floatArrayOf(0.5f, 1.0f, 2.0f)
    val centers: Map<Char, FloatArray> = HashMap<Char, FloatArray>().also { m ->
        rows.forEachIndexed { r, row -> row.forEachIndexed { i, c -> m[c] = floatArrayOf(offsets[r] + i, r.toFloat()) } }
    }
}

/**
 * Deciding which typed words go into Tokalot's dictionary (so they sync, and stop being "corrected").
 * Only words the word list doesn't know: names, trade terms, slang. An ordinary word is never
 * added, so the dictionary stays a list of the user's own vocabulary.
 */
object KeyboardLearn {
    /** Typed and kept this many times, a word not in the list is learned... */
    const val TIMES = 3
    /** ...as long as that was on this many different days: one busy afternoon is not a habit. */
    const val DAYS = 2
    /** Shorter words than this are only learned when saved from the bar: most slips are short, and sit one key from the commonest words. */
    const val MIN_AUTO = 4
    /** Typing this close to a real word (one slip) doesn't count as a new word by itself. */
    const val NEAR = 1.3f
    /** ...when that real word is at least this common. */
    const val NEAR_PROB = 60

    /** A word this common, typed so far, is likely finished: a low tap on c v b n after it is the space bar. */
    const val DONE_PROB = 90
    /** ...and a word at least this common that the letter would carry on into says the letter was meant. */
    const val ON_PROB = 100

    /**
     * A tap landed on the letter [c] but low, where the space bar reaches up while a word is typed. True when
     * the letter is the likelier aim: [soFar] isn't a common word by itself, and with [c] it starts one
     * ("sou" + n is "sound"). "the" + n stays a space.
     */
    fun letterMeant(soFar: String, c: Char, words: KeyboardWords): Boolean {
        if (soFar.isEmpty() || !soFar.all { it.isLetter() }) return false
        val p = words.probOf(soFar)
        // A word of one or two letters that the list has at all ("ha") is finished too.
        if (p >= DONE_PROB || (p >= 0 && soFar.length <= 2)) return false
        val on = words.complete(KeyboardWords.key(soFar + c), 1).firstOrNull() ?: return false
        return words.prob(on) >= ON_PROB
    }

    /** [word], typed and left alone with [nearest] as [Autocorrect.Result.nearest], counts as a use of a new word. */
    /** How much likelier (natural log) the sentence must find the word carried on than the word ended, for the letter to win. */
    const val LETTER_EDGE = 2f
    /** ...and a word put back together than the two pieces as typed, when both pieces are words. */
    const val JOIN_EDGE = 2f

    /**
     * [letterMeant], or, with the language model's view of the sentence so far ([next]), the letter also wins
     * over the space bar's reach when the word carried on fits the sentence far better than the word ended here:
     * after "and I", "ha" + v is "have", not "ha" and a space.
     */
    fun letterFits(soFar: String, c: Char, words: KeyboardWords, next: SentenceModel.NextWords?): Boolean {
        if (letterMeant(soFar, c, words)) return true
        if (next == null || soFar.isEmpty() || !soFar.all { it.isLetter() }) return false
        val on = words.complete(KeyboardWords.key(soFar + c), 6).filter { words.prob(it) >= ON_PROB && !words.offensive(it) }
            .mapNotNull { next.logProb(words.form(it)) }.maxOrNull() ?: return false
        // A word the model doesn't list, ended here, is as unlikely as its rarest words.
        val end = next.logProb(soFar) ?: -14f
        return on - end >= LETTER_EDGE
    }

    /**
     * After the space bar's reach took the letter [c] for a space between [first] and [second]: whether the three
     * together were one word after all ("ha" + v + "e" is "have"). The joined word has to be a common one, and,
     * where both pieces are words themselves, fit the sentence clearly better than the two ([before]: the
     * model's view before [first]).
     */
    fun joinFits(first: String, c: Char, second: String, words: KeyboardWords, before: SentenceModel.NextWords?): Boolean {
        val joined = first + c + second
        if (!joined.all { it.isLetter() }) return false
        if (maxOf(words.probOf(joined), words.probOf(joined.lowercase())) < ON_PROB) return false
        val piece = maxOf(words.probOf(second), words.probOf(second.lowercase()))
        // A second piece that is no word, or a lone letter that isn't "a" or "I": only the joined word makes sense.
        if (piece < 0 || (second.length == 1 && second.lowercase() !in setOf("a", "i"))) return true
        before ?: return false
        val one = before.logProb(joined) ?: return false
        val two = (before.logProb(first) ?: -14f) + (before.then(first).logProb(second) ?: -14f)
        return one - two >= JOIN_EDGE
    }

    /** The letters above the space bar: a tap meant for one of them can land on the bar itself. */
    const val OVER_SPACE = "cvbnm"
    /** What's left of a word typed without its apostrophe ("he s", "don t"): never a piece to join. */
    private val TAILS = setOf("s", "t", "m", "d", "ll", "re", "ve")

    /**
     * After an ordinary space between [first] and [second]: the letter the space was meant to be, if there is
     * one. A tap aimed at c, v, b, n or m that lands on the space bar leaves a piece that is no word ("a solutely",
     * "I k"); with one of those letters back in, the two pieces make a common word. Of several, the one that fits
     * the sentence best ([before]: the model's view before [first]).
     */
    fun joinLetter(first: String, second: String, words: KeyboardWords, before: SentenceModel.NextWords?): Char? {
        if (first.isEmpty() || second.isEmpty() || !first.all { it.isLetter() } || !second.all { it.isLetter() }) return null
        val low = second.lowercase()
        if (low in TAILS) return null
        val piece = maxOf(words.probOf(second), words.probOf(low))
        if (piece >= 0 && !(second.length == 1 && low !in setOf("a", "i"))) return null
        return OVER_SPACE.filter { c -> (first + c + second).lowercase().let { maxOf(words.probOf(it), words.probOf(first + c + second)) } >= ON_PROB }
            .maxByOrNull { c -> val j = (first + c + second).lowercase(); (before?.logProb(j) ?: -14f) + words.probOf(j) / 1000f }
    }

    fun counts(word: String, nearest: Float) = word.length >= MIN_AUTO && nearest > NEAR

    fun worth(word: String, words: KeyboardWords): Boolean {
        if (word.length < 2 || word.length > 30) return false
        if (!word.any { it.isLetter() } || Autocorrect.leaveAlone(word)) return false
        if (word.any { !(it.isLetter() || it == '\'' || it == '-') }) return false
        return words.formsOf(KeyboardWords.key(word)).none { words.form(it).equals(word, ignoreCase = true) }
    }
}
