package com.tokalot.app

/** Plain-code text handling: noise stripping, the no-AI fallback cleanup, and snippets. */
object TextTools {
    /**
     * Two words run together by a missed space ("did.We", "page.Also", "verticalAlso", "sideOf"): a lower-case word
     * of 2+ letters, maybe a full stop, then a capitalised word. Never a real name (iPhone, eBay, GitHub, McKay, macOS
     * all fail it). Such an entry is kept out of the speech model's hint and the cleanup's spelling list, where it
     * would teach them to glue sentences together, and is never learned.
     */
    private val GLUED = Regex("""^\p{Ll}{2,}[.!?]?\p{Lu}\p{Ll}+$""")
    /**
     * What to tell the user when a speech service turned a dictation down. A used-up daily limit or an account with no
     * credit is said plainly: otherwise the dictation quietly falls back to the weaker on-device model and it just
     * seems to have got worse.
     */
    fun sttTrouble(label: String, message: String?): String {
        val m = message.orEmpty()
        return when {
            "429" in m && Regex("(?i)per day|RPD").containsMatchIn(m) -> "$label's daily limit is used up (it resets within a day)"
            Regex("(?i)no credits|insufficient_quota|exceeded your current quota").containsMatchIn(m) -> "$label has no credit left on its account"
            else -> "$label failed: ${m.take(80)}"
        }
    }

    fun glued(word: String) = GLUED.matches(word)

    /** The dictionary as the speech model and the cleanup are given it: without [glued] entries. */
    fun speechWords(words: List<String>) = words.filterNot { glued(it) }

    /**
     * Which of [spans] (start to end, places in [before]) lie wholly inside the last occurrence of [inserted] in
     * [before]. When [before] starts partway into [inserted] (a long dictation), the part of it that is there counts.
     */
    fun spansInside(before: String, inserted: String?, spans: List<Pair<Int, Int>>): Set<Int> {
        if (inserted.isNullOrEmpty() || spans.isEmpty()) return emptySet()
        var from = before.lastIndexOf(inserted)
        var to = from + inserted.length
        if (from < 0) {
            // The window before the cursor begins inside the dictation: its longest tail that the window starts with.
            val cut = (1 until inserted.length).firstOrNull { inserted.length - it >= 8 && before.startsWith(inserted.substring(it)) } ?: return emptySet()
            from = 0; to = inserted.length - cut
        }
        return spans.indices.filter { spans[it].first >= from && spans[it].second <= to }.toSet()
    }

    private val NOISE = Regex("""\[[^\]]*]|\((?:music|laughs?|applause|silence|inaudible|blank_audio|noise)[^)]*\)|\*[^*]*\*""", RegexOption.IGNORE_CASE)
    private val FILLERS = Regex("""(?i)\b(?:um+|uh+|erm|hmm+)\b[,.]?\s*""") // not "er"/"mm": real words (the ER, 5 mm)
    private val SPACES = Regex("""\s+""")
    private val SPACE_BEFORE_PUNCT = Regex("""\s+([,.!?;:])""")

    /** Removes Whisper's sound tags like [BLANK_AUDIO] or (music). */
    fun stripNoise(s: String) = s.replace(NOISE, " ").replace(SPACES, " ").trim()

    private val NOT_LETTERS = Regex("""[^a-z ]""")
    private val PHANTOMS = setOf(
        "thank you", "thank you very much", "thank you for watching", "thanks for watching", "you", "bye", "beep",
    )

    /** Whisper invents these for silence. Only trusted as "nothing said" when barely any sound was heard. */
    fun isPhantom(s: String) = s.lowercase().replace(NOT_LETTERS, " ").replace(SPACES, " ").trim() in PHANTOMS

    private val PIECE = Regex("""[,.!?;:]+""")
    private val NOT_WORD = Regex("""[^\p{L}\p{N} ]""")
    private fun key(s: String) = s.lowercase().replace(NOT_WORD, " ").replace(SPACES, " ").trim()

    /**
     * Whisper is given the dictionary as its prompt. On a clip with nothing said it can hand that prompt back,
     * mixed with its stock phrases: "Thank you. Thank you. Hó, Tokalot, Marisol." True when the text is made of
     * nothing but those (plus a stray syllable or two). sparse: barely any sound was heard, so one dictionary
     * word or a stock phrase alone is enough; otherwise it takes two dictionary words and nothing else.
     */
    fun isEcho(s: String, words: List<String>, sparse: Boolean): Boolean {
        val dict = words.map { key(it) }.filter { it.isNotEmpty() }.toSet()
        val pieces = s.split(PIECE).map { key(it) }.filter { it.isNotEmpty() }
        if (pieces.isEmpty()) return false
        var fromDict = 0
        var stock = 0
        for (p in pieces) when {
            p in dict -> fromDict++
            p.replace(NOT_LETTERS, " ").replace(SPACES, " ").trim() in PHANTOMS -> stock++
            p.length <= 3 && ' ' !in p -> {} // "Hó", "Oh"
            else -> return false
        }
        return if (sparse) fromDict + stock > 0 else fromDict >= 2
    }

    /** The fallback when AI cleanup is off or unreachable. */
    fun basicClean(s: String) = s.replace(FILLERS, "")
        .replace(SPACES, " ")
        .replace(SPACE_BEFORE_PUNCT, "$1")
        .trim()
        .replaceFirstChar { it.uppercaseChar() }

    /**
     * Adds the spaces a dictated piece needs so it doesn't glue onto what's around the cursor.
     * [before] / [after] are the characters on either side of the cursor (null at the ends of the field).
     */
    fun pad(text: String, before: Char?, after: Char?): String {
        val spaceBefore = before != null && !before.isWhitespace()
        val spaceAfter = after != null && after.isLetterOrDigit()
        return (if (spaceBefore) " " else "") + text + (if (spaceAfter) " " else "")
    }

    fun wordCount(s: String) = s.split(SPACES).count { it.isNotBlank() }

    // ---------- "Note this…": a dictation that starts with a note phrase becomes a voice note ----------

    const val DEFAULT_NOTE_PHRASES = "note this, make a note, new note, take a note"
    private val NOTE_GLUE = Regex("""(?i)^(?:that|of|to|about)\s+""")

    /**
     * What's left of [text] when it starts with one of [phrases] ("Make a note to call Joe" → "Call Joe"), or
     * null when it doesn't. Only the very start counts, so "I need to make a note of that" in the middle of a
     * message stays ordinary text. "" means only the phrase was said.
     */
    fun noteTrigger(text: String, phrases: List<String>): String? {
        val t = text.trimStart()
        for (p in phrases.map { it.trim() }.filter { it.isNotEmpty() }.sortedByDescending { it.length }) {
            val words = p.split(SPACES).filter { it.isNotEmpty() }.map { Regex.escape(it) }
            val m = Regex("""(?i)^[^\w]*""" + words.joinToString("""[\s,.!?;:\-]*""") + """(?!\w)[\s,.!?;:\-]*""").find(t) ?: continue
            return t.substring(m.range.last + 1).replace(NOTE_GLUE, "").trim().replaceFirstChar { it.uppercaseChar() }
        }
        return null
    }

    /** Start phrases for a reminder and for a checklist on a voice note (beta). */
    const val REMINDER_PHRASES = "remind me, set a reminder, new reminder, reminder"
    const val LIST_PHRASES = "make a list, make a checklist, start a list, new list, new checklist, checklist"

    /**
     * "Remind me at 7:30 to lock the shop" → a reminder, "Make a list for the trip…" → a checklist, with the phrase
     * taken off. Only the very start counts. A reminder also needs a time in it, unless [anyReminder] (said into the
     * Voice note tile, where nothing else is meant): "Remind me what time the game starts?" in a text to a friend
     * stays a text.
     */
    fun planTrigger(text: String, now: java.time.ZonedDateTime, anyReminder: Boolean = false): Pair<Plans.Kind, String>? {
        noteTrigger(text, LIST_PHRASES.split(','))?.let { return Plans.Kind.LIST to it }
        val rest = noteTrigger(text, REMINDER_PHRASES.split(',')) ?: return null
        if (!anyReminder && SpokenTime.find(rest, now) == null) return null
        return Plans.Kind.REMINDER to rest
    }

    // ---------- fitting a dictation into the text around the cursor ----------

    /**
     * Where the cursor sits in the text already there. [mid]: inside a sentence (after a word or a comma),
     * so the dictation shouldn't start with a capital. [continues]: the sentence goes on after the cursor
     * (a lowercase word or punctuation follows on the same line), so it shouldn't end with a period.
     */
    class Spot(val mid: Boolean, val continues: Boolean) {
        val plain get() = !mid && !continues
    }

    private const val MID_AFTER = ",;:-–—"
    private const val GOES_ON = ",.;:!?)"

    /** [before] / [after]: a little of the text on either side of the cursor ("" at the ends of the box). */
    fun spot(before: CharSequence, after: CharSequence): Spot {
        val last = before.lastOrNull { !it.isWhitespace() || it == '\n' }
        val mid = last != null && (last.isLetterOrDigit() || last in MID_AFTER)
        val next = after.firstOrNull { !it.isWhitespace() || it == '\n' }
        val continues = next != null && (next.isLowerCase() || next in GOES_ON)
        return Spot(mid, continues)
    }

    /**
     * Fits [text] to [spot]. A mid-sentence dictation loses its first capital unless the first word is "I",
     * an acronym, a mixed-case word or one of [keep] (dictionary words); [lowercase] false leaves the first
     * letter alone, for when the AI cleanup already decided it (it knows names, this can't). A dictation that
     * runs into the rest of the sentence loses its closing period.
     */
    fun fit(text: String, spot: Spot, keep: Collection<String> = emptyList(), lowercase: Boolean = true): String {
        var t = text
        if (spot.mid && lowercase) {
            val first = t.takeWhile { it.isLetter() || it == '\'' || it == '’' }
            val bare = first.substringBefore('\'').substringBefore('’')
            val leave = first.isEmpty() || !first[0].isUpperCase() || bare == "I" ||
                first.drop(1).any { it.isUpperCase() } || keep.any { it.equals(first, ignoreCase = true) }
            if (!leave) t = t[0].lowercaseChar() + t.substring(1)
        }
        if (spot.continues && t.endsWith(".") && !t.endsWith("..")) t = t.dropLast(1)
        return t
    }

    /** Words that carry text: list numbers, bullets and bare punctuation don't count. */
    private fun spoken(s: String) = s.split(SPACES).count { w -> w.any { it.isLetter() } }

    /**
     * True when a cleanup result has clearly more words than went in. Cleanup removes fillers and reformats;
     * it never adds sentences. When it does, the model has answered the dictation instead of cleaning it
     * (a request to an AI, say, got a reply written under it), and the result must not be typed.
     */
    fun addedText(input: String, output: String) = spoken(output) > spoken(input) * 1.25 + 5

    /** Said aloud but rightly not typed as words: fillers, spoken punctuation and layout, and numbers (typed as digits). */
    private val NOT_KEPT = ("um umm uh uhh er erm hmm like you know i mean comma period full stop question mark exclamation point " +
        "colon semicolon quote unquote open close parenthesis dash hyphen slash at sign dot new line next paragraph skip bullet number " +
        "option step first firstly second secondly third thirdly zero one two three four five six seven eight nine ten eleven twelve " +
        "thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty thirty forty fifty sixty seventy eighty ninety hundred " +
        "thousand million billion percent dollar dollars cents point half quarter spelled spelt capital hashtag").split(" ").toSet()
    private val TAKEN_BACK = Regex("""(?i)\b(?:actually|i mean|scratch that|no wait|wait no|sorry|or rather|correction|rephrase|never ?mind|delete that|start over)\b""")

    /**
     * True when a cleanup result left out or swapped too many of the words that were said: it rewrote or cut the
     * dictation instead of cleaning it. Fillers, repeats, numbers and spoken punctuation don't count, and where
     * something was taken back ("no wait") far more may go.
     */
    fun lostText(input: String, output: String): Boolean {
        // Apostrophes don't count: the Very casual style types "I'll" as "ill" on purpose.
        fun words(s: String) = s.lowercase().replace("’", "").replace("'", "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 || it == "i" || it == "a" }
        val said = words(input).filterIndexed { i, w -> w !in NOT_KEPT }.fold(ArrayList<String>()) { l, w -> if (l.lastOrNull() != w) l.add(w); l }
        if (said.size < 6) return false // too little to judge by
        val typed = words(output).groupingBy { it }.eachCount().toMutableMap()
        val lost = said.count { w -> val n = typed[w] ?: 0; if (n > 0) typed[w] = n - 1; n == 0 }
        return lost > said.size * (if (TAKEN_BACK.containsMatchIn(input)) 0.5 else 0.2) + 2
    }

    private val ESCAPED_BREAK = Regex("""(?:\\r)?\\n""")
    private val SAYS_BACKSLASH = Regex("""(?i)\\|\bback ?slash""")

    /**
     * Some models write a line break as the two characters backslash and n ("options:\n1. Go to town"), which then got
     * typed as is. Turns those into real line breaks, unless the user's own text had a backslash or said "backslash"
     * (code, a file path), where a typed \n may be meant.
     */
    fun realLineBreaks(input: String, output: String): String =
        if (!output.contains("\\n") || SAYS_BACKSLASH.containsMatchIn(input)) output
        else output.replace(ESCAPED_BREAK, "\n")

    // Things only the AI cleanup can deal with: fillers, self-corrections, spoken punctuation and formatting.
    private val NEEDS_AI = Regex("""(?i)\b(?:um+|uh+|er+m?|hmm+|you know|i mean|actually|scratch that|no wait|wait no|sorry|or rather|correction|let me rephrase|new line|new paragraph|next line|bullet|number (?:one|two|three|four|five|\d+)|first(?:ly)?|second(?:ly)?|third(?:ly)?|comma|period|full stop|question mark|exclamation (?:point|mark)|colon|semicolon|quote|unquote|open paren\w*|close paren\w*|dash|hyphen|slash|at sign|dot com|hashtag|emoji|all caps|capital|lol|spelled|spelt)\b|(?<![\p{L}\d])\p{L}(?:[\s.,-]+\p{L}(?![\p{L}\d])){2,}(?![\p{L}\d])""")
    private val STUTTER = Regex("""(?i)\b(\w+)[ ,]+\1\b""")
    const val QUICK_WORDS = 20

    /**
     * True when a short dictation came out of speech recognition already fit to type, so the AI cleanup
     * (the slower half of a short dictation) has nothing to do: no fillers, corrections, repeats or spoken
     * formatting, no snippets, a style that is just normal capitals and punctuation, and no instructions
     * of the user's own. Email is left out because its greeting and sign-off are laid out by the cleanup.
     */
    fun nothingToFix(text: String, hasSnippets: Boolean, style: String, category: String, custom: String): Boolean {
        if (hasSnippets || text.isEmpty() || wordCount(text) > QUICK_WORDS) return false
        if (style != "FORMAL" && style != "CASUAL") return false
        if (category == "EMAIL") return false
        val own = custom.trim()
        if (own.isNotEmpty() && own != DEFAULT_INSTRUCTIONS) return false
        if ('\n' in text) return false
        return !NEEDS_AI.containsMatchIn(text) && !STUTTER.containsMatchIn(text)
    }

    // ---------- snippets ----------

    private fun triggerRegex(trigger: String): Regex {
        val parts = trigger.trim().split(SPACES).filter { it.isNotEmpty() }.map { Regex.escape(it) }
        // Whisper may add commas/periods between spoken words, so allow punctuation between them.
        return Regex("""(?i)(?<![\w])""" + parts.joinToString("""[\s,.!?;:\-]*""") + """(?![\w])""")
    }

    /**
     * Swaps spoken trigger phrases for placeholders like {{SNIP1}} before AI cleanup,
     * so the model can't reword the snippet text. Returns the text and placeholder map.
     */
    fun protect(text: String, snippets: List<Snippet>): Pair<String, Map<String, String>> {
        var out = text
        val map = LinkedHashMap<String, String>()
        // Longest triggers first so "my home address" wins over "address".
        snippets.filter { it.trigger.isNotBlank() }.sortedByDescending { it.trigger.length }.forEach { sn ->
            val re = triggerRegex(sn.trigger)
            if (re.containsMatchIn(out)) {
                val token = "{{SNIP${map.size + 1}}}"
                map[token] = sn.text
                out = out.replace(re, token)
            }
        }
        return out to map
    }

    /** Puts snippet text back. If the model dropped a placeholder, append it rather than lose it. */
    fun restore(text: String, map: Map<String, String>): String {
        var out = text
        for ((token, value) in map) {
            out = if (out.contains(token)) out.replace(token, value) else "$out $value".trim()
        }
        return out
    }
}
