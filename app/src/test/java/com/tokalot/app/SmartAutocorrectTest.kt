package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The on-phone language model and what the keyboard does with it: ranking, next words, the second look, strength. */
class SmartAutocorrectTest {
    companion object {
        val words: KeyboardWords by lazy { KeyboardTest.fresh() }
        val model: SentenceModel by lazy {
            val net = NextWordModel.parse(File("src/main/assets/keyboard/en.nwp.bin").readBytes())!!
            SentenceModel(net, File("src/main/assets/keyboard/en.nwp.usual").readBytes())
        }
        fun ac() = Autocorrect(words, null)
        fun check(a: Autocorrect = ac()) = SentenceCheck(words, model, a)
        fun typed(s: String) = s.split(' ').map { SentenceCheck.Typed(it) }
    }

    @Test fun modelFileIsTheOneCredited() {
        val bytes = File("src/main/assets/keyboard/en.nwp.bin").readBytes()
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("d0fd7da65f8b9f12f2375f329e764d74db7556878097709def424b1dd79f710b", sha)
        assertEquals(model.net.size + 3, File("src/main/assets/keyboard/en.nwp.usual").readBytes().size) // one a word, and the three markers
        assertTrue(File("src/main/assets/keyboard/en.nwp.NOTICE.md").readText().contains("Destin Moss"))
        assertTrue(File("src/main/assets/keyboard/en.nwp.CONTRIBUTORS.txt").length() > 1000)
    }

    @Test fun damagedModelIsRefused() {
        assertNull(NextWordModel.parse(ByteArray(64)))
        assertNull(NextWordModel.parse(File("src/main/assets/keyboard/en.nwp.bin").readBytes().copyOf(5000)))
    }

    @Test fun modelKnowsWhatComesNext() {
        // The reference answer from OpenSwipe's own reader for this context.
        assertEquals(listOf("thank", "know", "see"), model.after(listOf("i", "would", "like", "to")).top(3))
        val next = model.after(listOf("see", "you"))
        assertTrue(next.logProb("tomorrow")!! > next.logProb("yesterday")!!)
        assertNull(next.logProb("zzyzx"))
    }

    @Test fun sentenceIsCutAtItsStart() {
        assertEquals(listOf("See", "you"), SentenceModel.sentence("Thanks. See you "))
        // A full stop inside a number doesn't end the sentence.
        assertEquals(listOf("it", "costs", "3", "5", "now"), SentenceModel.sentence("it costs 3.5 now"))
        assertEquals(emptyList<String>(), SentenceModel.sentence("Done. "))
        val spans = SentenceModel.spans("ok. well, don't go")
        assertEquals(listOf("well", "don't", "go"), spans.map { it.word })
        assertEquals("don't", "ok. well, don't go".substring(spans[1].start, spans[1].end))
    }

    /** A digit among letters is a thumb one row too high, or one tap too many; real numbers stay as typed. */
    @Test fun aStrayDigitIsASlip() {
        val a = ac()
        fun at(prev: String, typed: String) = a.suggest(typed, prev, null, null, true, next = model.after(prev.split(' ')))
        assertEquals("then", at("i think", "th3n").correction)
        assertEquals("send", at("can you", "s3nd").correction)
        assertEquals("going", at("i am", "g0ing").correction)
        // Offered only: a digit at the end, two letters, or a word the list has with its digit.
        assertNull(at("i will be", "the1").correction); assertTrue("the" in at("i will be", "the1").shown)
        assertNull(at("the", "d0g").correction); assertTrue("dog" in at("the", "d0g").shown)
        assertNull(at("glass of", "h2o").correction)
        assertNull(at("a new", "web3").correction)
        assertNull(at("my", "mp3").correction)
        assertNull(at("on the", "2nd").correction)
        assertNull(at("see you", "b4").correction)
    }

    /** A few pairs typed twice don't push what the sentence calls for off the next-word bar; a real habit still shows. */
    @Test fun habitsAndTheSentenceShareTheBar() {
        val ctx = "i would like to".split(' ')
        val plain = ac().predict("to", 3, "like", model.after(ctx))
        val h = TypingHistory()
        repeat(2) { for (w in listOf("school", "work", "church")) h.used(w, "to", null) }
        val bar = Autocorrect(words, h).predict("to", 3, "like", model.after(ctx))
        assertTrue("$bar keeps something of $plain", bar.any { it in plain })
        // The same three words in a row, many times over: that one is offered.
        repeat(8) { h.used("order", "to", "like") }
        assertTrue("order" in Autocorrect(words, h).predict("to", 3, "like", model.after(ctx)))
        // A name the model has never heard of still gets there on habit alone.
        val n = TypingHistory()
        repeat(6) { n.used("Zorblat", "hi", null) }
        assertTrue("Zorblat" in Autocorrect(words, n).predict("hi", 3, null, model.after(listOf("hi"))))
    }

    /** One or two letters in, the bar has the word the sentence expects, not just the commonest words that start that way. */
    @Test fun theFirstLettersKeepTheExpectedWord() {
        val a = ac()
        fun bar(sentence: String, typed: String): List<String> {
            val ctx = sentence.split(' ')
            return a.suggest(typed, ctx.last(), null, null, true, prev2 = ctx.getOrNull(ctx.size - 2), next = model.after(ctx)).shown
        }
        assertTrue("questions" in bar("please let me know if you have any", "qu"))
        assertTrue("password" in bar("i need to reset my", "pa"))
        assertTrue("hearing" in bar("i look forward to", "he"))
        // Offered, not put in: "pa" and "he" are words, and stay what space leaves.
        val ctx = "i look forward to".split(' ')
        assertNull(a.suggest("he", "to", null, null, true, prev2 = "forward", next = model.after(ctx)).correction)
    }

    /** "its" or "it's", "were" or "we're": one word to the model, told apart by how the long way reads. */
    @Test fun shortFormsAreToldFromTheirTwins() {
        val c = SentenceCheck(words, model, ac())
        fun fix(sentence: String) = c.check(sentence.split(' ').map { SentenceCheck.Typed(it) }, 0, true).joinToString { "${it.from}>${it.to}" }
        assertEquals("its>it's", fix("its raining outside again"))
        assertEquals("it's>its", fix("the dog wagged it's tail at me"))
        assertEquals("we're>were", fix("we're you at home yesterday"))
        assertEquals("were>we're", fix("were going to the store later"))
        assertEquals("", fix("the dog wagged its tail at me"))
        assertEquals("", fix("it's raining outside again"))
        assertEquals("", fix("they were going to call us"))
        assertEquals("", fix("its battery is dead again"))
        // Still another word altogether where that is what fits.
        assertEquals("were>where", fix("were did you put the remote"))
    }

    /** A sentence longer than the model's window costs one step a word, not the whole window again each time. */
    @Test fun aLongSentenceIsReadOnce() {
        val m = SentenceModel(model.net, null)
        val words = ("i was going to tell you about the thing that happened at the store this morning when we were " +
            "waiting in line for coffee and the person in front of us dropped all of their change on the floor and nobody helped").split(' ')
        val before = m.steps
        for (i in 1..words.size) {
            val seen = words.subList(0, i)
            m.after(if (seen.size > SentenceModel.MAX_WORDS) seen.subList(seen.size - SentenceModel.MAX_WORDS, seen.size) else seen)
        }
        assertEquals(words.size, m.steps - before)
        // And what it expects is still about this sentence.
        val window = words.subList(words.size - SentenceModel.MAX_WORDS, words.size)
        assertTrue(m.after(window).top(1)[0] in SentenceModel(model.net, null).after(window).top(5))
    }

    /** Mid-word, the word the sentence expects is on the bar and beats a far-fetched fix of the letters so far. */
    @Test fun theWordBeingTypedIsPredicted() {
        val a = ac()
        fun at(sentence: String, typed: String, xs: FloatArray? = null, ys: FloatArray? = null): Autocorrect.Result {
            val ctx = sentence.split(' ')
            return a.suggest(typed, ctx.last(), xs, ys, true, prev2 = ctx.getOrNull(ctx.size - 2), next = model.after(ctx))
        }
        // Not "the" or "km": the sentence is on its way somewhere.
        assertEquals("think", at("what do you", "thi").correction)
        assertEquals("know", at("let me", "kn").correction)
        assertEquals("happen", at("this is the best thing that could ever", "happ").correction)
        // Taps that could pass for "help" (a low on the e side, p towards l) change nothing about that.
        val c = Qwerty.centers
        val xs = floatArrayOf(c['h']!![0], c['a']!![0] + 0.9f, c['p']!![0] - 0.3f, c['p']!![0] - 0.4f)
        val ys = floatArrayOf(c['h']!![1], c['a']!![1] - 0.45f, c['p']!![1] + 0.4f, c['p']!![1] + 0.4f)
        assertEquals("happen", at("this is the best thing that could ever", "happ", xs, ys).correction)
        // The letters are where the finger landed: a slip in them still finds the word.
        assertTrue("morning" in at("see you in the", "nor").shown)
        // A finished word with a slip in it is still just fixed.
        assertEquals("the", at("i went to", "thw").correction)
        assertEquals("from", at("i got it", "frim").correction)
    }

    /** Space before the word is finished: the word the sentence is waiting for goes in. */
    @Test fun spaceFinishesAnExpectedWord() {
        val a = ac()
        fun fix(sentence: String, typed: String, ac: Autocorrect = a): Autocorrect.Result {
            val ctx = sentence.split(' ')
            return ac.suggest(typed, ctx.last(), null, null, true, prev2 = ctx.getOrNull(ctx.size - 2), next = model.after(ctx))
        }
        assertEquals("absolutely", fix("it was", "absol").correction)
        assertEquals(Autocorrect.Why.COMPLETE, fix("it was", "absol").why)
        assertEquals("tomorrow", fix("see you", "tomor").correction)
        assertEquals("doing", fix("what are you", "doi").correction)
        // Not a word that is one already, not where nothing in particular is expected, not without the sentence, not at Gentle.
        assertNull(fix("check the", "rep").correction)
        assertNull(fix("i use the", "kub").correction)
        assertNull(a.suggest("absol", "was", null, null, true).correction)
        val gentle = ac().also { Strength.GENTLE.apply(it, null) }
        assertNull(fix("it was", "absol", gentle).correction)
    }

    @Test fun theSentenceDecidesBetweenCloseWords() {
        val a = ac()
        fun fix(sentence: String, typed: String): String? {
            val ctx = sentence.split(' ')
            return a.suggest(typed, ctx.last(), null, null, true, prev2 = ctx.getOrNull(ctx.size - 2), next = model.after(ctx)).correction
        }
        assertEquals("time", fix("what", "tine"))
        // The same letters where they are the word meant stay.
        assertNull(fix("the middle", "tine"))
    }

    @Test fun nextWordsComeFromTheModelToo() {
        val a = ac()
        val ctx = listOf("i", "would", "like", "to")
        val with = a.predict("to", 3, "like", model.after(ctx))
        assertEquals(3, with.size)
        assertTrue(with.any { it in setOf("thank", "know", "see") })
    }

    @Test fun earlierWordIsFixedOnceTheSentenceGoesOn() {
        val c = check()
        val fixes = c.check(typed("I need to by a new phone"))
        val f = fixes.single()
        assertEquals("by", f.from); assertEquals("buy", f.to); assertEquals(3, f.index)
        assertTrue(f.sure)
        assertEquals(Autocorrect.Why.SOUND, f.why)
    }

    @Test fun rightWordsAreLeftAlone() {
        val c = check()
        for (s in listOf("I will be there by nine tomorrow", "they went there to see their friends", "it is too late to go now",
            "we need to buy a new one", "your phone is on the table")) {
            assertEquals(s, emptyList<String>(), c.check(typed(s), last = true).filter { it.sure }.map { "${it.from}>${it.to}" })
        }
    }

    @Test fun lastWordOnlyWhenTheSentenceIsDone() {
        val c = check()
        val s = typed("I will see you their")
        assertTrue(c.check(s).none { it.index == 4 })
        assertTrue(c.check(s, last = true).any { it.index == 4 && it.to == "there" })
    }

    @Test fun namesNumbersAndKeptWordsAreNeverTouched() {
        val c = check()
        assertTrue(c.check(typed("I met By at the new place"), last = true).none { it.from == "By" })
        c.keep = { it == "by" }
        assertTrue(c.check(typed("I need to by a new phone")).isEmpty())
    }

    @Test fun gentleNeverChangesAnEarlierWordByItself() {
        val a = ac(); val c = check(a)
        Strength.GENTLE.apply(a, c)
        val f = c.check(typed("I need to by a new phone")).single()
        assertFalse(f.sure)
        Strength.BOLD.apply(a, c)
        assertTrue(c.check(typed("I need to by a new phone")).single().sure)
        Strength.NORMAL.apply(a, c)
        assertEquals(Autocorrect.SURE_ENOUGH, a.sureEnough, 0f); assertEquals(SentenceCheck.SURE, c.sure, 0f)
        assertEquals(Strength.NORMAL, Strength.of("nonsense")); assertEquals(Strength.BOLD, Strength.of("bold"))
        assertEquals(Strength.GENTLE, Strength.NORMAL.gentler())
    }

    @Test fun strengthMovesTheBarForSplits() {
        val gentle = ac().also { Strength.GENTLE.apply(it, null) }
        val bold = ac().also { Strength.BOLD.apply(it, null) }
        assertTrue(gentle.sureEnough > bold.sureEnough)
        assertTrue(gentle.closeEnough < bold.closeEnough)
        // A plain slip is fixed at every strength.
        for (a in listOf(gentle, bold)) assertEquals("the", a.suggest("teh", null, null, null, true).correction)
    }

    @Test fun formalStyleWritesShortFormsOut() {
        val a = ac()
        assertNull(a.suggest("thx", null, null, null, true).correction)
        a.formal = true
        val r = a.suggest("thx", null, null, null, true)
        assertEquals("thanks", r.correction)
        assertEquals(Autocorrect.Why.STYLE, r.why)
        a.keep = { it == "thx" }
        assertNull(a.suggest("thx", null, null, null, true).correction)
    }

    @Test fun correctionsSayWhy() {
        val r = ac().suggest("teh", null, null, null, true)
        assertNotNull(r.why)
        assertTrue(Autocorrect.Why.say(r.why).isNotBlank())
        assertTrue(Autocorrect.Why.say(null).isNotBlank())
    }

    @Test fun wordsOnScreenAreKnownAndWinCloseCalls() {
        val seen = ScreenWords("Zorblat said: are you coming to the Quenby's party? Password1 here")
        assertTrue(seen.has("zorblat")); assertTrue(seen.has("party")); assertFalse(seen.has("pizza"))
        val names = seen.unknown(words).map { it.first }
        assertTrue(names.toString(), "Zorblat" in names)
        assertFalse(names.any { it.any { c -> c.isDigit() } })
        assertTrue(names.none { it.equals("party", ignoreCase = true) })
        assertEquals(0, ScreenWords("").size)
        // A long text is cut, not read whole.
        assertTrue(ScreenWords("word ".repeat(5000) + "tailword").has("word"))
        assertFalse(ScreenWords("word ".repeat(5000) + "tailword").has("tailword"))
    }
}

/** A low tap on c, v, b or n: the letter or the space bar? (A phone test: "ha e" for "have", "I. The" for "in the".) */
class SpaceReachTest {
    private val words get() = SmartAutocorrectTest.words
    private fun after(s: String) = SmartAutocorrectTest.model.after(if (s.isEmpty()) emptyList() else s.split(' '))

    @Test fun theSentenceLetsTheLetterWin() {
        assertTrue(KeyboardLearn.letterFits("ha", 'v', words, after("and i")))
        assertTrue(KeyboardLearn.letterFits("i", 'n', words, after("the best thing that could have happened")))
        assertTrue(KeyboardLearn.letterFits("sou", 'n', words, null))
    }

    @Test fun aFinishedWordStillGetsItsSpace() {
        assertFalse(KeyboardLearn.letterFits("can", 'n', words, after("i")))
        assertFalse(KeyboardLearn.letterFits("the", 'n', words, after("on")))
        assertFalse(KeyboardLearn.letterFits("is", 'n', words, after("it")))
        assertFalse(KeyboardLearn.letterFits("you", 'v', words, after("see")))
        assertFalse(KeyboardLearn.letterFits("to", 'b', words, after("i want")))
        assertFalse(KeyboardLearn.letterFits("a", 'n', words, after("it was")))
        // Without the model, a known short word is finished, as before.
        assertFalse(KeyboardLearn.letterFits("ha", 'v', words, null))
    }

    @Test fun piecesArePutBackTogether() {
        assertTrue(KeyboardLearn.joinFits("ha", 'v', "e", words, after("and i")))
        assertTrue(KeyboardLearn.joinFits("ha", 'v', "e", words, null))
        assertTrue(KeyboardLearn.joinFits("e", 'v', "ery", words, after("we go")))
        assertTrue(KeyboardLearn.joinFits("so", 'u', "nds", words, null))
    }

    /** From a phone test: "drank the I k", "it was a solutely crazy". The taps landed on the space bar itself. */
    @Test fun anOrdinarySpaceCanHaveBeenALetter() {
        assertEquals('n', KeyboardLearn.joinLetter("i", "k", words, after("they ate the markers and drank the")))
        assertEquals('b', KeyboardLearn.joinLetter("a", "solutely", words, after("it was")))
        assertEquals('v', KeyboardLearn.joinLetter("ha", "e", words, null))
        // Two words stay two words, and so does a word and what's left of one typed without its apostrophe.
        assertNull(KeyboardLearn.joinLetter("a", "lot", words, after("thanks")))
        assertNull(KeyboardLearn.joinLetter("he", "s", words, after("i think")))
        assertNull(KeyboardLearn.joinLetter("plan", "b", words, after("we need a")))
        assertNull(KeyboardLearn.joinLetter("i", "a", words, null))
        assertNull(KeyboardLearn.joinLetter("the", "qzx", words, null))
    }

    /** From the same test: real words, wrong in the sentence. "hi" is "go" with both taps one key off. */
    @Test fun aShortWordWrongAtEveryLetterIsRead() {
        val c = SmartAutocorrectTest.check()
        val fixes = c.check(SmartAutocorrectTest.typed("when i was walking to hi to church and then turn around a go back to school"), 0, true)
        assertEquals(listOf("hi->go", "a->and"), fixes.filter { it.sure }.map { it.from + "->" + it.to })
        for (fine in listOf("i said hi to her", "hi how are you", "we can go to the store", "it was a good day for it"))
            assertTrue(fine, c.check(SmartAutocorrectTest.typed(fine), 0, true).none { it.sure })
        assertEquals("lot", c.check(SmartAutocorrectTest.typed("a pot better"), 0, true).single().to)
    }

    /** From a phone test: "what I was wanting to do with mj life". j is too far from y for the keys to explain it. */
    @Test fun theSentenceFixesAShortTypoTheKeysCant() {
        val a = SmartAutocorrectTest.ac()
        val ctx = "what i was wanting to do with"
        val r = a.suggest("mj", "with", null, null, true, prev2 = "do", next = after(ctx))
        assertEquals("my", r.correction)
        assertEquals(Autocorrect.Why.SENTENCE, r.why)
        // Not without a sentence to go on, not at Gentle, and never a real word or one typed with a capital.
        assertNull(a.suggest("mj", null, null, null, true).correction)
        assertNull(a.suggest("Mj", "with", null, null, true, prev2 = "do", next = after(ctx)).correction?.takeIf { it == "my" })
        Strength.GENTLE.apply(a, null)
        assertNull(a.suggest("mj", "with", null, null, true, prev2 = "do", next = after(ctx)).correction)
    }

    @Test fun twoRealWordsStayTwo() {
        assertFalse(KeyboardLearn.joinFits("i", 'n', "the", words, after("that happened")))
        assertFalse(KeyboardLearn.joinFits("a", 'n', "other", words, null))
        assertFalse(KeyboardLearn.joinFits("so", 'n', "is", words, after("and")))
        assertFalse(KeyboardLearn.joinFits("ca", 'n', "zzq", words, null))
    }
}

/** The last few words read again as one run of taps: see [TapDecoder]. Cases from phone tests. */
class TapDecoderTest {
    private fun decoder() = TapDecoder(SmartAutocorrectTest.words, SmartAutocorrectTest.model, SmartAutocorrectTest.ac())
    private fun pieces(s: String) = s.split(' ').map { TapDecoder.Piece(if (it == "I") "i" else it, it) }
    private fun read(before: String, typed: String, d: TapDecoder = decoder()) =
        d.decode(if (before.isEmpty()) emptyList() else before.split(' '), pieces(typed))

    @Test fun aSpaceThatWasALetter() {
        read("it", "was a solutely")!!.let { assertEquals("a solutely", it.from); assertEquals("absolutely", it.to); assertEquals(Autocorrect.Why.SPACE, it.why) }
        read("they ate the markers and", "drank the I k")!!.let { assertEquals("I k", it.from); assertEquals("ink", it.to) }
        read("and", "i ha e")!!.let { assertEquals("ha e", it.from); assertEquals("have", it.to) }
        // Two of them in one word.
        read("of the day", "i was ha I g")!!.let { assertEquals("ha I g", it.from); assertEquals("having", it.to) }
    }

    @Test fun aWordWrongAtEveryKeyIsReadWithItsNeighbours() {
        read("when i was", "walking to hi to")!!.let { assertEquals("hi", it.from); assertEquals("go", it.to); assertEquals(Autocorrect.Why.BACK, it.why) }
        read("what i was wanting to", "do with mj life")!!.let { assertEquals("mj", it.from); assertEquals("my", it.to) }
    }

    @Test fun aLetterThatWasTheSpaceBar() {
        read("can", "you turn the heatcup")!!.let { assertEquals("heatcup", it.from); assertEquals("heat up", it.to); assertEquals(Autocorrect.Why.SPACE, it.why) }
        read("", "we should probably meavecnpw")!!.let { assertEquals("leave now", it.to) }
        // A garbled word has less to prove than a real one, even as the last word.
        read("it", "is not wormong")!!.let { assertEquals("wormong", it.from); assertEquals("working", it.to) }
    }

    @Test fun goodTypingIsLeftAlone() {
        for (s in listOf("see you at the game", "i said hi to her", "we can go to the store", "thanks a lot for that", "plan b is to wait", "he is on the way now")) {
            val w = s.split(' ')
            for (n in 2..w.size) assertNull(s, read(w.subList(0, maxOf(0, n - TapDecoder.WINDOW)).joinToString(" "), w.subList(maxOf(0, n - TapDecoder.WINDOW), n).joinToString(" ")))
        }
    }

    @Test fun namesNumbersAndKeptWordsAreNotTouched() {
        // A capital mid-sentence is a name; a word the user put back is theirs.
        assertNull(read("i saw", "Hte dog and"))
        val d = decoder().also { it.keep = { w -> w == "solutely" } }
        assertNull(read("it", "was a solutely", d))
        // Gentle never changes earlier words.
        val g = decoder().also { Strength.GENTLE.apply(SmartAutocorrectTest.ac(), null, it) }
        assertNull(read("it", "was a solutely", g))
    }

    @Test fun aStoppedReadingGivesNothing() {
        val d = decoder().also { it.stop = { true } }
        assertNull(read("it", "was a solutely", d))
    }
}


class SwipeSentenceTest {
    private val words get() = SmartAutocorrectTest.words
    private val model get() = SmartAutocorrectTest.model

    /** Swipes [word] straight through its keys' centres on a 100 x 135 keyboard. */
    private fun swipe(g: Glide, word: String) {
        val kw = 100f; val kh = 135f
        val centers = Qwerty.centers.mapValues { floatArrayOf(it.value[0] * kw, it.value[1] * kh) }
        g.setLayout(centers, kw, kh)
        val keys = word.map { centers.getValue(it) }
        g.start(keys[0][0], keys[0][1])
        for (i in 1 until keys.size) {
            val a = keys[i - 1]; val b = keys[i]
            for (s in 1..10) g.add(a[0] + (b[0] - a[0]) * s / 10, a[1] + (b[1] - a[1]) * s / 10)
        }
    }

    @Test fun theSentencePicksBetweenSwipesThatLookAlike() {
        // "to" and "too" are the same swipe: the words before decide.
        val g = Glide(words)
        swipe(g, "too")
        assertEquals("too", g.candidates(3, "way", next = model.after(listOf("it", "is", "way"))).first().form)
        swipe(g, "to")
        assertEquals("to", g.candidates(3, "want", next = model.after(listOf("i", "want"))).first().form)
    }

    @Test fun aSwipeIsReadAgainOnceTheNextWordsAreIn() {
        val cands = listOf(Glide.Candidate("the", -2f, -5f), Glide.Candidate("there", -2.5f, -6f))
        assertEquals("there", Glide.rethink(cands, "the", emptyList(), listOf("is", "a"), model))
        assertNull(Glide.rethink(cands, "the", listOf("i", "fixed"), listOf("car", "today"), model))
        // Nothing after it yet: nothing to go on.
        assertNull(Glide.rethink(cands, "the", emptyList(), emptyList(), model))
    }
}
