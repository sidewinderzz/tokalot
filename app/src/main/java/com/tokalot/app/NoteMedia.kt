package com.tokalot.app

/**
 * The parts of a shared voice note that need no phone: lining Whisper's word timings up with its punctuated text,
 * the stretches playback can skip (silence, "um"), and the prompts and parsing for summaries and the index.
 * Ported from WAtranscribe (condense.py, outline.py, claude_integration.py). Times are in seconds.
 */
object NoteMedia {
    /** One word as shown: its punctuated text and when it was said. */
    data class Word(val text: String, val start: Double, val end: Double)

    /** A stretch of speech as Whisper split it. */
    data class Segment(val start: Double, val end: Double, val text: String)

    /** One line of the index: when the point was made, its topic (may be blank) and the point. */
    data class Point(val time: Double, val topic: String, val text: String)

    private val STRIP = Regex("[^a-z0-9'-]")
    fun bare(word: String) = STRIP.replace(word.lowercase(), "")

    /**
     * The words to show, with times. Whisper's word list has no punctuation and its segments have no word times,
     * so each word of the segment text takes the time of the matching timed word (looking a few ahead, since the two
     * can split numbers or contractions differently). A word with no match sits between its neighbours. With no
     * timed words at all, each segment's time is shared out evenly over its words.
     */
    fun align(segments: List<Segment>, timed: List<Word>): List<Word> {
        val out = ArrayList<Word>()
        var j = 0
        for (seg in segments) {
            val tokens = seg.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) continue
            if (timed.isEmpty()) {
                val step = (seg.end - seg.start).coerceAtLeast(0.0) / tokens.size
                tokens.forEachIndexed { i, t -> out.add(Word(t, seg.start + i * step, seg.start + (i + 1) * step)) }
                continue
            }
            for (t in tokens) {
                val b = bare(t)
                var hit = -1
                if (b.isNotEmpty()) {
                    for (k in j until minOf(j + 4, timed.size)) if (bare(timed[k].text) == b) { hit = k; break }
                }
                if (hit >= 0) {
                    out.add(Word(t, timed[hit].start, timed[hit].end))
                    j = hit + 1
                } else {
                    val from = out.lastOrNull()?.end ?: seg.start
                    val to = timed.getOrNull(j)?.start?.coerceAtLeast(from) ?: maxOf(from, seg.end)
                    out.add(Word(t, from, to))
                }
            }
        }
        return out
    }

    /** The transcript as text, with a new paragraph wherever the speaker paused for [pause] seconds or more. */
    fun text(words: List<Word>, pause: Double = 2.0): String = buildString {
        words.forEachIndexed { i, w ->
            if (i > 0) append(if (w.start - words[i - 1].end >= pause) "\n\n" else " ")
            append(w.text)
        }
    }

    /** Words joined with a paragraph break before each word in [breaks] (read aloud keeps the page's paragraphs). */
    fun text(words: List<Word>, breaks: Set<Int>): String = buildString {
        words.forEachIndexed { i, w ->
            if (i > 0) append(if (i in breaks) "\n\n" else " ")
            append(w.text)
        }
    }

    /** The index of the word playing at [t], or -1 before the first. */
    fun wordAt(words: List<Word>, t: Double): Int {
        var lo = 0
        var hi = words.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (words[mid].start <= t) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        return found
    }

    // ---------- what playback can skip ----------

    /** Sounds that are never a word. */
    private val DISFLUENCIES = setOf(
        "uh", "uhh", "uhhh", "um", "umm", "ummm", "er", "err", "erm", "ah", "ahh",
        "eh", "hm", "hmm", "hmmm", "mm", "mmm", "mhm", "mmhm", "uh-huh", "huh",
    )

    /** Real words that are filler only when set off by a comma or a pause ("I like that" must survive). */
    private val SOFT_FILLERS = setOf(
        "like", "basically", "literally", "actually", "honestly", "obviously",
        "seriously", "anyway", "right", "well", "so",
    )
    private val SOFT_PHRASES = listOf("you" to "know", "i" to "mean", "sort" to "of", "kind" to "of", "you" to "see")

    private const val SET_OFF_PAUSE = 0.18
    /** Gaps shorter than this are the rhythm of speech; cutting them sounds rushed. */
    const val MIN_GAP = 0.45
    /** Left on each side of a cut so a jump never clips the start of a word. */
    private const val PAD = 0.06

    private fun setOff(words: List<Word>, i: Int): Boolean {
        val raw = words[i].text.trim()
        if (raw.isNotEmpty() && raw.last() in ",.!?…;") return true
        val before = if (i > 0) words[i].start - words[i - 1].end else SET_OFF_PAUSE
        val after = if (i + 1 < words.size) words[i + 1].start - words[i].end else SET_OFF_PAUSE
        return before >= SET_OFF_PAUSE || after >= SET_OFF_PAUSE
    }

    fun fillerIndices(words: List<Word>): Set<Int> {
        val found = HashSet<Int>()
        words.forEachIndexed { i, w ->
            val b = bare(w.text)
            if (b in DISFLUENCIES) found.add(i)
            else if (b in SOFT_FILLERS && setOff(words, i)) found.add(i)
        }
        for (i in 0 until words.size - 1) {
            val pair = bare(words[i].text) to bare(words[i + 1].text)
            if (pair in SOFT_PHRASES && (setOff(words, i) || setOff(words, i + 1))) { found.add(i); found.add(i + 1) }
        }
        return found
    }

    /** Sorted, joined where they overlap or touch, and without the negligible ones. */
    fun merge(ranges: List<ClosedFloatingPointRange<Double>>, minLength: Double = 0.08): List<ClosedFloatingPointRange<Double>> {
        val usable = ranges.filter { it.endInclusive - it.start >= minLength }.sortedBy { it.start }
        val out = ArrayList<ClosedFloatingPointRange<Double>>()
        for (r in usable) {
            val last = out.lastOrNull()
            if (last != null && r.start <= last.endInclusive + 0.02) out[out.size - 1] = last.start..maxOf(last.endInclusive, r.endInclusive)
            else out.add(r)
        }
        return out
    }

    /** Stretches with no speech: before the first word, between words, and after the last. */
    fun gapCuts(words: List<Word>, duration: Double = 0.0): List<ClosedFloatingPointRange<Double>> {
        if (words.isEmpty()) return emptyList()
        val cuts = ArrayList<ClosedFloatingPointRange<Double>>()
        if (words[0].start > MIN_GAP) cuts.add(0.0..(words[0].start - PAD))
        for (i in 1 until words.size) {
            if (words[i].start - words[i - 1].end >= MIN_GAP) cuts.add((words[i - 1].end + PAD)..(words[i].start - PAD))
        }
        if (duration > 0 && duration - words.last().end > MIN_GAP) cuts.add((words.last().end + PAD)..duration)
        return merge(cuts)
    }

    // ---------- voice detection, for skipping silence ----------

    /** Each loudness value covers this many seconds of the recording. */
    const val FRAME = 0.02
    /** Kept around speech so a jump never clips a soft start or a trailing word. */
    private const val HANGOVER = 0.25
    /** Stretches without speech shorter than this are left in. */
    const val MIN_SILENCE = 0.6

    /**
     * Which frames hold speech, from their loudness in dB. The noise floor is measured from the recording itself
     * (its quietest stretches), so a steady background (an engine, wind, a fan) counts as silence and only what
     * stands clearly above it counts as speech. Short dips inside speech and the edges around it are kept.
     */
    fun speechFrames(db: FloatArray): BooleanArray {
        val n = db.size
        if (n == 0) return BooleanArray(0)
        val sorted = db.sortedArray()
        val floor = sorted[(n * 0.10).toInt().coerceIn(0, n - 1)]
        val loud = sorted[(n * 0.90).toInt().coerceIn(0, n - 1)]
        // Speech has to clear the floor by a margin that grows with how much louder the loud parts are.
        val threshold = floor + maxOf(6f, (loud - floor) * 0.35f)
        val raw = BooleanArray(n) { db[it] > threshold }
        val out = raw.copyOf()
        val pad = (HANGOVER / FRAME).toInt()
        for (i in 0 until n) if (raw[i]) for (k in maxOf(0, i - pad)..minOf(n - 1, i + pad)) out[k] = true
        return out
    }

    /**
     * The stretches to skip as silence: no speech heard in the audio and no word placed there by the transcript.
     * Requiring both keeps every word even where the word times are off or the detector misses a quiet one.
     */
    fun silenceCuts(speech: BooleanArray, words: List<Word>, duration: Double): List<ClosedFloatingPointRange<Double>> {
        val quiet = ArrayList<ClosedFloatingPointRange<Double>>()
        var i = 0
        while (i < speech.size) {
            if (speech[i]) { i++; continue }
            val start = i
            while (i < speech.size && !speech[i]) i++
            quiet.add(start * FRAME..minOf(i * FRAME, if (duration > 0) duration else i * FRAME))
        }
        val spoken = words.map { maxOf(0.0, it.start - PAD)..(it.end + PAD) }.sortedBy { it.start }
        val cuts = ArrayList<ClosedFloatingPointRange<Double>>()
        for (q in quiet) {
            var from = q.start
            for (w in spoken) {
                if (w.endInclusive <= from) continue
                if (w.start >= q.endInclusive) break
                if (w.start > from) cuts.add(from..w.start)
                from = maxOf(from, w.endInclusive)
            }
            if (from < q.endInclusive) cuts.add(from..q.endInclusive)
        }
        return merge(cuts.filter { it.endInclusive - it.start >= MIN_SILENCE })
    }

    // ---------- even pauses ----------
    // Whisper's word times are loose: a word often runs on into the pause after it, or starts early, so some pauses
    // hide inside words and Skip silence (which never cuts where a word is placed) can't reach them. Here each
    // word is pulled in to where its voice actually is, and the pauses between words are cut down to a natural
    // length. How hard depends on how clean the recording is: gentle on noisy ones, firm on clean ones.

    /** How clean a recording is: how many dB its loud parts stand above its quiet ones. */
    fun clarity(db: FloatArray): Float {
        if (db.isEmpty()) return 0f
        val sorted = db.sortedArray()
        val n = sorted.size
        return sorted[(n * 0.90).toInt().coerceIn(0, n - 1)] - sorted[(n * 0.10).toInt().coerceIn(0, n - 1)]
    }

    /**
     * Frames with any voice in them. A lower bar than [speechFrames] so soft word ends ("s", "f", "th") still
     * count, and only one frame of padding, so the edges of words are found closely.
     */
    fun voiceFrames(db: FloatArray): BooleanArray {
        val n = db.size
        if (n == 0) return BooleanArray(0)
        val sorted = db.sortedArray()
        val floor = sorted[(n * 0.10).toInt().coerceIn(0, n - 1)]
        val loud = sorted[(n * 0.90).toInt().coerceIn(0, n - 1)]
        val threshold = floor + maxOf(4f, (loud - floor) * 0.2f)
        val raw = BooleanArray(n) { db[it] > threshold }
        return BooleanArray(n) { raw[it] || (it > 0 && raw[it - 1]) || (it + 1 < n && raw[it + 1]) }
    }

    /** Kept before the first voiced frame of a word, and after its last, so a word's edges are never clipped. */
    private const val EDGE_BEFORE = 0.04
    private const val EDGE_AFTER = 0.08

    /**
     * Each word pulled in to where its voice is. A word never grows, and one where no voice is found (a quiet
     * speaker) or that would come out very short keeps the times the transcript gave it.
     */
    fun tighten(words: List<Word>, voice: BooleanArray): List<Word> = words.map { w ->
        val a = Math.floor(w.start / FRAME).toInt().coerceAtLeast(0)
        val b = (Math.ceil(w.end / FRAME).toInt() - 1).coerceAtMost(voice.size - 1)
        var first = -1; var last = -1
        for (i in a..b) if (voice[i]) { if (first < 0) first = i; last = i }
        if (first < 0) return@map w
        val s = maxOf(w.start, first * FRAME - EDGE_BEFORE)
        val e = minOf(w.end, (last + 1) * FRAME + EDGE_AFTER)
        if (e - s < 0.08) w else Word(w.text, s, e)
    }

    /** How hard to trim pauses: what's left of a pause after a word, a comma and a sentence, and the shortest jump. */
    data class Trim(val word: Double, val comma: Double, val sentence: Double, val minCut: Double)

    /**
     * From a recording's [clarity]: clean recordings keep short pauses, noisier ones longer ones, and one too noisy
     * to tell voice from background gets null (only the long silences are skipped, as before). [smoothSeek] is
     * false where every jump restarts the player (Linux, Mac), so only longer pauses are worth a jump there.
     */
    fun trimFor(clarity: Float, smoothSeek: Boolean = true): Trim? {
        val minCut = if (smoothSeek) 0.15 else 0.5
        return when {
            clarity >= 25f -> Trim(0.12, 0.25, 0.4, minCut)
            clarity >= 18f -> Trim(0.2, 0.35, 0.5, minCut)
            clarity >= 12f -> Trim(0.3, 0.45, 0.6, minCut)
            else -> null
        }
    }

    private fun pauseAfter(word: String, trim: Trim): Double {
        val last = word.trim().lastOrNull() ?: return trim.word
        return when (last) {
            '.', '!', '?', '…' -> trim.sentence
            ',', ';', ':', '-', '—' -> trim.comma
            else -> trim.word
        }
    }

    /**
     * Cuts that bring each pause between words down to about [trim]'s length, measured from where the voice
     * really stops and starts. Only frames with no voice at all are cut, so a laugh or a word the transcript
     * missed always plays.
     */
    fun pauseCuts(words: List<Word>, voice: BooleanArray, duration: Double, trim: Trim): List<ClosedFloatingPointRange<Double>> {
        if (words.isEmpty() || voice.isEmpty()) return emptyList()
        val tight = tighten(words, voice)
        val cuts = ArrayList<ClosedFloatingPointRange<Double>>()
        fun quiet(from: Double, to: Double) {
            if (to - from < trim.minCut) return
            val end = minOf(Math.floor(to / FRAME).toInt(), voice.size)
            var i = Math.ceil(from / FRAME).toInt().coerceAtLeast(0)
            var run = -1
            while (i <= end) {
                val silent = i < end && !voice[i]
                if (silent && run < 0) run = i
                if (!silent && run >= 0) {
                    if ((i - run) * FRAME >= trim.minCut) cuts.add(run * FRAME..i * FRAME)
                    run = -1
                }
                i++
            }
        }
        quiet(0.0, tight[0].start - 0.15)
        for (i in 0 until tight.size - 1) {
            val keep = pauseAfter(words[i].text, trim)
            quiet(tight[i].end + keep / 2, tight[i + 1].start - keep / 2)
        }
        val total = if (duration > 0) duration else voice.size * FRAME
        quiet(tight.last().end + 0.2, total)
        return merge(cuts, minLength = trim.minCut)
    }

    /**
     * Everything Skip silence jumps over: the long silences, as before, plus the pauses between words evened out
     * when the recording is clean enough to tell where the voice is.
     */
    fun quietCuts(db: FloatArray, words: List<Word>, duration: Double, smoothSeek: Boolean = true): List<ClosedFloatingPointRange<Double>> {
        val long = silenceCuts(speechFrames(db), words, duration)
        val trim = trimFor(clarity(db), smoothSeek) ?: return long
        return merge(long + pauseCuts(words, voiceFrames(db), duration, trim))
    }

    /** Loudness in dB of each [FRAME] of mono 16-bit samples, after a gentle high-pass that drops rumble below speech. */
    fun frameLoudness(samples: ShortArray, count: Int, rate: Int, state: FloatArray, out: MutableList<Float>) {
        // state: [previous input, previous output, running sum of squares, samples in the current frame]
        val per = (rate * FRAME).toInt().coerceAtLeast(1)
        val a = (1.0 / (1.0 + 2 * Math.PI * 150.0 / rate)).toFloat() // one-pole high-pass at about 150 Hz
        var px = state[0]; var py = state[1]; var sum = state[2]; var got = state[3].toInt()
        for (k in 0 until count) {
            val x = samples[k] / 32768f
            val y = a * (py + x - px)
            px = x; py = y
            sum += y * y
            if (++got >= per) {
                out.add((10 * Math.log10((sum / got).toDouble() + 1e-10)).toFloat())
                sum = 0f; got = 0
            }
        }
        state[0] = px; state[1] = py; state[2] = sum; state[3] = got.toFloat()
    }

    fun fillerCuts(words: List<Word>): List<ClosedFloatingPointRange<Double>> =
        merge(fillerIndices(words).sorted().map { maxOf(0.0, words[it].start - 0.02)..(words[it].end + 0.02) }, minLength = 0.03)

    /** Where playback at [t] should jump to, or null when [t] isn't inside a cut. */
    fun skipTo(cuts: List<ClosedFloatingPointRange<Double>>, t: Double): Double? =
        cuts.firstOrNull { t >= it.start && t < it.endInclusive - 0.01 }?.endInclusive

    fun total(cuts: List<ClosedFloatingPointRange<Double>>) = cuts.sumOf { it.endInclusive - it.start }

    // ---------- summaries ----------

    /** Detail level 1 to 5: the instruction, how many bullet points, and the output cap. */
    private val LEVELS = mapOf(
        1 to Triple("Capture only the single most important thing said.", 0, 400),
        2 to Triple("Capture the main points.", 2, 700),
        3 to Triple("Capture the key points and the context needed to act on them.", 4, 1200),
        4 to Triple("Cover all important points, supporting details, and context.", 6, 2000),
        5 to Triple("Cover everything: main points, nuance, context, details, implications.", 9, 3000),
    )
    val LEVEL_NAMES = listOf("One line", "Short", "Medium", "Detailed", "Everything")

    fun summaryMaxTokens(level: Int) = (LEVELS[level] ?: LEVELS.getValue(3)).third

    fun summarySystem(level: Int, voice: Boolean): String {
        val (instruction, bullets, _) = LEVELS[level] ?: LEVELS.getValue(3)
        val shape = if (bullets == 0) "Reply with a single sentence and nothing else."
        else "Reply in this exact shape:\nFirst line: one sentence giving the gist.\n" +
            "Then up to $bullets lines, each starting with '- ', one point per line.\nNo headings, no preamble, no closing remark."
        val what = if (voice) "a voice message" else "a note"
        return "You summarize $what for someone who does not have time to ${if (voice) "listen to" else "read"} it. $instruction\n\n$shape\n\n" +
            "Write plainly, in the third person, and never mention the transcript, the audio, or yourself. " +
            (if (voice) "Transcripts come from speech recognition and may contain misheard words: summarize the evident intent rather than quoting oddities." else "")
    }

    fun summaryUser(text: String) = "Summarize this:\n\n<note>\n$text\n</note>"

    // ---------- the title ----------

    const val TITLE_MAX_TOKENS = 30

    fun titleSystem() = "Write a short title, 3 to 7 words, for this note. Reply with the title only: no quotes, no trailing period."

    fun titleUser(text: String) = "Title this:\n\n<note>\n${text.take(4000)}\n</note>"

    /** The model's reply as a title: its first line, without quotes, a "Title:" label or a closing period, at most 80 characters. Null if nothing's left. */
    fun cleanTitle(raw: String): String? {
        var t = raw.lines().firstOrNull { it.isNotBlank() }?.trim() ?: return null
        t = t.removePrefix("Title:").removePrefix("title:").trim().trim('"', '\'', '“', '”', '‘', '’', '*', '`').trim()
        if (t.endsWith('.') && !t.endsWith("..")) t = t.dropLast(1).trimEnd()
        return t.take(80).trim().takeIf { it.isNotEmpty() }
    }

    // ---------- the index ----------

    const val MAX_POINTS = 40

    const val INDEX_SYSTEM =
        "You index voice messages so someone can see everything in one at a glance and jump to any part of it.\n\n" +
            "You are given the message in numbered segments. Return one line per distinct point, in the order it was said, in exactly this shape:\n\n" +
            "<segment number>|<topic>|<the point>\n\n" +
            "Rules:\n" +
            "- One line per distinct thing said. Never merge two points into one line, and never split one point across two.\n" +
            "- The segment number is where that point starts.\n" +
            "- Topic is one or two words. Repeat it on consecutive lines about the same subject so the run reads as a group.\n" +
            "- Drop the reasons, the background and the retelling. Keep every doubt, condition and qualifier (maybe, if, not sure, unless), because those change what a reply should say.\n" +
            "- Write a question as a question, and an ask as an ask.\n" +
            "- Say it plainly and in the third person. Do not mention the message, the recording or yourself.\n" +
            "- Output nothing but those lines: no preamble, no numbering, no bullets, no closing remark."

    fun indexUser(segments: List<Segment>) =
        "Index this message:\n\n" + segments.mapIndexed { i, s -> "[${i + 1}] ${s.text.trim()}" }.joinToString("\n")

    /** The model's lines as points in time order. A bad line costs only itself; a number out of range is clamped. */
    fun parseIndex(raw: String, segments: List<Segment>): List<Point> {
        if (raw.isBlank() || segments.isEmpty()) return emptyList()
        val points = ArrayList<Point>()
        for (line0 in raw.lines()) {
            val line = line0.trim().trimStart('-', '*', '•', '#').trim()
            if (line.isEmpty() || '|' !in line) continue
            val head = line.substringBefore('|')
            val rest = line.substringAfter('|')
            var topic = rest.substringBefore('|', rest).trim()
            var text = if ('|' in rest) rest.substringAfter('|').trim() else ""
            if (text.isEmpty()) { text = topic; topic = "" }
            if (text.isEmpty()) continue
            val n = head.trim().trim('[', ']').substringBefore('.').trim().toIntOrNull() ?: (points.size + 1)
            points.add(Point(segments[n.coerceIn(1, segments.size) - 1].start, topic, text))
            if (points.size >= MAX_POINTS) break
        }
        return points.sortedBy { it.time }
    }

    // ---------- speed ----------

    /** The speeds the speed wheel offers: 0.5× to 4× in steps of 0.1. */
    val WHEEL_SPEEDS: List<Float> = (5..40).map { it / 10f }

    const val MIN_SPEED = 0.5f
    const val MAX_SPEED = 4f

    /** Auto speed never goes past this, however slow the talking. */
    const val AUTO_MAX = 3f

    /** The paces Auto speed can aim for, in words a minute. 230 is a quick but easy listen. */
    val TARGET_WPM = listOf(180, 200, 230, 260, 300, 350)
    const val DEFAULT_WPM = 230

    /** "1×", "1.5×", "0.8×". */
    fun speedLabel(s: Float): String {
        val r = Math.round(s * 10) / 10f
        return if (r == r.toInt().toFloat()) "${r.toInt()}×" else "$r×"
    }

    /** Roughly how many syllables a word has (groups of vowels, a silent final e left out). At least 1. */
    fun syllables(word: String): Int {
        var w = word.lowercase().filter { it in 'a'..'z' }
        if (w.isEmpty()) return 1
        if (w.length > 2 && w.endsWith("e") && !w.endsWith("le")) w = w.dropLast(1)
        var n = 0
        var inVowel = false
        for (c in w) {
            val v = c in "aeiouy"
            if (v && !inVowel) n++
            inVowel = v
        }
        return n.coerceAtLeast(1)
    }

    /** An average English word has about this many syllables; it turns a syllable rate into words a minute. */
    private const val SYLLABLES_PER_WORD = 1.45

    /**
     * How fast the talking is around [t], in words a minute, over the [window] seconds before it. Counted in
     * syllables (then turned back into words), so long words said slowly count as slow and a string of short
     * words said quickly counts as quick. Only the time spent saying the words counts: gaps between them, and
     * [quiet] stretches inside a word's loose time, are Skip silence's job. Null when there's too little talking there to tell.
     */
    fun paceAt(words: List<Word>, t: Double, window: Double = 4.0, quiet: List<ClosedFloatingPointRange<Double>> = emptyList()): Double? {
        var syl = 0
        var talk = 0.0
        for (w in words) {
            if (w.end < t - window) continue
            if (w.start > t + 0.3) break
            // A word's time minus any pause it swallowed ([quiet], from Skip silence's listening), so a pause
            // hidden inside a word doesn't make the talking look slow.
            var inside = 0.0
            for (q in quiet) {
                if (q.start >= w.end) break
                if (q.endInclusive > w.start) inside += minOf(q.endInclusive, w.end) - maxOf(q.start, w.start)
            }
            val d = (w.end - w.start - inside).coerceIn(0.05, 2.0)
            syl += syllables(w.text)
            talk += d
        }
        if (talk < 1.0 || syl < 3) return null
        return syl / SYLLABLES_PER_WORD / talk * 60
    }

    /**
     * The speed that brings talking at [pace] words a minute up to [target]: never slower than 1× (Auto only
     * speeds up) and never past [AUTO_MAX].
     */
    fun autoSpeed(pace: Double?, target: Int): Float {
        if (pace == null || pace <= 0) return 1f
        return (target / pace).toFloat().coerceIn(1f, AUTO_MAX)
    }

    /**
     * One step from the speed playing now toward [want], [dt] seconds after the last step (about half a second
     * apart works well): it glides there over a second or so instead of jumping, in steps of 0.05×.
     */
    fun glide(now: Float, want: Float, dt: Double): Float {
        val next = now + (want - now) * (dt * 1.2).coerceAtMost(1.0).toFloat()
        return Math.round(next * 20) / 20f
    }

    fun clock(seconds: Double): String {
        val s = seconds.coerceAtLeast(0.0).toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }
}
