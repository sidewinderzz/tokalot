package com.tokalot.app

/**
 * The typing diary for donating (Settings › Keyboard › Donate typing data): off until switched on, it keeps
 * where each tap landed and what came of it, so someone who wants to help can export it as a .zip and hand it
 * to the developer themselves. Nothing is ever sent by the app.
 *
 * One JSON line per event:
 * - `w`: a finished word. keys = every key tapped for it in order (backspace is `<`), x/y = where each landed in
 *   key widths and rows (null when not tapped, as with swipes), dt = ms since the tap before, typed = the word as
 *   it stood, out = what went into the text box, why = autocorrect's reason, sep = what ended it, one = one-handed.
 * - `undo`: a correction put back (out → typed).
 * - `fix`: earlier words changed by the look back (from → to).
 * - `text`: what the text box held at the end, the answer to "what was meant".
 * - `round`: a donation round sentence: target = what was to be typed, text = what was.
 *
 * Masked before anything is written, never after: numbers, email addresses, links and names (a capitalised word
 * the word list doesn't know, or a word from the user's dictionary). A masked word keeps none of its taps.
 * Kept only where the keyboard may learn (never a password or private box), on this phone only: not synced, not
 * backed up. Pure Kotlin, tested in TypingDiaryTest; callers lock on the keyboard's lock.
 */
class TypingDiary {
    private val lines = ArrayList<String>()
    /** Lines not yet written to the file. */
    private val fresh = ArrayList<String>()

    val size get() = lines.size

    fun all(): List<String> = lines.toList()

    /** New lines since the last [taken]; the caller appends them to the file. */
    fun taken(): List<String> = fresh.toList().also { fresh.clear() }

    private fun add(line: String) {
        lines += line
        fresh += line
        if (lines.size > MAX) lines.subList(0, lines.size - MAX).clear()
    }

    fun clear() { lines.clear(); fresh.clear() }

    /** Drops the lines at [index] (positions in [all]); for the review before an export. */
    fun remove(index: Collection<Int>) {
        val drop = index.toSet()
        val keep = lines.filterIndexed { i, _ -> i !in drop }
        lines.clear(); lines += keep
    }

    /** One text box's worth of lines (or one round sentence), for the review before an export. */
    class Group(val session: Int, val kind: String, val app: String, val preview: String, val words: Int, val index: List<Int>)

    /** The diary by text box, oldest first: what each held at the end, or its words joined if that wasn't seen. */
    fun groups(): List<Group> {
        // Grouped by text box; in a typing round each sentence's words go with that sentence.
        val by = LinkedHashMap<String, MutableList<Int>>()
        val open = HashMap<Int, String>()
        for ((i, l) in lines.withIndex()) {
            val k = str(l, "k") ?: continue
            val s = num(l, "s") ?: -1
            val key = open.getOrPut(s) { "s$s.$i" }
            by.getOrPut(key) { ArrayList() } += i
            if (k == "round") open.remove(s)
        }
        return by.values.map { idx ->
            val ls = idx.map { lines[it] }
            val round = ls.firstOrNull { str(it, "k") == "round" }
            val text = ls.lastOrNull { str(it, "k") == "text" }
            val ws = ls.filter { str(it, "k") == "w" }
            val preview = when {
                round != null -> str(round, "text") ?: ""
                text != null -> str(text, "text") ?: ""
                else -> ws.joinToString("") { (str(it, "out") ?: "") + (str(it, "sep") ?: " ") }.trim()
            }
            Group(num(ls[0], "s") ?: -1, if (round != null) "round" else "typing", str(ls.firstOrNull { str(it, "app") != null } ?: "", "app") ?: "",
                preview, ws.size, idx)
        }
    }

    /** What a word looks like from outside: how it's checked against the word list and the user's dictionary. */
    class Words(val known: (String) -> Boolean, val mine: (String) -> Boolean)

    class Tap(val key: Char, val x: Float, val y: Float, val dt: Long)

    fun word(session: Int, app: String, taps: List<Tap>, typed: String, out: String, why: String?, sep: String, one: Boolean, w: Words) {
        if (typed.isEmpty() && out.isEmpty()) return
        val m = mask(out, w) ?: mask(typed, w)
        val o = StringBuilder("{\"k\":\"w\",\"s\":").append(session).append(",\"app\":").append(q(app))
        if (m != null) {
            o.append(",\"typed\":").append(q(m)).append(",\"out\":").append(q(m))
        } else {
            o.append(",\"keys\":").append(q(taps.joinToString("") { if (it.key == '\b') "<" else it.key.toString() }))
            o.append(",\"x\":").append(nums(taps.map { it.x })).append(",\"y\":").append(nums(taps.map { it.y }))
            o.append(",\"dt\":[").append(taps.joinToString(",") { it.dt.coerceIn(0, 60_000).toString() }).append(']')
            o.append(",\"typed\":").append(q(typed)).append(",\"out\":").append(q(out))
        }
        if (!why.isNullOrEmpty()) o.append(",\"why\":").append(q(why))
        o.append(",\"sep\":").append(q(if (sep.any { it.isLetterOrDigit() }) " " else sep.take(2)))
        if (one) o.append(",\"one\":1")
        add(o.append('}').toString())
    }

    fun undo(session: Int, out: String, typed: String, w: Words) {
        val m = mask(out, w) ?: mask(typed, w)
        add("{\"k\":\"undo\",\"s\":$session,\"out\":${q(m ?: out)},\"typed\":${q(m ?: typed)}}")
    }

    /** A word or run of words fixed later by the look back (see [TokalotKeyboard.fixEarlier]). */
    fun fix(session: Int, from: String, to: String, why: String?, w: Words) {
        add("{\"k\":\"fix\",\"s\":$session,\"from\":${q(maskText(from, w))},\"to\":${q(maskText(to, w))}" +
            (if (why.isNullOrEmpty()) "" else ",\"why\":${q(why)}") + "}")
    }

    fun text(session: Int, app: String, text: String, w: Words) {
        val t = maskText(text, w).trim()
        if (t.isEmpty()) return
        add("{\"k\":\"text\",\"s\":$session,\"app\":${q(app)},\"text\":${q(t)}}")
    }

    fun round(session: Int, target: String, text: String, w: Words) {
        add("{\"k\":\"round\",\"s\":$session,\"target\":${q(target)},\"text\":${q(maskText(text, w))}}")
    }

    companion object {
        /** About 3 MB of typing: the oldest go first. */
        const val MAX = 20_000

        fun parse(text: String): TypingDiary = TypingDiary().apply {
            for (l in text.lineSequence()) if (l.startsWith("{") && l.endsWith("}")) lines += l
            if (lines.size > MAX) lines.subList(0, lines.size - MAX).clear()
        }

        private val EMAIL = Regex("""\S+@\S+\.\S+|\S+@\S*""")
        private val LINK = Regex("""(?i)(https?://|www\.)\S*|\S+\.(com|net|org|io|co|us|uk|ca|edu|gov|app|dev|me)(/\S*)?\b""")

        /**
         * What a single word is replaced with, or null to keep it. A lone digit in a word is a slip ("th3") and is
         * kept; two or more digits are a number.
         */
        fun mask(word: String, w: Words): String? {
            val s = word.trim()
            if (s.isEmpty()) return null
            if ('@' in s) return "[email]"
            if (LINK.containsMatchIn(s)) return "[link]"
            if (s.count { it.isDigit() } >= 2 || (s.length == 1 && s[0].isDigit())) return "[number]"
            val core = s.trim { !it.isLetterOrDigit() }
            if (core.isEmpty()) return null
            val lower = core.lowercase()
            if (w.mine(lower)) return "[Name]"
            if (core[0].isUpperCase() && core.length >= 2 && !w.known(lower) && !w.known(lower.removeSuffix("'s").removeSuffix("’s"))) return "[Name]"
            return null
        }

        /** [mask] for each word of [text], keeping the spaces and punctuation between them. */
        fun maskText(text: String, w: Words): String {
            val t = EMAIL.replace(text, "[email]").let { LINK.replace(it, "[link]") }
            return Regex("""[^\s]+""").replace(t) { m ->
                val tok = m.value
                if (tok.startsWith("[") && tok.contains("]")) return@replace tok
                val lead = tok.takeWhile { !it.isLetterOrDigit() }
                val trail = tok.takeLastWhile { !it.isLetterOrDigit() }
                if (lead.length >= tok.length) return@replace tok
                val core = tok.substring(lead.length, tok.length - trail.length)
                // Sentence starts are capitalised anyway: only an unknown word there is a name.
                (mask(core, w)?.let { lead + it + trail }) ?: tok
            }
        }

        /** The string field [name] of a line written here, or null. */
        fun str(line: String, name: String): String? {
            val at = line.indexOf("\"$name\":\"").takeIf { it >= 0 } ?: return null
            val out = StringBuilder()
            var i = at + name.length + 4
            while (i < line.length) {
                val c = line[i]
                if (c == '"') return out.toString()
                if (c == '\\' && i + 1 < line.length) {
                    i++
                    when (val e = line[i]) {
                        'n' -> out.append('\n'); 'r' -> out.append('\r'); 't' -> out.append('\t'); 'b' -> out.append('\b')
                        'u' -> { line.substring(i + 1, minOf(i + 5, line.length)).toIntOrNull(16)?.let { out.append(it.toChar()) }; i += 4 }
                        else -> out.append(e)
                    }
                } else out.append(c)
                i++
            }
            return null
        }

        fun num(line: String, name: String): Int? =
            Regex("\"" + name + "\":(-?\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull()

        fun q(s: String): String = buildString {
            append('"')
            for (c in s) when (c) {
                '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
                '\b' -> append("\\b")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
            append('"')
        }

        private fun nums(v: List<Float>) = v.joinToString(",", "[", "]") { if (it.isNaN()) "null" else "%.3f".format(java.util.Locale.ROOT, it) }

        /** The kind of app a package is, never its name: chat, email, browser, notes, tokalot or other. */
        fun kind(pkg: String?, own: String): String {
            val p = pkg?.lowercase() ?: return "other"
            return when {
                p == own.lowercase() || p.startsWith(own.lowercase() + ".") -> "tokalot"
                "mail" in p || "outlook" in p -> "email"
                "messag" in p || "sms" in p || "chat" in p || "whatsapp" in p || "telegram" in p || "orca" in p ||
                    "signal" in p || "securesms" in p || "discord" in p || "snapchat" in p || "instagram" in p || "slack" in p -> "chat"
                "chrome" in p || "browser" in p || "firefox" in p || "quicksearchbox" in p || "sbrowser" in p || "opera" in p || "brave" in p -> "browser"
                "keep" in p || "notes" in p || "memo" in p || "docs" in p || "notion" in p -> "notes"
                else -> "other"
            }
        }

        /** Sentences for a donation round: everyday things people text, typed fast and not fixed. */
        val ROUND = listOf(
            "Hey are you still coming over tonight?",
            "I'll be there in about ten minutes.",
            "Can you grab some milk on your way home?",
            "That was the best movie I've seen all year.",
            "Sorry I missed your call, I was driving.",
            "We should get lunch sometime next week.",
            "Did you see what happened at the game last night?",
            "Thanks so much for helping me out today.",
            "I'm running a little late but I'm on my way.",
            "What time does the store close on Sunday?",
            "Just let me know when you get there.",
            "The weather is supposed to be nice this weekend.",
            "I can't believe how fast this year went by.",
            "Do you want to come with us to the lake?",
            "My phone was dead so I didn't get your message.",
            "Happy birthday, hope you have a great day!",
            "I think we need to leave a bit earlier tomorrow.",
            "Have you heard back from them about the job?",
            "It took forever to find a parking spot downtown.",
            "Talk to you later, I have to go cook dinner.",
            "Could you send me that picture from yesterday?",
            "I already told him we would probably be busy.",
            "The kids had a great time at the park this morning.",
            "Are we still on for Friday or should we move it?",
            "I found my keys, they were in the car the whole time.",
            "Don't forget to bring a jacket, it gets cold at night.",
            "Which one do you think looks better?",
            "We finally finished cleaning out the garage.",
            "Let's just order pizza, I'm too tired to cook.",
            "Good morning, did you sleep okay?",
            "I'm not sure that's going to work, but we can try.",
            "Everybody was asking where you were.",
            "Make sure you lock the door when you leave.",
            "My back has been sore ever since I moved that couch.",
            "Honestly I would rather stay home and watch something.",
            "Text me the address and I'll meet you there.",
            "They said the package should arrive by Thursday.",
            "It's been a long week, I'm ready for the weekend.",
            "We ran out of coffee again this morning.",
            "That sounds great, count me in!",
        )

        /** [n] round sentences, a different set each time. */
        fun pickRound(n: Int, seed: Long): List<String> = ROUND.shuffled(java.util.Random(seed)).take(n)
    }
}
