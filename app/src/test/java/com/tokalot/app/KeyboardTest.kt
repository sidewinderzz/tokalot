package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.random.Random

/** The keyboard's word list, autocorrect, swipe typing and layout, on the real word list. */
class KeyboardTest {
    companion object {
        /** Loaded once: it's the same file the keyboard reads (the tests run in the app folder). */
        val words: KeyboardWords by lazy {
            fresh()
        }

        /** A list of its own, for tests that add to it or take from it. */
        fun fresh(): KeyboardWords = GZIPInputStream(File("src/main/assets/keyboard/en_US.txt.gz").inputStream()).bufferedReader().use {
            KeyboardWords.load(it, File("src/main/assets/keyboard/en_US_extra.txt").bufferedReader(), File("src/main/assets/keyboard/en_US_chat.txt").bufferedReader())
        }.also { w ->
            GZIPInputStream(File("src/main/assets/keyboard/en_US_pairs.txt.gz").inputStream()).bufferedReader().use { w.addPairs(it) }
        }
    }

    private fun fixed(typed: String, prev: String? = null, history: TypingHistory? = null) =
        Autocorrect(words, history).suggest(typed, prev).correction

    @Test fun everydayPairsFillTheBar() {
        val ac = Autocorrect(words)
        assertTrue(ac.predict("thank", 3).contains("you"))
        assertTrue(ac.predict("how", 3).containsAll(listOf("to", "many")))
        assertTrue(ac.predict("see", 3).contains("you"))
    }

    @Test fun twoWordsOfContextChangeTheBar() {
        val ac = Autocorrect(words)
        // "you" alone offers "are/can/know"-type words; after "thank" it is "for/very/so".
        assertTrue(ac.predict("you", 3, "thank").containsAll(listOf("for", "very")))
        assertTrue(ac.predict("you", 3, "thank") != ac.predict("you", 3))
    }

    @Test fun wordListLoads() {
        assertTrue(words.size > 150_000)
        assertTrue(words.probOf("the") > 200)
        assertTrue(words.probOf("window") > 0)
        // Texting words were added to the list; nothing trade-specific (it's a public app).
        assertTrue(words.probOf("lol") > 100)
        assertTrue(words.next("thank")!!.contains("you"))
    }

    @Test fun commonTyposAreFixed() {
        assertEquals("the", fixed("teh"))
        assertEquals("hello", fixed("helo"))
        assertEquals("don't", fixed("dont"))
        assertEquals("I'm", fixed("im"))
        assertEquals("I", fixed("i"))
        assertEquals("receive", fixed("recieve"))
        assertEquals("monitor", fixed("monitr"))
        assertEquals("definitely", fixed("definately"))
        assertEquals("Wednesday", fixed("wenesday"))
        assertEquals("Toyota", fixed("toyota"))
    }

    @Test fun realWordsAndSlangAreLeftAlone() {
        for (w in listOf("its", "were", "nut", "lol", "ok", "thx")) assertNull(w, fixed(w))
        // Numbers, addresses and shouting aren't touched.
        assertNull(fixed("4wd"))
        assertNull(fixed("www.example.com"))
        assertNull(fixed("STOP"))
    }

    @Test fun runTogetherWordsAreSplit() {
        assertEquals("of the", fixed("ofthe"))
        assertEquals("in the", fixed("inthe"))
        assertEquals("going to", fixed("goingto"))
        assertEquals("have to", fixed("haveto"))
        // Compounds and names stay as typed: only common pairs are split.
        assertNull(fixed("squarespace"))
        assertNull(fixed("redis"))
        assertEquals("a lot", fixed("alot"))
        // An ordinary typo is still a typo, not two words.
        assertEquals("because", fixed("becuase"))
        assertEquals("hello", fixed("helo"))
    }

    @Test fun aLongTypoWithOneReadingIsFixed() {
        // Two slips in a long word, with nothing else near.
        assertEquals("different", fixed("dofferemt"))
        assertEquals("important", fixed("impirtsnt"))
        // Long words the list doesn't know, with no clear reading, stay as typed.
        for (w in listOf("kubectl", "zustandjs", "prettierrc")) assertNull(w, fixed(w))
    }

    @Test fun aBottomRowLetterTypedForTheSpace() {
        for ((typed, want) in listOf("needbmore" to "need more", "backnagain" to "back again", "thinknabout" to "think about"))
            assertEquals(typed, want, fixed(typed))
        for (w in listOf("carbon", "cabinet")) assertNull(w, fixed(w))
    }

    @Test fun namesAndAbbreviationsDontBeatCommonWords() {
        assertEquals("and", fixed("nad"))
        assertEquals("much", fixed("mich"))
        assertEquals("names", fixed("mames"))
        // A name is still right when nothing ordinary is close.
        assertEquals("Toyota", fixed("toyota"))
    }

    @Test fun textingWordsAndMisspellings() {
        for (w in listOf("ur", "prolly", "omw", "tonite", "yea")) assertNull(w, fixed(w))
        assertEquals("definitely", fixed("definatly"))
        assertEquals("separate", fixed("seperate"))
        // A real sentence from 1.56, where nothing was fixed because the word list never loaded.
        assertEquals("the", fixed("theb"))
        assertEquals("supposed", fixed("supoosed"))
        assertEquals("I", fixed("i"))
    }

    @Test fun newWordsAreLeftAlone() {
        // A word the list doesn't know stays as typed unless a correction is close and likely.
        for (w in listOf("kotlin", "venmo", "nginx", "supabase", "tokalot", "gradle", "async", "webhook", "lyft", "rizz")) assertNull(w, fixed(w))
        // A name doesn't beat a close everyday word.
        assertEquals("chain", fixed("chaim"))
        assertEquals("human", fixed("hunan"))
    }

    @Test fun contextHelps() {
        assertNull(fixed("goin", prev = "I'm"))  // dropped g typed on purpose stays (casual English)
    }

    @Test fun capitalsAreKept() {
        assertEquals("The", fixed("Teh"))
    }

    @Test fun aWordUsedTwiceIsNoLongerCorrected() {
        val h = TypingHistory()
        h.used("zibblet", null); h.used("zibblet", null)
        assertNull(fixed("zibblet", history = h))
        assertTrue(KeyboardLearn.worth("zibblet", words))
        assertFalse(KeyboardLearn.worth("window", words))
        assertFalse(KeyboardLearn.worth("4wd", words))
    }

    @Test fun suggestionBar() {
        val ac = Autocorrect(words)
        val r = ac.suggest("teh", null)
        // What was typed, the correction (picked, so bold), and one more.
        assertEquals("teh", r.shown[0])
        assertEquals("the", r.shown[r.pick])
        val known = ac.suggest("tract", null)
        assertTrue(known.known)
        assertEquals(-1, known.pick)
        assertTrue(ac.predict("thank", 3).contains("you"))
    }

    @Test fun userWordsBecomeKnown() {
        val w = GZIPInputStream(File("src/main/assets/keyboard/en_US.txt.gz").inputStream()).bufferedReader().use { KeyboardWords.load(it, File("src/main/assets/keyboard/en_US_extra.txt").bufferedReader()) }
        w.addUserWords(listOf("Marisolz"))
        assertNull(Autocorrect(w).suggest("Marisolz", null).correction)
        assertEquals("Marisolz", Autocorrect(w).suggest("marisolz", null).correction)
    }

    @Test fun pausingOnALetterPutsItInTheWord() {
        val g = Glide(words)
        val kw = 100f; val kh = 135f
        val centers = Qwerty.centers.mapValues { floatArrayOf(it.value[0] * kw, it.value[1] * kh) }
        g.setLayout(centers, kw, kh)
        // "pot", "pit" and "put" are the same straight line from p to t: only a pause says which.
        fun swipe(pauseOn: Char): String {
            val from = centers.getValue('p'); val to = centers.getValue('t'); val stop = centers.getValue(pauseOn)[0]
            var time = 0L; var stopped = false
            g.start(from[0], from[1], time)
            for (i in 1..40) {
                val x = from[0] + (to[0] - from[0]) * i / 40
                time += 10
                if (!stopped && x <= stop) { g.add(stop, from[1], time); time += 400; stopped = true }
                else g.add(x, from[1], time)
            }
            return g.words(1, null).first()
        }
        assertEquals("pot", swipe('o'))
        assertEquals("pit", swipe('i'))
        assertEquals("put", swipe('u'))
    }

    @Test fun swipeFollowsTheKeysWhenTheyMove() {
        fun at(kw: Float, kh: Float) = Qwerty.centers.mapValues { floatArrayOf(it.value[0] * kw, it.value[1] * kh) }
        fun swipe(g: Glide, word: String, keys: Map<Char, FloatArray>): List<Pair<String, Float>> {
            val p = word.map { keys.getValue(it) }
            g.start(p[0][0], p[0][1])
            for (i in 1 until p.size) for (s in 1..10) g.add(p[i - 1][0] + (p[i][0] - p[i - 1][0]) * s / 10, p[i - 1][1] + (p[i][1] - p[i - 1][1]) * s / 10)
            return g.candidates(5, null).map { it.form to it.score }
        }
        // One that has been through other sizes and the same size again reads a swipe exactly as a new one does.
        val used = Glide(words)
        for ((kw, kh) in listOf(100f to 135f, 100f to 135f, 82f to 135f, 100f to 120f, 100f to 135f)) {
            used.setLayout(at(kw, kh), kw, kh)
            val fresh = Glide(words).also { it.setLayout(at(kw, kh), kw, kh) }
            for (w in listOf("window", "because", "morning")) assertEquals(swipe(fresh, w, at(kw, kh)), swipe(used, w, at(kw, kh)))
        }
        // A word added later is found once the words are refreshed, with the keys where they were.
        val own = GZIPInputStream(File("src/main/assets/keyboard/en_US.txt.gz").inputStream()).bufferedReader().use { KeyboardWords.load(it, File("src/main/assets/keyboard/en_US_extra.txt").bufferedReader()) }
        val g = Glide(own).also { it.setLayout(at(100f, 135f), 100f, 135f) }
        swipe(g, "window", at(100f, 135f))
        own.addUserWords(listOf("Marisolz")); g.refreshWords()
        g.setLayout(at(100f, 135f), 100f, 135f)
        assertEquals("Marisolz", swipe(g, "marisolz", at(100f, 135f)).first().first)
        own.remove("Marisolz"); g.refreshWords()
        assertTrue(swipe(g, "marisolz", at(100f, 135f)).none { it.first == "Marisolz" })
    }

    @Test fun swipeFindsTheWord() {
        val g = Glide(words)
        val kw = 100f; val kh = 135f
        val centers = Qwerty.centers.mapValues { floatArrayOf(it.value[0] * kw, it.value[1] * kh) }
        g.setLayout(centers, kw, kh)
        val rnd = Random(4)
        val list = listOf("hello", "the", "window", "going", "because", "house", "thanks", "tomorrow", "weather", "field",
            "would", "could", "think", "truck", "coffee", "morning", "sounds", "great", "parts", "running")
        var right = 0
        for (word in list) {
            val pts = ArrayList<Pair<Float, Float>>()
            val keys = word.map { c -> centers.getValue(c).let { floatArrayOf(it[0] + rnd.nextFloat() * 50 - 25, it[1] + rnd.nextFloat() * 50 - 25) } }
            for (i in 0 until keys.size - 1) {
                val a = keys[i]; val b = keys[i + 1]
                val steps = maxOf(2, (kotlin.math.hypot(b[0] - a[0], b[1] - a[1]) / 15).toInt())
                for (s in 0 until steps) {
                    val t = s.toFloat() / steps
                    pts += (a[0] + (b[0] - a[0]) * t) to (a[1] + (b[1] - a[1]) * t)
                }
            }
            pts += keys.last()[0] to keys.last()[1]
            g.start(pts[0].first, pts[0].second)
            pts.drop(1).forEach { g.add(it.first, it.second) }
            if (g.words(4, null).firstOrNull()?.lowercase() == word) right++
        }
        assertTrue("$right of ${list.size}", right >= list.size - 2)
    }

    @Test fun layoutMatchesTheTouchModel() {
        val page = Layouts.letters(numberRow = false, symbolHints = true)
        page.layout(1080f, 150f, 10f)
        val c = page.letterCenters()
        // Key widths and rows, the same frame as Qwerty.centers: q is half a key in, a is one key in, a row down.
        assertEquals(0.5f, c.getValue('q')[0], 0.01f)
        assertEquals(0f, c.getValue('q')[1], 0.01f)
        assertEquals(1.0f, c.getValue('a')[0], 0.01f)
        assertEquals(1f, c.getValue('a')[1], 0.01f)
        assertEquals(2.0f, c.getValue('z')[0], 0.01f)
        // Every touch lands on a key: the gaps and the indented row's ends belong to their neighbours.
        assertEquals('a'.code, page.keyAt(1f, 150f + 75f)?.code)
        assertEquals('l'.code, page.keyAt(1079f, 150f + 75f)?.code)
        assertEquals(KeyCode.SPACE, page.keyAt(540f, 3 * 150f + 75f)?.code)
        // The thin margin under the space bar still types a space; above the keys is nothing.
        assertEquals(KeyCode.SPACE, page.keyAt(540f, page.height + 1f)?.code)
        assertNull(page.keyAt(540f, -1f))
        // The number row puts the letters a row lower, but their centres stay in the same frame.
        val withNumbers = Layouts.letters(numberRow = true, symbolHints = true)
        withNumbers.layout(1080f, 150f, 10f)
        assertEquals(0f, withNumbers.letterCenters().getValue('q')[1], 0.01f)
        // The number row is shorter than a letter row, and touches still land on the right row.
        assertEquals(150f * (3 + Layouts.SPACE_ROW + Layouts.NUMBER_ROW), withNumbers.height, 0.01f)
        assertEquals('1'.code, withNumbers.keyAt(5f, 150f * Layouts.NUMBER_ROW - 1f)?.code)
        assertEquals('q'.code, withNumbers.keyAt(5f, 150f * Layouts.NUMBER_ROW + 1f)?.code)
        assertEquals(150f * Layouts.NUMBER_ROW, withNumbers.lettersTop, 0.01f)
    }

    @Test fun spaceBarReachesUpWhileTyping() {
        val page = Layouts.letters(numberRow = false, symbolHints = true)
        page.layout(1080f, 150f, 10f)
        val space = page.keys.first { it.code == KeyCode.SPACE }
        val b = page.keys.first { it.code == 'b'.code }
        // The space bar row is a little taller than a letter row.
        assertEquals(150f * (3 + Layouts.SPACE_ROW), page.height, 0.01f)
        assertTrue(space.h > b.h)
        val x = b.cx
        assertTrue(x >= space.hitLeft && x < space.hitRight)
        // The bottom of b, just above space: b with no reach, space while a word is being typed.
        val low = 3 * 150f - 150f * 0.15f
        assertEquals('b'.code, page.keyAt(x, low)?.code)
        assertEquals(KeyCode.SPACE, page.keyAt(x, low, Layouts.SPACE_REACH)?.code)
        // Right after a space only the very edge goes to space; the middle of b is always b.
        assertEquals('b'.code, page.keyAt(x, low, Layouts.SPACE_REACH_IDLE)?.code)
        assertEquals('b'.code, page.keyAt(x, b.cy, Layouts.SPACE_REACH)?.code)
        // Only over the space bar: shift and delete keep their whole touch area, as does z beside the comma.
        assertEquals(KeyCode.SHIFT, page.keyAt(5f, low, Layouts.SPACE_REACH)?.code)
        assertEquals(KeyCode.DELETE, page.keyAt(1075f, low, Layouts.SPACE_REACH)?.code)
        // The number pad has no space bar, so nothing changes there.
        val pad = Layouts.numbers(phone = false)
        pad.layout(1080f, 150f, 10f)
        assertEquals('8'.code, pad.keyAt(400f, 3 * 150f - 5f, Layouts.SPACE_REACH)?.code)
    }

    @Test fun toolbar() {
        val t = KeyboardToolbar
        assertEquals(t.DEFAULT, t.parse(null))
        // Unknown names dropped, duplicates once, and the mic is always there.
        assertEquals(listOf("clipboard", "fix", "mic"), t.parse("clipboard,bogus,fix,clipboard"))
        assertEquals(listOf("mic", "fix", "clipboard"), t.move(t.DEFAULT, "mic", -5))
        assertEquals(t.DEFAULT, t.remove(t.DEFAULT, "mic"))
        assertEquals(listOf("fix", "mic"), t.remove(t.DEFAULT, "clipboard"))
        assertEquals(t.DEFAULT + "emoji", t.add(t.DEFAULT, "emoji"))
        assertTrue(t.valid("mic") && !t.valid("fix") && !t.valid("mic,mic"))
        // Clipboard sits in the middle by default, with the mic on the right beside suggestions.
        assertEquals(1, t.DEFAULT.indexOf("clipboard"))
        assertFalse(t.micOnLeft(t.DEFAULT))
        assertTrue(t.micOnLeft(listOf("mic", "fix", "clipboard")))
    }

    @Test fun typingHistoryRoundTrips() {
        val h = TypingHistory()
        h.used("ice", null); h.used("cream", "ice"); h.used("cream", "ice"); h.used("cream", "ice")
        val back = TypingHistory.parse(h.serialize())
        assertEquals(3, back.count("cream"))
        assertEquals(3, back.pairCount("ice", "cream"))
        assertEquals(listOf("cream"), back.after("ice", 3))
        back.forget("cream")
        assertEquals(0, back.count("cream"))
    }

    @Test fun emoji() {
        val e = File("src/main/assets/keyboard/emoji.txt").bufferedReader().use { EmojiData.load(it) }
        assertTrue(e.groups.size >= 8)
        assertTrue(e.groups.sumOf { it.emoji.size } > 1500)
        assertEquals("👍🏽", EmojiData.withTone("👍", 3))
        assertEquals("🧑🏽‍🌾", EmojiData.withTone("🧑‍🌾", 3))
        assertEquals("👍", EmojiData.withTone("👍", 0))
        assertTrue(e.search("rocket").any { it.text == "🚀" })
        assertTrue(e.search("thumbs up").any { it.text == "👍" })
        assertTrue(e.groups.flatMap { it.emoji }.any { it.text == "#️⃣" })
    }

    @Test fun cursorStepsOverWholeCharacters() {
        val family = "👨‍👩‍👧"
        val text = "a${family}b🇺🇸c👍🏽de\u0301f"
        // Right from the start: a, the family, b, the flag, c, the thumb with its skin tone, d, é (e + accent), f.
        val stops = ArrayList<Int>()
        var pos = 0
        while (true) { val next = TextSteps.move(text, pos, 1); if (next == pos) break; stops += next; pos = next }
        assertEquals(listOf(1, 1 + family.length, 2 + family.length, 6 + family.length, 7 + family.length,
            11 + family.length, 12 + family.length, 14 + family.length, 15 + family.length), stops)
        // Back again lands on the same places, and several steps at once is the same as one at a time.
        assertEquals(1 + family.length, TextSteps.move(text, 6 + family.length, -2))
        assertEquals(0, TextSteps.move(text, 3, -5))
        assertEquals(text.length, TextSteps.move(text, text.length, 3))
        // A position inside an emoji moves to its edge, never further inside.
        assertEquals(1 + family.length, TextSteps.move(text, 2, 1))
    }

    @Test fun heldBackspaceSpeedsUp() {
        // Steady for the first second or so, then quicker the longer it's held, and never past the fast rate.
        assertEquals(TextSteps.REPEAT_SLOW, TextSteps.repeatDelay(400))
        assertEquals(TextSteps.REPEAT_SLOW, TextSteps.repeatDelay(TextSteps.REPEAT_RAMP_FROM))
        var last = TextSteps.REPEAT_SLOW
        for (t in TextSteps.REPEAT_RAMP_FROM..TextSteps.REPEAT_RAMP_TO step 100) {
            val d = TextSteps.repeatDelay(t)
            assertTrue(d <= last)
            last = d
        }
        assertTrue(TextSteps.repeatDelay(2100) < TextSteps.REPEAT_SLOW)
        assertEquals(TextSteps.REPEAT_FAST, TextSteps.repeatDelay(TextSteps.REPEAT_RAMP_TO))
        assertEquals(TextSteps.REPEAT_FAST, TextSteps.repeatDelay(60_000))
    }

    @Test fun deleteSlideWords() {
        assertEquals("kitchen ".length, TextSteps.wordsBack("the kitchen ", 1))
        assertEquals("the kitchen ".length, TextSteps.wordsBack("the kitchen ", 2))
        assertEquals("kitchen".length, TextSteps.wordsBack("the kitchen", 1))
        // Punctuation and emoji go as a word of their own, and an emoji is never cut in half.
        assertEquals("!!".length, TextSteps.wordsBack("done!!", 1))
        assertEquals("👍🏽 ".length, TextSteps.wordsBack("done 👍🏽 ", 1))
        assertEquals("don't".length, TextSteps.wordsBack("I don't", 1))
        assertEquals("I don't".length, TextSteps.wordsBack("I don't", 5))
        assertEquals(0, TextSteps.wordsBack("day", 0))
    }

    @Test fun clipboardList() {
        val h = ClipHistory()
        val hour = ClipHistory.KEEP_MS
        h.add("first", 0)
        h.add("second", 1000)
        h.add("first", 2000) // copied again: back to the top, not twice
        assertEquals(listOf("first", "second"), h.items.map { it.text })
        h.pin("second", true)
        h.prune(hour + 2001)
        // Unpinned items go after an hour; pinned ones stay.
        assertEquals(listOf("second"), h.items.map { it.text })
        repeat(ClipHistory.MAX + 5) { h.add("item $it", hour + 3000L + it) }
        assertEquals(ClipHistory.MAX + 1, h.items.size)
        assertTrue(h.items.any { it.text == "second" && it.pinned })
        assertFalse(h.add("   ", 0))
        // Fresh only for a short while after copying.
        val now = hour + 3000L + ClipHistory.MAX + 4
        assertEquals("item ${ClipHistory.MAX + 4}", h.fresh(now)?.text)
        assertNull(h.fresh(now + ClipHistory.FRESH_MS + 1))
        val back = ClipHistory.parse(h.serialize())
        assertEquals(h.items.map { it.text to it.pinned }, back.items.map { it.text to it.pinned })
        back.clear()
        assertEquals(listOf("second"), back.items.map { it.text })
    }

    @Test fun clipboardChips() {
        assertEquals(listOf("https://example.com/parts"), ClipHistory.smart("https://example.com/parts"))
        assertEquals(listOf("https://example.com/parts", "Parts are at https://example.com/parts."),
            ClipHistory.smart("Parts are at https://example.com/parts."))
        assertEquals(listOf("sam@example.com", "(555) 123-4567", "Call (555) 123-4567 or mail sam@example.com"),
            ClipHistory.smart("Call (555) 123-4567 or mail sam@example.com"))
        // Plain numbers and dates aren't phone numbers.
        assertEquals(listOf("Box count 240 on 10/20"), ClipHistory.smart("Box count 240 on 10/20"))
    }

    @Test fun codesFromTexts() {
        assertEquals("123456", CodeFinder.find("Your Google verification code is 123456"))
        assertEquals("482913", CodeFinder.find("G-482913 is your Google verification code."))
        assertEquals("7731", CodeFinder.find("Use 7731 to log in to Example Cloud"))
        assertEquals("123456", CodeFinder.find("Your one-time passcode: 123 456. Don't share it."))
        assertEquals("90210", CodeFinder.find("Chase: 90210 is your security code. Expires in 10 min"))
        // Messages that don't talk about a code, and numbers that aren't one, are left alone.
        assertNull(CodeFinder.find("Meet at 1234 Main St at 5"))
        assertNull(CodeFinder.find("Your order total is $1234.56, code-free shipping"))
        assertNull(CodeFinder.find("Your code expires in 2026"))
        assertNull(CodeFinder.find(null))
        // Emails, as their notification shows them (sender, subject, the start of the email).
        assertEquals("482913", CodeFinder.find("Microsoft account team Your single-use code Your single-use code is: 482913 If you didn't request a code, ignore this email."))
        assertEquals("731942", CodeFinder.find("GitHub [GitHub] Please verify your device A sign in attempt requires further verification. Verification code: 731942"))
        assertEquals("559201", CodeFinder.find("Amazon Sign-in attempt To finish signing in, enter the code below. 559201 This code will expire in 10 minutes."))
        // An account or order number near a sign-in word is not a code.
        assertNull(CodeFinder.find("Your statement is ready. Account ending 4821. Log in to view."))
        assertNull(CodeFinder.find("Order # 5532 shipped. Sign in to track it."))
        assertEquals("660412", CodeFinder.find("Card ending in 4821: your verification code is 660412"))
    }

    // ---- the 2026-11 autocorrect review

    private fun ac() = Autocorrect(words)

    @Test fun realWordsAreNeverForceSwapped() {
        for (w in listOf("mow", "cam", "bot", "hum", "sill", "goo", "foe", "moat")) assertNull(w, fixed(w))
        // The same list still fixes what isn't a word.
        assertEquals("I'm", fixed("im"))
        assertEquals("don't", fixed("dont"))
    }

    @Test fun newWordsAndTextingWordsStay() {
        for (w in listOf("numpy", "yaml", "postgres", "airtag", "icloud", "jk", "tmoro", "ily", "gtg", "ofc", "tryna", "finna", "bruh", "sus")) assertNull(w, fixed(w))
        // Rude shorthand is taken as typed but never offered.
        assertNull(fixed("idgaf"))
        assertFalse("idgaf" in ac().suggest("idga", null).shown)
    }

    @Test fun aCapitalTheKeyboardAddedIsNotAName() {
        fun start(typed: String) = ac().suggest(typed, null, autoCap = true).correction
        assertEquals("Much", start("Mich"))
        assertEquals("And", start("Nad"))
        assertEquals("The", start("Teh"))
        assertNull(start("Friend's"))
        // Typed with shift, the capital is the user's: a name stays a name.
        assertNull(ac().suggest("Mich", null).correction)
    }

    @Test fun capsLockWordsAreFixedAndStayInCapitals() {
        fun locked(typed: String) = ac().suggest(typed, null, capsLock = true).correction
        assertEquals("THANKS", locked("THANKD"))
        assertEquals("HELLO", locked("HELO"))
        assertNull(locked("SSD"))
        assertNull(locked("STOP"))
        // Capitals typed one at a time are left alone.
        assertNull(fixed("THANKD"))
    }

    @Test fun farKeysCostMoreThanNeighbours() {
        assertEquals("What", ac().suggest("Qhat", null, autoCap = true).correction)
        assertEquals("lock", fixed("lovk"))
    }

    @Test fun missedSpacesWithIAndA() {
        assertEquals("I can", fixed("ican"))
        assertEquals("I don't", fixed("idont"))
        assertEquals("and I", fixed("andi"))
        assertEquals("in fact", fixed("infact"))
        assertEquals("thank you", fixed("thankyou"))
        assertEquals("do you", fixed("doyou"))
        // A slip onto the next key is still one word.
        assertEquals("arrive", fixed("areive"))
        assertEquals("soon", fixed("doon"))
    }

    @Test fun hyphensAndApostrophesThatWereTypedStay() {
        for (w in listOf("re-enter", "set-up", "touch-up", "drop-off", "time's", "minute's")) assertNull(w, fixed(w))
    }

    @Test fun contextLooksTwoWordsBack() {
        assertEquals("way", fixed("wat", "my"))
        val h = TypingHistory()
        repeat(2) { h.used("pick", null); h.used("up", "pick"); h.used("milk", "up", "pick") }
        assertEquals(2, h.tripleCount("pick", "up", "milk"))
        val back = TypingHistory.parse(h.serialize())
        assertEquals(2, back.tripleCount("pick", "up", "milk"))
        assertEquals("milk", Autocorrect(words, back).suggest("mikk", "up", prev2 = "pick").correction)
        // An undone correction is taken back out.
        back.unused("milk", "up", "pick"); back.unused("milk", "up", "pick")
        assertEquals(0, back.count("milk"))
        assertEquals(0, back.pairCount("up", "milk"))
        assertEquals(0, back.tripleCount("pick", "up", "milk"))
    }

    @Test fun wordsCanBeRemovedAndHidden() {
        val list = fresh()
        list.addUserWords(listOf("zibblet"), KeyboardWords.LEARNED_PROB)
        assertEquals(KeyboardWords.LEARNED_PROB, list.probOf("zibblet"))
        assertTrue(list.remove("zibblet"))
        assertTrue(list.probOf("zibblet") < 0)
        assertFalse(list.remove("zibblet"))
        // A hidden word is still a word when typed, but is never offered or corrected to.
        val a = Autocorrect(list)
        assertEquals("hello", a.suggest("helo", null).correction)
        list.hide("Hello")
        assertTrue(a.suggest("helo", null).correction != "hello")
        assertNull(a.suggest("hello", null).correction)
        assertFalse("hello" in a.suggest("hell", null).shown)
        list.unhide("hello")
        assertEquals("hello", a.suggest("helo", null).correction)
    }

    @Test fun commonNextWordsComeFromTheHandKeptList() {
        assertTrue(words.next("my")!!.take(3).contains("way"))
        assertTrue(words.next("I")!!.contains("can"))
        assertTrue(ac().predict("thank", 3).first() == "you")
    }

    // ---- learning: slowly, and never from a slip or an undo

    @Test fun aNewWordIsLearnedAfterThreeUsesOnTwoDays() {
        var day = 100L
        val log = LearnLog { day }
        assertFalse(log.used("zibblet"))
        assertFalse(log.used("zibblet"))
        // Three uses in one day are one busy afternoon, not a habit.
        assertFalse(log.used("zibblet"))
        day = 101
        assertTrue(log.used("zibblet"))
        // Learned, it has left the log.
        assertEquals(0, log.uses("zibblet"))
        // A word not typed again for a month starts over.
        log.used("quorble"); log.used("quorble")
        day = 101 + LearnLog.EXPIRE_DAYS + 1
        assertFalse(log.used("quorble"))
        assertEquals(1, log.uses("quorble"))
    }

    @Test fun theLearnLogSurvivesBeingSaved() {
        var day = 7L
        val log = LearnLog { day }
        log.used("zibblet"); log.undid("thr"); log.undid("thr")
        log.fixed("wrold", "world", LearnLog.EDIT_POINTS); log.fixed("wrold", "world", LearnLog.EDIT_POINTS)
        val back = LearnLog.parse(log.serialize()).also { it.today = { day } }
        assertEquals(1, back.uses("zibblet"))
        assertTrue(back.keeps("thr"))
        assertEquals("world", back.fixFor("wrold"))
        assertFalse(back.changed)
    }

    @Test fun aSlipNearARealWordDoesNotCountAsANewWord() {
        val a = ac()
        // Autocorrect isn't sure enough to change these, but each is one slip from a real word.
        for (typo in listOf("thyrsday", "sarurday", "ffiday")) {
            val r = a.suggest(typo, null)
            assertFalse("$typo counted", KeyboardLearn.counts(typo, r.nearest))
        }
        // Nothing is near these: new words.
        for (word in listOf("zibblet", "quorble")) assertTrue(word, KeyboardLearn.counts(word, a.suggest(word, null).nearest))
        // Short words are never learned by themselves, near a word or not.
        assertFalse(KeyboardLearn.counts("zq", Float.POSITIVE_INFINITY))
        assertFalse(KeyboardLearn.counts("zqx", Float.POSITIVE_INFINITY))
    }

    @Test fun aCorrectionUndoneTwiceIsNoLongerMade() {
        val log = LearnLog { 1L }
        val a = ac().also { it.keep = { t -> log.keeps(t) } }
        assertEquals("hello", a.suggest("hwllo", null).correction)
        log.undid("hwllo")
        assertEquals("hello", a.suggest("hwllo", null).correction)
        log.undid("Hwllo")
        assertNull(a.suggest("hwllo", null).correction)
        // Taking an undo back makes it one again.
        log.redid("hwllo")
        assertEquals("hello", a.suggest("hwllo", null).correction)
    }

    @Test fun theUsersOwnFixIsMadeForThem() {
        val log = LearnLog { 1L }
        val a = ac().also { it.ownFix = { t -> log.fixFor(t) } }
        assertNull(a.suggest("tmoro", null).correction)
        // Picked from the bar: three times.
        repeat(2) { log.fixed("tmoro", "tomorrow", LearnLog.PICK_POINTS) }
        assertNull(a.suggest("tmoro", null).correction)
        log.fixed("tmoro", "tomorrow", LearnLog.PICK_POINTS)
        assertEquals("tomorrow", a.suggest("tmoro", null).correction)
        assertEquals("Tomorrow", a.suggest("Tmoro", null).correction)
        // Changed by hand: twice. And a typo being fixed is no longer on its way to the dictionary.
        log.used("wroldy")
        log.fixed("wroldy", "world", LearnLog.EDIT_POINTS)
        assertEquals(0, log.uses("wroldy"))
        log.fixed("wroldy", "world", LearnLog.EDIT_POINTS)
        assertEquals("world", a.suggest("wroldy", null).correction)
        // Changing it to something else starts again.
        log.fixed("wroldy", "wordy", LearnLog.EDIT_POINTS)
        assertTrue(a.suggest("wroldy", null).correction != "wordy")
        // Undoing the keyboard's fix twice stops it.
        log.undid("tmoro"); log.undid("tmoro")
        assertNull(log.fixFor("tmoro"))
        // A real word is never swapped this way.
        log.fixed("mow", "now", LearnLog.EDIT_POINTS); log.fixed("mow", "now", LearnLog.EDIT_POINTS)
        assertNull(a.suggest("mow", null).correction)
    }

    @Test fun closeWordsAreSlipsOfEachOther() {
        assertTrue(LearnLog.close("wrold", "world"))
        assertTrue(LearnLog.close("Thier", "their"))
        assertFalse(LearnLog.close("cat", "dog"))
        assertFalse(LearnLog.close("hello", "hello"))
        assertFalse(LearnLog.close("hi", "tomorrow"))
    }

    @Test fun typedWordsComeLastInTheSpeechHint() {
        val words = listOf("Kowalski", "zibblet", "Nguyen", "quorble")
        assertEquals("quorble, Nguyen, zibblet, Kowalski", Dictation.hintWords(words, emptySet()))
        assertEquals("Nguyen, Kowalski, quorble, zibblet", Dictation.hintWords(words, setOf("zibblet", "quorble")))
        // With no room left, it's the typed words that are dropped.
        val many = (1..80).map { "Handword$it" } + (1..80).map { "typedword$it" }
        val hint = Dictation.hintWords(many, many.filter { it.startsWith("typed") }.toSet())
        assertTrue(hint.length <= 600)
        assertTrue(hint.startsWith("Handword80, "))
        assertFalse(hint.contains("typedword"))
    }

    @Test fun clearingTheLearnLogForgetsEverything() {
        val log = LearnLog { 1L }
        log.used("zibblet"); log.undid("hwllo"); log.undid("hwllo")
        repeat(2) { log.fixed("wrold", "world", LearnLog.EDIT_POINTS) }
        log.clear()
        assertEquals(0, log.uses("zibblet"))
        assertFalse(log.keeps("hwllo"))
        assertNull(log.fixFor("wrold"))
        assertEquals("", log.serialize())
    }

    @Test fun aLowTapOnALetterThatCarriesTheWordOnIsThatLetter() {
        // "sou" + n is "sound(s)": the space bar's reach gives the letter back.
        assertTrue(KeyboardLearn.letterMeant("sou", 'n', words))
        assertTrue(KeyboardLearn.letterMeant("Sou", 'n', words))
        assertTrue(KeyboardLearn.letterMeant("tha", 'n', words))
        // A finished common word, or a letter that leads nowhere: still the space bar.
        assertFalse(KeyboardLearn.letterMeant("the", 'n', words))
        assertFalse(KeyboardLearn.letterMeant("good", 'b', words))
        assertFalse(KeyboardLearn.letterMeant("hello", 'v', words))
        assertFalse(KeyboardLearn.letterMeant("eve", 'n', words))
        assertFalse(KeyboardLearn.letterMeant("ha", 'n', words))
        assertFalse(KeyboardLearn.letterMeant("", 'n', words))
    }

    @Test fun plainLettersNeverBecomeALoneLettersPossessive() {
        assertNotEquals("D's", ac().suggest("ds", "sou").correction)
        assertNotEquals("D's", ac().suggest("ds", null).correction)
        // The ordinary apostrophe fixes stay.
        assertEquals("don't", ac().suggest("dont", null).correction)
        assertEquals("I'm", ac().suggest("im", null).correction)
    }

    @Test fun aWordTheCheckTurnedDownStopsCounting() {
        var day = 1L
        val log = LearnLog { day }
        log.used("sounfs"); day = 2; log.used("sounfs")
        log.refuse("sounfs")
        assertTrue(log.refused("Sounfs"))
        day = 3
        repeat(5) { assertFalse(log.used("sounfs")) }
        assertEquals(0, log.uses("sounfs"))
        // It survives a save and load, and saving the word by hand lifts it.
        val back = LearnLog.parse(log.serialize())
        assertTrue(back.refused("sounfs"))
        back.drop("sounfs")
        assertFalse(back.refused("sounfs"))
    }

    @Test fun aCheckThatCouldNotBeMadeAsksAgainAtTheNextUse() {
        var day = 1L
        val log = LearnLog { day }
        log.used("zibblet"); day = 2; log.used("zibblet")
        assertTrue(log.used("zibblet"))
        log.again("zibblet")
        assertTrue(log.used("zibblet"))
    }

    @Test fun theWordCheckOnlyNamesWordsItWasAsked() {
        val asked = listOf("zibblet", "sounfs", "Kowalski", "thr", "teh")
        assertEquals(setOf("sounfs", "thr"), WordCheck.parse("sounfs\nthr\n", asked))
        assertEquals(setOf("sounfs", "thr"), WordCheck.parse("- Sounfs\n- \"thr\"\nsounds", asked))
        assertEquals(setOf("sounfs", "teh"), WordCheck.parse("sounfs, teh", asked))
        assertEquals(emptySet<String>(), WordCheck.parse("NONE", asked))
        assertEquals(emptySet<String>(), WordCheck.parse("None of these are mistakes.", asked))
        // Everything called junk: the question was misread, so nothing goes.
        assertEquals(emptySet<String>(), WordCheck.parse(asked.joinToString("\n"), asked))
        assertTrue(WordCheck.question(listOf("a", "b")).contains("a\nb"))
    }
}
